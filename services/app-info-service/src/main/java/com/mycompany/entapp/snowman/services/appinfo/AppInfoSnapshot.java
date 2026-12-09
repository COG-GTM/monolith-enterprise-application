package com.mycompany.entapp.snowman.services.appinfo;

import java.util.HashMap;
import java.util.Map;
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
        Map<Integer, AppInfo> byId = new HashMap<>();
        jdbc.query("SELECT id, version FROM app_info",
                (rs, row) -> new AppInfo(rs.getInt("id"), rs.getString("version")))
                .forEach(info -> byId.put(info.id(), info));
        entry = byId.size() == 1 ? Optional.of(byId.values().iterator().next()) : Optional.empty();
    }

    Optional<AppInfo> singleEntry() {
        return entry;
    }

    @Override
    public Health health() {
        return entry.isPresent() ? Health.up().build() : Health.down().build();
    }
}
