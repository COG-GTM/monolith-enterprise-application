package com.mycompany.entapp.snowman;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs({OS.LINUX, OS.MAC})
class SnowmanLauncherITest {
    private static final Path LAUNCHER = Path.of("run.sh").toAbsolutePath();

    @TempDir
    Path workingDirectory;

    @Test
    void startsPackagedApplicationFromAnotherDirectory() throws Exception {
        assertLaunch(2, "Configuration error: Usage: java -jar Snowman.jar", LAUNCHER.toString(), "--launcher-probe");
    }

    @Test
    void reportsMissingPackagedApplication() throws Exception {
        Path launcher = Files.copy(LAUNCHER, workingDirectory.resolve("run.sh"), StandardCopyOption.COPY_ATTRIBUTES);
        assertLaunch(1, "Snowman executable JAR not found:", launcher.toString());
    }

    private void assertLaunch(int exitCode, String expectedOutput, String... command)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(workingDirectory.toFile())
                .redirectErrorStream(true);
        var environment = builder.environment();
        String javaBin = Path.of(System.getProperty("java.home"), "bin").toString();
        String path = environment.get("PATH");
        environment.put("PATH", path == null || path.isEmpty() ? javaBin : javaBin + File.pathSeparator + path);
        Process process = builder.start();
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS), "Launcher did not exit");
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(exitCode, process.exitValue(), output);
            assertTrue(output.contains(expectedOutput), output);
        } finally {
            process.destroyForcibly();
        }
    }
}
