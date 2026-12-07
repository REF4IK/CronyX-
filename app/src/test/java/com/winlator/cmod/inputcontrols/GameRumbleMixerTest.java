package com.winlator.cmod.inputcontrols;

import com.winlator.cmod.inputcontrols.GameRumbleProtocol.Packet;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class GameRumbleMixerTest {
    private static final long TOKEN = 0x1020304050607080L;
    private static final int PORT = 41000;
    private static final int PID = 1234;

    @Test
    public void leaseExpiresWithoutBeingExtendedByReadsOrHello() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(1, 65535, 32768, 1500), PORT, 100));
        assertState(mixer, 100, 65535, 32768, 1500);
        assertState(mixer, 600, 65535, 32768, 1000);
        assertTrue(mixer.accept(control(GameRumbleProtocol.KIND_HELLO, 2), PORT, 900));
        assertState(mixer, 1599, 65535, 32768, 1);
        assertState(mixer, 1600, 0, 0, 0);
        assertState(mixer, 1601, 0, 0, 0);
        assertEquals(1, mixer.getReceivedCommandCount());
    }

    @Test
    public void channelsExpireAtTheirOwnSourceDeadline() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(1, 65535, 10, 400), PORT, 0));
        assertTrue(mixer.accept(rumble(1, 20, 50000, 1500), PORT + 1, 100));
        assertState(mixer, 100, 65535, 50000, 300);
        assertState(mixer, 400, 20, 50000, 1200);
        assertState(mixer, 1600, 0, 0, 0);
    }

    @Test
    public void zeroRumbleCancelsOnlyItsOwnPeerAndCountsAsCommand() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(1, 60000, 40000, 1000), PORT, 0));
        assertTrue(mixer.accept(rumble(1, 123, 456, 1200), PORT + 1, 0));
        assertTrue(mixer.accept(rumble(2, 0, 0, 0), PORT, 100));
        assertState(mixer, 100, 123, 456, 1100);
        assertFalse(mixer.accept(rumble(1, 65535, 65535, 1500), PORT, 101));
        assertState(mixer, 101, 123, 456, 1099);
        assertEquals(3, mixer.getReceivedCommandCount());
    }

    @Test
    public void byeCancelsOnlyItsOwnPeerAndKeepsSequenceTombstone() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(10, 60000, 40000, 1000), PORT, 0));
        assertTrue(mixer.accept(rumble(1, 123, 456, 1200), PORT + 1, 0));
        assertTrue(mixer.accept(control(GameRumbleProtocol.KIND_BYE, 11), PORT, 100));
        assertState(mixer, 100, 123, 456, 1100);
        assertEquals(1, mixer.getConnectedProcessCount(100));
        assertFalse(mixer.accept(rumble(10, 65535, 65535, 1500), PORT, 101));
        assertFalse(mixer.accept(control(GameRumbleProtocol.KIND_BYE, 11), PORT, 102));
        assertEquals(2, mixer.getReceivedCommandCount());
        assertTrue(mixer.accept(control(GameRumbleProtocol.KIND_BYE, 2), PORT + 1, 103));
        assertState(mixer, 103, 0, 0, 0);
        assertEquals(0, mixer.getConnectedProcessCount(103));
    }

    @Test
    public void sequenceWrapRejectsDuplicatesOldAndHalfRangePackets() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(-2, 10, 20, 1000), PORT, 0));
        assertTrue(mixer.accept(rumble(-1, 30, 40, 1000), PORT, 1));
        assertTrue(mixer.accept(rumble(0, 50, 60, 1000), PORT, 2));
        assertFalse(mixer.accept(rumble(0, 65535, 65535, 1500), PORT, 100));
        assertFalse(mixer.accept(rumble(-1, 65535, 65535, 1500), PORT, 101));
        assertFalse(mixer.accept(rumble(Integer.MIN_VALUE, 65535, 65535, 1500), PORT, 102));
        assertState(mixer, 102, 50, 60, 900);
        assertEquals(3, mixer.getReceivedCommandCount());
        assertTrue(mixer.accept(rumble(1, 70, 80, 1000), PORT, 103));
    }

    @Test
    public void sequenceAlsoCrossesSignedIntegerBoundary() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(Integer.MAX_VALUE, 1, 2, 1000), PORT, 0));
        assertTrue(mixer.accept(rumble(Integer.MIN_VALUE, 3, 4, 1000), PORT, 1));
        assertFalse(mixer.accept(rumble(Integer.MAX_VALUE, 5, 6, 1000), PORT, 2));
        assertState(mixer, 2, 3, 4, 999);
    }

    @Test
    public void mismatchedSlotsCannotCreateUpdateOrStopSlotZero() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        for (int slot = 1; slot < GameRumbleProtocol.SLOT_COUNT; slot++) {
            assertFalse(mixer.accept(packet(GameRumbleProtocol.KIND_HELLO, slot, PID,
                    100, 0, 0, 0, GameRumbleProtocol.SOURCE_XINPUT), PORT, 0));
            assertFalse(mixer.accept(packet(GameRumbleProtocol.KIND_RUMBLE, slot, PID,
                    101, 65535, 65535, 1500, GameRumbleProtocol.SOURCE_XINPUT), PORT, 0));
        }
        assertEquals(0, mixer.getConnectedProcessCount(0));
        assertEquals(0, mixer.getReceivedCommandCount());
        assertTrue(mixer.accept(rumble(1, 123, 456, 1000), PORT, 0));
        assertFalse(mixer.accept(packet(GameRumbleProtocol.KIND_BYE, 1, PID,
                200, 0, 0, 0, GameRumbleProtocol.SOURCE_XINPUT), PORT, 100));
        assertState(mixer, 100, 123, 456, 900);
    }

    @Test
    public void senderPortsSeparateDllSequenceCountersInSameProcess() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(100, 60000, 10, 1000), PORT, 0));
        assertTrue(mixer.accept(rumble(1, 20, 50000, 1200), PORT + 1, 0));
        assertState(mixer, 100, 60000, 50000, 900);
        assertEquals(1, mixer.getConnectedProcessCount(100));
        assertFalse(mixer.accept(rumble(99, 65535, 65535, 1500), PORT, 100));
        assertTrue(mixer.accept(rumble(2, 30, 40000, 1000), PORT + 1, 100));
        assertState(mixer, 100, 60000, 40000, 900);
        assertEquals(3, mixer.getReceivedCommandCount());
    }

    @Test
    public void pidAndSourceAlsoSeparatePeersOnSameSenderPort() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(100, 60000, 0, 1000), PORT, 0));
        assertTrue(mixer.accept(packet(GameRumbleProtocol.KIND_RUMBLE, 0, PID,
                1, 0, 50000, 1200, GameRumbleProtocol.SOURCE_DINPUT), PORT, 0));
        assertTrue(mixer.accept(packet(GameRumbleProtocol.KIND_RUMBLE, 0, PID + 1,
                1, 100, 200, 1500, GameRumbleProtocol.SOURCE_XINPUT), PORT, 0));
        assertState(mixer, 100, 60000, 50000, 900);
        assertEquals(2, mixer.getConnectedProcessCount(100));
        assertTrue(mixer.accept(control(GameRumbleProtocol.KIND_BYE, 101), PORT, 100));
        assertState(mixer, 100, 100, 50000, 1100);
        assertEquals(2, mixer.getConnectedProcessCount(100));
    }

    @Test
    public void helloDoesNotResetAnOngoingSequenceOrCountAsGameCommand() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(control(GameRumbleProtocol.KIND_HELLO, 1), PORT, 0));
        assertEquals(0, mixer.getReceivedCommandCount());
        assertTrue(mixer.accept(rumble(100, 123, 456, 1500), PORT, 1));
        assertFalse(mixer.accept(control(GameRumbleProtocol.KIND_HELLO, 1), PORT, 100));
        assertFalse(mixer.accept(rumble(2, 65535, 65535, 1500), PORT, 101));
        assertTrue(mixer.accept(control(GameRumbleProtocol.KIND_HELLO, 101), PORT, 200));
        assertState(mixer, 200, 123, 456, 1301);
        assertFalse(mixer.accept(rumble(100, 65535, 65535, 1500), PORT, 201));
        assertEquals(1, mixer.getReceivedCommandCount());
    }

    @Test
    public void expiredLeaseStillRejectsOldSequenceBeforePeerEviction() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(100, 123, 456, 1), PORT, 0));
        assertState(mixer, 1, 0, 0, 0);
        assertFalse(mixer.accept(rumble(1, 65535, 65535, 1500), PORT, 100));
        assertState(mixer, 100, 0, 0, 0);
        assertTrue(mixer.accept(rumble(101, 1000, 2000, 100), PORT, 101));
        assertState(mixer, 101, 1000, 2000, 100);
    }

    @Test
    public void fullMapRejectsThirtyThirdActivePeerUntilLeaseExpires() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        for (int i = 0; i < 32; i++) {
            assertTrue(mixer.accept(packet(GameRumbleProtocol.KIND_RUMBLE, 0, PID + i,
                    1, 100, 200, i == 0 ? 100 : 1500,
                    GameRumbleProtocol.SOURCE_XINPUT), PORT, 0));
        }
        Packet extra = packet(GameRumbleProtocol.KIND_RUMBLE, 0, PID + 32,
                1, 60000, 50000, 1500, GameRumbleProtocol.SOURCE_XINPUT);
        assertFalse(mixer.accept(extra, PORT, 99));
        assertEquals(32, mixer.getReceivedCommandCount());
        assertEquals(32, mixer.getConnectedProcessCount(99));
        assertState(mixer, 99, 100, 200, 1401);
        assertTrue(mixer.accept(extra, PORT, 100));
        assertEquals(33, mixer.getReceivedCommandCount());
        assertEquals(32, mixer.getConnectedProcessCount(100));
        assertState(mixer, 100, 60000, 50000, 1500);
    }

    @Test
    public void mapRemainsBoundedWhileReplacingInactivePeers() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        for (int i = 0; i < 1000; i++) {
            assertTrue(mixer.accept(packet(GameRumbleProtocol.KIND_HELLO, 0, PID + i,
                    1, 0, 0, 0, GameRumbleProtocol.SOURCE_XINPUT), PORT, i));
            assertEquals(Math.min(32, i + 1), mixer.getConnectedProcessCount(i));
        }
        assertEquals(0, mixer.getReceivedCommandCount());
        assertState(mixer, 1000, 0, 0, 0);
    }

    @Test
    public void idlePeersExpireAfterThirtySecondsAndDuplicatesDoNotKeepThemAlive() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        Packet hello = control(GameRumbleProtocol.KIND_HELLO, 100);
        assertTrue(mixer.accept(hello, PORT, 10));
        assertEquals(1, mixer.getConnectedProcessCount(30009));
        assertFalse(mixer.accept(hello, PORT, 30009));
        assertEquals(0, mixer.getConnectedProcessCount(30010));
        assertTrue(mixer.accept(rumble(1, 123, 456, 1000), PORT, 30010));
        assertState(mixer, 30010, 123, 456, 1000);
    }

    @Test
    public void resetClearsAllPeersCommandsAndSequenceHistoryForNextGame() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(100, 65535, 65535, 1500), PORT, 0));
        assertTrue(mixer.accept(rumble(50, 1000, 2000, 1500), PORT + 1, 0));
        mixer.reset();
        assertState(mixer, 100, 0, 0, 0);
        assertEquals(0, mixer.getConnectedProcessCount(100));
        assertEquals(0, mixer.getReceivedCommandCount());
        assertTrue(mixer.accept(rumble(1, 123, 456, 1000), PORT, 100));
        assertState(mixer, 100, 123, 456, 1000);
        assertEquals(1, mixer.getReceivedCommandCount());
    }

    @Test
    public void missingPacketAndInvalidSenderPortDoNotChangeState() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertFalse(mixer.accept(null, PORT, 0));
        assertFalse(mixer.accept(rumble(1, 123, 456, 1000), 0, 0));
        assertFalse(mixer.accept(rumble(1, 123, 456, 1000), -1, 0));
        assertFalse(mixer.accept(rumble(1, 123, 456, 1000), 65536, 0));
        assertEquals(0, mixer.getConnectedProcessCount(0));
        assertEquals(0, mixer.getReceivedCommandCount());
        assertState(mixer, 0, 0, 0, 0);
    }

    @Test
    public void shorterStrongSourceCannotBorrowWeakerSourcesLease() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(1, 1000, 2000, 1500), PORT, 0));
        assertTrue(mixer.accept(packet(GameRumbleProtocol.KIND_RUMBLE, 0, PID,
                1, 60000, 50000, 100, GameRumbleProtocol.SOURCE_DINPUT), PORT, 50));
        assertState(mixer, 50, 60000, 50000, 100);
        assertState(mixer, 150, 1000, 2000, 1350);
    }

    @Test
    public void identicalOrWeakerShortPeerDoesNotShortenSustainedMaxima() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(1, 40000, 30000, 1500), PORT, 0));
        assertTrue(mixer.accept(rumble(1, 40000, 30000, 100), PORT + 1, 50));
        assertTrue(mixer.accept(rumble(1, 1000, 2000, 50), PORT + 2, 50));
        assertState(mixer, 50, 40000, 30000, 1450);
        assertState(mixer, 150, 40000, 30000, 1350);
    }

    @Test
    public void sameLevelRenewalAndShorterLeaseBothReplaceDeadline() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(1, 40000, 30000, 500), PORT, 0));
        assertTrue(mixer.accept(rumble(2, 40000, 30000, 1500), PORT, 100));
        assertState(mixer, 500, 40000, 30000, 1100);
        assertTrue(mixer.accept(rumble(3, 40000, 30000, 100), PORT, 600));
        assertState(mixer, 600, 40000, 30000, 100);
        assertState(mixer, 700, 0, 0, 0);
    }

    @Test
    public void oldZeroFloodCannotCancelFreshOnAcrossUnsignedWrap() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        assertTrue(mixer.accept(rumble(-2, 50000, 10000, 1500), PORT, 0));
        Packet zero = rumble(-1, 0, 0, 0);
        assertTrue(mixer.accept(zero, PORT, 1));
        assertTrue(mixer.accept(rumble(0, 50000, 10000, 1500), PORT, 2));
        for (int i = 0; i < 1000; i++) assertFalse(mixer.accept(zero, PORT, 3));
        assertState(mixer, 3, 50000, 10000, 1499);
        assertEquals(3, mixer.getReceivedCommandCount());
    }

    @Test
    public void sameLevelFloodRenewsLeaseWithoutGrowingPeerMap() {
        GameRumbleMixer mixer = new GameRumbleMixer();
        for (int sequence = 1; sequence <= 20000; sequence++) {
            assertTrue(mixer.accept(rumble(sequence, 50000, 10000, 1500), PORT, sequence));
        }
        assertState(mixer, 21499, 50000, 10000, 1);
        assertState(mixer, 21500, 0, 0, 0);
        assertEquals(20000, mixer.getReceivedCommandCount());
        assertEquals(1, mixer.getConnectedProcessCount(21500));
    }

    private static Packet rumble(int sequence, int low, int high, int durationMs) {
        return packet(GameRumbleProtocol.KIND_RUMBLE, 0, PID, sequence, low, high,
                durationMs, GameRumbleProtocol.SOURCE_XINPUT);
    }

    private static Packet control(int kind, int sequence) {
        return packet(kind, 0, PID, sequence, 0, 0, 0, GameRumbleProtocol.SOURCE_XINPUT);
    }

    private static Packet packet(int kind, int slot, int pid, int sequence,
                                 int low, int high, int durationMs, int source) {
        ByteBuffer buffer = ByteBuffer.allocate(GameRumbleProtocol.PACKET_SIZE)
                .order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(GameRumbleProtocol.MAGIC);
        buffer.putShort((short) GameRumbleProtocol.VERSION);
        buffer.put((byte) kind);
        buffer.put((byte) slot);
        buffer.putLong(TOKEN);
        buffer.putInt(pid);
        buffer.putInt(sequence);
        buffer.putShort((short) low);
        buffer.putShort((short) high);
        buffer.putShort((short) durationMs);
        buffer.putShort((short) source);
        Packet packet = GameRumbleProtocol.decode(buffer.array(), buffer.position(), TOKEN);
        assertNotNull(packet);
        return packet;
    }

    private static void assertState(GameRumbleMixer mixer, long nowMs,
                                    int low, int high, int durationMs) {
        GameRumbleMixer.State state = mixer.current(nowMs);
        assertEquals("low", low, state.low);
        assertEquals("high", high, state.high);
        assertEquals("durationMs", durationMs, state.durationMs);
    }
}
