package com.backup;

import com.backup.Models.FileRec;
import com.backup.Models.Folder;
import com.backup.Models.LogEntry;

import java.sql.*;
import java.util.*;

/** All SQL lives here (data-access layer). */
public class Repository {

    // ---------- watched_folders ----------
    public int addFolder(String source, String backup) throws SQLException {
        String sql = "INSERT INTO watched_folders(source_path, backup_path) VALUES (?,?)";
        try (Connection c = Database.connect();
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, source);
            ps.setString(2, backup);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    public List<Folder> listFolders() throws SQLException {
        List<Folder> out = new ArrayList<>();
        try (Connection c = Database.connect();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, source_path, backup_path, active FROM watched_folders ORDER BY id")) {
            while (rs.next()) out.add(mapFolder(rs));
        }
        return out;
    }

    public Optional<Folder> getFolder(int id) throws SQLException {
        try (Connection c = Database.connect();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, source_path, backup_path, active FROM watched_folders WHERE id=?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapFolder(rs)) : Optional.empty();
            }
        }
    }

    public void removeFolder(int id) throws SQLException {
        try (Connection c = Database.connect();
             PreparedStatement ps = c.prepareStatement("DELETE FROM watched_folders WHERE id=?")) {
            ps.setInt(1, id);
            ps.executeUpdate();
        }
    }

    public void setActive(int id, boolean active) throws SQLException {
        try (Connection c = Database.connect();
             PreparedStatement ps = c.prepareStatement("UPDATE watched_folders SET active=? WHERE id=?")) {
            ps.setInt(1, active ? 1 : 0);
            ps.setInt(2, id);
            ps.executeUpdate();
        }
    }

    private Folder mapFolder(ResultSet rs) throws SQLException {
        return new Folder(rs.getInt("id"), rs.getString("source_path"),
                rs.getString("backup_path"), rs.getInt("active") == 1);
    }

    // ---------- file_records ----------
    public Optional<FileRec> findFile(int folderId, String rel) throws SQLException {
        try (Connection c = Database.connect();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT size, last_modified, checksum, status FROM file_records WHERE folder_id=? AND relative_path=?")) {
            ps.setInt(1, folderId);
            ps.setString(2, rel);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new FileRec(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)))
                        : Optional.empty();
            }
        }
    }

    public void upsertFile(int folderId, String rel, long size, long lastMod, String checksum) throws SQLException {
        String sql = """
                INSERT INTO file_records(folder_id, relative_path, size, last_modified, checksum, status, last_synced)
                VALUES (?,?,?,?,?, 'SYNCED', datetime('now','localtime'))
                ON CONFLICT(folder_id, relative_path) DO UPDATE SET
                    size=excluded.size, last_modified=excluded.last_modified,
                    checksum=excluded.checksum, status='SYNCED', last_synced=excluded.last_synced
                """;
        try (Connection c = Database.connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, folderId);
            ps.setString(2, rel);
            ps.setLong(3, size);
            ps.setLong(4, lastMod);
            ps.setString(5, checksum);
            ps.executeUpdate();
        }
    }

    public void markDeleted(int folderId, String rel) throws SQLException {
        try (Connection c = Database.connect();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE file_records SET status='DELETED', last_synced=datetime('now','localtime') " +
                             "WHERE folder_id=? AND relative_path=?")) {
            ps.setInt(1, folderId);
            ps.setString(2, rel);
            ps.executeUpdate();
        }
    }

    /** Files we believe still exist (used by the full scan to spot deletions). */
    public Set<String> syncedPaths(int folderId) throws SQLException {
        Set<String> out = new HashSet<>();
        try (Connection c = Database.connect();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT relative_path FROM file_records WHERE folder_id=? AND status='SYNCED'")) {
            ps.setInt(1, folderId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
        }
        return out;
    }

    /** Returns {fileCount, totalBytes} of live files. */
    public long[] stats(int folderId) throws SQLException {
        try (Connection c = Database.connect();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*), COALESCE(SUM(size),0) FROM file_records WHERE folder_id=? AND status='SYNCED'")) {
            ps.setInt(1, folderId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new long[]{rs.getLong(1), rs.getLong(2)};
            }
        }
    }

    // ---------- backup_log ----------
    public void log(int folderId, String rel, String action, String backupFile, String archivedFile,
                    long size, String status, String message) {
        String sql = "INSERT INTO backup_log(folder_id, relative_path, action, backup_file, archived_file, size, status, message) " +
                "VALUES (?,?,?,?,?,?,?,?)";
        try (Connection c = Database.connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, folderId);
            ps.setString(2, rel);
            ps.setString(3, action);
            ps.setString(4, backupFile);
            ps.setString(5, archivedFile);
            ps.setLong(6, size);
            ps.setString(7, status);
            ps.setString(8, message);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[log] could not write log row: " + e.getMessage());
        }
    }

    public List<LogEntry> recentLogs(int limit) throws SQLException {
        return queryLogs("SELECT * FROM backup_log ORDER BY id DESC LIMIT ?", ps -> ps.setInt(1, limit));
    }

    /** Older versions of one file, newest first. */
    public List<LogEntry> versions(int folderId, String rel) throws SQLException {
        return queryLogs(
                "SELECT * FROM backup_log WHERE folder_id=? AND relative_path=? " +
                        "AND archived_file IS NOT NULL AND status='SUCCESS' ORDER BY id DESC",
                ps -> { ps.setInt(1, folderId); ps.setString(2, rel); });
    }

    private interface Binder { void bind(PreparedStatement ps) throws SQLException; }

    private List<LogEntry> queryLogs(String sql, Binder b) throws SQLException {
        List<LogEntry> out = new ArrayList<>();
        try (Connection c = Database.connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            b.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new LogEntry(rs.getInt("id"), rs.getInt("folder_id"), rs.getString("relative_path"),
                            rs.getString("action"), rs.getString("backup_file"), rs.getString("archived_file"),
                            rs.getLong("size"), rs.getString("status"), rs.getString("message"),
                            rs.getString("logged_at")));
                }
            }
        }
        return out;
    }
}
