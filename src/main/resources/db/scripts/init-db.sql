-- Local development only; do not use this account or password in deployments.
CREATE DATABASE IF NOT EXISTS snowman;
CREATE USER IF NOT EXISTS 'username'@'localhost' IDENTIFIED BY 'password';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
    ON snowman.* TO 'username'@'localhost';
