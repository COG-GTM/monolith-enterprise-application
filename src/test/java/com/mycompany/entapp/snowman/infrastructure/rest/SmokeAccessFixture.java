package com.mycompany.entapp.snowman.infrastructure.rest;

import java.io.IOException;
import java.util.Set;

public final class SmokeAccessFixture {
    private SmokeAccessFixture() {
    }

    public static SnowmanAccessFilter filter() {
        return new SnowmanAccessFilter(token -> switch (token) {
            case "local.synthetic.operator" -> "1001";
            case "local.synthetic.slow-operator", "local.synthetic.stalled-operator" -> {
                System.out.println("Smoke: in-flight request entered verifier");
                try {
                    Thread.sleep("local.synthetic.stalled-operator".equals(token) ? 20_000 : 4_000);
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
