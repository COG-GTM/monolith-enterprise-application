package com.mycompany.entapp.snowman.services.appinfo;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@DependsOnDatabaseInitialization
class AppInfoSnapshot {
    private final Map<Integer, AppInfo> entries;

    AppInfoSnapshot(JdbcTemplate jdbc) {
        Map<Integer, AppInfo> byId = new HashMap<>();
        jdbc.query("SELECT id, version FROM app_info",
                (rs, row) -> new AppInfo(rs.getInt("id"), rs.getString("version")))
                .forEach(info -> byId.put(info.id(), info));
        entries = Map.copyOf(byId);
    }

    Optional<AppInfo> singleEntry() {
        return entries.size() == 1 ? Optional.of(entries.values().iterator().next()) : Optional.empty();
    }
}
