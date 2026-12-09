package com.mycompany.entapp.snowman.services.appinfo;

import java.util.Optional;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@DependsOnDatabaseInitialization
class AppInfoSnapshot implements HealthIndicator {
    private final Optional<AppInfo> entry;

    AppInfoSnapshot(JdbcTemplate jdbc) {
        var rows = jdbc.query("SELECT id, version FROM app_info",
                (rs, row) -> new AppInfo(rs.getInt("id"), rs.getString("version")));
        entry = rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    Optional<AppInfo> singleEntry() {
        return entry;
    }

    @Override
    public Health health() {
        return entry.isPresent() ? Health.up().build() : Health.down().build();
    }
}
