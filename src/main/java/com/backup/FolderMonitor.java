package com.backup;

import com.backup.Models.Folder;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;

import static java.nio.file.StandardWatchEventKinds.*;

/**
 * Background thread that listens for file-system events in one folder tree
 * (using java.nio WatchService) and hands work to the worker pool.
 */
public class FolderMonitor implements Runnable {
    private static final long DEBOUNCE_MS = 700;   // editors fire many events per save

    private final Folder folder;
    private final SyncService sync;
    private final ScheduledExecutorService pool;
    private final WatchService watcher;
    private final Map<WatchKey, Path> keys = new HashMap<>();
    private final Map<Path, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();
    private final Path backupRoot;
    private volatile boolean running = true;

    public FolderMonitor(Folder folder, SyncService sync, ScheduledExecutorService pool) throws IOException {
        this.folder = folder;
        this.sync = sync;
        this.pool = pool;
        this.backupRoot = Path.of(folder.backupPath());
        this.watcher = FileSystems.getDefault().newWatchService();
        registerAll(Path.of(folder.sourcePath()));
    }

    public Folder folder() { return folder; }

    public void stop() {
        running = false;
        try { watcher.close(); } catch (IOException ignored) { }
        pending.values().forEach(f -> f.cancel(false));
    }

    // ------------------------------------------------------------------
    @Override
    public void run() {
        System.out.println("[" + Thread.currentThread().getName() + "] watching " + folder.sourcePath());
        while (running) {
            WatchKey key;
            try {
                key = watcher.poll(1, TimeUnit.SECONDS);
            } catch (InterruptedException | ClosedWatchServiceException e) {
                break;
            }
            if (key == null) continue;

            Path dir = keys.get(key);
            for (WatchEvent<?> ev : key.pollEvents()) {
                WatchEvent.Kind<?> kind = ev.kind();
                if (kind == OVERFLOW) {                       // too many events: fall back to a full scan
                    pool.execute(() -> sync.fullScan(folder));
                    continue;
                }
                Path child = dir.resolve((Path) ev.context());
                if (child.toAbsolutePath().normalize().startsWith(backupRoot)) continue;

                if (kind == ENTRY_DELETE) {
                    cancelPending(child);
                    pool.execute(() -> sync.handleDelete(folder, child));
                } else if (Files.isDirectory(child)) {
                    if (kind == ENTRY_CREATE) onNewDirectory(child);
                } else {
                    schedule(child);                          // CREATE or MODIFY of a file
                }
            }
            if (!key.reset()) keys.remove(key);
        }
        System.out.println("[" + Thread.currentThread().getName() + "] stopped " + folder.sourcePath());
    }

    // ------------------------------------------------------------------
    /** Wait for the file to settle, then sync once. */
    private void schedule(Path file) {
        ScheduledFuture<?> f = pool.schedule(() -> {
            pending.remove(file);
            sync.syncFile(folder, file);
        }, DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        ScheduledFuture<?> previous = pending.put(file, f);
        if (previous != null) previous.cancel(false);
    }

    private void cancelPending(Path file) {
        ScheduledFuture<?> f = pending.remove(file);
        if (f != null) f.cancel(false);
    }

    private void onNewDirectory(Path dir) {
        try {
            registerAll(dir);
            // files may have been dropped in before we registered the watch
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                    schedule(file);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            System.err.println("Could not watch new directory " + dir + ": " + e.getMessage());
        }
    }

    private void registerAll(Path start) throws IOException {
        Files.walkFileTree(start, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) throws IOException {
                if (dir.toAbsolutePath().normalize().startsWith(backupRoot)) return FileVisitResult.SKIP_SUBTREE;
                WatchKey k = dir.register(watcher, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE);
                synchronized (keys) { keys.put(k, dir); }
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
