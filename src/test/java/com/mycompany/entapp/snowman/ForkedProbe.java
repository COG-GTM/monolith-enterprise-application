package com.mycompany.entapp.snowman;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

public final class ForkedProbe {

    private static final long FIXTURE_TIMEOUT_SECONDS = 90;

    private ForkedProbe() {
    }

    public static void ready(Path marker) throws IOException {
        Files.createFile(marker);
    }

    static void ready(Path marker, int port) throws IOException {
        Path staged = marker.resolveSibling(marker.getFileName() + ".port");
        Files.writeString(staged, Integer.toString(port));
        Files.move(staged, marker, ATOMIC_MOVE);
    }

    public static void awaitReady(Process process, Path marker, Path output, String probe) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(FIXTURE_TIMEOUT_SECONDS);
        while (!Files.exists(marker) && process.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        if (!Files.exists(marker)) {
            String phase = process.isAlive() ? "did not signal readiness" : "exited before readiness";
            throw new AssertionError(probe + " " + phase + ":\n" + Files.readString(output));
        }
    }

    static void awaitExit(Process process, Path output, String probe) throws Exception {
        if (!process.waitFor(FIXTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            throw new AssertionError(probe + " did not exit:\n" + Files.readString(output));
        }
    }
}
