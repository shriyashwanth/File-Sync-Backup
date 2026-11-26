-- Folders the user has chosen to monitor, and where their backups go
CREATE TABLE IF NOT EXISTS watched_folders (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    source_path TEXT NOT NULL UNIQUE,
    backup_path TEXT NOT NULL,
    active      INTEGER NOT NULL DEFAULT 1,
    created_at  TEXT NOT NULL DEFAULT (datetime('now','localtime'))
);

-- Last known state of every file; used to detect modifications / deletions
CREATE TABLE IF NOT EXISTS file_records (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    folder_id     INTEGER NOT NULL REFERENCES watched_folders(id) ON DELETE CASCADE,
    relative_path TEXT NOT NULL,
    size          INTEGER NOT NULL,
    last_modified INTEGER NOT NULL,
    checksum      TEXT NOT NULL,
    status        TEXT NOT NULL DEFAULT 'SYNCED',   -- SYNCED | DELETED
    last_synced   TEXT NOT NULL DEFAULT (datetime('now','localtime')),
    UNIQUE (folder_id, relative_path)
);

-- Audit trail of every backup action (also stores archived older versions)
CREATE TABLE IF NOT EXISTS backup_log (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    folder_id     INTEGER NOT NULL REFERENCES watched_folders(id) ON DELETE CASCADE,
    relative_path TEXT NOT NULL,
    action        TEXT NOT NULL,        -- CREATED | MODIFIED | DELETED | RESTORED | ERROR
    backup_file   TEXT,
    archived_file TEXT,                 -- old version moved aside on MODIFIED
    size          INTEGER NOT NULL DEFAULT 0,
    status        TEXT NOT NULL,        -- SUCCESS | FAILED
    message       TEXT,
    logged_at     TEXT NOT NULL DEFAULT (datetime('now','localtime'))
);

CREATE INDEX IF NOT EXISTS idx_log_folder_path ON backup_log(folder_id, relative_path);
CREATE INDEX IF NOT EXISTS idx_files_folder    ON file_records(folder_id, status);
