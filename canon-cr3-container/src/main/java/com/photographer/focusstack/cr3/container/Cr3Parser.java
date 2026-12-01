package com.photographer.focusstack.cr3.container;

import com.photographer.focusstack.cr3.Cr3FormatException;
import com.photographer.focusstack.cr3.bmff.CcdtEntry;
import com.photographer.focusstack.cr3.bmff.CctpBox;
import com.photographer.focusstack.cr3.bmff.Cmp1Box;
import com.photographer.focusstack.cr3.bmff.CncvBox;
import com.photographer.focusstack.cr3.bmff.CtboBox;
import com.photographer.focusstack.cr3.bmff.FtypBox;
import com.photographer.focusstack.cr3.bmff.Iad1Box;
import com.photographer.focusstack.cr3.bmff.IsoBox;
import com.photographer.focusstack.cr3.bmff.IsoBmffReader;
import com.photographer.focusstack.cr3.bmff.PrvwBox;
import com.photographer.focusstack.cr3.bmff.ThmbBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses a Canon CR3 file into a {@link Cr3Container} structure.
 */
public final class Cr3Parser {

    private static final Logger LOG = LoggerFactory.getLogger(Cr3Parser.class);

    private Cr3Parser() {}

    /**
     * Parses the CR3 container from the stream's current position. Box, track and
     * CTBO positions in the result address the supplied stream.
     *
     * @param input stream positioned at the first box of the CR3 image
     * @return the parsed container and track descriptors
     * @throws Cr3FormatException if the container lacks a required box or a CR3 brand
     * @throws IOException if the container cannot be read
     */
    public static Cr3Container parse(ImageInputStream input) throws Cr3FormatException, IOException {
        return parse(input, false);
    }

    /** Server-side RAW inspection omits embedded cover bytes and their unrelated CTBO table. */
    public static Cr3Container parseSensorTracks(ImageInputStream input) throws Cr3FormatException, IOException {
        return parse(input, true);
    }

    private static Cr3Container parse(ImageInputStream input, boolean sensorOnly) throws IOException, Cr3FormatException {
        input.setByteOrder(ByteOrder.BIG_ENDIAN);

        long origin = input.getStreamPosition();
        List<IsoBox> boxes = IsoBmffReader.readBoxes(input, origin, input.length(), sensorOnly ? 1024 : 65_536);
        if (boxes.isEmpty()) {
            throw new Cr3FormatException("No boxes found in file");
        }

        IsoBox ftypIsoBox = findBox(boxes, "ftyp");
        if (ftypIsoBox == null) {
            throw new Cr3FormatException("Missing ftyp box — not a valid BMFF file");
        }

        FtypBox ftypBox = FtypBox.parse(input, ftypIsoBox);
        if (!ftypBox.isCr3()) {
            throw new Cr3FormatException(
                    "Not a CR3 file: major brand is '%s'".formatted(ftypBox.majorBrand()));
        }

        IsoBox moovBox = findBox(boxes, "moov");
        if (moovBox == null) {
            throw new Cr3FormatException("Missing moov box");
        }

        IsoBox mdatBox = findBox(boxes, "mdat");
        if (mdatBox == null) {
            throw new Cr3FormatException("Missing mdat box");
        }

        // Parse Canon-specific boxes from moov
        CncvBox cncvBox = null;
        CctpBox cctpBox = null;
        CtboBox ctboBox = null;
        ThmbBox thmbBox = null;
        PrvwBox prvwBox = null;

        IsoBox cncvIso = moovBox.findDescendant("CNCV");
        if (cncvIso != null) {
            try { cncvBox = CncvBox.parse(input, cncvIso); } catch (IOException | RuntimeException e) {
                LOG.warn("Failed to parse CNCV box", e);
            }
        }

        IsoBox cctpIso = moovBox.findDescendant("CCTP");
        if (cctpIso != null) {
            try { cctpBox = CctpBox.parse(input, cctpIso); } catch (IOException | RuntimeException e) {
                cctpBox = new CctpBox(List.of()); // A malformed descriptor table cannot establish sensor roles.
                LOG.warn("Failed to parse CCTP box", e);
            }
        }

        IsoBox ctboIso = moovBox.findDescendant("CTBO");
        if (!sensorOnly && ctboIso != null) {
            try { ctboBox = CtboBox.parse(input, ctboIso, origin); } catch (IOException | RuntimeException e) {
                LOG.warn("Failed to parse CTBO box", e);
            }
        }

        IsoBox thmbIso = moovBox.findDescendant("THMB");
        if (!sensorOnly && thmbIso != null) {
            try { thmbBox = ThmbBox.parse(input, thmbIso); } catch (IOException | RuntimeException e) {
                LOG.warn("Failed to parse THMB box", e);
            }
        }

        // Parse PRVW from top-level uuid boxes.
        // IsoBmffReader now identifies the Canon PRVW UUID (EA F4 2B 5E...) and correctly
        // skips the 8-byte Canon header before the PRVW child box, so findChild("PRVW") works.
        for (IsoBox box : boxes) {
            if (!sensorOnly && "uuid".equals(box.type())) {
                IsoBox prvwChild = box.findChild("PRVW");
                if (prvwChild != null) {
                    try { prvwBox = PrvwBox.parse(input, prvwChild); }
                    catch (IOException | RuntimeException e) {
                        LOG.warn("Failed to parse PRVW box", e);
                    }
                    break;
                }
            }
        }

        List<Cr3Track> tracks = parseTracks(input, moovBox, boxes.stream().filter(b -> "mdat".equals(b.type())).toList(), cctpBox, origin, sensorOnly ? 4096 : Cr3SampleTable.MAX_SAMPLES);

        return new Cr3Container(ftypBox, moovBox, mdatBox, boxes, tracks,
                cncvBox, cctpBox, ctboBox, thmbBox, prvwBox);
    }

    /**
     * Tests for a CR3 brand in the first box at the stream's current position.
     * Restores the byte position, bit offset and byte order before returning.
     *
     * @param input stream positioned at the candidate file's first box
     * @return true if the first box identifies a CR3 file
     * @throws IOException if an I/O error prevents probing or restoring the stream
     */
    public static boolean isCr3(ImageInputStream input) throws IOException {
        long start = input.getStreamPosition();
        ByteOrder order = input.getByteOrder();
        input.mark();
        try {
            input.setByteOrder(ByteOrder.BIG_ENDIAN);
            long size = input.readUnsignedInt();
            if (input.readInt() != 0x66747970) { // ftyp
                return false;
            }
            boolean extended = size == 1;
            if (extended) {
                size = input.readLong();
            }
            long length = input.length();
            if (!extended && size == 0 && length >= 0) {
                size = length - start;
            }
            int headerSize = extended ? 16 : 8;
            boolean unknownEnd = !extended && size == 0 && length < 0;
            if (!unknownEnd && (size < headerSize + 8 || (length >= 0 && size > length - start))) {
                return false;
            }
            IsoBox ftyp = new IsoBox("ftyp", size, start, List.of(), extended);
            return FtypBox.parse(input, ftyp).isCr3();
        } catch (java.io.EOFException e) {
            return false;
        } finally {
            input.setByteOrder(order);
            input.reset();
        }
    }

    private static List<Cr3Track> parseTracks(ImageInputStream input, IsoBox moovBox, List<IsoBox> media,
                                               CctpBox cctpBox, long origin, int remaining) throws IOException {
        List<Cr3Track> tracks = new ArrayList<>();
        int trackIndex = 0;

        for (IsoBox child : moovBox.children()) {
            if ("trak".equals(child.type())) {
                if (trackIndex >= 256) throw new IOException("CR3 track count exceeds supported limit");
                Cr3Track track = parseTrack(input, child, trackIndex, media, cctpBox, origin, remaining);
                if (track != null) {
                    tracks.add(track);
                    remaining -= track.sampleCount();
                }
                trackIndex++;
            }
        }

        return tracks;
    }

    private static Cr3Track parseTrack(ImageInputStream input, IsoBox trakBox, int index,
                                        List<IsoBox> media, CctpBox cctpBox, long origin, int remaining) throws IOException {
        IsoBox mdiaBox = trakBox.findChild("mdia");
        if (mdiaBox == null) { LOG.warn("Track {} has no mdia box", index); return null; }

        IsoBox minfBox = mdiaBox.findChild("minf");
        if (minfBox == null) { LOG.warn("Track {} has no minf box", index); return null; }

        IsoBox stblBox = minfBox.findChild("stbl");
        if (stblBox == null) { LOG.warn("Track {} has no stbl box", index); return null; }

        IsoBox stsdBox = stblBox.findChild("stsd");
        int width = 0;
        int height = 0;
        String codecType = "";
        boolean jpegChild = false;
        Cmp1Box cmp1Box = null;
        Iad1Box iad1Box = null;

        if (stsdBox != null) {
            if (stsdBox.dataSize() < 8) throw new IOException("Truncated sample description");
            input.seek(stsdBox.dataOffset());
            if (input.readInt() != 0) throw new IOException("Unsupported sample description version");
            long count = input.readUnsignedInt();
            if (count > 0) {
                if (stsdBox.dataSize() < 24) throw new IOException("Truncated sample entry");
                long entrySize = input.readUnsignedInt();
                if (entrySize < 16 || entrySize > stsdBox.dataSize() - 8) {
                    throw new IOException("Invalid sample description extent");
                }
                byte[] entryType = new byte[4];
                input.readFully(entryType);
                codecType = new String(entryType, java.nio.charset.StandardCharsets.US_ASCII);
                input.skipBytes(8);
                if ("CRAW".equals(codecType) || codecType.equalsIgnoreCase("jpeg")) {
                    if (entrySize < 36) throw new IOException("Truncated visual sample entry");
                    input.skipBytes(16);
                    width = input.readUnsignedShort();
                    height = input.readUnsignedShort();
                }

                if ("CRAW".equals(codecType)) {
                    IsoBox crawBox = stsdBox.findChild("CRAW");
                    if (crawBox != null && crawBox.offset() == stsdBox.dataOffset() + 8) {
                        jpegChild = crawBox.findChild("JPEG") != null || crawBox.findChild("jpeg") != null;
                        IsoBox cmp1Iso = crawBox.findChild("CMP1");
                        if (cmp1Iso != null) {
                            try { cmp1Box = Cmp1Box.parse(input, cmp1Iso); } catch (IOException | RuntimeException e) {
                                LOG.warn("Failed to parse CMP1 box in track {}", index, e);
                            }
                        }
                        IsoBox cdi1Box = crawBox.findChild("CDI1");
                        if (cdi1Box != null) {
                            IsoBox iad1Iso = cdi1Box.findChild("IAD1");
                            if (iad1Iso != null) {
                                try { iad1Box = Iad1Box.parse(input, iad1Iso); } catch (IOException | RuntimeException e) {
                                    LOG.warn("Failed to parse IAD1 box in track {}", index, e);
                                }
                            }
                        }
                    }
                }
            }
        }

        var samples = Cr3SampleTable.read(input, stblBox, media, origin, remaining);
        if (!samples.isEmpty() && codecType.isEmpty()) throw new IOException("Missing sample description");
        var first = samples.isEmpty() ? new Cr3Sample(0, 0, -1, -1) : samples.getFirst();
        long timeScale = Cr3SampleTable.timeScale(input, mdiaBox.findChild("mdhd"));
        Cr3Track.TrackType type = determineTrackType(index, codecType, cmp1Box, jpegChild, cctpBox);

        CompressionMode compressionMode;
        if (cmp1Box != null) {
            compressionMode = cmp1Box.isLossless() ? CompressionMode.RAW_LOSSLESS : CompressionMode.CRAW_LOSSY;
        } else {
            compressionMode = determineCompressionMode(codecType);
        }

        return new Cr3Track(index, type, first.offset(), first.size(), width, height, codecType,
                compressionMode, cmp1Box, iad1Box, samples, timeScale);
    }

    private static Cr3Track.TrackType determineTrackType(int index, String codec, Cmp1Box cmp1,
                                                          boolean jpegChild, CctpBox descriptors) {
        boolean jpeg = jpegChild || codec.equalsIgnoreCase("jpeg");
        boolean sensor = "CRAW".equals(codec) && cmp1 != null && !jpeg;
        CcdtEntry declared = null;
        if (descriptors != null) {
            for (var entry : descriptors.entries()) {
                if (entry.trakIndex() != index + 1) continue;
                if (declared != null && !declared.equals(entry)) return Cr3Track.TrackType.UNKNOWN;
                declared = entry;
            }
        }
        if (declared != null) {
            if (declared.imageType() < 0 || declared.imageType() > Integer.MAX_VALUE) return Cr3Track.TrackType.UNKNOWN;
            return switch ((int) declared.imageType()) {
                case 0 -> sensor ? Cr3Track.TrackType.CRX_BIG : Cr3Track.TrackType.UNKNOWN;
                case 1 -> sensor ? Cr3Track.TrackType.CRX_SMALL : Cr3Track.TrackType.UNKNOWN;
                case 2, 16 -> jpeg ? Cr3Track.TrackType.JPEG_BIG : Cr3Track.TrackType.UNKNOWN;
                case 4 -> sensor ? Cr3Track.TrackType.CRX_DUAL_PIXEL : Cr3Track.TrackType.UNKNOWN;
                case 256 -> sensor && declared.dualPixelFlag() == 1
                        ? Cr3Track.TrackType.CRX_DUAL_PIXEL : Cr3Track.TrackType.UNKNOWN;
                default -> Cr3Track.TrackType.UNKNOWN;
            };
        }
        if (sensor && descriptors == null) return Cr3Track.TrackType.CRX_RAW;
        if (!jpeg) return Cr3Track.TrackType.UNKNOWN;
        if (jpegChild) return Cr3Track.TrackType.JPEG_BIG;
        return index == 0 ? Cr3Track.TrackType.JPEG_THUMBNAIL : Cr3Track.TrackType.JPEG_PREVIEW;
    }

    private static CompressionMode determineCompressionMode(String codecType) {
        if (!"CRAW".equals(codecType)) {
            return CompressionMode.UNKNOWN;
        }
        return CompressionMode.RAW_LOSSLESS;
    }

    private static IsoBox findBox(List<IsoBox> boxes, String type) {
        for (IsoBox box : boxes) {
            if (box.type().equals(type)) return box;
        }
        return null;
    }
}
