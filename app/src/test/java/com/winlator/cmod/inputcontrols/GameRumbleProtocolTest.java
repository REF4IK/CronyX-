package com.winlator.cmod.inputcontrols;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

public class GameRumbleProtocolTest {
    private static final long TOKEN = 0xfedcba9876543210L;

    // Независимый wire-fixture: CHR1, v1, RUMBLE/P4, PID 0x80000001,
    // seq 0xfffffffe, low 0x1234, high 0xabcd, 1500 мс, DirectInput.
    private static byte[] datagram() {
        return new byte[] {
                0x43, 0x48, 0x52, 0x31, 0x01, 0x00, 0x02, 0x03,
                0x10, 0x32, 0x54, 0x76, (byte) 0x98, (byte) 0xba, (byte) 0xdc, (byte) 0xfe,
                0x01, 0x00, 0x00, (byte) 0x80, (byte) 0xfe, (byte) 0xff, (byte) 0xff, (byte) 0xff,
                0x34, 0x12, (byte) 0xcd, (byte) 0xab, (byte) 0xdc, 0x05, 0x02, 0x00
        };
    }

    private static GameRumbleProtocol.Packet decode(byte[] data) {
        return GameRumbleProtocol.decode(data, data.length, TOKEN);
    }

    private static void putU16(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
    }

    @Test
    public void decodesIndependentLittleEndianFixtureIncludingUnsignedFields() {
        GameRumbleProtocol.Packet packet = decode(datagram());
        assertNotNull(packet);
        assertEquals(2, packet.kind);
        assertEquals(3, packet.slot);
        assertEquals(0x80000001, packet.pid);
        assertEquals(0xfffffffe, packet.sequence);
        assertEquals(0x1234, packet.low);
        assertEquals(0xabcd, packet.high);
        assertEquals(1500, packet.durationMs);
        assertEquals(2, packet.source);
    }

    @Test
    public void acceptsAllSlotsKindsAndSources() {
        for (int slot = 0; slot < 4; slot++) {
            for (int kind = 1; kind <= 3; kind++) {
                for (int source = 1; source <= 2; source++) {
                    byte[] data = datagram();
                    data[6] = (byte) kind;
                    data[7] = (byte) slot;
                    putU16(data, 30, source);
                    GameRumbleProtocol.Packet packet = decode(data);
                    assertNotNull(packet);
                    assertEquals(slot, packet.slot);
                    assertEquals(kind, packet.kind);
                    assertEquals(source, packet.source);
                }
            }
        }
    }

    @Test
    public void helloAndByeAcceptZeroMotorPayload() {
        for (int kind : new int[] {1, 3}) {
            byte[] data = datagram();
            data[6] = (byte) kind;
            Arrays.fill(data, 24, 30, (byte) 0);
            assertNotNull(decode(data));
        }
    }

    @Test
    public void preservesFullStrengthAndUnsignedPidAndSequence() {
        byte[] data = datagram();
        Arrays.fill(data, 16, 28, (byte) 0xff);
        putU16(data, 28, 1);
        GameRumbleProtocol.Packet packet = decode(data);
        assertNotNull(packet);
        assertEquals(-1, packet.pid);
        assertEquals(-1, packet.sequence);
        assertEquals(65535, packet.low);
        assertEquals(65535, packet.high);
        assertEquals(1, packet.durationMs);
    }

    @Test
    public void zeroMotorsCanStopImmediatelyOrKeepAValidDuration() {
        for (int duration : new int[] {0, 1, 1500}) {
            byte[] data = datagram();
            Arrays.fill(data, 24, 28, (byte) 0);
            putU16(data, 28, duration);
            GameRumbleProtocol.Packet packet = decode(data);
            assertNotNull(packet);
            assertEquals(0, packet.low);
            assertEquals(0, packet.high);
            assertEquals(duration, packet.durationMs);
        }
    }

    @Test
    public void nonzeroRumbleRequiresPositiveDurationForEitherMotor() {
        for (int offset : new int[] {24, 26}) {
            byte[] data = datagram();
            Arrays.fill(data, 24, 30, (byte) 0);
            putU16(data, offset, 1);
            assertNull(decode(data));
            putU16(data, 28, 1);
            assertNotNull(decode(data));
        }
    }

    @Test
    public void rejectsOversizedDurationForEveryKindIncludingZeroMotors() {
        for (int kind = 1; kind <= 3; kind++) {
            for (int duration : new int[] {1501, 32768, 65535}) {
                byte[] data = datagram();
                data[6] = (byte) kind;
                putU16(data, 28, duration);
                assertNull(decode(data));
                Arrays.fill(data, 24, 28, (byte) 0);
                assertNull(decode(data));
            }
        }
    }

    @Test
    public void rejectsNullTruncatedAndInvalidDeclaredLengthsWithoutThrowing() {
        assertNull(GameRumbleProtocol.decode(null, 32, TOKEN));
        for (int length : new int[] {Integer.MIN_VALUE, -1, 0, 1, 31, 33, Integer.MAX_VALUE}) {
            assertNull(GameRumbleProtocol.decode(datagram(), length, TOKEN));
        }
        for (int capacity : new int[] {0, 1, 8, 31}) {
            assertNull(GameRumbleProtocol.decode(new byte[capacity], 32, TOKEN));
        }
        assertNull(decode(Arrays.copyOf(datagram(), 33)));
    }

    @Test
    public void allowsLargerReceiveBufferOnlyWhenActualDatagramLengthIs32() {
        byte[] receiveBuffer = Arrays.copyOf(datagram(), 64);
        Arrays.fill(receiveBuffer, 32, 64, (byte) 0xff);
        assertNotNull(GameRumbleProtocol.decode(receiveBuffer, 32, TOKEN));
        assertNull(GameRumbleProtocol.decode(receiveBuffer, 64, TOKEN));
    }

    @Test
    public void rejectsEveryCorruptedMagicByte() {
        for (int offset = 0; offset < 4; offset++) {
            byte[] data = datagram();
            data[offset] ^= 0x01;
            assertNull(decode(data));
        }
    }

    @Test
    public void rejectsUnknownAndByteSwappedVersions() {
        for (int version : new int[] {0, 2, 256, 257, 65535}) {
            byte[] data = datagram();
            putU16(data, 4, version);
            assertNull(decode(data));
        }
    }

    @Test
    public void checksEveryByteOfSessionToken() {
        for (int offset = 8; offset < 16; offset++) {
            byte[] data = datagram();
            data[offset] ^= (byte) 0x80;
            assertNull(decode(data));
        }
        assertNull(GameRumbleProtocol.decode(datagram(), 32, 0L));
    }

    @Test
    public void zeroExpectedTokenStillRequiresAnExactMatch() {
        byte[] data = datagram();
        Arrays.fill(data, 8, 16, (byte) 0);
        assertNull(decode(data));
        assertNotNull(GameRumbleProtocol.decode(data, 32, 0L));
    }

    @Test
    public void rejectsZeroPidButAcceptsEveryUnsignedPidBit() {
        byte[] data = datagram();
        Arrays.fill(data, 16, 20, (byte) 0);
        assertNull(decode(data));
        for (int offset = 16; offset < 20; offset++) {
            data[offset] = (byte) 0x80;
            assertNotNull(decode(data));
            data[offset] = 0;
        }
    }

    @Test
    public void rejectsOutOfRangeSlotWithoutSignedByteLoophole() {
        for (int slot : new int[] {4, 127, 128, 255}) {
            byte[] data = datagram();
            data[7] = (byte) slot;
            assertNull(decode(data));
        }
    }

    @Test
    public void rejectsUnknownKindWithoutSignedByteLoophole() {
        for (int kind : new int[] {0, 4, 127, 128, 255}) {
            byte[] data = datagram();
            data[6] = (byte) kind;
            assertNull(decode(data));
        }
    }

    @Test
    public void validatesFullUnsignedSourceRatherThanOnlyLowByte() {
        for (int source : new int[] {0, 3, 256, 257, 258, 32768, 65535}) {
            byte[] data = datagram();
            putU16(data, 30, source);
            assertNull(decode(data));
        }
    }

    @Test
    public void packetOwnsItsValuesAfterReceiveBufferIsReused() {
        byte[] data = datagram();
        GameRumbleProtocol.Packet packet = decode(data);
        assertNotNull(packet);
        Arrays.fill(data, (byte) 0);
        assertEquals(2, packet.kind);
        assertEquals(3, packet.slot);
        assertEquals(0x80000001, packet.pid);
        assertEquals(0xfffffffe, packet.sequence);
        assertEquals(0x1234, packet.low);
        assertEquals(0xabcd, packet.high);
        assertEquals(1500, packet.durationMs);
        assertEquals(2, packet.source);
    }

    @Test
    public void sequenceAdvancesAcrossSignedAndUnsignedWrapBoundaries() {
        assertTrue(GameRumbleProtocol.isNewerSequence(11, 10));
        assertTrue(GameRumbleProtocol.isNewerSequence(Integer.MIN_VALUE, Integer.MAX_VALUE));
        assertTrue(GameRumbleProtocol.isNewerSequence(0, 0xffffffff));
        assertTrue(GameRumbleProtocol.isNewerSequence(1, 0xfffffffe));
        assertTrue(GameRumbleProtocol.isNewerSequence(0x7fffffff, 0));
    }

    @Test
    public void duplicateLateAndAmbiguousHalfRangeSequencesAreNotNewer() {
        assertFalse(GameRumbleProtocol.isNewerSequence(10, 10));
        assertFalse(GameRumbleProtocol.isNewerSequence(0xffffffff, 0xffffffff));
        assertFalse(GameRumbleProtocol.isNewerSequence(10, 11));
        assertFalse(GameRumbleProtocol.isNewerSequence(Integer.MAX_VALUE, Integer.MIN_VALUE));
        assertFalse(GameRumbleProtocol.isNewerSequence(0xffffffff, 0));
        assertFalse(GameRumbleProtocol.isNewerSequence(0x80000000, 0));
        assertFalse(GameRumbleProtocol.isNewerSequence(0, 0x80000000));
    }

    @Test
    public void mapsEachExistingButtonIndexToTheWindowsXinputAbi() {
        int[][] cases = {
                {0, 0x1000}, {1, 0x2000}, {2, 0x4000}, {3, 0x8000},
                {4, 0x0100}, {5, 0x0200}, {6, 0x0020}, {7, 0x0010},
                {8, 0x0040}, {9, 0x0080}
        };
        for (int[] testCase : cases) {
            GamepadState state = new GamepadState();
            state.setPressed(testCase[0], true);
            assertEquals("button index " + testCase[0], testCase[1],
                    GameRumbleProtocol.xinputButtons(state));
        }
    }

    @Test
    public void mapsDpadCardinalsAndDiagonalsUsingWindowsBits() {
        GamepadState state = new GamepadState();
        state.dpad[0] = true;
        assertEquals(0x0001, GameRumbleProtocol.xinputButtons(state));
        state.dpad[1] = true;
        assertEquals(0x0009, GameRumbleProtocol.xinputButtons(state));
        state.dpad[0] = false;
        assertEquals(0x0008, GameRumbleProtocol.xinputButtons(state));
        state.dpad[1] = false;
        state.dpad[2] = true;
        assertEquals(0x0002, GameRumbleProtocol.xinputButtons(state));
        state.dpad[3] = true;
        assertEquals(0x0006, GameRumbleProtocol.xinputButtons(state));
        state.dpad[2] = false;
        assertEquals(0x0004, GameRumbleProtocol.xinputButtons(state));
    }

    @Test
    public void sticksTriggersAndReservedButtonBitsNeverBecomeFakeDpad() {
        GamepadState state = new GamepadState();
        state.buttons = (short) 0xfc00;
        state.thumbLX = 1.0f;
        state.thumbLY = -1.0f;
        state.thumbRX = -1.0f;
        state.thumbRY = 1.0f;
        state.triggerL = 1.0f;
        state.triggerR = 1.0f;
        assertEquals(0, GameRumbleProtocol.xinputButtons(state));
        state.buttons = (short) 0xffff;
        assertEquals(0xf3f0, GameRumbleProtocol.xinputButtons(state));
    }

    @Test
    public void combinesIndependentControlsWithoutChangingInputState() {
        GamepadState state = new GamepadState();
        state.setPressed(0, true); // A.
        state.setPressed(4, true); // LB.
        state.setPressed(7, true); // Start.
        state.setPressed(8, true); // L3.
        state.dpad[1] = true; // Right.
        state.dpad[2] = true; // Down.
        assertEquals(0x115a, GameRumbleProtocol.xinputButtons(state));
        assertEquals(0x0191, state.buttons & 0xffff);
        assertTrue(state.dpad[1]);
        assertTrue(state.dpad[2]);
        assertEquals(0, GameRumbleProtocol.xinputButtons(null));
    }

    @Test
    public void triggerUsesFullByteRangeWithSaturationAndNearestRounding() {
        assertEquals(0, GameRumbleProtocol.trigger(-Float.MAX_VALUE));
        assertEquals(0, GameRumbleProtocol.trigger(-1.0f));
        assertEquals(0, GameRumbleProtocol.trigger(0.0f));
        assertEquals(64, GameRumbleProtocol.trigger(0.25f));
        assertEquals(128, GameRumbleProtocol.trigger(0.5f));
        assertEquals(191, GameRumbleProtocol.trigger(0.75f));
        assertEquals(255, GameRumbleProtocol.trigger(1.0f));
        assertEquals(255, GameRumbleProtocol.trigger(Float.MAX_VALUE));
    }

    @Test
    public void nonfiniteTriggersAreNeutralRatherThanFullyPressed() {
        assertEquals(0, GameRumbleProtocol.trigger(Float.NaN));
        assertEquals(0, GameRumbleProtocol.trigger(Float.POSITIVE_INFINITY));
        assertEquals(0, GameRumbleProtocol.trigger(Float.NEGATIVE_INFINITY));
    }

    @Test
    public void horizontalAxisPreservesLeftAndRightWithExactSignedEndpoints() {
        assertEquals(-32768, GameRumbleProtocol.axis(-1.0f, false));
        assertEquals(32767, GameRumbleProtocol.axis(1.0f, false));
        assertEquals(-32768, GameRumbleProtocol.axis(-Float.MAX_VALUE, false));
        assertEquals(32767, GameRumbleProtocol.axis(Float.MAX_VALUE, false));
    }

    @Test
    public void invertedAndroidYAxisMakesUpPositiveAndDownNegative() {
        assertEquals(32767, GameRumbleProtocol.axis(-1.0f, true));
        assertEquals(-32768, GameRumbleProtocol.axis(1.0f, true));
        assertEquals(32767, GameRumbleProtocol.axis(-Float.MAX_VALUE, true));
        assertEquals(-32768, GameRumbleProtocol.axis(Float.MAX_VALUE, true));
        assertEquals(8192, GameRumbleProtocol.axis(-0.25f, true));
        assertEquals(-8192, GameRumbleProtocol.axis(0.25f, true));
    }

    @Test
    public void axisRetainsNeutralAndInteriorPositions() {
        assertEquals(0, GameRumbleProtocol.axis(0.0f, false));
        assertEquals(0, GameRumbleProtocol.axis(-0.0f, true));
        assertEquals(16384, GameRumbleProtocol.axis(0.5f, false));
        assertEquals(-16384, GameRumbleProtocol.axis(-0.5f, false));
        assertEquals(8192, GameRumbleProtocol.axis(0.25f, false));
        assertEquals(-8192, GameRumbleProtocol.axis(-0.25f, false));
    }

    @Test
    public void nonfiniteAxesAreNeutralWithEitherDirection() {
        for (boolean invert : new boolean[] {false, true}) {
            assertEquals(0, GameRumbleProtocol.axis(Float.NaN, invert));
            assertEquals(0, GameRumbleProtocol.axis(Float.POSITIVE_INFINITY, invert));
            assertEquals(0, GameRumbleProtocol.axis(Float.NEGATIVE_INFINITY, invert));
        }
    }

    @Test
    public void sharedConstantsMatchTheNativeWireAndSnapshotAbi() {
        assertEquals(32, GameRumbleProtocol.PACKET_SIZE);
        assertEquals(0x31524843, GameRumbleProtocol.MAGIC);
        assertEquals(1, GameRumbleProtocol.VERSION);
        assertEquals(1, GameRumbleProtocol.KIND_HELLO);
        assertEquals(2, GameRumbleProtocol.KIND_RUMBLE);
        assertEquals(3, GameRumbleProtocol.KIND_BYE);
        assertEquals(1, GameRumbleProtocol.SOURCE_XINPUT);
        assertEquals(2, GameRumbleProtocol.SOURCE_DINPUT);
        assertEquals(1500, GameRumbleProtocol.MAX_DURATION_MS);
        assertEquals(4, GameRumbleProtocol.SLOT_COUNT);
        assertEquals(256, GameRumbleProtocol.SIZE);
        assertEquals(64, GameRumbleProtocol.SLOT_OFFSET);
        assertEquals(32, GameRumbleProtocol.SLOT_STRIDE);
        assertEquals(0x31504d43, GameRumbleProtocol.SNAPSHOT_MAGIC);
        assertTrue(GameRumbleProtocol.SLOT_OFFSET
                + GameRumbleProtocol.SLOT_COUNT * GameRumbleProtocol.SLOT_STRIDE
                <= GameRumbleProtocol.SIZE);
    }
}
