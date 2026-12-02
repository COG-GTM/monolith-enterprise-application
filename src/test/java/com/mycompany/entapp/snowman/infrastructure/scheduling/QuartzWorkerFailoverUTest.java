package com.mycompany.entapp.snowman.infrastructure.scheduling;

import com.mycompany.entapp.snowman.application.schedule.ReportingSnapshotTask;
import com.mycompany.entapp.snowman.application.schedule.service.ReportingService;
import org.h2.tools.Server;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.JobPersistenceException;
import org.quartz.Scheduler;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartz.listeners.JobListenerSupport;
import org.quartz.spi.JobFactory;
import org.quartz.spi.OperableTrigger;
import org.springframework.beans.factory.config.TypedStringValue;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.scheduling.quartz.LocalDataSourceJobStore;
import org.springframework.transaction.support.TransactionTemplate;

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
import static org.mockito.Mockito.mock;

public class QuartzWorkerFailoverUTest {

    @Rule
    public TemporaryFolder files = new TemporaryFolder();

    @Test(timeout = 90000)
    public void survivorResumesTriggerHeldBeforeExecution() throws Exception {
        verifyFailover(KillPoint.ACQUIRED, false);
    }

    @Test(timeout = 90000)
    public void survivorResumesTriggerHeldDuringExecution() throws Exception {
        verifyFailover(KillPoint.EXECUTING, false);
    }

    @Test(timeout = 110000)
    public void freshDcSchedulerReleasesStrandedAcquiredTrigger() throws Exception {
        verifyFailover(KillPoint.ACQUIRED, true);
    }

    @Test(timeout = 110000)
    public void freshDcSchedulerReleasesStrandedExecutingTrigger() throws Exception {
        verifyFailover(KillPoint.EXECUTING, true);
    }

    private void verifyFailover(KillPoint killPoint, boolean coldStart) throws Exception {
        String mysqlUrl = System.getenv("QUARTZ_TEST_MYSQL_URL");
        if (mysqlUrl != null) {
            verifyFailover(mysqlUrl, killPoint, coldStart);
            return;
        }
        String database = "mem:quartz-failover-" + UUID.randomUUID();
        try (var anchor = dataSource("jdbc:h2:" + database).getConnection()) {
            ScriptUtils.executeSqlScript(anchor, new ClassPathResource("org/quartz/impl/jdbcjobstore/tables_h2.sql"));
            var server = Server.createTcpServer("-tcpPort", "0", "-tcpDaemon", "-ifExists").start();
            try {
                verifyFailover("jdbc:h2:tcp://127.0.0.1:" + server.getPort() + "/" + database, killPoint, coldStart);
            } finally {
                server.stop();
            }
        }
    }

    private void verifyFailover(String url, KillPoint killPoint, boolean coldStart) throws Exception {
        Path workerEvents = files.newFile("worker-events").toPath();
        Path survivorEvents = files.newFile("survivor-events").toPath();
        Path workerLog = files.newFile("worker.log").toPath();
        Path barrier = workerEvents.resolveSibling("worker-at-barrier");
        Path ready = workerEvents.resolveSibling("worker-ready");
        String schedulerName = "failover-probe-" + UUID.randomUUID();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String interval = coldStart ? "5000" : "400";
        var worker = new ProcessBuilder(java, "-cp", classpath, Worker.class.getName(), schedulerName, url,
            workerEvents.toString(), barrier.toString(), killPoint.name(), interval, ready.toString())
            .redirectErrorStream(true).redirectOutput(workerLog.toFile()).start();
        try {
            try {
                awaitWorkerFile(worker, ready, Duration.ofSeconds(35), "finish scheduler startup");
                awaitWorkerFile(worker, barrier, Duration.ofSeconds(10), "reach " + killPoint);
            } catch (AssertionError failure) {
                throw new AssertionError(failure.getMessage() + ": " + Files.readString(workerLog), failure);
            }
            var jdbc = new JdbcTemplate(dataSource(url));
            TriggerKey trigger = TriggerKey.triggerKey("simpleTrigger");
            if (coldStart) {
                var held = heldTrigger(jdbc, schedulerName, trigger, killPoint, workerEvents);
                long killCompleted = kill(worker);
                verifyColdStartup(jdbc, schedulerName, url, survivorEvents, killPoint, interval, trigger, held,
                    killCompleted);
                return;
            }
            try (var survivor = startScheduler(schedulerName, "survivor", url, survivorEvents, null, null, interval)) {
                await(() -> schedulerIds(jdbc, schedulerName).contains("survivor"), Duration.ofSeconds(5));
                var job = survivor.getBean(Scheduler.class).getJobDetail(JobKey.jobKey("reportingSnapshotJob"));
                assertTrue(job.isConcurrentExecutionDisallowed());
                assertFalse(job.requestsRecovery());

                var held = heldTrigger(jdbc, schedulerName, trigger, killPoint, workerEvents);
                long killCompleted = kill(worker);

                await(() -> ticks(survivorEvents).size() >= 2, Duration.ofSeconds(30));
                var resumed = assertResumed(jdbc, schedulerName, survivorEvents, trigger, held, killCompleted);
                System.out.printf("Quartz worker killed while holding %s (%s) at tick %d; "
                        + "survivor resumed the same trigger at %d and %d without replay%n",
                    trigger, killPoint, held.scheduled(), resumed.get(0).scheduled(), resumed.get(1).scheduled());
            }
        } finally {
            if (worker.isAlive()) {
                worker.destroyForcibly();
                assertTrue("Worker did not die before cleanup", worker.waitFor(5, TimeUnit.SECONDS));
            }
            if (!url.startsWith("jdbc:h2:")) {
                deleteSchedulerRows(dataSource(url), schedulerName);
            }
        }
    }

    private static void deleteSchedulerRows(DriverManagerDataSource dataSource, String schedulerName) {
        var jdbc = new JdbcTemplate(dataSource);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.executeWithoutResult(status -> {
            for (String table : List.of("FIRED_TRIGGERS", "SIMPLE_TRIGGERS", "CRON_TRIGGERS", "SIMPROP_TRIGGERS",
                    "BLOB_TRIGGERS", "TRIGGERS", "JOB_DETAILS", "CALENDARS", "PAUSED_TRIGGER_GRPS",
                    "SCHEDULER_STATE", "LOCKS")) {
                jdbc.update("DELETE FROM QRTZ_" + table + " WHERE SCHED_NAME = ?", schedulerName);
            }
        });
    }

    private static void verifyColdStartup(JdbcTemplate jdbc, String schedulerName, String url, Path survivorEvents,
            KillPoint killPoint, String interval, TriggerKey trigger, HeldTrigger held, long killCompleted)
            throws Exception {
        assertEquals("Only the dead worker's scheduler state should be present",
            List.of("worker"), schedulerIds(jdbc, schedulerName));
        assertEquals("The fire record must remain stranded", 1, firedRecords(jdbc, schedulerName, held));
        String strandedState = killPoint == KillPoint.ACQUIRED ? "ACQUIRED" : "BLOCKED";
        assertEquals(strandedState, triggerState(jdbc, schedulerName, trigger));
        AcquisitionBarrierJobStore.deferAcquisition = true;
        long dcStarted = System.currentTimeMillis();
        try (var dc = startScheduler(schedulerName, null, url, survivorEvents, null, null, interval)) {
            String dcId = dc.getBean(Scheduler.class).getSchedulerInstanceId();
            assertFalse("The DC scheduler needs a new instance ID", "worker".equals(dcId));
            await(() -> schedulerIds(jdbc, schedulerName).equals(List.of(dcId))
                    && firedRecords(jdbc, schedulerName, held) == 0
                    && "WAITING".equals(triggerState(jdbc, schedulerName, trigger)),
                Duration.ofSeconds(25));
            long released = System.currentTimeMillis();
            AcquisitionBarrierJobStore.deferAcquisition = false;
            await(() -> !ticks(survivorEvents).isEmpty(), Duration.ofSeconds(38));
            long firstFireMs = ticks(survivorEvents).get(0).started() - dcStarted;
            assertTrue("DC took too long to fire the released trigger: " + firstFireMs, firstFireMs <= 60000);
            await(() -> ticks(survivorEvents).size() >= 2, Duration.ofSeconds(7));
            assertResumed(jdbc, schedulerName, survivorEvents, trigger, held, killCompleted);
            System.out.printf("Fresh DC recovered %s from %s to WAITING in %d ms and fired it in %d ms without replay%n",
                trigger, strandedState, released - dcStarted, firstFireMs);
        } finally {
            AcquisitionBarrierJobStore.deferAcquisition = false;
        }
    }

    private static HeldTrigger heldTrigger(JdbcTemplate jdbc, String schedulerName, TriggerKey trigger,
            KillPoint killPoint, Path workerEvents) {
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
        return held;
    }

    private static long kill(Process worker) throws InterruptedException {
        worker.destroyForcibly();
        assertTrue("Worker did not die", worker.waitFor(5, TimeUnit.SECONDS));
        return System.currentTimeMillis();
    }

    private static List<Tick> assertResumed(JdbcTemplate jdbc, String schedulerName, Path events,
            TriggerKey trigger, HeldTrigger held, long killCompleted) {
        var resumed = ticks(events);
        assertTrue("Survivor started before the killed worker exited", resumed.stream()
            .allMatch(tick -> tick.started() > killCompleted));
        assertEquals("Cluster recovery must clear the killed worker's fire record", 0,
            firedRecords(jdbc, schedulerName, held));
        assertTrue(resumed.stream().noneMatch(Tick::recovering));
        assertTrue("Survivor must fire the same trigger", resumed.stream()
            .allMatch(tick -> trigger.equals(tick.trigger())));
        assertTrue("Survivor must not replay the lost tick", resumed.stream()
            .allMatch(tick -> tick.scheduled() > held.scheduled()));
        assertEquals(resumed.size(), resumed.stream().map(Tick::scheduled).distinct().count());
        return resumed;
    }

    private static List<String> schedulerIds(JdbcTemplate jdbc, String schedulerName) {
        return jdbc.queryForList("SELECT INSTANCE_NAME FROM QRTZ_SCHEDULER_STATE WHERE SCHED_NAME = ?", String.class,
            schedulerName);
    }

    private static int firedRecords(JdbcTemplate jdbc, String schedulerName, HeldTrigger held) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM QRTZ_FIRED_TRIGGERS WHERE SCHED_NAME = ? AND ENTRY_ID = ?",
            Integer.class, schedulerName, held.fireId());
    }

    private static String triggerState(JdbcTemplate jdbc, String schedulerName, TriggerKey trigger) {
        return jdbc.queryForObject("""
            SELECT TRIGGER_STATE FROM QRTZ_TRIGGERS WHERE SCHED_NAME = ? AND TRIGGER_NAME = ? AND TRIGGER_GROUP = ?
            """, String.class, schedulerName, trigger.getName(), trigger.getGroup());
    }

    private static DriverManagerDataSource dataSource(String url) {
        return url.startsWith("jdbc:h2:")
            ? new DriverManagerDataSource(url, "sa", "")
            : new DriverManagerDataSource(url, System.getenv("QUARTZ_TEST_MYSQL_USERNAME"),
                System.getenv("QUARTZ_TEST_MYSQL_PASSWORD"));
    }

    private static GenericXmlApplicationContext startScheduler(String schedulerName, String id, String url,
            Path events, Path barrier, KillPoint killPoint, String interval) {
        var context = new GenericXmlApplicationContext();
        var dataSource = dataSource(url);
        context.registerBean("dataSource", DriverManagerDataSource.class, () -> dataSource);
        context.registerBean("transactionManager", DataSourceTransactionManager.class,
            () -> new DataSourceTransactionManager(dataSource));
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
            "QUARTZ_ENABLED", "true", "quartz.reportingIntervalMs", interval,
            "quartz.reportingStartDelayMs", "250", "quartz.threadCount", "2")));
        new AnnotatedBeanDefinitionReader(context).register(QuartzSchedulingConfiguration.class);
        context.registerBean(PropertySourcesPlaceholderConfigurer.class);
        var task = killPoint == null ? new RecordingReportingTask(events) : null;
        if (task != null) {
            context.registerBean(ReportingService.class, () -> mock(ReportingService.class));
            context.registerBean(ReportingSnapshotTask.class, () -> task);
        }
        context.addBeanFactoryPostProcessor(factory -> {
            var properties = Arrays.stream(factory.getBeanDefinitionNames()).map(factory::getBeanDefinition)
                .filter(bean -> ClusteredSchedulerFactoryBean.class.getName().equals(bean.getBeanClassName()))
                .findFirst().orElseThrow().getPropertyValues();
            var quartz = new Properties();
            ((Properties) properties.get("quartzProperties")).forEach((key, value) ->
                quartz.setProperty(((TypedStringValue) key).getValue(), ((TypedStringValue) value).getValue()));
            assertEquals("AUTO", quartz.getProperty("org.quartz.scheduler.instanceId"));
            if (id != null) {
                quartz.setProperty("org.quartz.scheduler.instanceId", id);
            }
            assertEquals("7500", quartz.getProperty("org.quartz.jobStore.clusterCheckinInterval"));
            assertEquals("5000", quartz.getProperty("org.quartz.jobStore.misfireThreshold"));
            if (killPoint == KillPoint.ACQUIRED) {
                AcquisitionBarrierJobStore.barrier = barrier;
            }
            if (killPoint == KillPoint.ACQUIRED || id == null) {
                quartz.setProperty("org.quartz.jobStore.class", AcquisitionBarrierJobStore.class.getName());
            }
            properties.add("quartzProperties", quartz);
            properties.add("schedulerName", schedulerName);
            if (task == null) {
                properties.removePropertyValue("triggers");
                properties.add("jobFactory", (JobFactory) (bundle, scheduler) ->
                    new ProbeJob(events, killPoint == KillPoint.EXECUTING ? barrier : null));
            } else {
                properties.add("globalJobListeners", List.of(task.listener));
            }
        });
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

    private static void awaitWorkerFile(Process worker, Path signal, Duration timeout, String phase)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!Files.exists(signal) && worker.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertTrue("Worker exited before it could " + phase, worker.isAlive());
        assertTrue("Timed out waiting for worker to " + phase, Files.exists(signal));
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

        static Tick started(JobExecutionContext context) {
            return new Tick(context.getScheduledFireTime().getTime(), context.isRecovering(), context.getTrigger().getKey(),
                context.getFireInstanceId(), System.currentTimeMillis());
        }

        void record(Path events) throws IOException {
            Files.writeString(events, "%d,%b,%s,%s,%s,%d%n".formatted(scheduled, recovering, trigger.getName(),
                trigger.getGroup(), fireId, started), StandardOpenOption.APPEND);
        }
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
                    Path.of(args[3]), KillPoint.valueOf(args[4]), args[5])) {
                var scheduler = context.getBean(Scheduler.class);
                var job = context.getBean("reportingSnapshotJob", JobDetail.class);
                var trigger = context.getBean("simpleTrigger", Trigger.class);
                trigger.getJobDataMap().remove("jobDetail");
                Files.createFile(Path.of(args[6]));
                scheduler.scheduleJob(job, trigger.getTriggerBuilder().startNow().build());
                Thread.currentThread().join();
            }
        }
    }

    public static class AcquisitionBarrierJobStore extends LocalDataSourceJobStore {
        private static volatile Path barrier;
        private static volatile boolean deferAcquisition;

        @Override
        public List<OperableTrigger> acquireNextTriggers(long noLaterThan, int maxCount, long timeWindow)
                throws JobPersistenceException {
            if (deferAcquisition) {
                return List.of();
            }
            var triggers = super.acquireNextTriggers(noLaterThan, maxCount, timeWindow);
            if (barrier != null && !triggers.isEmpty()) {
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

    private static class RecordingReportingTask extends ReportingSnapshotTask {
        private final Path events;
        private final ThreadLocal<Tick> tick = new ThreadLocal<>();
        private final JobListenerSupport listener = new JobListenerSupport() {
            @Override
            public String getName() {
                return "reporting-task-tick";
            }

            @Override
            public void jobToBeExecuted(JobExecutionContext context) {
                tick.set(Tick.started(context));
            }

            @Override
            public void jobWasExecuted(JobExecutionContext context, JobExecutionException jobException) {
                tick.remove();
            }
        };

        RecordingReportingTask(Path events) {
            this.events = events;
        }

        @Override
        public void executeTask() {
            try {
                tick.get().record(events);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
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
            try {
                Tick.started(context).record(events);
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
