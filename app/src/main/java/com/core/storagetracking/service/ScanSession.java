package com.core.storagetracking.service;

import com.core.storagetracking.scan.folder.FolderConfig;
import com.core.storagetracking.scan.folder.FolderScanController;
import com.core.storagetracking.scan.file.FileScanConfig;
import com.core.storagetracking.scan.file.FileScanController;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Process-local scan ownership, independent of Activity and ViewModel lifetimes.
 * All session transitions occur on the main thread; controllers synchronize their workers.
 */
public final class ScanSession {
    private static final ScanSession PROCESS = new ScanSession();

    public static ScanSession process() { return PROCESS; }

    private final ReentrantLock scanLock = new ReentrantLock();
    private int nextId;
    private Run current;

    public static final class Run {
        public final int id;
        public final FolderConfig folderConfig;
        public final FileScanConfig fileConfig;
        public final String root, exclusions, minSizeMib;
        private FolderScanController folderController;
        private FileScanController fileController;
        private boolean cancelRequested;
        private boolean completionConsumed;
        private String launchError;

        private Run(int id, FolderConfig folderConfig, FileScanConfig fileConfig,
                    String root, String exclusions, String minSizeMib) {
            this.id = id;
            this.folderConfig = folderConfig;
            this.fileConfig = fileConfig;
            this.root = root;
            this.exclusions = exclusions;
            this.minSizeMib = minSizeMib;
        }

        public boolean isFolder() { return folderConfig != null; }
        public FolderScanController folderController() { return folderController; }
        public FileScanController fileController() { return fileController; }
        public boolean isPending() { return folderController == null && fileController == null && launchError == null; }
        public boolean isCancelRequested() { return cancelRequested; }
        public String launchError() { return launchError; }
        public boolean consumeCompletion() {
            if (completionConsumed) return false;
            completionConsumed = true;
            return true;
        }
        public boolean isFinished() {
            if (launchError != null) return true;
            if (folderController != null) return folderController.snapshot().isFinished();
            if (fileController != null) return fileController.snapshot().isFinished();
            return false;
        }

        public long filesScanned() {
            if (folderController != null) return folderController.snapshot().getProgress().getFilesScanned();
            if (fileController != null) return fileController.snapshot().getProgress().getFilesScanned();
            return 0;
        }

        public boolean failed() {
            return launchError != null
                    || (folderController != null && folderController.snapshot().getError() != null)
                    || (fileController != null && fileController.snapshot().getError() != null);
        }
        public boolean partial() {
            if (folderController != null) {
                return com.core.storagetracking.scan.folder.FolderResultStore.STATE_PARTIAL
                        .equals(folderController.snapshot().getStore().getState());
            }
            return fileController != null && fileController.snapshot().getProgress().getErrors() > 0;
        }
        public boolean cancelled() {
            if (folderController != null) {
                FolderScanController.RunSnapshot s = folderController.snapshot();
                return s.getSummary() != null && s.getSummary().isCancelled();
            }
            if (fileController != null) {
                FileScanController.RunSnapshot s = fileController.snapshot();
                return s.getSummary() != null && s.getSummary().isCancelled();
            }
            return cancelRequested;
        }
    }

    public Run current() { return current; }

    public Run prepare(FolderConfig folder, FileScanConfig file, String root,
                       String exclusions, String minSizeMib) {
        if ((folder == null) == (file == null)) throw new IllegalArgumentException("Exactly one scanner is required");
        clear();
        current = new Run(++nextId, folder, file, root, exclusions, minSizeMib);
        return current;
    }

    /** Called only after the service has entered foreground (or by the JVM test launcher). */
    public void start(int id) {
        Run run = current;
        if (run == null || run.id != id || !run.isPending()) return;
        if (run.isFolder()) {
            FolderScanController controller = new FolderScanController(scanLock);
            controller.start(run.folderConfig);
            run.folderController = controller;
        } else {
            FileScanController controller = new FileScanController(scanLock);
            controller.start(run.fileConfig);
            run.fileController = controller;
        }
        if (run.cancelRequested) cancel(id);
    }

    public void fail(int id, String error) {
        Run run = current;
        if (run != null && run.id == id && run.isPending()) run.launchError = error;
    }

    public void cancel(int id) {
        Run run = current;
        if (run == null || run.id != id || run.isFinished()) return;
        run.cancelRequested = true;
        if (run.folderController != null) run.folderController.cancel();
        if (run.fileController != null) run.fileController.cancel();
    }

    public void clear() {
        if (current != null) {
            if (current.folderController != null) current.folderController.close();
            if (current.fileController != null) current.fileController.close();
            current = null;
        }
    }
}
