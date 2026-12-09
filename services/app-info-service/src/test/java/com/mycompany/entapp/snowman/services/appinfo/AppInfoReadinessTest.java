package com.mycompany.entapp.snowman.services.appinfo;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class AppInfoReadinessTest {
    @ParameterizedTest
    @CsvSource({"0, false, false", "2, false, false", "2, true, true"})
    void readinessAndReadUseTheSameDistinctIdRule(int rowCount, boolean sameId, boolean ready) throws SQLException {
        var url = "jdbc:h2:mem:" + UUID.randomUUID();
        try (var db = DriverManager.getConnection(url, "sa", ""); var sql = db.createStatement()) {
            sql.execute("CREATE TABLE app_info (id INT, version VARCHAR(20))");
            for (int row = 1; row <= rowCount; row++) {
                int id = sameId ? 1 : row;
                sql.execute("INSERT INTO app_info (id, version) VALUES (%d, 'version-%d')".formatted(id, row));
            }
            try (var app = new SpringApplicationBuilder(AppInfoApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + url, "--spring.datasource.username=sa")) {
                var port = ((ServletWebServerApplicationContext) app).getWebServer().getPort();
                var baseUrl = "http://localhost:" + port;
                var http = new TestRestTemplate();

                var readiness = http.getForEntity(baseUrl + "/actuator/health/readiness", JsonNode.class);
                assertThat(readiness.getStatusCode()).isEqualTo(ready ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE);
                assertThat(readiness.getBody()).isNotNull();
                assertThat(readiness.getBody().path("status").asText()).isEqualTo(ready ? "UP" : "DOWN");
                assertThat(http.getForEntity(baseUrl + "/actuator/health/liveness", JsonNode.class).getStatusCode())
                        .isEqualTo(HttpStatus.OK);

                var info = http.getForEntity(baseUrl + "/app/info", JsonNode.class);
                assertThat(info.getStatusCode()).isEqualTo(ready ? HttpStatus.OK : HttpStatus.INTERNAL_SERVER_ERROR);
                if (ready) {
                    assertThat(info.getBody()).isNotNull();
                    assertThat(info.getBody().path("id").asInt()).isEqualTo(1);
                    assertThat(info.getBody().path("version").asText()).isEqualTo("version-2");
                }
            }
        }
    }
}
