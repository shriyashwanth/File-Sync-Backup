# File Synchronization & Backup Management System

Java 17 + SQL (SQLite via JDBC). Monitors folders, detects changes, keeps backups
and older versions, and records everything in a database.

## Run
```
mvn clean package
java -jar target/file-sync-backup-1.0-shaded.jar
```
The database file `backup.db` is created in the working directory on first run.

## How it works
| Thread | Job |
|---|---|
| `watcher-N` (one per folder) | Listens for create / modify / delete events (java.nio `WatchService`) |
| `sync-worker-1..4` | Hash and copy files; events are debounced (700 ms) so each save is handled once |
| `periodic-scanner` | Full scan every 5 min and at start-up, to catch missed events or offline changes |

Change detection: size + timestamp first (cheap), then SHA-256 (to ignore "touch" only).
On modification the previous backup is moved to `<backup>/.versions/<path>.<timestamp>`.
Deleting a source file keeps its backup copy and logs the deletion.

## Database (see `src/main/resources/schema.sql`)
- `watched_folders`: source and backup paths, active flag
- `file_records`: last known size / modified time / checksum / status per file
- `backup_log`: audit trail (CREATED, MODIFIED, DELETED, RESTORED, ERROR) and archived versions

## Try it
1. Option 1: add `~/test-src` and `~/test-backup`
2. Create or edit files in `test-src` and watch the console
3. Option 7 shows the log, option 8 restores an older version

## Using MySQL instead
Swap the dependency for `mysql-connector-j`, change the URL in `Database.java`,
replace `AUTOINCREMENT` with `AUTO_INCREMENT`, `datetime('now','localtime')` with `NOW()`,
and the upsert with `INSERT ... ON DUPLICATE KEY UPDATE`.
