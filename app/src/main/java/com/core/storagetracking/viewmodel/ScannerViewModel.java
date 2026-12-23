package com.core.storagetracking.viewmodel;

import androidx.lifecycle.ViewModel;

import com.core.storagetracking.scan.common.PathPolicy;
import com.core.storagetracking.scan.common.SizeConverter;
import com.core.storagetracking.scan.file.FileScanConfig;
import com.core.storagetracking.scan.file.FileScanController;
import com.core.storagetracking.scan.file.FileScanProgress;
import com.core.storagetracking.scan.file.FileScanSummary;
import com.core.storagetracking.scan.folder.FolderConfig;
import com.core.storagetracking.scan.folder.FolderProgress;
import com.core.storagetracking.scan.folder.FolderResultStore;
import com.core.storagetracking.scan.folder.FolderScanController;
import com.core.storagetracking.scan.folder.FolderSummary;
import com.core.storagetracking.storage.StorageDiscovery;
import com.core.storagetracking.storage.StorageVolumeProvider;
import com.core.storagetracking.ui.FileTreeState;
import com.core.storagetracking.ui.FolderTreeState;
import com.core.storagetracking.ui.TreeRowItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import com.core.storagetracking.service.ScanSession;
import java.util.function.IntConsumer;

/**
 * Coordinates scan mode, scope configuration, process-owned snapshots, and 1,000ms UI updates.
 * Reattaches to the same session after Activity recreation without restarting scans.
 */
public final class ScannerViewModel extends ViewModel {
    public static final String MODE_FOLDER = "folder";
    public static final String MODE_FILE = "file";
    public static final int DEFAULT_UPDATE_MS = 1000;

    public enum StatusKind {
        SELECT_FOLDER,
        CHECKING_DRIVES,
        DRIVES_UNAVAILABLE,
        READY,
        READY_PRESS_SCAN,
        SCANNING_STARTING,
        CANCELLING,
        SCANNING,
        COMPLETED,
        COMPLETED_PARTIAL,
        CANCELLED,
        CANCELLED_PARTIAL,
        FAILED,
        FAILED_PARTIAL
    }

    public static final class StatusUiInfo {
        private final StatusKind kind;
        private final boolean folderMode;
        private final long filesScanned;
        private final long directoriesScanned;
        private final long foldersStored;
        private final long bytesScanned;
        private final long matches;
        private final long errors;
        private final double elapsedSeconds;
        private final String detail;

        public StatusUiInfo(
                StatusKind kind,
                boolean folderMode,
                long filesScanned,
                long directoriesScanned,
                long foldersStored,
                long bytesScanned,
                long matches,
                long errors,
                double elapsedSeconds,
                String detail) {
            this.kind = kind;
            this.folderMode = folderMode;
            this.filesScanned = filesScanned;
            this.directoriesScanned = directoriesScanned;
            this.foldersStored = foldersStored;
            this.bytesScanned = bytesScanned;
            this.matches = matches;
            this.errors = errors;
            this.elapsedSeconds = elapsedSeconds;
            this.detail = detail == null ? "" : detail;
        }

        public StatusKind getKind() {
            return kind;
        }

        public boolean isFolderMode() {
            return folderMode;
        }

        public long getFilesScanned() {
            return filesScanned;
        }

        public long getDirectoriesScanned() {
            return directoriesScanned;
        }

        public long getFoldersStored() {
            return foldersStored;
        }

        public long getBytesScanned() {
            return bytesScanned;
        }

        public long getMatches() {
            return matches;
        }

        public long getErrors() {
            return errors;
        }

        public double getElapsedSeconds() {
            return elapsedSeconds;
        }

        public String getDetail() {
            return detail;
        }
    }

    public static final class CompletionNotice {
        private final int runId;
        private final Object storeIdentity;
        private final boolean error;
        private final String title;
        private final String message;
        private final boolean hasMetrics;
        private final boolean folderMode;
        private final long primaryCount;
        private final long bytesScanned;
        private final boolean partial;
        private final long filesScanned;
        private final long errors;
        private final double elapsedSeconds;

        public CompletionNotice(int runId, Object storeIdentity, boolean error, String title, String message) {
            this(runId, storeIdentity, error, title, message, false, true, 0L, 0L, false, 0L, 0L, 0.0);
        }

        public CompletionNotice(
                int runId,
                Object storeIdentity,
                boolean error,
                String title,
                String message,
                boolean hasMetrics,
                boolean folderMode,
                long primaryCount,
                long bytesScanned,
                boolean partial,
                long filesScanned,
                long errors,
                double elapsedSeconds) {
            this.runId = runId;
            this.storeIdentity = storeIdentity;
            this.error = error;
            this.title = title;
            this.message = message;
            this.hasMetrics = hasMetrics;
            this.folderMode = folderMode;
            this.primaryCount = primaryCount;
            this.bytesScanned = bytesScanned;
            this.partial = partial;
            this.filesScanned = filesScanned;
            this.errors = errors;
            this.elapsedSeconds = elapsedSeconds;
        }

        public int getRunId() {
            return runId;
        }

        public Object getStoreIdentity() {
            return storeIdentity;
        }

        public boolean isError() {
            return error;
        }

        public String getTitle() {
            return title;
        }

        public String getMessage() {
            return message;
        }

        public boolean hasMetrics() {
            return hasMetrics;
        }

        public boolean isFolderMode() {
            return folderMode;
        }

        public long getPrimaryCount() {
            return primaryCount;
        }

        public long getBytesScanned() {
            return bytesScanned;
        }

        public boolean isPartial() {
            return partial;
        }

        public long getFilesScanned() {
            return filesScanned;
        }

        public long getErrors() {
            return errors;
        }

        public double getElapsedSeconds() {
            return elapsedSeconds;
        }
    }

    private final ScanSession session;
    private final IntConsumer launcher;
    private final boolean ownsSession;
    private ScanSession.Run attachedRun;
    private final FolderTreeState folderTreeState = new FolderTreeState();
    private final FileTreeState fileTreeState = new FileTreeState();

    private String scanMode = MODE_FOLDER;
    private FolderScanController folderController;
    private FileScanController fileController = null;

    private StorageDiscovery discovery = new StorageDiscovery(
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList());
    private boolean discovering = false;
    private String selectedFolder = null;
    private String minSizeMibText = SizeConverter.bytesToMib(SizeConverter.DEFAULT_MIN_SIZE_BYTES);
    private String excludedPathsText = "";
    private boolean scopeExpanded = true;
    private boolean editExclusionsRaw = false;

    private Integer runId = null;
    private String activeScanRoot = null;
    private Integer presentedRunId = null;
    private Integer notifiedRunId = null;
    private CompletionNotice pendingNotice = null;
    private String pendingReportFocusPath = null;

    private boolean cancelEnabled = false;
    private boolean scanning = false;
    private String statusText = "Select a folder to scan.";
    private StatusUiInfo statusUiInfo = simpleStatus(StatusKind.SELECT_FOLDER, "");
    private String currentPathText = "";

    /** Standalone launcher retained for JVM scanner tests. */
    public ScannerViewModel() {
        this.session = new ScanSession();
        this.launcher = session::start;
        this.ownsSession = true;
    }

    public ScannerViewModel(ScanSession session, IntConsumer launcher) {
        this.session = session;
        this.launcher = launcher;
        this.ownsSession = false;
        syncSession();
        tick();
    }

    private void syncSession() {
        ScanSession.Run run = session.current();
        if (run == null) return;
        if (run != attachedRun) {
            attachedRun = run;
            scanMode = run.isFolder() ? MODE_FOLDER : MODE_FILE;
            activeScanRoot = run.root;
            selectedFolder = run.root;
            excludedPathsText = run.exclusions;
            minSizeMibText = run.minSizeMib;
            folderController = null;
            fileController = null;
            runId = null;
            presentedRunId = null;
            notifiedRunId = null;
            pendingNotice = null;
            folderTreeState.reset(null, null);
            fileTreeState.reset(null, null);
        }
        if (run.launchError() != null) {
            currentPathText = run.launchError();
            scanning = false;
            cancelEnabled = false;
            statusText = run.launchError();
            statusUiInfo = simpleStatus(StatusKind.FAILED, run.launchError());
            return;
        }
        if (run.isPending()) {
            scanning = true;
            cancelEnabled = !run.isCancelRequested();
            statusText = run.isCancelRequested() ? "Cancelling…" : "Scanning…";
            statusUiInfo = simpleStatus(run.isCancelRequested() ? StatusKind.CANCELLING : StatusKind.SCANNING_STARTING, "");
            return;
        }
        if (runId == null) {
            folderController = run.folderController();
            fileController = run.fileController();
            if (folderController != null) {
                FolderScanController.RunSnapshot snapshot = folderController.snapshot();
                runId = snapshot.getRunId();
                folderTreeState.reset(snapshot.getStore(), runId);
            } else {
                FileScanController.RunSnapshot snapshot = fileController.snapshot();
                runId = snapshot.getRunId();
                fileTreeState.reset(snapshot.getStore(), runId);
            }
        }
        scanning = !run.isFinished();
        cancelEnabled = scanning && !run.isCancelRequested();
    }

    private static StatusUiInfo simpleStatus(StatusKind kind, String detail) {
        return new StatusUiInfo(kind, true, 0L, 0L, 0L, 0L, 0L, 0L, 0.0, detail);
    }

    public StatusUiInfo getStatusUiInfo() {
        return statusUiInfo;
    }

    public String getScanMode() {
        return scanMode;
    }

    public boolean isFolderMode() {
        return MODE_FOLDER.equals(scanMode);
    }

    public boolean isFileMode() {
        return MODE_FILE.equals(scanMode);
    }

    public String getModeDescription() {
        if (MODE_FOLDER.equals(scanMode)) {
            return "All regular files; logical sizes. Aggregating until complete; cancelled/error totals are partial.";
        }
        return "Folder sizes include matching files only.";
    }

    public String getSizeHeadingText() {
        return MODE_FOLDER.equals(scanMode)
                ? folderTreeState.getSizeHeadingText()
                : fileTreeState.getSizeHeadingText();
    }

    public void changeMode(String mode) {
        if (!MODE_FOLDER.equals(mode) && !MODE_FILE.equals(mode)) {
            throw new IllegalArgumentException("scan_mode must be folder or file");
        }
        if (mode.equals(scanMode)) {
            return;
        }
        session.clear();
        attachedRun = null;
        folderTreeState.reset(null, null);
        fileTreeState.reset(null, null);
        this.scanMode = mode;
        folderController = null;
        fileController = null;
        this.runId = null;
        this.activeScanRoot = null;
        this.presentedRunId = null;
        this.notifiedRunId = null;
        this.pendingNotice = null;
        this.currentPathText = "";
        this.cancelEnabled = false;
        this.scanning = false;
        this.statusText = "Ready - press Scan / Restart.";
        this.statusUiInfo = simpleStatus(StatusKind.READY_PRESS_SCAN, "");
    }

    public StorageDiscovery getDiscovery() {
        return discovery;
    }

    public void setDiscovery(StorageDiscovery discovery, boolean initial) {
        this.discovery = discovery;
        this.discovering = false;
        if (initial && attachedRun == null && excludedPathsText.isEmpty() && discovery != null && !discovery.getDefaultExclusions().isEmpty()) {
            this.excludedPathsText = String.join("\n", discovery.getDefaultExclusions()) + "\n";
        }
        if (!hasSelectedFolder() && discovery != null) {
            String defaultFolder = StorageVolumeProvider.resolveDefaultFolder(discovery);
            if (defaultFolder != null && !defaultFolder.trim().isEmpty()) {
                this.selectedFolder = PathPolicy.pathKey(defaultFolder);
            }
        }
        if (runId == null && !scanning && attachedRun == null) {
            boolean hasFolder = hasSelectedFolder();
            this.statusText = hasFolder ? "Ready" : "Select a folder to scan.";
            this.statusUiInfo = simpleStatus(hasFolder ? StatusKind.READY : StatusKind.SELECT_FOLDER, "");
        }
    }

    public void setDiscoveryFailed(String reason) {
        this.discovery = null;
        this.discovering = false;
        this.statusText = "Drives unavailable: " + reason;
        this.statusUiInfo = simpleStatus(StatusKind.DRIVES_UNAVAILABLE, reason);
    }

    public void markDiscovering() {
        this.discovering = true;
        if (runId == null && !scanning && attachedRun == null) {
            this.statusText = "Checking drives…";
            this.statusUiInfo = simpleStatus(StatusKind.CHECKING_DRIVES, "");
        }
    }

    public boolean isDiscovering() {
        return discovering;
    }

    public String getSelectedFolder() {
        return selectedFolder;
    }

    public boolean hasSelectedFolder() {
        return selectedFolder != null && !selectedFolder.trim().isEmpty();
    }

    public void selectFolder(String folderPath) {
        if (folderPath == null || folderPath.trim().isEmpty()) {
            return;
        }
        this.selectedFolder = PathPolicy.pathKey(folderPath);
        if (runId == null && !scanning && !discovering && discovery != null) {
            this.statusText = "Ready";
            this.statusUiInfo = simpleStatus(StatusKind.READY, "");
        }
    }

    public void clearSelectedFolder() {
        this.selectedFolder = null;
        if (runId == null && !scanning && !discovering && discovery != null) {
            this.statusText = "Select a folder to scan.";
            this.statusUiInfo = simpleStatus(StatusKind.SELECT_FOLDER, "");
        }
    }

    public boolean isStartEnabled() {
        return discovery != null && !discovering && hasSelectedFolder();
    }

    public boolean isCancelEnabled() {
        return cancelEnabled;
    }

    public boolean isScanning() {
        return scanning;
    }

    public String getMinSizeMibText() {
        return minSizeMibText;
    }

    public void setMinSizeMibText(String minSizeMibText) {
        this.minSizeMibText = minSizeMibText != null ? minSizeMibText : "";
    }

    public String getExcludedPathsText() {
        return excludedPathsText;
    }

    public void setExcludedPathsText(String excludedPathsText) {
        this.excludedPathsText = excludedPathsText != null ? excludedPathsText : "";
    }

    public List<String> getExcludedPaths() {
        return parseExcludedLines(excludedPathsText);
    }

    public boolean addExcludedPath(String folderPath) {
        if (folderPath == null || folderPath.trim().isEmpty()) {
            return false;
        }
        String normalized = PathPolicy.pathKey(folderPath.trim());
        List<String> current = new ArrayList<>(parseExcludedLines(excludedPathsText));
        if (current.contains(normalized)) {
            return false;
        }
        current.add(normalized);
        this.excludedPathsText = String.join("\n", current);
        return true;
    }

    public boolean removeExcludedPath(String folderPath) {
        if (folderPath == null || folderPath.trim().isEmpty()) {
            return false;
        }
        String normalized = PathPolicy.pathKey(folderPath.trim());
        List<String> current = new ArrayList<>(parseExcludedLines(excludedPathsText));
        boolean removed = current.remove(normalized);
        if (removed) {
            this.excludedPathsText = current.isEmpty() ? "" : String.join("\n", current);
        }
        return removed;
    }

    public void clearExcludedPaths() {
        this.excludedPathsText = "";
    }

    public boolean isScopeExpanded() {
        return scopeExpanded;
    }

    public void setScopeExpanded(boolean scopeExpanded) {
        this.scopeExpanded = scopeExpanded;
    }

    public boolean isEditExclusionsRaw() {
        return editExclusionsRaw;
    }

    public void setEditExclusionsRaw(boolean editExclusionsRaw) {
        this.editExclusionsRaw = editExclusionsRaw;
    }

    public boolean hasRunStarted() {
        return attachedRun != null;
    }

    public boolean canExportReport() {
        if (runId == null) {
            return false;
        }
        if (MODE_FOLDER.equals(scanMode)) {
            return getActiveFolderStore() != null;
        }
        return getActiveFileStore() != null;
    }

    public FolderResultStore getActiveFolderStore() {
        if (folderController == null || runId == null) {
            return null;
        }
        FolderScanController.RunSnapshot snap = folderController.snapshot();
        return (snap != null && snap.getRunId() == runId) ? snap.getStore() : null;
    }

    public com.core.storagetracking.scan.file.FileResultStore getActiveFileStore() {
        if (fileController == null || runId == null) {
            return null;
        }
        FileScanController.RunSnapshot snap = fileController.snapshot();
        return (snap != null && snap.getRunId() == runId) ? snap.getStore() : null;
    }

    public String getPendingReportFocusPath() {
        return pendingReportFocusPath;
    }

    public void setPendingReportFocusPath(String pendingReportFocusPath) {
        this.pendingReportFocusPath = pendingReportFocusPath;
    }

    public String getStatusText() {
        return statusText;
    }

    public String getCurrentPathText() {
        return currentPathText;
    }

    public Integer getRunId() {
        return runId;
    }

    public FolderTreeState getFolderTreeState() {
        return folderTreeState;
    }

    public FileTreeState getFileTreeState() {
        return fileTreeState;
    }

    public void startScan() {
        if (discovery == null) {
            throw new IllegalStateException("Drives unavailable");
        }
        if (!hasSelectedFolder()) {
            throw new IllegalArgumentException("Select a folder first.");
        }
        String targetRoot = PathPolicy.pathKey(selectedFolder);
        List<String> roots = Collections.singletonList(targetRoot);
        StorageVolumeProvider.validateRoots(discovery, roots);
        List<String> parsedExclusions = parseExcludedLines(excludedPathsText);
        List<String> effectiveExclusions = StorageVolumeProvider.mergeExclusions(discovery, parsedExclusions);
        List<String> boundaries = discovery.getBoundaryPaths();

        FolderConfig folder = null;
        FileScanConfig file = null;
        if (MODE_FOLDER.equals(scanMode)) {
            folder = new FolderConfig(roots, effectiveExclusions, boundaries);
        } else {
            long minSizeBytes = SizeConverter.mibToBytes(minSizeMibText);
            file = new FileScanConfig(roots, minSizeBytes, effectiveExclusions, boundaries);
        }
        ScanSession.Run run = session.prepare(folder, file, targetRoot, excludedPathsText, minSizeMibText);
        try {
            launcher.accept(run.id);
        } catch (RuntimeException e) {
            session.fail(run.id, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            syncSession();
            throw new IllegalStateException(statusText, e);
        }
        currentPathText = "";
        syncSession();
    }

    public void cancelScan() {
        if (attachedRun != null) session.cancel(attachedRun.id);
        cancelEnabled = false;
        statusText = "Cancelling…";
        statusUiInfo = simpleStatus(StatusKind.CANCELLING, "");
    }

    public void tick() {
        syncSession();
        if (attachedRun != null && (attachedRun.isPending() || attachedRun.launchError() != null)) return;
        if (MODE_FOLDER.equals(scanMode)) {
            tickFolderMode();
        } else {
            tickFileMode();
        }
        if (scanning && attachedRun != null && attachedRun.isCancelRequested()) {
            statusText = "Cancelling…";
            statusUiInfo = simpleStatus(StatusKind.CANCELLING, "");
        }
    }

    private void tickFolderMode() {
        if (folderController == null || runId == null) {
            return;
        }
        FolderScanController.RunSnapshot snapshot = folderController.snapshot();
        if (snapshot == null || snapshot.getRunId() != runId) {
            return;
        }
        FolderProgress progress = snapshot.getProgress();
        String state = "Scanning";
        StatusKind kind = StatusKind.SCANNING;
        if (!snapshot.isFinished() || !Integer.valueOf(snapshot.getRunId()).equals(presentedRunId)) {
            folderTreeState.pollChanges();
            folderTreeState.refreshAllPending();
        }
        if (snapshot.isFinished()) {
            cancelEnabled = false;
            scanning = false;
            boolean partial = FolderResultStore.STATE_PARTIAL.equals(snapshot.getStore().getState());
            boolean cancelled = snapshot.getSummary() != null && snapshot.getSummary().isCancelled();
            if (snapshot.getError() != null) {
                state = "Failed";
                kind = partial ? StatusKind.FAILED_PARTIAL : StatusKind.FAILED;
            } else if (cancelled) {
                state = "Cancelled";
                kind = partial ? StatusKind.CANCELLED_PARTIAL : StatusKind.CANCELLED;
            } else {
                state = "Completed";
                kind = partial ? StatusKind.COMPLETED_PARTIAL : StatusKind.COMPLETED;
            }
            if (!Integer.valueOf(snapshot.getRunId()).equals(presentedRunId)) {
                folderTreeState.pollChanges();
                folderTreeState.refreshAllPending();
                if (snapshot.getError() == null && !cancelled) {
                    if (activeScanRoot != null) {
                        folderTreeState.expand(activeScanRoot);
                    }
                    scopeExpanded = false;
                }
                presentedRunId = snapshot.getRunId();
            }
            if (partial) {
                state += " (partial totals)";
            }
        }
        int foldersStored = snapshot.getStore().getFolderCount();
        statusText = String.format(
                Locale.US,
                "%s | Folder scan | Files %,d | Folders %,d | Folders stored %,d | Bytes %,d | Errors %,d | %.1fs",
                state,
                progress.getFilesScanned(),
                progress.getDirectoriesScanned(),
                foldersStored,
                progress.getBytesScanned(),
                progress.getErrors(),
                snapshot.getElapsedSeconds());
        statusUiInfo = new StatusUiInfo(
                kind,
                true,
                progress.getFilesScanned(),
                progress.getDirectoriesScanned(),
                foldersStored,
                progress.getBytesScanned(),
                0L,
                progress.getErrors(),
                snapshot.getElapsedSeconds(),
                snapshot.getError());
        currentPathText = snapshot.getError() != null ? snapshot.getError() : progress.getCurrentDirectory();

        if (snapshot.isFinished() && !Integer.valueOf(snapshot.getRunId()).equals(notifiedRunId)) {
            notifiedRunId = snapshot.getRunId();
            if (snapshot.getError() != null) {
                pendingNotice = new CompletionNotice(
                        snapshot.getRunId(),
                        snapshot.getStore(),
                        true,
                        "Scan failed",
                        snapshot.getError());
            } else if (snapshot.getSummary() != null && !snapshot.getSummary().isCancelled()) {
                FolderSummary summary = snapshot.getSummary();
                boolean partialTotals = FolderResultStore.STATE_PARTIAL.equals(snapshot.getStore().getState());
                String msg = String.format(
                        Locale.US,
                        "Folders stored: %,d\nLogical bytes: %,d\nTotals: %s\nFiles: %,d\nErrors: %,d\nTime: %.1fs",
                        foldersStored,
                        summary.getBytesScanned(),
                        snapshot.getStore().getState(),
                        summary.getFilesScanned(),
                        summary.getErrors(),
                        summary.getElapsedSeconds());
                pendingNotice = new CompletionNotice(
                        snapshot.getRunId(),
                        snapshot.getStore(),
                        false,
                        "Scan complete",
                        msg,
                        true,
                        true,
                        foldersStored,
                        summary.getBytesScanned(),
                        partialTotals,
                        summary.getFilesScanned(),
                        summary.getErrors(),
                        summary.getElapsedSeconds());
            }
        }
    }

    private void tickFileMode() {
        if (fileController == null || runId == null) {
            return;
        }
        FileScanController.RunSnapshot snapshot = fileController.snapshot();
        if (snapshot == null || snapshot.getRunId() != runId) {
            return;
        }
        FileScanProgress progress = snapshot.getProgress();
        String state = "Scanning";
        StatusKind kind = StatusKind.SCANNING;
        if (!snapshot.isFinished() || !Integer.valueOf(snapshot.getRunId()).equals(presentedRunId)) {
            fileTreeState.pollChanges();
            fileTreeState.refreshAllPending();
        }
        if (snapshot.isFinished()) {
            cancelEnabled = false;
            scanning = false;
            boolean cancelled = snapshot.getSummary() != null && snapshot.getSummary().isCancelled();
            if (snapshot.getError() != null) {
                state = "Failed";
                kind = StatusKind.FAILED;
            } else if (cancelled) {
                state = "Cancelled";
                kind = StatusKind.CANCELLED;
            } else {
                state = "Completed";
                kind = StatusKind.COMPLETED;
            }
            if (!Integer.valueOf(snapshot.getRunId()).equals(presentedRunId)) {
                fileTreeState.pollChanges();
                fileTreeState.refreshAllPending();
                if (snapshot.getError() == null && !cancelled) {
                    if (activeScanRoot != null) {
                        fileTreeState.expand(activeScanRoot);
                    }
                    scopeExpanded = false;
                }
                presentedRunId = snapshot.getRunId();
            }
        }
        statusText = String.format(
                Locale.US,
                "%s | File scan | Files %,d | Folders %,d | Matches %,d | Errors %,d | %.1fs",
                state,
                progress.getFilesScanned(),
                progress.getDirectoriesScanned(),
                progress.getFilesMatched(),
                progress.getErrors(),
                snapshot.getElapsedSeconds());
        statusUiInfo = new StatusUiInfo(
                kind,
                false,
                progress.getFilesScanned(),
                progress.getDirectoriesScanned(),
                0L,
                0L,
                progress.getFilesMatched(),
                progress.getErrors(),
                snapshot.getElapsedSeconds(),
                snapshot.getError());
        currentPathText = snapshot.getError() != null ? snapshot.getError() : progress.getCurrentDirectory();

        if (snapshot.isFinished() && !Integer.valueOf(snapshot.getRunId()).equals(notifiedRunId)) {
            notifiedRunId = snapshot.getRunId();
            if (snapshot.getError() != null) {
                pendingNotice = new CompletionNotice(
                        snapshot.getRunId(),
                        snapshot.getStore(),
                        true,
                        "Scan failed",
                        snapshot.getError());
            } else if (snapshot.getSummary() != null && !snapshot.getSummary().isCancelled()) {
                FileScanSummary summary = snapshot.getSummary();
                String msg = String.format(
                        Locale.US,
                        "Matches: %,d\nFiles: %,d\nErrors: %,d\nTime: %.1fs",
                        summary.getFilesMatched(),
                        summary.getFilesScanned(),
                        summary.getErrors(),
                        summary.getElapsedSeconds());
                pendingNotice = new CompletionNotice(
                        snapshot.getRunId(),
                        snapshot.getStore(),
                        false,
                        "Scan complete",
                        msg,
                        true,
                        false,
                        summary.getFilesMatched(),
                        0L,
                        false,
                        summary.getFilesScanned(),
                        summary.getErrors(),
                        summary.getElapsedSeconds());
            }
        }
    }

    public CompletionNotice consumeCompletionNotice() {
        CompletionNotice notice = this.pendingNotice;
        this.pendingNotice = null;
        if (notice == null || runId == null || notice.getRunId() != runId) {
            return null;
        }
        Object activeStore = MODE_FOLDER.equals(scanMode)
                ? (folderController != null && folderController.snapshot() != null
                        ? folderController.snapshot().getStore() : null)
                : (fileController != null && fileController.snapshot() != null
                        ? fileController.snapshot().getStore() : null);
        if (activeStore != notice.getStoreIdentity() || attachedRun == null || !attachedRun.consumeCompletion()) {
            return null;
        }
        return notice;
    }

    public List<TreeRowItem> getVisibleRows() {
        if (MODE_FOLDER.equals(scanMode)) {
            folderTreeState.refreshAllPending();
            return folderTreeState.buildVisibleRows();
        } else {
            fileTreeState.refreshAllPending();
            return fileTreeState.buildVisibleRows();
        }
    }

    public void onRowClicked(TreeRowItem item) {
        if (item == null) {
            return;
        }
        if (item.isLoadMoreRow()) {
            if (MODE_FOLDER.equals(scanMode)) {
                folderTreeState.loadMore(item.getPath());
            } else {
                fileTreeState.loadMore(item.getPath());
            }
        } else if (item.isDirectory()) {
            if (MODE_FOLDER.equals(scanMode)) {
                folderTreeState.toggleExpand(item.getPath());
            } else {
                fileTreeState.toggleExpand(item.getPath());
            }
        } else {
            if (MODE_FOLDER.equals(scanMode)) {
                folderTreeState.selectPath(item.getPath());
            } else {
                fileTreeState.selectPath(item.getPath());
            }
        }
    }

    public static List<String> parseExcludedLines(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String[] lines = rawText.split("\\r?\\n");
        List<String> result = new ArrayList<>();
        for (String line : lines) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                result.add(PathPolicy.pathKey(trimmed));
            }
        }
        return result;
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        if (ownsSession) session.clear();
    }
}
