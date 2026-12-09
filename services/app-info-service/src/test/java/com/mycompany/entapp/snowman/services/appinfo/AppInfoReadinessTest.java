package com.mycompany.entapp.snowman.services.appinfo;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class AppInfoReadinessTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void staysLiveButNotReadyWhenSnapshotDoesNotHaveExactlyOneRow(int rowCount) throws SQLException {
        var url = "jdbc:h2:mem:" + UUID.randomUUID();
        try (var db = DriverManager.getConnection(url, "sa", ""); var sql = db.createStatement()) {
            sql.execute("CREATE TABLE app_info (id INT, version VARCHAR(20))");
            for (int row = 0; row < rowCount; row++) {
                sql.execute("INSERT INTO app_info (id, version) VALUES (1, '1.0.0')");
            }
            try (var app = new SpringApplicationBuilder(AppInfoApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + url, "--spring.datasource.username=sa")) {
                var port = ((ServletWebServerApplicationContext) app).getWebServer().getPort();
                var healthUrl = "http://localhost:" + port + "/actuator/health/";
                var http = new TestRestTemplate();

                var readiness = http.getForEntity(healthUrl + "readiness", JsonNode.class);
                assertThat(readiness.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                assertThat(readiness.getBody()).isNotNull();
                assertThat(readiness.getBody().path("status").asText()).isEqualTo("DOWN");
                assertThat(http.getForEntity(healthUrl + "liveness", JsonNode.class).getStatusCode())
                        .isEqualTo(HttpStatus.OK);
            }
        }
    }
}
