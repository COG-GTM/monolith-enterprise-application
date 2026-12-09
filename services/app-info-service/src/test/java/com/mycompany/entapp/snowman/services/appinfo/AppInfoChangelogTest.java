package com.mycompany.entapp.snowman.services.appinfo;

import java.util.UUID;

import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

class AppInfoChangelogTest {
    @Test
    void marksTheBootstrapRanWithoutChangingAnExistingTable() throws Exception {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        try (var connection = dataSource.getConnection();
             var liquibase = new Liquibase("db/changelog/app-info.xml", new ClassLoaderResourceAccessor(),
                     new JdbcConnection(connection))) {
            var jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("CREATE TABLE app_info (id INT, version VARCHAR(20))");
            jdbc.update("INSERT INTO app_info (id, version) VALUES (42, '9.8.7-test')");

            liquibase.update();

            assertThat(jdbc.queryForList("SELECT id FROM app_info", Integer.class)).containsExactly(42);
            assertThat(jdbc.queryForList("SELECT version FROM app_info", String.class)).containsExactly("9.8.7-test");
            assertThat(jdbc.queryForList("SELECT exectype FROM databasechangelog", String.class))
                    .containsExactly("MARK_RAN");
        }
    }
}
