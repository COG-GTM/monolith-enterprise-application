package com.mycompany.entapp.snowman.infrastructure.rest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class SmokeAccessFixture {
    private static final Path DRAIN_PROBES_COMPLETE = Path.of("/tmp/snowman-drain-probes-complete");

    private SmokeAccessFixture() {
    }

    public static SnowmanAccessFilter filter() {
        return new SnowmanAccessFilter(token -> switch (token) {
            case "local.synthetic.operator" -> "1001";
            case "local.synthetic.slow-operator", "local.synthetic.stalled-operator" -> {
                System.out.println("Smoke: in-flight request entered verifier");
                try {
                    if ("local.synthetic.stalled-operator".equals(token)) {
                        CompletableFuture.runAsync(() -> { },
                            CompletableFuture.delayedExecutor(20, TimeUnit.SECONDS)).join();
                    } else {
                        while (!Files.exists(DRAIN_PROBES_COMPLETE)) {
                            Thread.sleep(25);
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                yield "1001";
            }
            case "local.synthetic.admin" -> "1002";
            default -> null;
        }, Set.of("1001"), Set.of("1002"));
    }
}
