CREATE TABLE saved_searches (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    name TEXT NOT NULL, definitionVersion INTEGER NOT NULL,
    definitionJson TEXT NOT NULL, showAsAlbum INTEGER NOT NULL,
    rank INTEGER NOT NULL, updatedAt INTEGER NOT NULL
);
INSERT INTO saved_searches VALUES(1, 'Example', 99, 'future', 1, 0, 123);
