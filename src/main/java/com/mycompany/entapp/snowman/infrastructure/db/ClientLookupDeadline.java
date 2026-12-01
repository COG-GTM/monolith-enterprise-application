package com.mycompany.entapp.snowman.infrastructure.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

public final class ClientLookupDeadline {

    private static final long CLEANUP_MARGIN_MS = 500;
    private static final ThreadLocal<Long> DEADLINE = new ThreadLocal<>();

    private ClientLookupDeadline() {
    }

    public static <T> T call(long deadline, Callable<T> lookup) throws Exception {
        if (deadline - System.nanoTime() <= 0) {
            throw new SQLTimeoutException("Client lookup deadline expired before connection checkout");
        }
        DEADLINE.set(deadline);
        try {
            return lookup.call();
        } finally {
            DEADLINE.remove();
        }
    }

    static void applyNetworkTimeout(Connection connection) throws SQLException {
        Long deadline = DEADLINE.get();
        if (deadline == null) {
            return;
        }
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new SQLTimeoutException("Client lookup deadline expired during connection checkout");
        }
        int limit = (int) (TimeUnit.NANOSECONDS.toMillis(remaining) + CLEANUP_MARGIN_MS);
        int configured = connection.getNetworkTimeout();
        if (configured == 0 || configured > limit) {
            connection.setNetworkTimeout(Runnable::run, limit);
        }
    }
}
