package com.backup;

import com.backup.Models.FileRec;
import com.backup.Models.Folder;
import com.backup.Models.LogEntry;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/**
 * Core logic: compares a source file with what the database remembers,
 * and copies it to the backup folder (archiving the previous version).
 */
public class SyncService {
    public static final String VERSIONS_DIR = ".versions";
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");

    public enum Result { CREATED, MODIFIED, UNCHANGED, SKIPPED, FAILED }

    private final Repository repo;
    private final ExecutorService workers;
    /** One lock object per file so two threads never copy the same file at once. */
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

    public SyncService(Repository repo, ExecutorService workers) {
        this.repo = repo;
        this.workers = workers;
    }

    // ------------------------------------------------------------------
    public Result syncFile(Folder f, Path abs) {
        Path src = Path.of(f.sourcePath());
        Path dst = Path.of(f.backupPath());
        abs = abs.toAbsolutePath().normalize();
        if (abs.startsWith(dst) || !Files.isRegularFile(abs)) return Result.SKIPPED;

        String rel = src.relativize(abs).toString().replace('\\', '/');
        synchronized (locks.computeIfAbsent(f.id() + ":" + rel, k -> new Object())) {
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    return doSync(f, abs, rel, dst);
                } catch (IOException e) {
                    // File may still be locked by the program writing it - retry shortly
                    if (attempt == 3) {
                        repo.log(f.id(), rel, "ERROR", null, null, 0, "FAILED", e.toString());
                        System.out.printf("[%s] FAILED  %s (%s)%n", Thread.currentThread().getName(), rel, e.getMessage());
                        return Result.FAILED;
                    }
                    sleep(500);
                } catch (Exception e) {
                    repo.log(f.id(), rel, "ERROR", null, null, 0, "FAILED", e.toString());
                    return Result.FAILED;
                }
            }
            return Result.FAILED;
        }
    }

    private Result doSync(Folder f, Path abs, String rel, Path dst) throws Exception {
        long size = Files.size(abs);
        long mod = Files.getLastModifiedTime(abs).toMillis();

        Optional<FileRec> known = repo.findFile(f.id(), rel);
        boolean wasSynced = known.isPresent() && "SYNCED".equals(known.get().status());

        // Fast check: same size + timestamp -> nothing changed
        if (wasSynced && known.get().size() == size && known.get().lastModified() == mod) return Result.UNCHANGED;

        String sum = ChecksumUtil.sha256(abs);

        // Timestamp changed but content did not (e.g. "touch") -> just refresh metadata
        if (wasSynced && known.get().checksum().equals(sum)) {
            repo.upsertFile(f.id(), rel, size, mod, sum);
            return Result.UNCHANGED;
        }

        Path target = dst.resolve(rel);
        Files.createDirectories(target.getParent());

        Result result = Result.CREATED;
        String archived = null;
        if (Files.exists(target)) {                       // keep the old version before overwriting
            Path vDir = dst.resolve(VERSIONS_DIR).resolve(rel).getParent();
            Files.createDirectories(vDir);
            Path old = vDir.resolve(target.getFileName() + "." + LocalDateTime.now().format(TS));
            Files.move(target, old);
            archived = old.toString();
            result = Result.MODIFIED;
        }

        Files.copy(abs, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        repo.upsertFile(f.id(), rel, size, mod, sum);
        repo.log(f.id(), rel, result.name(), target.toString(), archived, size, "SUCCESS", null);
        System.out.printf("[%s] %-8s %s%n", Thread.currentThread().getName(), result, rel);
        return result;
    }

    // ------------------------------------------------------------------
    /** Source file vanished: keep the backup copy, just record the deletion. */
    public void handleDelete(Folder f, Path abs) {
        try {
            Path src = Path.of(f.sourcePath());
            String rel = src.relativize(abs.toAbsolutePath().normalize()).toString().replace('\\', '/');
            Optional<FileRec> rec = repo.findFile(f.id(), rel);
            if (rec.isPresent() && "SYNCED".equals(rec.get().status())) {
                repo.markDeleted(f.id(), rel);
                repo.log(f.id(), rel, "DELETED", Path.of(f.backupPath()).resolve(rel).toString(), null,
                        rec.get().size(), "SUCCESS", "Deleted at source; backup copy retained");
                System.out.printf("[%s] DELETED  %s (backup kept)%n", Thread.currentThread().getName(), rel);
            }
        } catch (Exception e) {
            System.err.println("handleDelete failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    /** Walks the whole source tree, syncing files in parallel on the worker pool. */
    public Map<Result, Integer> fullScan(Folder f) {
        Path src = Path.of(f.sourcePath());
        Path dst = Path.of(f.backupPath());
        List<Future<Result>> futures = new ArrayList<>();
        Set<String> seen = ConcurrentHashMap.newKeySet();

        try {
            Files.walkFileTree(src, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) {
                    return dir.toAbsolutePath().normalize().startsWith(dst) ? FileVisitResult.SKIP_SUBTREE
                            : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                    seen.add(src.relativize(file).toString().replace('\\', '/'));
                    futures.add(workers.submit(() -> syncFile(f, file)));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            System.err.println("Scan failed for " + src + ": " + e.getMessage());
        }

        Map<Result, Integer> summary = new EnumMap<>(Result.class);
        for (Future<Result> fu : futures) {
            try {
                summary.merge(fu.get(), 1, Integer::sum);
            } catch (Exception e) {
                summary.merge(Result.FAILED, 1, Integer::sum);
            }
        }

        // Anything the DB thinks exists but we did not see -> deleted while we weren't watching
        try {
            for (String rel : repo.syncedPaths(f.id())) {
                if (!seen.contains(rel)) handleDelete(f, src.resolve(rel));
            }
        } catch (Exception e) {
            System.err.println("Deletion check failed: " + e.getMessage());
        }
        return summary;
    }

    // ------------------------------------------------------------------
    /** Copies an archived version back into the source folder. */
    public void restore(Folder f, LogEntry version) throws IOException {
        Path archived = Path.of(version.archivedFile());
        Path target = Path.of(f.sourcePath()).resolve(version.relativePath());
        Files.createDirectories(target.getParent());
        Files.copy(archived, target, StandardCopyOption.REPLACE_EXISTING);
        repo.log(f.id(), version.relativePath(), "RESTORED", archived.toString(), null,
                Files.size(target), "SUCCESS", "Restored version from " + version.loggedAt());
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
