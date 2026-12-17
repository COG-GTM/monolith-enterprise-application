-- Bootstraps the Snowman database and its accounts. Run as a MySQL administrator
-- (MySQL 5.7.6+ or MariaDB 10.2+). Passwords are supplied by the operator at run time, never stored here:
--   mysql -u root -p
--   mysql> SET SESSION sql_log_off = ON;
--   mysql> SET @app_password = '<app password>', @migration_password = '<migration password>';
--   mysql> SOURCE src/main/resources/db/scripts/init-db.sql
-- sql_log_off keeps the passwords out of the general query log. If either password is unset or empty,
-- every account statement below fails and no account is created, changed or granted.
-- Re-running the script resets both accounts to the supplied passwords.

SET @saved_sql_mode = @@SESSION.sql_mode;
-- QUOTE() escapes with backslashes, which NO_BACKSLASH_ESCAPES would keep in the stored password.
SET SESSION sql_mode = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', @@SESSION.sql_mode, ','), ',NO_BACKSLASH_ESCAPES,', ','));
SET @passwords_set = COALESCE(@app_password, '') <> '' AND COALESCE(@migration_password, '') <> '';

CREATE DATABASE IF NOT EXISTS snowman;

-- Application account: data access only.
SET @stmt = IF(@passwords_set, CONCAT('CREATE USER IF NOT EXISTS ''username''@''localhost'' IDENTIFIED BY ', QUOTE(@app_password),
    ', ''username''@''127.0.0.1'' IDENTIFIED BY ', QUOTE(@app_password)), NULL);
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @stmt = IF(@passwords_set, CONCAT('ALTER USER ''username''@''localhost'' IDENTIFIED BY ', QUOTE(@app_password),
    ', ''username''@''127.0.0.1'' IDENTIFIED BY ', QUOTE(@app_password)), NULL);
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @stmt = IF(@passwords_set,
    'GRANT SELECT, INSERT, UPDATE, DELETE ON snowman.* TO ''username''@''localhost'', ''username''@''127.0.0.1''', NULL);
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- Migration account (Liquibase): schema changes on snowman only.
SET @stmt = IF(@passwords_set, CONCAT('CREATE USER IF NOT EXISTS ''snowman_migrator''@''localhost'' IDENTIFIED BY ', QUOTE(@migration_password),
    ', ''snowman_migrator''@''127.0.0.1'' IDENTIFIED BY ', QUOTE(@migration_password)), NULL);
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @stmt = IF(@passwords_set, CONCAT('ALTER USER ''snowman_migrator''@''localhost'' IDENTIFIED BY ', QUOTE(@migration_password),
    ', ''snowman_migrator''@''127.0.0.1'' IDENTIFIED BY ', QUOTE(@migration_password)), NULL);
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @stmt = IF(@passwords_set,
    'GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES, CREATE VIEW, SHOW VIEW, LOCK TABLES ON snowman.* TO ''snowman_migrator''@''localhost'', ''snowman_migrator''@''127.0.0.1''', NULL);
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET SESSION sql_mode = @saved_sql_mode;
SET @app_password = NULL, @migration_password = NULL, @stmt = NULL;
