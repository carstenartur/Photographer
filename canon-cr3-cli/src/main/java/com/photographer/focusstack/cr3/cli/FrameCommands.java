package com.photographer.focusstack.cr3.cli;

import com.photographer.focusstack.cr3.container.Cr3Track;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.imageio.Cr3FrameExport;
import java.nio.file.*;
import java.util.List;
import java.util.Locale;

final class FrameCommands {
    private FrameCommands() {}

    static void run(String command, Path source, List<String> args) throws Exception {
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(source);
            var tracks = decoder.getRawTracks();
            if (command.equals("list-tracks") && args.isEmpty()) {
                System.out.println("track\trole\tsamples\ttimescale");
                for (var track : tracks) System.out.printf("%d\t%s\t%d\t%d%n",
                        track.index(), track.type(), track.sampleCount(), track.timeScale());
                return;
            }
            if (command.equals("list-frames") && args.size() <= 1) {
                var track = args.isEmpty() ? decoder.primaryTrack() : track(tracks, args.getFirst());
                System.out.println("track\tframe\toffset\tbytes\tdecodeTicks\tdurationTicks");
                if (track != null) {
                    for (int i = 0; i < track.sampleCount(); i++) {
                        var s = track.sample(i);
                        System.out.printf("%d\t%d\t%d\t%d\t%d\t%d%n", track.index(), i,
                                s.offset(), s.size(), s.decodeTime(), s.duration());
                    }
                }
                return;
            }
            if (!command.equals("export-frames") || args.size() != 5) {
                throw new IllegalArgumentException("Expected list-tracks, list-frames [TRACK], or export-frames TRACK FIRST LAST FORMAT DIRECTORY");
            }
            var track = track(tracks, args.get(0));
            int first = Integer.parseInt(args.get(1)), last = Integer.parseInt(args.get(2));
            if (first < 0 || last < first || last >= track.sampleCount() || last - first >= 64) {
                throw new IllegalArgumentException("Select 1–64 existing consecutive samples (zero-based inclusive)");
            }
            var format = Cr3FrameExport.Format.valueOf(args.get(3).toUpperCase(Locale.ROOT));
            var directory = Files.createDirectories(Path.of(args.get(4)));
            for (int i = first; i <= last; i++) {
                Path target = directory.resolve("track-%d-frame-%06d.%s".formatted(track.index(), i, format.extension));
                if (Files.exists(target)) throw new FileAlreadyExistsException(target.toString());
                Path temporary = Files.createTempFile(directory, ".frame-", ".part");
                try {
                    try (var out = Files.newOutputStream(temporary)) {
                        Cr3FrameExport.write(decoder, track, i, format, 1, out);
                    }
                    Files.move(temporary, target);
                    System.out.println(target);
                } finally { Files.deleteIfExists(temporary); }
            }
        }
    }

    private static Cr3Track track(List<Cr3Track> tracks, String value) {
        int id = Integer.parseInt(value);
        return tracks.stream().filter(t -> t.index() == id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No such RAW track"));
    }
}
