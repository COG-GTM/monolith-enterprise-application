-- liquibase formatted sql

-- changeset snowman:007-user-iap-subject dbms:mysql
ALTER TABLE user
    MODIFY COLUMN email VARCHAR(320) NULL,
    ADD COLUMN iap_subject VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    ADD UNIQUE KEY uq_user_iap_subject (iap_subject);
-- rollback ALTER TABLE user DROP INDEX uq_user_iap_subject, DROP COLUMN iap_subject;
