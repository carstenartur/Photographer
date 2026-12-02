package com.photographer.focusstack.camera.rawframes;

import com.photographer.focusstack.analysis.service.RawDecodeBudget;
import com.photographer.focusstack.camera.exception.CameraException;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.camera.service.StackingJobService;
import com.photographer.focusstack.cr3.Cr3Exception;
import com.photographer.focusstack.cr3.container.*;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.imageio.Cr3FrameExport;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;
import java.io.*;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.zip.*;

@Service
public final class JobRawFrames {
    // Web inspection accepts at most 1,024 boxes and 4,096 samples, and skips embedded JPEGs.
    // The metadata allowance includes bounded TIFF arrays, MakerNote maps and CTMD calibration.
    private static final long INDEX_BYTES = 1L << 20;
    private static final long METADATA_BYTES = 8L << 20;
    private static final long MAX_EXPORT = 512L << 20;
    private static final long MAX_PIXELS = 100_000_000;
    private final Semaphore requests = new Semaphore(8);
    private final StackingJobService jobs;
    private final FrameDataStore originals;
    private final RawDecodeBudget budget;

    JobRawFrames(StackingJobService jobs, FrameDataStore originals, RawDecodeBudget budget) {
        this.jobs = jobs;
        this.originals = originals;
        this.budget = budget;
    }

    public record Track(int index, String role, int count, int width, int height, long timeScale) {}
    public record Catalog(int primaryTrack, boolean calibratedFirstFrame, List<Track> tracks) {}
    public record Sample(int index, long offset, long bytes, long decodeTime, long duration) {}

    public static final class Problem extends RuntimeException {
        final HttpStatus status;
        public HttpStatus status() { return status; }
        Problem(HttpStatus status, String message) { super(message); this.status = status; }
    }

    private interface Operation<T> { T run(Cr3Decoder decoder) throws IOException, Cr3Exception; }

    private OriginalFrame member(String jobId, String frameId) {
        try {
            if (!jobs.getJob(jobId).frames().contains(frameId)) throw missing();
        } catch (CameraException missingJob) { throw missing(); }
        return originals.getOriginalFrame(frameId);
    }

    private <T> T read(OriginalFrame original, long bytes, boolean metadata, Operation<T> operation) {
        if (original == null) throw missing();
        if (!requests.tryAcquire()) throw new Problem(HttpStatus.TOO_MANY_REQUESTS, "RAW readers are busy");
        try (var lease = budget.acquire(bytes, 1); var decoder = new Cr3Decoder();
             var input = new FileImageInputStream(original.path().toFile())) {
            if (!Cr3Parser.isCr3(input)) throw new Problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "This capture is not a CR3 original");
            decoder.setSensorInput(input, metadata);
            if (decoder.getRawTracks().isEmpty()) throw new Problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "No addressable RAW sensor tracks");
            return operation.run(decoder);
        } catch (FileNotFoundException e) {
            throw missing();
        } catch (Cr3Exception | IOException e) {
            throw new Problem(HttpStatus.UNPROCESSABLE_ENTITY, "Cannot read this RAW layout with the available decode budget");
        } finally { requests.release(); }
    }

    /** Release the table-only preflight completely before waiting for a combined parse/pixel lease. */
    private <T> T decoded(OriginalFrame original, int trackIndex, Operation<T> operation) {
        long pixelBytes = read(original, INDEX_BYTES, false, decoder -> memory(track(decoder, trackIndex)));
        return read(original, METADATA_BYTES + pixelBytes, true, decoder -> {
            if (memory(track(decoder, trackIndex)) > pixelBytes) {
                throw new Problem(HttpStatus.CONFLICT, "Original dimensions changed during RAW inspection");
            }
            return operation.run(decoder);
        });
    }

    private static Problem missing() { return new Problem(HttpStatus.NOT_FOUND, "Job frame or stored original was not found"); }

    Catalog describe(String job, String frame) {
        return describe(member(job, frame));
    }

    /** Caller must verify ownership before resolving the stored original. */
    public Catalog describe(OriginalFrame original) {
        boolean metadata = budget.capacityBytes() >= METADATA_BYTES;
        return read(original, metadata ? METADATA_BYTES : INDEX_BYTES, metadata, decoder -> new Catalog(decoder.primaryTrack() == null ? -1 : decoder.primaryTrack().index(),
                Cr3FrameExport.calibration(decoder) != null, decoder.getRawTracks().stream().map(t ->
                new Track(t.index(), t.type().name(), t.sampleCount(), width(t), height(t), t.timeScale())).toList()));
    }

    List<Sample> samples(String job, String frame, int track, int start, int limit) {
        return samples(member(job, frame), track, start, limit);
    }

    public List<Sample> samples(OriginalFrame original, int track, int start, int limit) {
        return read(original, INDEX_BYTES, false, decoder -> {
            var selected = track(decoder, track);
            if (start < 0 || start >= selected.sampleCount() || limit < 1 || limit > 32) throw invalid();
            return java.util.stream.IntStream.range(start, Math.min(start + limit, selected.sampleCount())).mapToObj(i -> {
                var s = selected.sample(i);
                return new Sample(i, s.offset(), s.size(), s.decodeTime(), s.duration());
            }).toList();
        });
    }

    byte[] preview(String job, String frame, int track, int index, int size) {
        return preview(member(job, frame), track, index, size);
    }

    public byte[] preview(OriginalFrame original, int track, int index, int size) {
        return decoded(original, track, decoder -> {
            var selected = track(decoder, track);
            if (index < 0 || index >= selected.sampleCount() || size < 32 || size > 1600) throw invalid();
            var image = Cr3FrameExport.preview(decoder, selected, index, size, 1);
            var out = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "JPEG", out)) throw new IOException("Missing JPEG writer");
            return out.toByteArray();
        });
    }

    @FunctionalInterface public interface Download { void send(String name, String type, Path file) throws IOException; }

    void export(String job, String frame, int track, int first, int last, String requested, Download download) {
        export(member(job, frame), track, first, last, requested, download);
    }

    public void export(OriginalFrame original, int track, int first, int last, String requested, Download download) {
        Cr3FrameExport.Format format;
        try { format = Cr3FrameExport.Format.valueOf(requested.toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException ex) { throw invalid(); }
        Operation<Void> write = decoder -> {
            var selected = track(decoder, track);
            if (first < 0 || last < first || last >= selected.sampleCount() || last - first >= 16) throw invalid();
            if (format == Cr3FrameExport.Format.DNG && (first != 0 || last != 0
                    || selected != decoder.primaryTrack() || Cr3FrameExport.calibration(decoder) == null)) {
                throw new Problem(HttpStatus.UNPROCESSABLE_ENTITY, "DNG calibration is unavailable for this selection; use native TIFF");
            }
            if (selected.type() == Cr3Track.TrackType.CRX_DUAL_PIXEL && format != Cr3FrameExport.Format.CRX
                    && format != Cr3FrameExport.Format.TIFF) throw invalid();
            long estimated = 0;
            for (int i = first; i <= last; i++) {
                estimated += format == Cr3FrameExport.Format.CRX ? selected.sample(i).size()
                        : pixels(selected) * (format == Cr3FrameExport.Format.PNG || format == Cr3FrameExport.Format.JPEG ? 4 : 2) + 65536;
                if (estimated > MAX_EXPORT) throw new Problem(HttpStatus.PAYLOAD_TOO_LARGE, "Select a smaller export range");
            }
            Path temp = Files.createTempFile("photographer-raw-", ".part");
            try {
                try (var out = new BufferedOutputStream(new LimitedOutput(Files.newOutputStream(temp)))) {
                    if (first == last) {
                        Cr3FrameExport.write(decoder, selected, first, format, 1, out);
                    } else {
                        try (var zip = new ZipOutputStream(out)) {
                            zip.setLevel(0);
                            for (int i = first; i <= last; i++) {
                                zip.putNextEntry(new ZipEntry(fileName(track, i, format)));
                                Cr3FrameExport.write(decoder, selected, i, format, 1, zip);
                                zip.closeEntry();
                            }
                        }
                    }
                }
                if (Files.size(temp) > MAX_EXPORT) throw new Problem(HttpStatus.PAYLOAD_TOO_LARGE, "Export exceeds byte limit");
                boolean zip = first != last;
                download.send(zip ? "track-%d-frames-%d-%d.zip".formatted(track, first, last) : fileName(track, first, format),
                        zip ? "application/zip" : format.mediaType, temp);
            } finally { Files.deleteIfExists(temp); }
            return null;
        };
        if (format == Cr3FrameExport.Format.CRX) read(original, INDEX_BYTES, false, write);
        else decoded(original, track, write);
    }

    private static final class LimitedOutput extends FilterOutputStream {
        long remaining = MAX_EXPORT;
        LimitedOutput(OutputStream out) { super(out); }

        @Override public void write(int value) throws IOException {
            reserve(1);
            out.write(value);
        }

        @Override public void write(byte[] buffer, int start, int count) throws IOException {
            reserve(count);
            out.write(buffer, start, count);
        }

        private void reserve(int count) {
            if (count > remaining) throw new Problem(HttpStatus.PAYLOAD_TOO_LARGE, "Export exceeds byte limit");
            remaining -= count;
        }
    }

    private static int width(Cr3Track t) { return t.cmp1() == null ? t.width() : t.cmp1().imageWidth(); }
    private static int height(Cr3Track t) { return t.cmp1() == null ? t.height() : t.cmp1().imageHeight(); }
    private static long pixels(Cr3Track t) {
        int w = width(t), h = height(t);
        if (w <= 0 || h <= 0 || (long) w * h > MAX_PIXELS) throw new Problem(HttpStatus.UNPROCESSABLE_ENTITY, "Unsupported RAW dimensions");
        return (long) w * h;
    }
    private static long memory(Cr3Track t) {
        return Math.max(pixels(t) * 16 + (8L << 20), RawDecodeBudget.estimateRawBytes(width(t), height(t)));
    }
    private static String fileName(int track, int i, Cr3FrameExport.Format f) {
        return "track-%d-frame-%06d.%s".formatted(track, i, f.extension);
    }
    private static Cr3Track track(Cr3Decoder decoder, int index) {
        return decoder.getRawTracks().stream().filter(t -> t.index() == index).findFirst().orElseThrow(JobRawFrames::invalid);
    }
    private static Problem invalid() { return new Problem(HttpStatus.BAD_REQUEST, "Invalid RAW track, sample range, size or output format"); }
}
