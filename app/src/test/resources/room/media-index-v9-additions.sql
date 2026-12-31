-- v9 pending changes must survive a schema upgrade independently of the media index.
CREATE TABLE pending_media_changes (
    operationId TEXT NOT NULL PRIMARY KEY, action TEXT NOT NULL,
    createdAtMs INTEGER NOT NULL, requestId TEXT,
    volumeName TEXT NOT NULL, sourceVersion TEXT NOT NULL,
    mediaType TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
    generationAdded INTEGER NOT NULL, sizeBytes INTEGER NOT NULL,
    dateModifiedMs INTEGER NOT NULL
);
INSERT INTO pending_media_changes VALUES ('pending-1', 'TRASH', 987, 'request-1',
    'external_primary', 'original', 'image', 11, 5, 1024, 101);
