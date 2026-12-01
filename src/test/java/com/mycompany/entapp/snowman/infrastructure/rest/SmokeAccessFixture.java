package com.mycompany.entapp.snowman.infrastructure.rest;

import java.util.Set;

public final class SmokeAccessFixture {
    private SmokeAccessFixture() {
    }

    public static SnowmanAccessFilter filter() {
        return new SnowmanAccessFilter(token -> switch (token) {
            case "local.synthetic.operator" -> "1001";
            case "local.synthetic.admin" -> "1002";
            default -> null;
        }, Set.of("1001"), Set.of("1002"));
    }
}
