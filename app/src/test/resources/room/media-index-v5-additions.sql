-- Apply after media-index-v4.sql. Table definition from Core v5 Room output.
CREATE TABLE IF NOT EXISTS `folder_preferences` (
    `folderKey` TEXT NOT NULL, `pinned` INTEGER NOT NULL, `hidden` INTEGER NOT NULL,
    `customRank` INTEGER, `coverRef` TEXT, PRIMARY KEY(`folderKey`)
);
INSERT INTO folder_preferences VALUES
    ('/storage/emulated/0/DCIM/Camera', 1, 1, 7, 'image-v1|external_primary|11|5|v');
