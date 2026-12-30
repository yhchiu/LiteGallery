-- Apply after v4 and v5. A saved anchor for the original Camera folder.
CREATE TABLE folder_positions (
    folderKey TEXT NOT NULL PRIMARY KEY, sourceVersion TEXT NOT NULL,
    mediaType TEXT NOT NULL, mediaStoreId INTEGER NOT NULL, generationAdded INTEGER NOT NULL,
    adapterHint INTEGER NOT NULL, offsetPx INTEGER NOT NULL, sortOrder TEXT NOT NULL,
    groupBy TEXT NOT NULL, viewMode TEXT NOT NULL, spanCount INTEGER NOT NULL,
    widthPx INTEGER NOT NULL, densityDpi INTEGER NOT NULL, updatedAtMs INTEGER NOT NULL
);
INSERT INTO folder_positions VALUES
    ('/storage/emulated/0/DCIM/Camera', 'original', 'image', 11, 5, 4, -13,
     'date_desc', 'none', 'GRID', 3, 720, 320, 1000);
