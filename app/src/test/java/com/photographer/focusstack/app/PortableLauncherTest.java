package com.photographer.focusstack.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs({OS.LINUX, OS.MAC})
class PortableLauncherTest {
    @TempDir Path directory;

    @Test
    void preservesPathsWithSpacesAndDoesNotPutPasswordInArgumentsOrOutput() throws Exception {
        Path bundle = Files.createDirectories(directory.resolve("portable app"));
        Path javaHome = Files.createDirectories(directory.resolve("java runtime/bin"));
        Path java = javaHome.resolve("java");
        Files.writeString(java, """
                #!/bin/sh
                if [ "$1" = '-version' ]; then
                    echo 'openjdk version "25.0.1"' >&2
                    exit 0
                fi
                printf '%s\\n' "$@" > "$LAUNCH_TEST_ARGS"
                printf '%s' "$PHOTOGRAPHER_DATA_DIR" > "$LAUNCH_TEST_DATA"
                """);
        assertTrue(java.toFile().setExecutable(true));
        Path launcher = bundle.resolve("photographer.sh");
        Files.copy(Path.of("../scripts/local/photographer.sh"), launcher);
        Files.write(bundle.resolve("focusstack.jar"), new byte[]{0});
        Path arguments = directory.resolve("args");
        Path data = directory.resolve("data-path");
        var process = new ProcessBuilder("bash", launcher.toString(), "--server.port=8099").redirectErrorStream(true);
        process.environment().put("JAVA_HOME", javaHome.getParent().toString());
        process.environment().put("FOCUSSTACK_SECURITY_ADMIN_PASSWORD", "A-local-test-password!");
        process.environment().put("LAUNCH_TEST_ARGS", arguments.toString());
        process.environment().put("LAUNCH_TEST_DATA", data.toString());
        process.environment().remove("PHOTOGRAPHER_JAR");
        process.environment().remove("PHOTOGRAPHER_DATA_DIR");
        var running = process.start();
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(0, running.waitFor()));
        var output = new String(running.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertFalse(output.contains("A-local-test-password!"));
        assertEquals(List.of("-jar", bundle.resolve("focusstack.jar").toString(),
                "--spring.profiles.active=local", "--server.port=8099"), Files.readAllLines(arguments));
        assertEquals(bundle.resolve("data").toString(), Files.readString(data));
    }
}
