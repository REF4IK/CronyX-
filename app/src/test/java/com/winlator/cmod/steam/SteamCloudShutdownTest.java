package com.winlator.cmod.steam;

import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class SteamCloudShutdownTest {
    private File directory() throws Exception { return Files.createTempDirectory("cloud-shutdown-").toFile().getCanonicalFile(); }
    private void write(File root, String name, String text) throws Exception { Files.write(new File(root, name).toPath(), text.getBytes(StandardCharsets.UTF_8)); }
    private static final class Clock implements SteamCloudShutdown.Clock {
        long now;
        Runnable onSleep;
        public long now() { return now; }
        public void sleep(long millis) { now += millis; if (onSleep != null) onSleep.run(); }
    }
    @Test public void missingGuestReportAtTimeoutIsVisibleFailure() throws Exception {
        File root = directory(); write(root, "ludashi-steam-launcher-ready.txt", "ready");
        Clock clock = new Clock();
        SteamCloudShutdown.Result result = SteamCloudShutdown.await(root, 440, 75000, clock);
        assertEquals(SteamCloudShutdown.State.TIMED_OUT, result.state); assertTrue(result.needsAttention());
        assertEquals(75000, clock.now); assertTrue(result.report.contains("state=-1"));
        assertTrue(new File(root, "ludashi-launcher.shutdown").isFile());
    }
    @Test public void launchSuccessIsNotExitConfirmation() throws Exception {
        File root = directory(); write(root, "ludashi-steam-launcher-ready.txt", "ready"); write(root, "ludashi-steam-shutdown-complete.txt", "complete");
        write(root, "ludashi-steam-cloud-status.txt", "appid=440\nphase=launch\nstate=2\ntransfers=1\n");
        assertEquals(SteamCloudShutdown.State.UNCONFIRMED, SteamCloudShutdown.await(root, 440, 1000, new Clock()).state);
    }
    @Test public void wrongGameAndDuplicateFieldsAreNotConfirmation() {
        assertFalse(SteamCloudShutdown.confirmsExit("appid=441\nphase=exit\nstate=2\ntransfers=1", 440));
        assertFalse(SteamCloudShutdown.confirmsExit("appid=440\nphase=exit\nstate=2\nstate=2\ntransfers=1", 440));
        assertFalse(SteamCloudShutdown.confirmsExit("appid=440\nphase=exit\nstate=2\ntransfers=-1", 440));
    }
    @Test public void successRequiresGuestCompletionAndMatchingExitReport() throws Exception {
        File root = directory(); write(root, "ludashi-steam-launcher-ready.txt", "ready");
        Clock clock = new Clock(); clock.onSleep = () -> {
            try { write(root, "ludashi-steam-cloud-status.txt", "appid=440\nphase=exit\nstate=2\ntransfers=2\n"); write(root, "ludashi-steam-shutdown-complete.txt", "complete"); }
            catch (Exception e) { throw new RuntimeException(e); }
        };
        SteamCloudShutdown.Result result = SteamCloudShutdown.await(root, 440, 1000, clock);
        assertEquals(SteamCloudShutdown.State.CONFIRMED, result.state); assertFalse(result.needsAttention()); assertTrue(result.report.contains("source=guest"));
    }
    @Test public void interruptionReturnsResultAndRestoresInterruptFlag() throws Exception {
        File root = directory(); write(root, "ludashi-steam-launcher-ready.txt", "ready");
        try {
            SteamCloudShutdown.Result result = SteamCloudShutdown.await(root, 440, 1000, new SteamCloudShutdown.Clock() {
                public long now() { return 0; }
                public void sleep(long millis) throws InterruptedException { throw new InterruptedException(); }
            });
            assertEquals(SteamCloudShutdown.State.INTERRUPTED, result.state); assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }
    @Test public void readyMarkerWaitSharesTheSameBoundedDeadline() throws Exception {
        File root = directory(); Clock clock = new Clock();
        assertEquals(SteamCloudShutdown.State.TIMED_OUT, SteamCloudShutdown.await(root, 440, 75000, clock).state);
        assertEquals(75000, clock.now); assertFalse(new File(root, "ludashi-launcher.shutdown").exists());
    }
}
