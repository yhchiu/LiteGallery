-- v8 favorites are independent of published and pending media.
CREATE TABLE favorites (
    addedAtMs INTEGER NOT NULL, state TEXT NOT NULL, trashKey TEXT,
    volumeName TEXT NOT NULL, sourceVersion TEXT NOT NULL,
    mediaType TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
    generationAdded INTEGER NOT NULL, sizeBytes INTEGER NOT NULL,
    dateModifiedMs INTEGER NOT NULL,
    PRIMARY KEY(volumeName, sourceVersion, mediaType, mediaStoreId, generationAdded)
);
INSERT INTO favorites (addedAtMs, state, volumeName, sourceVersion, mediaType,
    mediaStoreId, generationAdded, sizeBytes, dateModifiedMs)
    VALUES (123, 'active', 'external_primary', 'original', 'image', 11, 5, 1024, 101);
