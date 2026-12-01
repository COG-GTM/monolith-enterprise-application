package com.mycompany.entapp.snowman.infrastructure.rest.security;

public final class UserOwnership {

    private UserOwnership() {
    }

    public static boolean fromEnvironment() {
        return resolve(System.getenv("USER_OWNERSHIP_ENFORCED"), System.getenv("K_SERVICE"));
    }

    static boolean resolve(String configured, String cloudRunService) {
        if (configured == null || "true".equals(configured)) {
            return true;
        }
        if (!"false".equals(configured)) {
            throw new IllegalArgumentException("USER_OWNERSHIP_ENFORCED must be true or false");
        }
        if (cloudRunService != null) {
            throw new IllegalArgumentException("USER_OWNERSHIP_ENFORCED must be true on Cloud Run");
        }
        return false;
    }
}
