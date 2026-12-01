CREATE DATABASE IF NOT EXISTS snowman;
CREATE USER IF NOT EXISTS 'username'@'localhost' IDENTIFIED BY 'password';
CREATE USER IF NOT EXISTS 'username'@'127.0.0.1' IDENTIFIED BY 'password';
CREATE USER IF NOT EXISTS 'username'@'::1' IDENTIFIED BY 'password';
GRANT ALL PRIVILEGES ON snowman.* TO 'username'@'localhost';
GRANT ALL PRIVILEGES ON snowman.* TO 'username'@'127.0.0.1';
GRANT ALL PRIVILEGES ON snowman.* TO 'username'@'::1';
