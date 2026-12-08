package com.winlator.cmod.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Reads only signal/abort/crashing-thread frames from the public AOSP tombstone.proto schema.
 * Skips command lines, registers, memory, file descriptors and embedded log buffers entirely. */
final class LaunchReportTombstone {
    static String decode(byte[] bytes) throws IOException {
        Cursor root = new Cursor(bytes, 0, bytes.length);
        long tid = -1;
        String signal = "", abort = "";
        while (root.next()) {
            if (root.field == 6 && root.wire == 0) tid = root.value;
            if (root.field == 10 && root.wire == 2) signal = signal(root.message());
            if (root.field == 14 && root.wire == 2) abort = root.text();
        }
        StringBuilder out = new StringBuilder("Native trace from Android (crashing thread only)\n");
        out.append("signal: ").append(signal).append("\ncrashing tid: ").append(tid).append('\n');
        if (!abort.isEmpty()) out.append("abort: ").append(abort).append('\n');
        root = new Cursor(bytes, 0, bytes.length);
        boolean found = false;
        while (root.next()) {
            if (root.field != 16 || root.wire != 2) continue;
            Cursor entry = root.message(), thread = null;
            long key = -1;
            while (entry.next()) {
                if (entry.field == 1 && entry.wire == 0) key = entry.value;
                if (entry.field == 2 && entry.wire == 2) thread = entry.message();
            }
            if (key == tid && thread != null) { frames(thread, out); found = true; break; }
        }
        if (!found) out.append("[crashing thread frames unavailable]\n");
        return out.toString();
    }

    private static String signal(Cursor cursor) throws IOException {
        String name = "", code = "";
        long number = 0, address = 0;
        boolean hasAddress = false;
        while (cursor.next()) {
            if (cursor.field == 1 && cursor.wire == 0) number = cursor.value;
            if (cursor.field == 2 && cursor.wire == 2) name = cursor.text();
            if (cursor.field == 4 && cursor.wire == 2) code = cursor.text();
            if (cursor.field == 8 && cursor.wire == 0) hasAddress = cursor.value != 0;
            if (cursor.field == 9 && cursor.wire == 0) address = cursor.value;
        }
        return name + " (" + number + ", " + code + ")" + (hasAddress ? " fault=0x" + Long.toHexString(address) : "");
    }

    private static void frames(Cursor thread, StringBuilder out) throws IOException {
        int count = 0;
        while (thread.next()) {
            if (thread.field == 2 && thread.wire == 2) out.append("thread: ").append(thread.text()).append('\n');
            if (thread.field != 4 || thread.wire != 2 || count >= 64) continue;
            Cursor frame = thread.message();
            long pc = 0, offset = 0;
            String function = "", file = "", build = "";
            while (frame.next()) {
                if (frame.field == 1 && frame.wire == 0) pc = frame.value;
                if (frame.field == 4 && frame.wire == 2) function = frame.text();
                if (frame.field == 5 && frame.wire == 0) offset = frame.value;
                if (frame.field == 6 && frame.wire == 2) file = frame.text();
                if (frame.field == 8 && frame.wire == 2) build = frame.text();
            }
            out.append('#').append(count++).append(" pc 0x").append(Long.toHexString(pc)).append("  ").append(file);
            if (!function.isEmpty()) out.append(" (").append(function).append('+').append(offset).append(')');
            if (!build.isEmpty()) out.append(" build=").append(build);
            out.append('\n');
        }
        if (count == 64) out.append("[at most 64 frames shown]\n");
    }

    private static final class Cursor {
        final byte[] bytes;
        final int end;
        int at, field, wire, start, length;
        long value;
        Cursor(byte[] bytes, int at, int end) { this.bytes = bytes; this.at = at; this.end = end; }
        boolean next() throws IOException {
            if (at == end) return false;
            long tag = varint();
            field = (int) (tag >>> 3); wire = (int) (tag & 7);
            if (field <= 0) throw new IOException("Invalid protobuf field");
            if (wire == 0) value = varint();
            else if (wire == 2) {
                long size = varint();
                if (size < 0 || size > end - at) throw new IOException("Truncated protobuf field");
                start = at; length = (int) size; at += length;
            } else if (wire == 1 || wire == 5) {
                int size = wire == 1 ? 8 : 4;
                if (size > end - at) throw new IOException("Truncated protobuf scalar");
                at += size;
            } else throw new IOException("Unsupported protobuf wire type");
            return true;
        }
        long varint() throws IOException {
            long value = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                if (at >= end) throw new IOException("Truncated protobuf varint");
                int item = bytes[at++] & 255;
                if (shift == 63 && (item & 254) != 0) throw new IOException("Protobuf varint overflow");
                value |= (long) (item & 127) << shift;
                if ((item & 128) == 0) return value;
            }
            throw new IOException("Protobuf varint overflow");
        }
        Cursor message() { return new Cursor(bytes, start, start + length); }
        String text() {
            if (length > 2048) return "[oversized trace field omitted]";
            return new String(bytes, start, length, StandardCharsets.UTF_8).replace('\n', ' ').replace('\r', ' ');
        }
    }
}
