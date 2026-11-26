# File Synchronization & Backup Manager

![Java](https://img.shields.io/badge/Java-17-orange)
![SQLite](https://img.shields.io/badge/Database-SQLite-blue)
![Build](https://img.shields.io/badge/Build-Maven-red)

A Java application that monitors selected folders in real time, detects file changes, and automatically keeps backup copies with full version history. Every action is recorded in an SQL database. Monitoring and copying run on background threads, so changes are picked up the moment they happen.

---

## Table of Contents

- [Features](#features)
- [How It Works](#how-it-works)
- [Tech Stack](#tech-stack)
- [Project Structure](#project-structure)
- [Database Design](#database-design)
- [Getting Started](#getting-started)
- [Usage](#usage)
- [Example Session](#example-session)
- [Design Decisions](#design-decisions)
- [Future Improvements](#future-improvements)

---

## Features

- **Real-time monitoring** of any number of folders, including subfolders
- **Change detection** for created, modified and deleted files
- **Automatic backups** that mirror the source folder structure
- **Version history**: older copies of a modified file are archived and can be restored
- **Safe deletes**: when a source file is deleted, its backup is kept
- **Catch-up scanning** at start-up and every 5 minutes, so nothing is missed while the app is off
- **Audit log** of every action stored in the database
- **Resumes automatically**: folders that were being monitored are restarted on launch

---

## How It Works

```
        +-------------------+
        |   Console Menu    |
        +---------+---------+
                  |
        +---------v---------+
        |  MonitorManager   |  starts / stops all threads
        +----+---------+----+
             |         |
   +---------v--+   +--v------------------+
   | watcher-N  |   |  periodic-scanner   |
   | (1 per     |   |  full scan every    |
   |  folder)   |   |  5 minutes          |
   +------+-----+   +----------+----------+
          | file events        | scan results
          +---------+----------+
                    v
          +---------+----------+
          | sync-worker pool   |  4 threads: hash + copy files
          +---------+----------+
                    v
          +---------+----------+        +------------------+
          |    SyncService     +------->|  SQLite database |
          +--------------------+        +------------------+
                    |
                    v
             Backup folder
```

| Thread | Responsibility |
|---|---|
| `watcher-N` | One per monitored folder. Listens for create, modify and delete events using Java `WatchService`. |
| `sync-worker-1..4` | Thread pool that computes checksums and copies files in parallel. |
| `periodic-scanner` | Runs a full scan at start-up and every 5 minutes as a safety net. |

**Change detection** runs in two stages:

1. Compare file size and last-modified time (fast).
2. If they differ, compare the SHA-256 checksum, so a file that was only "touched" is not backed up again.

**Debouncing:** editors often fire several events for a single save. Events are held for 700 ms so each save is processed once.

**Versioning:** when a file changes, the previous backup is moved to
`<backup>/.versions/<path>.<timestamp>` before the new copy is written.

---

## Tech Stack

| Area | Technology |
|---|---|
| Language | Java 17 |
| Database | SQLite (JDBC) |
| File monitoring | `java.nio.file.WatchService` |
| Concurrency | `ExecutorService`, `ScheduledExecutorService`, per-file locks |
| Hashing | SHA-256 (`MessageDigest`) |
| Build tool | Maven |

---

## Project Structure

```
File-Sync-Backup
├── pom.xml
├── README.md
└── src/main
    ├── java/com/backup
    │   ├── Main.java            Console menu (user interface)
    │   ├── MonitorManager.java  Creates and stops all background threads
    │   ├── FolderMonitor.java   Watcher thread: listens for file events
    │   ├── SyncService.java     Change detection, copying, versioning, restore
    │   ├── Repository.java      All SQL queries (data access layer)
    │   ├── Database.java        JDBC connection and schema set-up
    │   ├── ChecksumUtil.java    SHA-256 helper
    │   └── Models.java          Data classes
    └── resources
        └── schema.sql           Database tables
```

---

## Database Design

| Table | Purpose |
|---|---|
| `watched_folders` | Source and backup path of each monitored folder, and whether monitoring is active |
| `file_records` | Last known size, modified time, checksum and status of every file |
| `backup_log` | Audit trail of actions (`CREATED`, `MODIFIED`, `DELETED`, `RESTORED`, `ERROR`) and archived version paths |

Tables are linked by `folder_id` with `ON DELETE CASCADE`, and indexes speed up file and log lookups. See [`schema.sql`](src/main/resources/schema.sql) for the full definition.

---

## Getting Started

### Prerequisites

- Java JDK 17 or later
- Apache Maven 3.8 or later

### Build and run

```bash
git clone https://github.com/shriyashwanth/File-Sync-Backup.git
cd File-Sync-Backup
mvn clean package
java -jar target/file-sync-backup-1.0-shaded.jar
```

The database file `backup.db` is created automatically in the working directory on first run.

---

## Usage

The application is controlled from a console menu:

| Option | Action |
|---|---|
| 1 | Add a folder to monitor (source and backup paths) |
| 2 | List monitored folders and their state |
| 3 | Start monitoring a folder |
| 4 | Stop monitoring a folder |
| 5 | Run a full sync immediately |
| 6 | Show status and statistics |
| 7 | Show the recent activity log |
| 8 | List and restore older versions of a file |
| 9 | Remove a folder from monitoring |
| 0 | Exit |

---

## Example Session

1. Choose option `1`, then enter a source folder and a backup folder.
2. Create or edit a file in the source folder. The console shows output such as:

```
[sync-worker-1] CREATED  notes.txt
[sync-worker-2] MODIFIED notes.txt
[sync-worker-1] DELETED  notes.txt (backup kept)
```

3. Use option `7` to view the activity log, or option `8` to restore an earlier version of `notes.txt`.

---

## Design Decisions

- **SQLite** needs no server, so the project runs anywhere. Moving to MySQL or PostgreSQL only requires a new driver, a changed JDBC URL and small SQL syntax changes.
- **A new database connection per operation** keeps the code thread-safe without sharing connections between threads.
- **One lock per file** prevents two threads from copying the same file at the same time.
- **Retry on failure:** if a file is still being written by another program, the copy is retried up to three times.
- **Backups are never deleted automatically**, which protects against accidental or malicious deletion at the source.

---

## Future Improvements

- Limit the number of stored versions per file
- Graphical user interface (JavaFX or Swing)
- Exclude patterns (for example `*.tmp`)
- Compression and encryption of backups
- Email or desktop notifications on failures
- Cloud storage as a backup destination

---

## Author

Created by [shriyashwanth](https://github.com/shriyashwanth).
