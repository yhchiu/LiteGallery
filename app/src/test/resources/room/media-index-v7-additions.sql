-- Apply after v4 through v6. Preserve existing playback alongside album choices and a staged scan.
CREATE TABLE playback_history (
    mediaStoreId INTEGER NOT NULL PRIMARY KEY, sourceVersion TEXT NOT NULL,
    generationAdded INTEGER NOT NULL, dateModifiedMs INTEGER NOT NULL,
    sizeBytes INTEGER NOT NULL, positionMs INTEGER NOT NULL, durationMs INTEGER NOT NULL,
    lastPlayedAtMs INTEGER NOT NULL, completed INTEGER NOT NULL
);
INSERT INTO playback_history VALUES (12, 'original', 6, 1000, 4096, 6000, 30000, 2000, 0);
