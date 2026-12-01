package com.mycompany.entapp.snowman.infrastructure.db;

import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.xml.parsers.DocumentBuilderFactory;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

public class QuartzSchemaValidationUTest {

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
    public void onlyThePrimaryKeyCheckRejectsASchedulerKeyWithoutInstanceName() throws Exception {
        assertOnlyOneCheckFails("QRTZ_SCHEDULER_STATE DROP PRIMARY KEY, ADD PRIMARY KEY (SCHED_NAME)",
            "QRTZ_SCHEDULER_STATE DROP PRIMARY KEY, ADD PRIMARY KEY (SCHED_NAME, INSTANCE_NAME)", "AS primary_keys");
    }

    private static void assertOnlyOneCheckFails(String alterTable, String restoreTable, String expectedCheck)
            throws Exception {
        String url = System.getenv("QUARTZ_MIGRATION_TEST_MYSQL_URL");
        assumeTrue("Set QUARTZ_MIGRATION_TEST_MYSQL_URL to a disposable local MySQL fixture", url != null);
        try (var changelog = new ClassPathResource("db/changelog/008_Validate_Quartz_JobStore.xml").getInputStream();
             var connection = DriverManager.getConnection(url, System.getenv("QUARTZ_TEST_MYSQL_USERNAME"),
                 System.getenv("QUARTZ_TEST_MYSQL_PASSWORD"));
             var statement = connection.createStatement()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/changelog/006_Quartz_JobStore.sql"));
            var checks = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(changelog)
                .getElementsByTagName("sqlCheck");
            statement.execute("SET SESSION group_concat_max_len = 4");
            assertEquals(List.of(), failedChecks(statement, checks));
            statement.execute("ALTER TABLE " + alterTable);
            try {
                var failures = failedChecks(statement, checks);
                assertEquals(1, failures.size());
                assertTrue(failures.get(0), failures.get(0).contains(expectedCheck));
            } finally {
                statement.execute("ALTER TABLE " + restoreTable);
            }
            assertEquals(List.of(), failedChecks(statement, checks));
        }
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
