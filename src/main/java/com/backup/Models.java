package com.backup;

/** Simple immutable data holders. */
public final class Models {
    private Models() {}

    public record Folder(int id, String sourcePath, String backupPath, boolean active) {}

    public record FileRec(long size, long lastModified, String checksum, String status) {}

    public record LogEntry(int id, int folderId, String relativePath, String action,
                           String backupFile, String archivedFile, long size,
                           String status, String message, String loggedAt) {}
}
