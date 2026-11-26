package com.backup;

import com.backup.Models.Folder;

import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owns all background threads:
 *   - one "watcher-N" thread per monitored folder (event listener)
 *   - a pool of "sync-worker-N" threads that copy files
 *   - one "periodic-scanner" thread that does a safety-net full scan on a schedule
 */
public class MonitorManager {
    private final Repository repo;
    private final ScheduledExecutorService workers = Executors.newScheduledThreadPool(4, named("sync-worker"));
    private final ScheduledExecutorService scanner = Executors.newSingleThreadScheduledExecutor(named("periodic-scanner"));
    private final SyncService sync;
    private final Map<Integer, FolderMonitor> monitors = new ConcurrentHashMap<>();
    private final Map<Integer, Thread> threads = new ConcurrentHashMap<>();

    public MonitorManager(Repository repo) {
        this.repo = repo;
        this.sync = new SyncService(repo, workers);
    }

    public SyncService sync() { return sync; }

    public boolean isRunning(int folderId) { return monitors.containsKey(folderId); }

    public synchronized void start(Folder f) throws Exception {
        if (isRunning(f.id())) return;
        FolderMonitor m = new FolderMonitor(f, sync, workers);
        Thread t = new Thread(m, "watcher-" + f.id());
        t.setDaemon(true);
        monitors.put(f.id(), m);
        threads.put(f.id(), t);
        t.start();
        repo.setActive(f.id(), true);
        scanner.execute(() -> sync.fullScan(f));         // catch up on changes made while we were off
    }

    public synchronized void stop(int folderId) throws Exception {
        FolderMonitor m = monitors.remove(folderId);
        Thread t = threads.remove(folderId);
        if (m != null) m.stop();
        if (t != null) t.join(2000);
        repo.setActive(folderId, false);
    }

    /** Re-scan every running folder every N minutes in case an event was missed. */
    public void startPeriodicScan(int minutes) {
        scanner.scheduleWithFixedDelay(() -> {
            for (FolderMonitor m : monitors.values()) {
                try { sync.fullScan(m.folder()); } catch (Exception e) { System.err.println("Scan error: " + e); }
            }
        }, minutes, minutes, TimeUnit.MINUTES);
    }

    public void shutdown() {
        monitors.values().forEach(FolderMonitor::stop);
        monitors.clear();
        workers.shutdown();
        scanner.shutdown();
        try { workers.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
    }

    private static ThreadFactory named(String prefix) {
        AtomicInteger n = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + "-" + n.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }
}
