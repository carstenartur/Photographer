package com.photographer.focusstack.cr3.processing;

import static com.photographer.focusstack.cr3.processing.LensProfiles.canonModel;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** Only verified camera modes and centered, rectilinear calibrations. */
final class LensfunCatalog {
    private static final int FILE_LIMIT = 4 << 20;
    private static final String HEADER = "<!DOCTYPE lensdatabase SYSTEM \"lensfun-database.dtd\">";
    private final Map<String, LocalLens> lenses;
    private final List<String> diagnostics;

    private LensfunCatalog(Builder b) {
        lenses = Map.copyOf(b.lenses);
        diagnostics = List.copyOf(b.messages);
    }

    List<String> diagnostics() { return diagnostics; }

    Optional<LensSource.Match> find(LensSource.Capture c) {
        if (c.camera() == null || !Double.isFinite(c.focal()) || c.focal() <= 0) return Optional.empty();
        Body body = Body.of(canonModel(c.camera()));
        if (body == null || body.width != c.width() || body.height != c.height()) return Optional.empty();
        String key = body == Body.G5 ? body.mount : c.lens() == null ? "" : canonModel(c.lens());
        var lens = lenses.get(key);
        return lens == null ? Optional.empty() : lens.match(c);
    }

    enum Body {
        G5("POWERSHOTG5XMARKII", "canonG5X2", 2.73, 5496, 3668),
        R("EOSR", "Canon RF", 1, 6744, 4500);

        final String model, mount;
        final double crop;
        final int width, height;

        Body(String model, String mount, double crop, int width, int height) {
            this.model = model;
            this.mount = mount;
            this.crop = crop;
            this.width = width;
            this.height = height;
        }

        static Body of(String model) {
            for (Body b : values()) if (b.model.equals(model)) return b;
            return null;
        }
    }

    static LensfunCatalog read(Path directory) throws IOException {
        var b = new Builder();
        try (var files = Files.list(directory)) {
            var paths = files.filter(p -> p.toString().endsWith(".xml")).limit(257).sorted().toList();
            if (paths.isEmpty() || paths.size() > 256) throw new IOException("Expected 1–256 Lensfun XML files");
            int remaining = 32 << 20;
            for (Path path : paths) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Expected a regular Lensfun file: " + path);
                }
                try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] data = input.readNBytes(FILE_LIMIT + 1);
                    remaining -= data.length;
                    if (data.length > FILE_LIMIT || remaining < 0) throw new IOException("Lensfun size limit: " + path);
                    b.parse(data, path);
                }
            }
        }
        b.lenses.entrySet().removeIf(e -> !b.cameras.contains(e.getValue().body()));
        return new LensfunCatalog(b);
    }

    private static final class Builder {
        final Map<String, LocalLens> lenses = new HashMap<>();
        final Set<String> ambiguous = new HashSet<>();
        final Set<Body> cameras = new HashSet<>();
        final Set<Body> duplicates = new HashSet<>();
        final List<String> messages = new ArrayList<>();

        void parse(byte[] data, Path path) throws IOException {
            try {
                var factory = DocumentBuilderFactory.newDefaultInstance();
                factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
                factory.setAttribute("jdk.xml.maxElementDepth", "12");
                factory.setAttribute("jdk.xml.elementAttributeLimit", "32");
                factory.setXIncludeAware(false);
                factory.setExpandEntityReferences(false);
                var parser = factory.newDocumentBuilder();
                parser.setErrorHandler(new DefaultHandler());
                // Drop only the database's literal inert header. Never resolve a DTD.
                if (new String(data, 0, Math.min(data.length, HEADER.length()), StandardCharsets.US_ASCII).equals(HEADER)) {
                    data = java.util.Arrays.copyOfRange(data, HEADER.length(), data.length);
                }
                var root = parser.parse(new ByteArrayInputStream(data)).getDocumentElement();
                if (!root.getTagName().equals("lensdatabase")
                        || !Set.of("1", "2").contains(root.getAttribute("version"))) {
                    throw new IOException("Unsupported Lensfun database: " + path);
                }
                String revision = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
                for (Element e : children(root)) {
                    if (!Set.of("camera", "lens").contains(e.getTagName())) continue;
                    try {
                        register(e, "local/" + path.getFileName() + "/" + revision);
                    } catch (IllegalArgumentException ex) {
                        messages.add(path.getFileName() + ": " + ex.getMessage());
                    }
                }
            } catch (ParserConfigurationException | SAXException | NoSuchAlgorithmException ex) {
                throw new IOException("Cannot read Lensfun XML " + path + ": " + ex.getMessage(), ex);
            }
        }

        void register(Element e, String source) {
            if (!"Canon".equalsIgnoreCase(text(e, "maker"))) return;
            String name = canonModel(text(e, "model"));
            if (name.isBlank()) throw new IllegalArgumentException("Missing model");
            String mount = text(e, "mount");
            if (e.getTagName().equals("camera")) {
                Body body = Body.of(name);
                if (body == null || !body.mount.equals(mount) || !compatible(e, body)) return;
                if (duplicates.contains(body) || !cameras.add(body)) {
                    cameras.remove(body);
                    duplicates.add(body);
                    messages.add("Ambiguous camera " + name);
                }
                return;
            }
            Body body = mount.equals(Body.G5.mount) ? Body.G5 : Body.R;
            if (!body.mount.equals(mount) || !compatible(e, body)) return;
            if (body == Body.R && !name.startsWith("RF")) return;
            if (!Set.of("", "rectilinear").contains(text(e, "type"))
                    || !Set.of("", "3:2", "1.5").contains(text(e, "aspect-ratio"))
                    || !elements(e, "center").isEmpty()) {
                throw new IllegalArgumentException("Unsupported geometry for " + name);
            }
            String key = body == Body.G5 ? mount : name;
            if (ambiguous.contains(key) || lenses.containsKey(key)) {
                lenses.remove(key);
                ambiguous.add(key);
                messages.add("Ambiguous lens " + key);
                return;
            }
            var calibration = elements(e, "calibration");
            if (calibration.size() != 1 || calibration.getFirst().hasAttributes()) {
                throw new IllegalArgumentException("Expected one unqualified calibration for " + name);
            }
            lenses.put(key, LocalLens.parse(body, source + "/" + name, calibration.getFirst(), messages));
        }

        boolean compatible(Element e, Body body) {
            return Double.parseDouble(text(e, "cropfactor")) == body.crop;
        }
    }

    static List<Element> children(Element parent) {
        var list = new ArrayList<Element>();
        for (var n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) list.add(e);
        }
        return list;
    }

    private static List<Element> elements(Element parent, String tag) {
        return children(parent).stream().filter(e -> e.getTagName().equals(tag) && !e.hasAttribute("lang")).toList();
    }

    private static String text(Element parent, String tag) {
        var matches = elements(parent, tag);
        if (matches.size() > 1) throw new IllegalArgumentException("Ambiguous " + tag);
        return matches.isEmpty() ? "" : matches.getFirst().getTextContent().strip();
    }
}
