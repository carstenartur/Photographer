package com.photographer.focusstack.cr3.imageio;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.imageio.stream.ImageInputStreamImpl;

/**
 * Seekable input for immutable HTTP(S) RAW objects. The caller chooses a trusted URI.
 * Reads only 206 responses and retains at most 32 aligned blocks (2 MiB).
 * A strong ETag pins subsequent reads when available. No redirects or full-download fallback.
 */
public final class HttpRangeImageInputStream extends ImageInputStreamImpl {
    private static final int BLOCK = 65536;
    private static final Pattern RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)");
    private final URI uri;
    private final long budget;
    private final LinkedHashMap<Long, byte[]> blocks = new LinkedHashMap<>(32, .75f, true);
    private long size = -1;
    private long transferred;
    private String etag;

    public HttpRangeImageInputStream(URI uri, long byteBudget) throws IOException {
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || byteBudget < BLOCK) {
            throw new IllegalArgumentException("Expected an HTTP(S) URI and a budget of at least 65536 bytes");
        }
        this.uri = uri;
        budget = byteBudget;
        block(0);
    }

    @Override public long length() { return size; }
    public long bytesTransferred() { return transferred; }

    private byte[] block(long first) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("HTTP image read interrupted");
        byte[] cached = blocks.get(first);
        if (cached != null) return cached;
        long last = size < 0 ? BLOCK - 1 : first + Math.min(BLOCK, size - first) - 1;
        if (last - first + 1 > budget - transferred) throw new IOException("HTTP range byte budget exceeded");
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Range", "bytes=" + first + "-" + last);
        if (etag != null) connection.setRequestProperty("If-Match", etag);
        try {
            int status = connection.getResponseCode();
            if (status != 206) throw new IOException("Expected HTTP 206, got " + status);
            String encoding = connection.getContentEncoding();
            if (encoding != null && !encoding.equalsIgnoreCase("identity")) throw new IOException("Encoded range");
            String tag = connection.getHeaderField("ETag");
            if (etag != null && !etag.equals(tag)) throw new IOException("RAW object changed");
            var range = RANGE.matcher(Objects.toString(connection.getHeaderField("Content-Range"), ""));
            if (!range.matches()) throw new IOException("Missing or malformed Content-Range");
            long total = Long.parseLong(range.group(3));
            long end = Math.min(last, total - 1);
            if (first != Long.parseLong(range.group(1)) || end != Long.parseLong(range.group(2))
                    || end < first || (size >= 0 && total != size)) throw new IOException("Inconsistent Content-Range");
            int count = Math.toIntExact(end - first + 1);
            try (var body = connection.getInputStream()) {
                byte[] data = body.readNBytes(count + 1);
                transferred += data.length;
                if (data.length != count) throw new IOException("Incorrect range length");
                if (size < 0 && tag != null && tag.startsWith("\"")) etag = tag;
                size = total;
                if (blocks.size() == 32) blocks.pollFirstEntry();
                blocks.put(first, data);
                return data;
            }
        } catch (NumberFormatException ex) {
            throw new IOException("Invalid HTTP range number", ex);
        } finally {
            connection.disconnect();
        }
    }

    @Override public int read() throws IOException {
        checkClosed();
        bitOffset = 0;
        if (streamPos >= size) return -1;
        byte[] data = block(streamPos / BLOCK * BLOCK);
        return data[(int) (streamPos++ % BLOCK)] & 255;
    }

    @Override public int read(byte[] out, int start, int count) throws IOException {
        checkClosed();
        Objects.checkFromIndexSize(start, count, out.length);
        bitOffset = 0;
        if (count == 0) return 0;
        if (streamPos >= size) return -1;
        int n = 0;
        while (n < count && streamPos < size) {
            byte[] data = block(streamPos / BLOCK * BLOCK);
            int offset = (int) (streamPos % BLOCK);
            int chunk = Math.min(count - n, data.length - offset);
            System.arraycopy(data, offset, out, start + n, chunk);
            streamPos += chunk;
            n += chunk;
        }
        return n;
    }

    @Override public void close() throws IOException {
        blocks.clear();
        super.close();
    }
}
