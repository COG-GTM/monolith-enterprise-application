-- Captured from Liquibase Maven plugin 3.0.5 using the AB-658 baseline changelog.
UPDATE DATABASECHANGELOG
SET MD5SUM = CASE CONCAT(SUBSTRING_INDEX(FILENAME, '/', -1), ':', ID)
    WHEN '001_Create_Schema.xml:1' THEN '7:8c491644a4a9e08b72e8b2153414e156'
    WHEN '001_Create_Schema.xml:2' THEN '7:97e154c8a6ddc381cd27fd8a89e57c33'
    WHEN '001_Create_Schema.xml:3' THEN '7:15c8b761b3d4164a8dafda76dfed33a0'
    WHEN '002_Insert_Initial_Data.xml:1' THEN '7:4470220356410af7638d0f0f88e25801'
    WHEN '002_Insert_Initial_Data.xml:2' THEN '7:aa6d61c9a803ecee27d921ed997f04fd'
    WHEN '002_Insert_Initial_Data.xml:3' THEN '7:9b8f5153a2b459be92055d0725fde6cc'
    WHEN '002_Insert_Initial_Data.xml:4' THEN '7:b0ff7474b0c91ba7c3f4789af3782560'
    WHEN '002_Insert_Initial_Data.xml:5' THEN '7:210b6cad579f6385f249dfab26f45f3a'
    WHEN '003_Insert_App_Info.xml:1' THEN '7:af1fa36c097a9f69ed9e3e0a8b5cdd20'
    WHEN '004_Insert_Dummy_Users.xml:1' THEN '7:f90b3e914bf8db15ec2bd920db29ff27'
    ELSE MD5SUM
END
WHERE AUTHOR = 'Colin' AND FILENAME LIKE 'src/main/resources/db/changelog/%';
