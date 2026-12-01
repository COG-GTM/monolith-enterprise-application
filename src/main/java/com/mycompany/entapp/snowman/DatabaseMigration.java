package com.mycompany.entapp.snowman;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;

import java.sql.DriverManager;

final class DatabaseMigration {

    private DatabaseMigration() {
    }

    static void run(RuntimeSettings.Database settings, boolean localDemo) throws Exception {
        try (var connection = DriverManager.getConnection(settings.url(), settings.username(), settings.password())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            String changelog = localDemo ? "liquibase-changelog-local-demo.xml" : "liquibase-changelog-schema.xml";
            try (var liquibase = new Liquibase("src/main/resources/db/" + changelog,
                    new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }
}
