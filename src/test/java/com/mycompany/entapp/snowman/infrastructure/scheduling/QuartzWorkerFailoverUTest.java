package com.mycompany.entapp.snowman.infrastructure.scheduling;

import org.h2.tools.Server;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.JobPersistenceException;
import org.quartz.Scheduler;
import org.quartz.TriggerKey;
import org.quartz.spi.JobFactory;
import org.quartz.spi.OperableTrigger;
import org.springframework.beans.factory.config.TypedStringValue;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.scheduling.quartz.LocalDataSourceJobStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class QuartzWorkerFailoverUTest {

    @Rule
    public TemporaryFolder files = new TemporaryFolder();

    @Test(timeout = 55000)
    public void survivorResumesTriggerHeldBeforeExecution() throws Exception {
        verifyFailover(KillPoint.ACQUIRED);
    }

    @Test(timeout = 55000)
    public void survivorResumesTriggerHeldDuringExecution() throws Exception {
        verifyFailover(KillPoint.EXECUTING);
    }

    private void verifyFailover(KillPoint killPoint) throws Exception {
        String mysqlUrl = System.getenv("QUARTZ_TEST_MYSQL_URL");
        if (mysqlUrl != null) {
            verifyFailover(mysqlUrl, killPoint);
            return;
        }
        String database = "mem:quartz-failover-" + UUID.randomUUID();
        try (var anchor = dataSource("jdbc:h2:" + database).getConnection()) {
            ScriptUtils.executeSqlScript(anchor, new ClassPathResource("org/quartz/impl/jdbcjobstore/tables_h2.sql"));
            var server = Server.createTcpServer("-tcpPort", "0", "-tcpDaemon", "-ifExists").start();
            try {
                verifyFailover("jdbc:h2:tcp://127.0.0.1:" + server.getPort() + "/" + database, killPoint);
            } finally {
                server.stop();
            }
        }
    }

    private void verifyFailover(String url, KillPoint killPoint) throws Exception {
        Path workerEvents = files.newFile("worker-events").toPath();
        Path survivorEvents = files.newFile("survivor-events").toPath();
        Path workerLog = files.newFile("worker.log").toPath();
        Path barrier = workerEvents.resolveSibling("worker-at-barrier");
        String schedulerName = "failover-probe-" + UUID.randomUUID();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var worker = new ProcessBuilder(java, "-cp", classpath, Worker.class.getName(), schedulerName, url,
            workerEvents.toString(), barrier.toString(), killPoint.name())
            .redirectErrorStream(true).redirectOutput(workerLog.toFile()).start();
        try {
            try {
                await(() -> !worker.isAlive() || Files.exists(barrier), Duration.ofSeconds(10));
                assertTrue("Worker exited before reaching the barrier", worker.isAlive());
            } catch (AssertionError failure) {
                throw new AssertionError("Worker did not start its tick: " + Files.readString(workerLog), failure);
            }
            try (var survivor = startScheduler(schedulerName, "survivor", url, survivorEvents, null, null)) {
                var jdbc = new JdbcTemplate(dataSource(url));
                await(() -> jdbc.queryForObject("SELECT COUNT(*) FROM QRTZ_SCHEDULER_STATE "
                    + "WHERE SCHED_NAME = ? AND INSTANCE_NAME = 'survivor'", Integer.class, schedulerName) == 1,
                    Duration.ofSeconds(5));
                var job = survivor.getBean(Scheduler.class).getJobDetail(JobKey.jobKey("reportingSnapshotJob"));
                assertTrue(job.isConcurrentExecutionDisallowed());
                assertFalse(job.requestsRecovery());

                TriggerKey trigger = TriggerKey.triggerKey("simpleTrigger");
                var held = jdbc.queryForObject("""
                    SELECT ENTRY_ID, SCHED_TIME FROM QRTZ_FIRED_TRIGGERS
                    WHERE SCHED_NAME = ? AND INSTANCE_NAME = 'worker' AND STATE = ?
                      AND TRIGGER_NAME = ? AND TRIGGER_GROUP = ?
                    """, (row, index) -> new HeldTrigger(row.getString(1), row.getLong(2)),
                    schedulerName, killPoint.name(), trigger.getName(), trigger.getGroup());
                var workerTicks = ticks(workerEvents);
                assertEquals(killPoint == KillPoint.ACQUIRED ? 0 : 1, workerTicks.size());
                if (killPoint == KillPoint.EXECUTING) {
                    Tick interrupted = workerTicks.get(0);
                    assertEquals(trigger, interrupted.trigger());
                    assertEquals(held.fireId(), interrupted.fireId());
                    assertEquals(held.scheduled(), interrupted.scheduled());
                    assertFalse(interrupted.recovering());
                }
                worker.destroyForcibly();
                assertTrue("Worker did not die", worker.waitFor(5, TimeUnit.SECONDS));
                long killCompleted = System.currentTimeMillis();

                await(() -> ticks(survivorEvents).size() >= 2, Duration.ofSeconds(30));
                var resumed = ticks(survivorEvents);
                assertTrue("Survivor started before the killed worker exited", resumed.stream()
                    .allMatch(tick -> tick.started() > killCompleted));
                assertEquals("Cluster recovery must clear the killed worker's fire record",
                    Integer.valueOf(0), jdbc.queryForObject("""
                        SELECT COUNT(*) FROM QRTZ_FIRED_TRIGGERS WHERE SCHED_NAME = ? AND ENTRY_ID = ?
                    """, Integer.class, schedulerName, held.fireId()));
                assertTrue(resumed.stream().noneMatch(Tick::recovering));
                assertTrue("Survivor must fire the same trigger", resumed.stream()
                    .allMatch(tick -> trigger.equals(tick.trigger())));
                assertTrue("Survivor must not replay the lost tick", resumed.stream()
                    .allMatch(tick -> tick.scheduled() > held.scheduled()));
                assertEquals(resumed.size(), resumed.stream().map(Tick::scheduled).distinct().count());
                System.out.printf("Quartz worker killed while holding %s (%s) at tick %d; "
                        + "survivor resumed the same trigger at %d and %d without replay%n",
                    trigger, killPoint, held.scheduled(), resumed.get(0).scheduled(), resumed.get(1).scheduled());
            }
        } finally {
            if (worker.isAlive()) {
                worker.destroyForcibly();
                worker.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static DriverManagerDataSource dataSource(String url) {
        return url.startsWith("jdbc:h2:")
            ? new DriverManagerDataSource(url, "sa", "")
            : new DriverManagerDataSource(url, System.getenv("QUARTZ_TEST_MYSQL_USERNAME"),
                System.getenv("QUARTZ_TEST_MYSQL_PASSWORD"));
    }

    private static GenericXmlApplicationContext startScheduler(String schedulerName, String id, String url,
            Path events, Path barrier, KillPoint killPoint) {
        var context = new GenericXmlApplicationContext();
        context.load("classpath:META-INF/application-context-scheduling.xml");
        var dataSource = dataSource(url);
        context.registerBean("dataSource", DriverManagerDataSource.class, () -> dataSource);
        context.registerBean("transactionManager", DataSourceTransactionManager.class,
            () -> new DataSourceTransactionManager(dataSource));
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
            "quartz.reportingIntervalMs", "400", "quartz.reportingStartDelayMs", "250", "quartz.threadCount", "2")));
        context.registerBean(PropertySourcesPlaceholderConfigurer.class);
        var factory = context.getBeanFactory();
        var properties = Arrays.stream(factory.getBeanDefinitionNames()).map(factory::getBeanDefinition)
            .filter(bean -> ClusteredSchedulerFactoryBean.class.getName().equals(bean.getBeanClassName()))
            .findFirst().orElseThrow().getPropertyValues();
        var quartz = new Properties();
        ((Properties) properties.get("quartzProperties")).forEach((key, value) ->
            quartz.setProperty(((TypedStringValue) key).getValue(), ((TypedStringValue) value).getValue()));
        quartz.setProperty("org.quartz.scheduler.instanceId", id);
        assertEquals("7500", quartz.getProperty("org.quartz.jobStore.clusterCheckinInterval"));
        assertEquals("5000", quartz.getProperty("org.quartz.jobStore.misfireThreshold"));
        if (killPoint == KillPoint.ACQUIRED) {
            AcquisitionBarrierJobStore.barrier = barrier;
            quartz.setProperty("org.quartz.jobStore.class", AcquisitionBarrierJobStore.class.getName());
        }
        properties.add("quartzProperties", quartz);
        properties.add("schedulerName", schedulerName);
        properties.add("jobFactory", (JobFactory) (bundle, scheduler) ->
            new ProbeJob(events, killPoint == KillPoint.EXECUTING ? barrier : null));
        context.refresh();
        return context;
    }

    private static void await(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertTrue("Timed out waiting for Quartz worker", condition.getAsBoolean());
    }

    private static List<Tick> ticks(Path events) {
        try {
            return Files.readAllLines(events).stream().filter(line -> !line.isEmpty()).map(line -> {
                String[] fields = line.split(",");
                return new Tick(Long.parseLong(fields[0]), Boolean.parseBoolean(fields[1]),
                    TriggerKey.triggerKey(fields[2], fields[3]), fields[4], Long.parseLong(fields[5]));
            }).toList();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private record Tick(long scheduled, boolean recovering, TriggerKey trigger, String fireId, long started) {
    }

    private record HeldTrigger(String fireId, long scheduled) {
    }

    private enum KillPoint {
        ACQUIRED, EXECUTING
    }

    private static void holdAt(Path barrier) throws IOException, InterruptedException {
        Files.createFile(barrier);
        new CountDownLatch(1).await();
    }

    public static class Worker {
        public static void main(String[] args) throws Exception {
            try (var context = startScheduler(args[0], "worker", args[1], Path.of(args[2]),
                    Path.of(args[3]), KillPoint.valueOf(args[4]))) {
                Thread.currentThread().join();
            }
        }
    }

    public static class AcquisitionBarrierJobStore extends LocalDataSourceJobStore {
        private static volatile Path barrier;

        @Override
        public List<OperableTrigger> acquireNextTriggers(long noLaterThan, int maxCount, long timeWindow)
                throws JobPersistenceException {
            var triggers = super.acquireNextTriggers(noLaterThan, maxCount, timeWindow);
            if (!triggers.isEmpty()) {
                try {
                    holdAt(barrier);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new JobPersistenceException("Interrupted at acquisition barrier", e);
                } catch (IOException e) {
                    throw new JobPersistenceException("Could not signal acquisition barrier", e);
                }
            }
            return triggers;
        }
    }

    private static class ProbeJob extends ReportingSnapshotJob {
        private final Path events;
        private final Path barrier;

        private ProbeJob(Path events, Path barrier) {
            super(null);
            this.events = events;
            this.barrier = barrier;
        }

        @Override
        protected void executeInternal(JobExecutionContext context) {
            long started = System.currentTimeMillis();
            try {
                TriggerKey trigger = context.getTrigger().getKey();
                Files.writeString(events, "%d,%b,%s,%s,%s,%d%n".formatted(context.getScheduledFireTime().getTime(),
                    context.isRecovering(), trigger.getName(), trigger.getGroup(), context.getFireInstanceId(), started),
                    StandardOpenOption.APPEND);
                if (barrier != null) {
                    holdAt(barrier);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
