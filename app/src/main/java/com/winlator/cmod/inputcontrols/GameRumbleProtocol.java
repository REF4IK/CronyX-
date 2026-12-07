package com.winlator.cmod.inputcontrols;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Общий контракт собственного UDP-bridge; не зависит от Android API. */
public final class GameRumbleProtocol {
    public static final int PACKET_SIZE = 32;
    public static final int MAGIC = 0x31524843;
    public static final int VERSION = 1;
    public static final int KIND_HELLO = 1;
    public static final int KIND_RUMBLE = 2;
    public static final int KIND_BYE = 3;
    public static final int SOURCE_XINPUT = 1;
    public static final int SOURCE_DINPUT = 2;
    public static final int SLOT_COUNT = 4;
    public static final int MAX_DURATION_MS = 1500;

    public static final int SIZE = 256;
    public static final int SLOT_OFFSET = 64;
    public static final int SLOT_STRIDE = 32;
    public static final int SNAPSHOT_MAGIC = 0x31504d43;

    private GameRumbleProtocol() {}

    /** Декодирует ровно одну датаграмму. length — длина данных, не ёмкость буфера. */
    public static Packet decode(byte[] data, int length, long expectedToken) {
        if (data == null || length != PACKET_SIZE || data.length < PACKET_SIZE) return null;

        ByteBuffer buffer = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN);
        if (buffer.getInt() != MAGIC || (buffer.getShort() & 0xffff) != VERSION) return null;

        int kind = buffer.get() & 0xff;
        int slot = buffer.get() & 0xff;
        long token = buffer.getLong();
        int pid = buffer.getInt();
        int sequence = buffer.getInt();
        int low = buffer.getShort() & 0xffff;
        int high = buffer.getShort() & 0xffff;
        int durationMs = buffer.getShort() & 0xffff;
        int source = buffer.getShort() & 0xffff;

        if (kind < KIND_HELLO || kind > KIND_BYE || slot >= SLOT_COUNT
                || token != expectedToken || pid == 0
                || (source != SOURCE_XINPUT && source != SOURCE_DINPUT)
                || durationMs > MAX_DURATION_MS) return null;
        if (kind == KIND_RUMBLE && (low != 0 || high != 0) && durationMs == 0) return null;

        return new Packet(kind, slot, pid, sequence, low, high, durationMs, source);
    }

    /** Порядок u32 в пределах половины диапазона; дубликат и точная половина не новее. */
    public static boolean isNewerSequence(int candidate, int previous) {
        return candidate - previous > 0;
    }

    /** Маска XInput; D-pad берётся только из dpad[], без синтеза из осей и кнопок. */
    public static int xinputButtons(GamepadState state) {
        if (state == null) return 0;
        int pressed = state.buttons & 0xffff;
        int buttons = (pressed & 0x000f) << 12; // A, B, X, Y.
        buttons |= (pressed & 0x0030) << 4; // LB, RB.
        buttons |= (pressed & 0x0040) >> 1; // Back.
        buttons |= (pressed & 0x0080) >> 3; // Start.
        buttons |= (pressed & 0x0300) >> 2; // L3, R3.
        if (state.dpad[0]) buttons |= 0x0001; // Up.
        if (state.dpad[1]) buttons |= 0x0008; // Right.
        if (state.dpad[2]) buttons |= 0x0002; // Down.
        if (state.dpad[3]) buttons |= 0x0004; // Left.
        return buttons;
    }

    /** Нормализованный триггер в u8, с округлением до ближайшего значения. */
    public static int trigger(float value) {
        if (!Float.isFinite(value)) return 0;
        return Math.round(Math.max(0.0f, Math.min(1.0f, value)) * 255.0f);
    }

    /** Знаковая ось XInput. Инверсия применяется до асимметричного масштабирования. */
    public static int axis(float value, boolean invert) {
        if (!Float.isFinite(value)) return 0;
        float normalized = Math.max(-1.0f, Math.min(1.0f, value));
        if (invert) normalized = -normalized;
        return Math.round(normalized * (normalized < 0.0f ? 32768.0f : 32767.0f));
    }

    public static final class Packet {
        public final int kind;
        public final int slot;
        /** Сохраняет все биты u32; отрицательный Java int — допустимый PID. */
        public final int pid;
        public final int sequence;
        public final int low;
        public final int high;
        public final int durationMs;
        public final int source;

        private Packet(int kind, int slot, int pid, int sequence, int low, int high,
                       int durationMs, int source) {
            this.kind = kind;
            this.slot = slot;
            this.pid = pid;
            this.sequence = sequence;
            this.low = low;
            this.high = high;
            this.durationMs = durationMs;
            this.source = source;
        }
    }
}
