-- Private local development only. Set local credentials and unlock the accounts before use.
CREATE DATABASE IF NOT EXISTS snowman;
CREATE USER IF NOT EXISTS 'username'@'localhost' ACCOUNT LOCK;
CREATE USER IF NOT EXISTS 'username'@'127.0.0.1' ACCOUNT LOCK;
CREATE USER IF NOT EXISTS 'username'@'::1' ACCOUNT LOCK;
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
    ON snowman.* TO 'username'@'localhost', 'username'@'127.0.0.1', 'username'@'::1';
