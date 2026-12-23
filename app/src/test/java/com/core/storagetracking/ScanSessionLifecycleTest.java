package com.core.storagetracking;

import com.core.storagetracking.scan.folder.FolderConfig;
import com.core.storagetracking.scan.file.FileScanConfig;
import com.core.storagetracking.service.ScanSession;
import com.core.storagetracking.viewmodel.ScannerViewModel;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.util.Collections;

import static org.junit.Assert.*;

public class ScanSessionLifecycleTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void reconnectToPendingAndFinishedScanWithoutRestart() throws Exception {
        String root = temp.getRoot().getCanonicalPath();
        Files.write(temp.getRoot().toPath().resolve("file.bin"), new byte[32]);
        ScanSession session = new ScanSession();
        ScanSession.Run run = session.prepare(new FolderConfig(Collections.singletonList(root)),
                null, root, "", "100");
        ScannerViewModel first = new ScannerViewModel(session, session::start);
        assertTrue(first.isScanning());
        assertNull(run.folderController());
        session.start(run.id);
        awaitFinished(run);
        ScannerViewModel reopened = new ScannerViewModel(session, session::start);
        assertSame(run.folderController().snapshot().getStore(), reopened.getActiveFolderStore());
        assertEquals(root, reopened.getSelectedFolder());
        assertFalse(reopened.isScanning());
        assertNotNull(reopened.consumeCompletionNotice());
        first.tick();
        assertNull(first.consumeCompletionNotice());
    }

    @Test public void staleStartAndCancelCannotAffectReplacement() throws Exception {
        String root = temp.getRoot().getCanonicalPath();
        ScanSession session = new ScanSession();
        ScanSession.Run old = session.prepare(new FolderConfig(Collections.singletonList(root)),
                null, root, "", "100");
        ScanSession.Run replacement = session.prepare(null,
                new FileScanConfig(Collections.singletonList(root), 0), root, "", "0");
        session.start(old.id);
        session.cancel(old.id);
        assertTrue(replacement.isPending());
        assertFalse(replacement.isCancelRequested());
        session.start(replacement.id);
        awaitFinished(replacement);
        ScannerViewModel reopened = new ScannerViewModel(session, session::start);
        assertTrue(reopened.isFileMode());
        assertSame(replacement.fileController().snapshot().getStore(), reopened.getActiveFileStore());
    }

    @Test public void startupFailureIsTerminalAndNeverStartsWorker() throws Exception {
        String root = temp.getRoot().getCanonicalPath();
        ScanSession session = new ScanSession();
        ScanSession.Run run = session.prepare(new FolderConfig(Collections.singletonList(root)),
                null, root, "", "100");
        session.fail(run.id, "Test failure");
        session.start(run.id);
        assertTrue(run.isFinished());
        assertTrue(run.failed());
        assertNull(run.folderController());
        ScannerViewModel reopened = new ScannerViewModel(session, session::start);
        assertFalse(reopened.isScanning());
        assertEquals(ScannerViewModel.StatusKind.FAILED, reopened.getStatusUiInfo().getKind());
    }

    private static void awaitFinished(ScanSession.Run run) throws Exception {
        long end = System.nanoTime() + 5_000_000_000L;
        while (!run.isFinished() && System.nanoTime() < end) Thread.sleep(10L);
        assertTrue("Scan failed to finish", run.isFinished());
    }
}
