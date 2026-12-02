-- Creates the Snowman application account. No credentials are stored here: set them for the
-- session before sourcing this script, e.g. from the mysql client connected as an admin
-- (sql_log_off keeps the password assignment out of the general query log):
--   SET SESSION sql_log_off = ON;
--   SET @snowman_db_username = 'snowman_app';
--   SET @snowman_db_password = '<strong unique password>';
--   SOURCE src/main/resources/db/scripts/init-db.sql;
-- The account only accepts TLS connections (REQUIRE SSL), matching sslMode=REQUIRED in application.properties.
-- Use the same values for SNOWMAN_DB_USERNAME / SNOWMAN_DB_PASSWORD when running the application.

CREATE DATABASE IF NOT EXISTS snowman;

-- A new account is created with the password and REQUIRE SSL in one statement; an existing account
-- (e.g. from an earlier setup) gets the new password and REQUIRE SSL instead.
SET @account_exists = (SELECT COUNT(*) FROM mysql.user WHERE User = @snowman_db_username AND Host = 'localhost');
SET @create_user = CONCAT(IF(@account_exists > 0, 'ALTER USER ', 'CREATE USER '), QUOTE(@snowman_db_username), '@''localhost'' IDENTIFIED BY ', QUOTE(@snowman_db_password), ' REQUIRE SSL');
PREPARE stmt FROM @create_user;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @grant_user = CONCAT('GRANT ALL PRIVILEGES ON snowman.* TO ', QUOTE(@snowman_db_username), '@''localhost''');
PREPARE stmt FROM @grant_user;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @create_user = NULL;
SET @account_exists = NULL;
SET @snowman_db_password = NULL;

FLUSH PRIVILEGES;

USE snowman;
