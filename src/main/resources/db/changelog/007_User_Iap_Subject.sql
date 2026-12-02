-- liquibase formatted sql

-- changeset snowman:007-user-iap-subject dbms:mysql
-- preconditions onFail:MARK_RAN
-- precondition-sql-check expectedResult:0 SELECT COUNT(*) FROM information_schema.COLUMNS s JOIN information_schema.COLUMNS e ON e.TABLE_SCHEMA = s.TABLE_SCHEMA AND e.TABLE_NAME = s.TABLE_NAME JOIN information_schema.STATISTICS i ON i.TABLE_SCHEMA = s.TABLE_SCHEMA AND i.TABLE_NAME = s.TABLE_NAME WHERE s.TABLE_SCHEMA = DATABASE() AND s.TABLE_NAME = 'user' AND s.COLUMN_NAME = 'iap_subject' AND s.COLUMN_TYPE = 'varchar(255)' AND s.IS_NULLABLE = 'YES' AND s.COLLATION_NAME = 'utf8mb4_0900_bin' AND e.COLUMN_NAME = 'email' AND e.COLUMN_TYPE = 'varchar(320)' AND i.INDEX_NAME = 'uq_user_iap_subject' AND i.COLUMN_NAME = 'iap_subject' AND i.NON_UNIQUE = 0 AND i.SUB_PART IS NULL AND (SELECT COUNT(*) FROM information_schema.STATISTICS x WHERE x.TABLE_SCHEMA = i.TABLE_SCHEMA AND x.TABLE_NAME = i.TABLE_NAME AND x.INDEX_NAME = i.INDEX_NAME) = 1
ALTER TABLE user
    MODIFY COLUMN email VARCHAR(320) NULL,
    ADD COLUMN iap_subject VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    ADD UNIQUE KEY uq_user_iap_subject (iap_subject);
-- rollback SET @rollback_007_sql = IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user' AND COLUMN_NAME = 'iap_subject'), 'SELECT NOT EXISTS(SELECT 1 FROM user WHERE iap_subject IS NOT NULL) INTO @rollback_007_drop_column', 'SET @rollback_007_drop_column = 0');
-- rollback PREPARE rollback_007 FROM @rollback_007_sql;
-- rollback EXECUTE rollback_007;
-- rollback DEALLOCATE PREPARE rollback_007;
-- rollback SET @rollback_007_sql = IF(@rollback_007_drop_column, IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user' AND INDEX_NAME = 'uq_user_iap_subject'), 'ALTER TABLE user DROP INDEX uq_user_iap_subject, DROP COLUMN iap_subject', 'ALTER TABLE user DROP COLUMN iap_subject'), 'DO 0');
-- rollback PREPARE rollback_007 FROM @rollback_007_sql;
-- rollback EXECUTE rollback_007;
-- rollback DEALLOCATE PREPARE rollback_007;
