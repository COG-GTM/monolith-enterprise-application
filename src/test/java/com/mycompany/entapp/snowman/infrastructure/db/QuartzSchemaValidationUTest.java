package com.mycompany.entapp.snowman.infrastructure.db;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.core.MySQLDatabase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.exception.PreconditionFailedException;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.xml.parsers.DocumentBuilderFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

public class QuartzSchemaValidationUTest {

    private static final String CHANGELOG = "db/changelog/008_Validate_Quartz_JobStore.xml";

    @Test
    public void onlyTheWidthCheckRejectsAnUndersizedTriggerState() throws Exception {
        assertOnlyOneCheckFails("QRTZ_TRIGGERS MODIFY TRIGGER_STATE VARCHAR(15) NOT NULL",
            "QRTZ_TRIGGERS MODIFY TRIGGER_STATE VARCHAR(16) NOT NULL", "CHARACTER_MAXIMUM_LENGTH < required_width");
    }

    @Test
    public void onlyTheBigintCheckRejectsAnIntCheckinTime() throws Exception {
        assertOnlyOneCheckFails("QRTZ_SCHEDULER_STATE MODIFY LAST_CHECKIN_TIME INT NOT NULL",
            "QRTZ_SCHEDULER_STATE MODIFY LAST_CHECKIN_TIME BIGINT NOT NULL", "DATA_TYPE = 'bigint'");
    }

    @Test
    public void rejectsGeneratedCanonicalCheckinTime() throws Exception {
        for (String storage : List.of("VIRTUAL", "STORED")) {
            assertOnlyOneCheckFails("QRTZ_SCHEDULER_STATE DROP COLUMN LAST_CHECKIN_TIME, "
                    + "ADD COLUMN LAST_CHECKIN_TIME BIGINT GENERATED ALWAYS AS (CHECKIN_INTERVAL) " + storage + " NOT NULL",
                "QRTZ_SCHEDULER_STATE DROP COLUMN LAST_CHECKIN_TIME, ADD COLUMN LAST_CHECKIN_TIME BIGINT NOT NULL",
                "expected_nullability IS NOT NULL AND GENERATION_EXPRESSION");
        }
    }

    @Test
    public void onlyTheNumericTypeCheckRejectsABitMisfireInstruction() throws Exception {
        assertOnlyOneCheckFails("QRTZ_TRIGGERS MODIFY MISFIRE_INSTR BIT(1)",
            "QRTZ_TRIGGERS MODIFY MISFIRE_INSTR SMALLINT", "DATA_TYPE IN ('smallint'");
    }

    @Test
    public void onlyTheNumericTypeCheckRejectsAnUndersizedDecimalProperty() throws Exception {
        assertOnlyOneCheckFails("QRTZ_SIMPROP_TRIGGERS MODIFY DEC_PROP_1 NUMERIC(13,3)",
            "QRTZ_SIMPROP_TRIGGERS MODIFY DEC_PROP_1 NUMERIC(13,4)", "NUMERIC_SCALE >= 4");
    }

    @Test
    public void onlyTheBlobTypeCheckRejectsAnUndersizedJobDataColumn() throws Exception {
        assertOnlyOneCheckFails("QRTZ_JOB_DETAILS MODIFY JOB_DATA TINYBLOB",
            "QRTZ_JOB_DETAILS MODIFY JOB_DATA BLOB", "DATA_TYPE IN ('blob'");
    }

    @Test
    public void onlyTheNullabilityCheckRejectsANonNullableDescription() throws Exception {
        assertOnlyOneCheckFails("QRTZ_JOB_DETAILS MODIFY DESCRIPTION VARCHAR(250) NOT NULL",
            "QRTZ_JOB_DETAILS MODIFY DESCRIPTION VARCHAR(250) NULL", "IS_NULLABLE");
    }

    @Test
    public void onlyTheNullabilityCheckRejectsANullableJobClassName() throws Exception {
        assertOnlyOneCheckFails("QRTZ_JOB_DETAILS MODIFY JOB_CLASS_NAME VARCHAR(250) NULL",
            "QRTZ_JOB_DETAILS MODIFY JOB_CLASS_NAME VARCHAR(250) NOT NULL", "IS_NULLABLE");
    }

    @Test
    public void onlyTheNullabilityCheckRejectsAnExtraRequiredColumnWithoutADefault() throws Exception {
        assertOnlyOneCheckFails("QRTZ_JOB_DETAILS ADD COLUMN FIXTURE_REQUIRED INT NOT NULL",
            "QRTZ_JOB_DETAILS DROP COLUMN FIXTURE_REQUIRED", "expected_nullability");
    }

    @Test
    public void allowsExtraNullableOrDefaultedColumnsEvenWhenTheirNamesAreKnownOnOtherTables() throws Exception {
        assertSchemaChecksAfterAlter("QRTZ_LOCKS ADD COLUMN DESCRIPTION VARCHAR(80) NULL, "
                + "ADD COLUMN IS_DURABLE INT NOT NULL DEFAULT 0",
            "QRTZ_LOCKS DROP COLUMN DESCRIPTION, DROP COLUMN IS_DURABLE", null);
    }

    @Test
    public void liquibaseHaltsWhenAnAlreadyRecordedQuartzChangesetFindsDrift() throws Exception {
        String history = "quartz_history_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = openFixture(); var statement = connection.createStatement()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/changelog/006_Quartz_JobStore.sql"));
            var database = new MySQLDatabase();
            database.setConnection(new JdbcConnection(connection));
            database.setDatabaseChangeLogTableName(history);
            database.setDatabaseChangeLogLockTableName(history + "_lock");
            try (var liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
                assertQuartzExecutionType(statement, history, "EXECUTED");

                statement.execute("ALTER TABLE QRTZ_JOB_DETAILS MODIFY DESCRIPTION VARCHAR(250) NOT NULL");
                try {
                    var failure = assertThrows(LiquibaseException.class,
                        () -> liquibase.update(new Contexts(), new LabelExpression()));
                    assertTrue(failure.getMessage(), failure.getMessage().contains("Incompatible Quartz JobStore"));
                    Throwable cause = failure;
                    while (cause.getCause() != null && !(cause instanceof PreconditionFailedException)) {
                        cause = cause.getCause();
                    }
                    assertTrue(cause.toString(), cause instanceof PreconditionFailedException);
                    assertQuartzExecutionType(statement, history, "EXECUTED");
                } finally {
                    statement.execute("ALTER TABLE QRTZ_JOB_DETAILS MODIFY DESCRIPTION VARCHAR(250) NULL");
                }

                liquibase.update(new Contexts(), new LabelExpression());
                assertQuartzExecutionType(statement, history, "RERAN");
            }
        }
    }

    private static void assertQuartzExecutionType(Statement statement, String history, String expected) throws Exception {
        try (var result = statement.executeQuery("SELECT EXECTYPE FROM " + history
                + " WHERE ID = '008-validate-quartz-jobstore'")) {
            assertTrue(result.next());
            assertEquals(expected, result.getString(1));
        }
    }

    @Test
    public void onlyThePrimaryKeyCheckRejectsASchedulerKeyWithoutInstanceName() throws Exception {
        assertOnlyOneCheckFails("QRTZ_SCHEDULER_STATE DROP PRIMARY KEY, ADD PRIMARY KEY (SCHED_NAME)",
            "QRTZ_SCHEDULER_STATE DROP PRIMARY KEY, ADD PRIMARY KEY (SCHED_NAME, INSTANCE_NAME)", "AS primary_keys");
    }

    @Test
    public void onlyTheUniqueIndexCheckRejectsAnExtraUniqueSchedulerName() throws Exception {
        assertOnlyOneCheckFails("QRTZ_SCHEDULER_STATE ADD UNIQUE INDEX custom_sched_name (SCHED_NAME)",
            "QRTZ_SCHEDULER_STATE DROP INDEX custom_sched_name", "NON_UNIQUE = 0");
        assertSchemaChecksAfterAlter("QRTZ_SCHEDULER_STATE ADD INDEX custom_sched_name (SCHED_NAME)",
            "QRTZ_SCHEDULER_STATE DROP INDEX custom_sched_name", null);
    }

    private static void assertOnlyOneCheckFails(String alterTable, String restoreTable, String expectedCheck)
            throws Exception {
        assertSchemaChecksAfterAlter(alterTable, restoreTable, expectedCheck);
    }

    private static void assertSchemaChecksAfterAlter(String alterTable, String restoreTable, String expectedCheck)
            throws Exception {
        try (var connection = openFixture();
             var changelog = new ClassPathResource(CHANGELOG).getInputStream();
             var statement = connection.createStatement()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/changelog/006_Quartz_JobStore.sql"));
            var checks = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(changelog)
                .getElementsByTagName("sqlCheck");
            statement.execute("SET SESSION group_concat_max_len = 4");
            assertEquals(List.of(), failedChecks(statement, checks));
            statement.execute("ALTER TABLE " + alterTable);
            try {
                var failures = failedChecks(statement, checks);
                if (expectedCheck == null) {
                    assertEquals(List.of(), failures);
                } else {
                    assertEquals(1, failures.size());
                    assertTrue(failures.get(0), failures.get(0).contains(expectedCheck));
                }
            } finally {
                statement.execute("ALTER TABLE " + restoreTable);
            }
            assertEquals(List.of(), failedChecks(statement, checks));
        }
    }

    private static Connection openFixture() throws Exception {
        String url = System.getenv("QUARTZ_MIGRATION_TEST_MYSQL_URL");
        assumeTrue("Set QUARTZ_MIGRATION_TEST_MYSQL_URL to a disposable local MySQL fixture", url != null);
        return DriverManager.getConnection(url, System.getenv("QUARTZ_TEST_MYSQL_USERNAME"),
            System.getenv("QUARTZ_TEST_MYSQL_PASSWORD"));
    }

    private static List<String> failedChecks(Statement statement, org.w3c.dom.NodeList checks) throws Exception {
        var failures = new ArrayList<String>();
        for (int i = 0; i < checks.getLength(); i++) {
            var check = checks.item(i);
            String query = check.getTextContent();
            try (var result = statement.executeQuery(query)) {
                assertTrue(result.next());
                if (!result.getString(1).equals(check.getAttributes().getNamedItem("expectedResult").getNodeValue())) {
                    failures.add(query);
                }
            }
        }
        return failures;
    }
}
