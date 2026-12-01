package com.mycompany.entapp.snowman.infrastructure.db;

import org.junit.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.SQLTransientConnectionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

public class MysqlIdleValidationUTest {

    @Test(timeout = 12000)
    public void stalledMysqlValidationDoesNotExceedTheCheckoutBudget() throws Exception {
        assertStalledMysqlValidation(2000, 900, 3000);
    }

    @Test(timeout = 12000)
    public void stalledMysqlValidationHonorsShortCheckoutBudget() throws Exception {
        assertStalledMysqlValidation(250, 200, 750);
    }

    private void assertStalledMysqlValidation(long checkoutMs, long minimumMs, long maximumMs) throws Exception {
        String mysqlPort = System.getenv("MYSQL_VALIDATION_TEST_PORT");
        assumeTrue("Set MYSQL_VALIDATION_TEST_PORT to the port of a local MySQL fixture", mysqlPort != null);
        var loopback = InetAddress.getByName("127.0.0.1");
        var traffic = Executors.newFixedThreadPool(2);
        var stall = new AtomicBoolean();
        var validationBlocked = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var listener = new ServerSocket(0, 1, loopback)) {
            traffic.submit(() -> {
                try (var client = listener.accept(); var mysql = new Socket(loopback, Integer.parseInt(mysqlPort))) {
                    listener.close();
                    traffic.submit(() -> mysql.getInputStream().transferTo(client.getOutputStream()));
                    var input = client.getInputStream();
                    var output = mysql.getOutputStream();
                    byte[] buffer = new byte[8192];
                    for (int size; (size = input.read(buffer)) != -1;) {
                        if (stall.get()) {
                            validationBlocked.countDown();
                            resume.await();
                        }
                        output.write(buffer, 0, size);
                    }
                }
                return null;
            });
            String url = "jdbc:mysql://127.0.0.1:" + listener.getLocalPort()
                + "/?sslMode=DISABLED&allowPublicKeyRetrieval=true&socketTimeout=0";
            try (var pool = new MysqlTlsDataSource(url, System.getenv("MYSQL_VALIDATION_TEST_USERNAME"),
                    System.getenv("MYSQL_VALIDATION_TEST_PASSWORD"))) {
                pool.setMaximumPoolSize(1);
                pool.setConnectionTimeout(checkoutMs);
                try (var connection = pool.getConnection()) {
                    assertEquals(0, connection.getNetworkTimeout());
                }
                // Hikari skips validation if the same connection was used within the last 500 ms.
                Thread.sleep(650);
                stall.set(true);

                long started = System.nanoTime();
                try {
                    assertThrows(SQLTransientConnectionException.class, pool::getConnection);
                    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                    assertEquals("Checkout did not validate through the proxy", 0, validationBlocked.getCount());
                    assertTrue("Stalled validation checkout took " + elapsedMs + "ms",
                        elapsedMs >= minimumMs && elapsedMs < maximumMs);
                    System.out.println(checkoutMs + "ms checkout with stalled MySQL validation and socketTimeout=0 failed in "
                        + elapsedMs + "ms");
                } finally {
                    resume.countDown();
                }
            }
        } finally {
            traffic.shutdownNow();
        }
    }
}
