package com.photographer.focusstack.cr3.cli;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

final class CalibrationCommands {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();

    private CalibrationCommands() {}

    static void run(String command, Path input, List<String> args) throws Exception {
        int expected = switch (command) {
            case "noise-pair", "fit-response" -> 2;
            case "calibrate-sensor" -> 1;
            default -> 3;
        };
        if (args.size() != expected) throw new IllegalArgumentException("Check calibration arguments in the CLI help");
        Object output;
        if ("fit-response".equals(command)) {
            output = ResponseModels.read(input,args.getFirst());
        } else if ("noise-pair".equals(command)) {
            var first = SensorSample.read(input);
            output = first.pair(SensorSample.read(Path.of(args.getFirst())));
        } else if ("calibrate-sensor".equals(command)) {
            output = SensorCalibration.fit(input);
        } else {
            var profile = JSON.fromJson(Files.readString(Path.of(args.getFirst())),SensorCalibration.class);
            output = "calibrate-live".equals(command) ? LiveCalibration.read(input,profile,args.get(1)) :
                    RawPlan.read(input,profile,"plan-stack".equals(command),Integer.parseInt(args.get(1)));
        }
        Files.writeString(Path.of(args.getLast()),JSON.toJson(output) + System.lineSeparator(),StandardOpenOption.CREATE_NEW);
    }
}
