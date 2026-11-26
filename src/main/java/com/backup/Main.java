package com.backup;

import com.backup.Models.Folder;
import com.backup.Models.LogEntry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Scanner;

/** Console UI. */
public class Main {
    private static final Repository repo = new Repository();
    private static final MonitorManager manager = new MonitorManager(repo);
    private static final Scanner in = new Scanner(System.in);

    public static void main(String[] args) throws Exception {
        Database.init();
        Runtime.getRuntime().addShutdownHook(new Thread(manager::shutdown));

        // Resume folders that were active last time
        for (Folder f : repo.listFolders()) {
            if (f.active() && Files.isDirectory(Path.of(f.sourcePath()))) manager.start(f);
        }
        manager.startPeriodicScan(5);

        System.out.println("=== File Synchronization & Backup Manager ===");
        while (true) {
            System.out.println("""

                    1. Add folder to monitor      6. Show status / statistics
                    2. List folders               7. Show recent activity log
                    3. Start monitoring           8. File versions & restore
                    4. Stop monitoring            9. Remove folder
                    5. Sync now (full scan)       0. Exit
                    """);
            try {
                switch (ask("Choose")) {
                    case "1" -> addFolder();
                    case "2" -> listFolders();
                    case "3" -> startMonitoring();
                    case "4" -> manager.stop(pickId());
                    case "5" -> syncNow();
                    case "6" -> status();
                    case "7" -> activity();
                    case "8" -> versions();
                    case "9" -> removeFolder();
                    case "0" -> { manager.shutdown(); return; }
                    default -> System.out.println("Unknown option.");
                }
            } catch (Exception e) {
                System.out.println("Error: " + e.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- actions
    private static void addFolder() throws Exception {
        Path src = Path.of(ask("Source folder to monitor")).toAbsolutePath().normalize();
        Path dst = Path.of(ask("Backup folder")).toAbsolutePath().normalize();
        if (!Files.isDirectory(src)) { System.out.println("Source is not a directory."); return; }
        if (src.equals(dst) || src.startsWith(dst)) {
            System.out.println("Backup folder must not be the source or a parent of it."); return;
        }
        Files.createDirectories(dst);
        int id = repo.addFolder(src.toString(), dst.toString());
        System.out.println("Added folder #" + id + ". Starting monitor...");
        repo.getFolder(id).ifPresent(f -> { try { manager.start(f); } catch (Exception e) { throw new RuntimeException(e); } });
    }

    private static void listFolders() throws Exception {
        List<Folder> all = repo.listFolders();
        if (all.isEmpty()) { System.out.println("No folders yet."); return; }
        System.out.printf("%-4s %-9s %-40s %s%n", "ID", "STATE", "SOURCE", "BACKUP");
        for (Folder f : all) {
            System.out.printf("%-4d %-9s %-40s %s%n", f.id(), manager.isRunning(f.id()) ? "RUNNING" : "STOPPED",
                    f.sourcePath(), f.backupPath());
        }
    }

    private static void startMonitoring() throws Exception {
        Folder f = folder(pickId());
        manager.start(f);
        System.out.println("Monitoring started.");
    }

    private static void syncNow() throws Exception {
        Folder f = folder(pickId());
        System.out.println("Scanning...");
        Map<SyncService.Result, Integer> r = manager.sync().fullScan(f);
        System.out.println("Done: " + r);
    }

    private static void status() throws Exception {
        for (Folder f : repo.listFolders()) {
            long[] s = repo.stats(f.id());
            System.out.printf("#%d %s -> %s | %s | %d files, %.1f KB tracked%n", f.id(), f.sourcePath(),
                    f.backupPath(), manager.isRunning(f.id()) ? "RUNNING" : "STOPPED", s[0], s[1] / 1024.0);
        }
    }

    private static void activity() throws Exception {
        List<LogEntry> logs = repo.recentLogs(20);
        if (logs.isEmpty()) { System.out.println("No activity yet."); return; }
        System.out.printf("%-19s %-9s %-8s %s%n", "TIME", "ACTION", "STATUS", "FILE");
        for (LogEntry l : logs) {
            System.out.printf("%-19s %-9s %-8s %s%n", l.loggedAt(), l.action(), l.status(), l.relativePath());
        }
    }

    private static void versions() throws Exception {
        Folder f = folder(pickId());
        String rel = ask("Relative file path (e.g. docs/report.txt)").replace('\\', '/');
        List<LogEntry> v = repo.versions(f.id(), rel);
        if (v.isEmpty()) { System.out.println("No older versions stored for that file."); return; }
        for (int i = 0; i < v.size(); i++) {
            System.out.printf("%d) saved-over at %s  (%d bytes)%n", i + 1, v.get(i).loggedAt(), v.get(i).size());
        }
        String pick = ask("Restore which version? (number, blank to cancel)");
        if (pick.isBlank()) return;
        manager.sync().restore(f, v.get(Integer.parseInt(pick) - 1));
        System.out.println("Restored into source folder.");
    }

    private static void removeFolder() throws Exception {
        int id = pickId();
        manager.stop(id);
        repo.removeFolder(id);
        System.out.println("Removed (backup files on disk are left untouched).");
    }

    // ---------------------------------------------------------------- helpers
    private static int pickId() throws Exception {
        listFolders();
        return Integer.parseInt(ask("Folder ID"));
    }

    private static Folder folder(int id) throws Exception {
        Optional<Folder> f = repo.getFolder(id);
        return f.orElseThrow(() -> new IllegalArgumentException("No folder with id " + id));
    }

    private static String ask(String prompt) {
        System.out.print(prompt + "> ");
        return in.nextLine().trim();
    }
}
