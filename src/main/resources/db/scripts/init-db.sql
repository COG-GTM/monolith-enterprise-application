-- Bootstraps the Snowman database and its accounts. Run as a MySQL administrator.
-- Passwords are supplied by the operator at run time, never stored here:
--   mysql -u root -p
--   mysql> SET @app_password = '<app password>', @migration_password = '<migration password>';
--   mysql> SOURCE src/main/resources/db/scripts/init-db.sql
-- The script stops at the first CREATE USER if either variable is unset or empty.

CREATE DATABASE IF NOT EXISTS snowman;

-- Application account: data access only.
SET @create_user = IF(COALESCE(@app_password, '') = '', NULL,
    CONCAT('CREATE USER IF NOT EXISTS ''username''@''localhost'' IDENTIFIED BY ', QUOTE(@app_password),
        ', ''username''@''127.0.0.1'' IDENTIFIED BY ', QUOTE(@app_password)));
PREPARE create_user FROM @create_user;
EXECUTE create_user;
DEALLOCATE PREPARE create_user;

GRANT SELECT, INSERT, UPDATE, DELETE ON snowman.* TO 'username'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON snowman.* TO 'username'@'127.0.0.1';

-- Migration account (Liquibase): schema changes on snowman only.
SET @create_user = IF(COALESCE(@migration_password, '') = '', NULL,
    CONCAT('CREATE USER IF NOT EXISTS ''snowman_migrator''@''localhost'' IDENTIFIED BY ', QUOTE(@migration_password),
        ', ''snowman_migrator''@''127.0.0.1'' IDENTIFIED BY ', QUOTE(@migration_password)));
PREPARE create_user FROM @create_user;
EXECUTE create_user;
DEALLOCATE PREPARE create_user;

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES, CREATE VIEW, SHOW VIEW, LOCK TABLES
    ON snowman.* TO 'snowman_migrator'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES, CREATE VIEW, SHOW VIEW, LOCK TABLES
    ON snowman.* TO 'snowman_migrator'@'127.0.0.1';
