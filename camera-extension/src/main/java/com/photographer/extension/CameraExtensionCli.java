package com.photographer.extension;

import com.photographer.ptp.core.PtpException;
import com.photographer.ptp.session.PtpSession;
import com.photographer.ptp.usb.UsbDeviceScanner;
import com.photographer.ptp.usb.UsbPtpTransport;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/** Command-line developer controls for an already provisioned extension runtime. */
public final class CameraExtensionCli {
    private static final String HELP = """
            Photographer Camera Extension
              package --model MODEL --firmware FIRMWARE --architecture ARCH --module-id ID --image FILE --output FILE
              inspect --package FILE
              keygen --key-file FILE
              status|stop|abort CONNECTION
              deploy CONNECTION --package FILE [--allow-host-reference]

            CONNECTION is one of
              --transport tcp --host HOST --port PORT --key-file FILE [--timeout-ms N]
              --transport usb --key-file FILE [--timeout-ms N]
            """;

    private CameraExtensionCli() {}

    public static void main(String[] args) {
        int result = run(args, System.out, System.err);
        if (result != 0) System.exit(result);
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0 || (args.length == 1 && args[0].equals("--help"))) {
            out.print(HELP);
            return 0;
        }
        try {
            String command = args[0];
            Options options = Options.parse(command, args);
            switch (command) {
                case "package" -> {
                    var target = new TargetIdentity(options.required("model"), options.required("firmware"),
                            options.required("architecture"));
                    ModulePackage module = ModulePackage.create(target, options.required("module-id"),
                            options.path("image"));
                    module.write(options.path("output"));
                    printModule(module, out);
                }
                case "inspect" -> printModule(ModulePackage.read(options.path("package")), out);
                case "keygen" -> generateKey(options.path("key-file"));
                case "status", "deploy", "stop", "abort" -> printRuntime(remote(command, options), out);
                default -> throw new IllegalArgumentException("Unknown command. Use --help for usage.");
            }
            return 0;
        } catch (ExtensionClient.CommandRejectedException rejected) {
            err.println("Extension command rejected (" + rejected.result() + ")");
            printRuntime(rejected.runtimeInfo(), err);
            return 1;
        } catch (IOException | IllegalArgumentException | PtpException | SecurityException failure) {
            err.println(failure.getMessage());
            return 1;
        }
    }

    private static RuntimeInfo remote(String command, Options options) throws IOException {
        boolean allowHostReference = options.values.containsKey("allow-host-reference");
        ModulePackage module = command.equals("deploy") ? ModulePackage.read(options.path("package")) : null;
        Duration timeout = Duration.ofMillis(options.integer("timeout-ms", 5000, 1, 120_000));
        String transport = options.required("transport");
        byte[] key = readKey(options.path("key-file"));
        try {
            return switch (transport) {
                case "tcp" -> {
                    String host = options.required("host");
                    int port = options.integer("port", 0, 1, 65_535);
                    var link = TcpFrameTransport.connect(host, port, timeout);
                    yield runCommand(link, key, command, module, allowHostReference);
                }
                case "usb" -> {
                    if (options.values.containsKey("host") || options.values.containsKey("port")) {
                        throw new IllegalArgumentException("Use --host and --port with TCP only");
                    }
                    var cameras = UsbDeviceScanner.findCanonCameras();
                    if (cameras.size() != 1) {
                        throw new IOException("USB requires exactly one connected Canon PTP candidate");
                    }
                    try (var physical = new UsbPtpTransport(cameras.getFirst())) {
                        physical.open();
                        var session = new PtpSession(physical);
                        session.openBounded(timeout);
                        try {
                            var link = UsbFrameTransport.open(session, timeout);
                            yield runCommand(link, key, command, module, allowHostReference);
                        } catch (IOException | RuntimeException failure) {
                            try {
                                if (session.isOpen()) session.closeBounded(timeout);
                            } catch (PtpException closeFailure) {
                                failure.addSuppressed(closeFailure);
                            }
                            throw failure;
                        }
                    }
                }
                default -> throw new IllegalArgumentException("--transport must be tcp or usb");
            };
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static RuntimeInfo runCommand(FrameTransport link, byte[] key, String command, ModulePackage module,
                                          boolean allowHostReference) throws IOException {
        try (var client = ExtensionClient.connect(link, key)) {
            Arrays.fill(key, (byte) 0);
            return switch (command) {
                case "status" -> client.status();
                case "deploy" -> client.deploy(module, allowHostReference);
                case "stop" -> client.stop();
                case "abort" -> client.abort();
                default -> throw new IllegalArgumentException("Unknown remote command");
            };
        }
    }

    private static byte[] readKey(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("Provisioning key must be read from a regular file");
        try (var input = Files.newInputStream(path)) {
            byte[] key = input.readNBytes(Wire.TAG_BYTES + 1);
            if (key.length == Wire.TAG_BYTES) return key;
            Arrays.fill(key, (byte) 0);
            throw new IOException("Provisioning key file must contain exactly 32 bytes");
        }
    }

    private static void generateKey(Path path) throws IOException {
        byte[] key = new byte[Wire.TAG_BYTES];
        new SecureRandom().nextBytes(key);
        var permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
        try (var output = Files.newByteChannel(path, Set.of(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW),
                permissions)) {
            var bytes = ByteBuffer.wrap(key);
            while (bytes.hasRemaining()) output.write(bytes);
        } catch (UnsupportedOperationException unsupported) {
            throw new IOException("Key generation requires a filesystem that supports owner-only POSIX permissions",
                    unsupported);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static void printModule(ModulePackage module, PrintStream out) {
        var target = module.target();
        out.printf("model=%s firmware=%s architecture=%s abi=%d moduleId=%s imageBytes=%d digest=%s%n",
                target.model(), target.firmware(), target.architecture(), Wire.ABI,
                module.moduleId(), module.imageLength(), HexFormat.of().formatHex(module.imageDigest()));
    }

    private static void printRuntime(RuntimeInfo info, PrintStream out) {
        var target = info.target();
        out.printf("kind=%s state=%s model=%s firmware=%s architecture=%s abi=%d "
                        + "moduleId=%s receivedBytes=%d declaredBytes=%d digest=%s lastPlatformResult=%d%n",
                info.kind(), info.state(), target.model(), target.firmware(), target.architecture(), Wire.ABI,
                info.moduleId().isEmpty() ? "-" : info.moduleId(), info.receivedBytes(), info.declaredBytes(),
                HexFormat.of().formatHex(info.imageDigest()), info.lastPlatformResult());
    }

    private record Options(Map<String, String> values) {
        private static final Set<String> CONNECTION = Set.of("transport", "host", "port", "key-file", "timeout-ms");

        static Options parse(String command, String[] args) {
            Set<String> allowed = switch (command) {
                case "package" -> Set.of("model", "firmware", "architecture", "module-id", "image", "output");
                case "inspect" -> Set.of("package");
                case "keygen" -> Set.of("key-file");
                case "status", "stop", "abort" -> CONNECTION;
                case "deploy" -> Set.of("transport", "host", "port", "key-file", "timeout-ms",
                        "package", "allow-host-reference");
                default -> throw new IllegalArgumentException("Unknown command. Use --help for usage.");
            };
            Map<String, String> values = new HashMap<>();
            for (int i = 1; i < args.length; i++) {
                String option = args[i];
                if (!option.startsWith("--")) throw new IllegalArgumentException("Expected a named option");
                String name = option.substring(2);
                if (!allowed.contains(name) || values.containsKey(name)) {
                    throw new IllegalArgumentException("Unexpected or repeated option. Use --help for usage.");
                }
                if (name.equals("allow-host-reference")) {
                    values.put(name, "true");
                    continue;
                }
                if (++i == args.length || args[i].startsWith("--") || args[i].isBlank()) {
                    throw new IllegalArgumentException("Missing value for " + option);
                }
                values.put(name, args[i]);
            }
            return new Options(Map.copyOf(values));
        }

        String required(String option) {
            String value = values.get(option);
            if (value == null) throw new IllegalArgumentException("Missing --" + option);
            return value;
        }

        Path path(String option) {
            return Path.of(required(option));
        }

        int integer(String option, int defaultValue, int minimum, int maximum) {
            String value = values.get(option);
            if (value == null && defaultValue >= minimum) return defaultValue;
            if (value == null) required(option);
            try {
                int parsed = Integer.parseInt(value);
                if (parsed >= minimum && parsed <= maximum) return parsed;
            } catch (NumberFormatException ignored) {
                // Report the allowed range without echoing arbitrary arguments.
            }
            throw new IllegalArgumentException("--" + option + " must be an integer from " + minimum + " to " + maximum);
        }
    }
}
