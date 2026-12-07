"""Windows x64: real CMOD PE API -> bridge -> UDP; Android motors are not tested.

Run after building app/src/main/assets/cmod-input/x64:
    python tools/test_cmod_input.py
    python tools/test_cmod_input.py --dll-dir C:\\path\\to\\x64
    python tools/test_cmod_input.py --xinput-only --dll-dir C:\\path\\to\\x64
    python tools/test_cmod_input.py --dll-dir C:\\path\\to\\x64 --java-home C:\\path\\to\\jdk-17

The default requires xinput1_4.dll, xinput1_3.dll, dinput8.dll and dinput.dll.
All four are called in one process, checking their common sender/sequence and
motor ownership. --xinput-only runs XInput/transport cases with xinput1_4.dll.

The producer's odd seqlock is a busy publication, not a device detach: GetState
may return that slot's last stable state while its session remains valid. An
uncached busy slot must be disconnected, and partially written data must not leak.

Renewal is scheduled every 500 ms, while each nonzero UDP packet leases the
motors for at most 1500 ms. Observation windows of 650/700 ms check ownership;
they are not the delivery deadline. A missing renewal is awaited only until the
previous packet's decoded lease expires, and every observed gap is bounded by
that lease. --timing logs receiver timestamps (upper bounds on arrival), waits
and deadline overruns; a descheduled receiver is not proof of a native stall.

Only the standard library is required. Native calls run in a child with a hard
deadline; its exit releases DLL mappings before the temporary snapshot is removed.
The wire fixtures below are independent of the native implementation.
--java-home additionally replays captured PE datagrams through the production
Java decoder/mixer, including dropped, duplicate, reordered and stale commands.
--sequence-probe accepts an explicitly built TEST-ONLY bridge helper which seeds
the shared counter; subsequent wrapping datagrams still come from XInputSetState.
--probe-compiler C:\\path\\to\\x86_64-w64-mingw32-clang.exe builds that helper in
the unique temporary test directory, with no extra exports in production DLLs.
--send-faults runs only local sendto failure/retry cases against a TEST-ONLY
fixture exposing CmodFaultSendOnce. --fault-compiler builds it from production
sources in the temporary directory; no private bridge memory is modified.
"""

import argparse
from collections import deque
import ctypes as ct
from dataclasses import dataclass
import json
import math
import mmap
import os
from pathlib import Path
import secrets
import socket
import struct
import subprocess
import sys
import tempfile
import time
import uuid


U8, U16, U32, I16, I32 = ct.c_uint8, ct.c_uint16, ct.c_uint32, ct.c_int16, ct.c_int32
PTR = ct.c_void_p
WIRE = struct.Struct("<IHBBQIIHHHH")
SUCCESS, BAD_ARGUMENTS, DISCONNECTED = 0, 160, 1167
# packet, buttons (including Guide + a reserved bit), LT, RT, LX, LY, RX, RY.
INITIAL = (0xFFFFFFFE, 0x9D29, 17, 231, -32768, 32767, -12345, 23456)


class Failure(Exception):
    pass


def check(condition, message):
    if not condition:
        raise Failure(message)


def passed(message):
    print("PASS " + message, flush=True)


def status(actual, expected, operation):
    check(actual == expected,
          f"{operation}: status 0x{actual & 0xffffffff:08x}, expected 0x{expected:08x}")


class Gamepad(ct.Structure):
    _fields_ = [("buttons", U16), ("lt", U8), ("rt", U8),
                ("lx", I16), ("ly", I16), ("rx", I16), ("ry", I16)]


class State(ct.Structure):
    _fields_ = [("packet", U32), ("pad", Gamepad)]


class Motors(ct.Structure):
    _fields_ = [("low", U16), ("high", U16)]


class Capabilities(ct.Structure):
    _fields_ = [("type", U8), ("subtype", U8), ("flags", U16),
                ("pad", Gamepad), ("motors", Motors)]


class Guid(ct.Structure):
    _fields_ = [("data1", U32), ("data2", U16), ("data3", U16), ("data4", U8 * 8)]

    @classmethod
    def parse(cls, text):
        return cls.from_buffer_copy(uuid.UUID(text).bytes_le)


@dataclass(frozen=True)
class Packet:
    kind: int
    slot: int
    token: int
    pid: int
    sequence: int
    low: int
    high: int
    duration: int
    source: int
    received_at: float
    raw: bytes


class Capture:
    """Decode the complete datagram, never count HELLO/BYE as motor commands."""

    def __init__(self, token, timing=False):
        self.token = token
        self.socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.socket.bind(("127.0.0.1", 0))
        self.port = self.socket.getsockname()[1]
        self.sender = None
        self.sequence = None
        self.hello_count = 0
        self.packet_count = 0
        self.sources = set()
        self.started_at = time.monotonic()
        self.timing = timing
        self.history = deque(maxlen=40)
        self.last_rumble = {}
        self.trace = []
        self.trace_resets = set()

    def record(self, event, **fields):
        entry = {"event": event, "t_ms": round((time.monotonic() - self.started_at) * 1000, 3), **fields}
        self.history.append(entry)
        if self.timing:
            print("TIMING " + json.dumps(entry, sort_keys=True), flush=True)

    def dump(self):
        print("DIAGNOSTICS " + json.dumps(list(self.history), sort_keys=True),
              file=sys.stderr, flush=True)

    def save(self, path):
        trace = [f"{self.token:016x} {self.sender[1]}"]
        for index, packet in enumerate(self.trace):
            if index in self.trace_resets:
                trace.append("TEST_ONLY_COUNTER_SEED")
            trace.append(f"{int((packet.received_at - self.started_at) * 1000)} {packet.raw.hex()}")
        path.write_text("\n".join(trace) + "\n", encoding="ascii")

    def receive(self, deadline):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            return None
        self.socket.settimeout(remaining)
        wait_started = time.monotonic()
        try:
            raw, address = self.socket.recvfrom(65535)
        except socket.timeout:
            self.record("recv_timeout", requested_ms=round(remaining * 1000, 3),
                        elapsed_ms=round((time.monotonic() - wait_started) * 1000, 3),
                        deadline_late_ms=round(max(0, time.monotonic() - deadline) * 1000, 3))
            return None
        received_at = time.monotonic()
        check(address[0] == "127.0.0.1", f"UDP sender is not loopback: {address}")
        if self.sender is None:
            self.sender = address
        check(address == self.sender, f"UDP sender changed between DLLs: {self.sender} -> {address}")
        check(len(raw) == 32, f"UDP length {len(raw)}: {raw.hex()}")
        magic, version, kind, slot, token, pid, seq, low, high, duration, source = WIRE.unpack(raw)
        check(magic == 0x31524843 and version == 1, f"UDP magic/version: {raw.hex()}")
        check(kind in (1, 2, 3) and slot < 4 and source in (1, 2),
              f"UDP kind/slot/source: {raw.hex()}")
        check(token == self.token and pid == os.getpid(), f"UDP token/PID: {raw.hex()}")
        check(duration <= 1500 and (kind != 2 or not (low or high) or duration > 0),
              f"UDP duration: {raw.hex()}")
        check(kind == 2 or (low, high) == (0, 0), f"Control packet has motors: {raw.hex()}")
        previous = self.sequence
        if previous is not None:
            delta = (seq - previous) & 0xFFFFFFFF
            check(0 < delta < 0x80000000,
                  f"Shared UDP sequence reset/reordered: {previous} -> {seq}, source={source}")
        else:
            check(seq == 1 and kind == 1, f"First bridge packet must be HELLO seq=1: {raw.hex()}")
        self.sequence = seq
        self.packet_count += 1
        self.sources.add(source)
        if kind == 1:
            self.hello_count += 1
            check(self.hello_count == 1, "DLL attached a second transport/HELLO in the same process")
        check(kind != 3, "A DLL shut down the process transport while regression is still running")
        packet = Packet(kind, slot, token, pid, seq, low, high, duration, source, received_at, raw)
        self.trace.append(packet)
        previous_rumble = self.last_rumble.get(source)
        gap = None if previous_rumble is None else round((received_at - previous_rumble.received_at) * 1000, 3)
        self.record("recv", kind=kind, source=source, seq=seq, slot=slot, low=low, high=high,
                    lease_ms=duration, gap_ms=gap,
                    wait_ms=round((received_at - wait_started) * 1000, 3),
                    deadline_late_ms=round(max(0, received_at - deadline) * 1000, 3))
        if kind == 2:
            self.last_rumble[source] = packet
        return packet

    def collect(self, seconds):
        started = time.monotonic()
        cpu_started = time.process_time()
        deadline = started + seconds
        packets = []
        while time.monotonic() < deadline:
            packet = self.receive(deadline)
            if packet is None:
                break
            packets.append(packet)
            check(len(packets) <= 4096, "UDP flood: more than 4096 packets in one capture window")
        self.record("window_end", requested_ms=round(seconds * 1000, 3),
                    elapsed_ms=round((time.monotonic() - started) * 1000, 3),
                    process_cpu_ms=round((time.process_time() - cpu_started) * 1000, 3),
                    packets=len(packets))
        return packets

    def expect(self, low, high, source=1, timeout=1.4, previous=None, other_states=None):
        deadline = time.monotonic() + timeout
        seen = []
        while time.monotonic() < deadline:
            packet = self.receive(deadline)
            if packet is None:
                break
            if packet.kind != 2:
                continue
            if other_states is not None and packet.source != source:
                self.check_motors(packet, other_states)
            if (packet.slot, packet.source, packet.low, packet.high) == (0, source, low, high):
                return packet
            if previous is not None and packet.source == source:
                check(packet.slot == 0 and (packet.low, packet.high) in previous,
                      f"Motor transition introduced an unexpected state: {packet}")
            seen = (seen + [(packet.source, packet.slot, packet.low, packet.high)])[-8:]
        raise Failure(f"No RUMBLE source={source} slot=0 motors=({low},{high}); seen={seen}")

    def quiet(self, seconds, source=None, allow_zero=False):
        for packet in self.collect(seconds):
            if packet.kind != 2 or (source is not None and packet.source != source):
                continue
            check(allow_zero and (packet.low, packet.high) == (0, 0),
                  f"Unexpected RUMBLE during quiet window: {packet}")

    @staticmethod
    def check_motors(packet, states):
        expected = states.get(packet.source)
        check(packet.slot == 0 and expected == (packet.low, packet.high),
              f"Motor ownership/state changed: source={packet.source} "
              f"motors=({packet.low},{packet.high}), expected={states}")

    def observe(self, seconds, states, require=()):
        started = time.monotonic()
        anchors = {source: self.last_rumble.get(source) for source in require}
        for source, packet in anchors.items():
            check(packet is not None and (packet.low, packet.high) == states[source]
                  and (packet.low or packet.high) and packet.duration > 0,
                  f"Source {source} needs a matching positive command before waiting for renewal")
        self.record("observe_begin", window_ms=round(seconds * 1000, 3), states=states,
                    required=list(require), anchor_seq={s: p.sequence for s, p in anchors.items()},
                    lease_deadline_ms={s: round((p.received_at + p.duration / 1000 - self.started_at)
                                               * 1000, 3) for s, p in anchors.items()})
        seen = set()
        previous = dict(anchors)
        gaps = {source: [] for source in require}

        def validate(packet):
            if packet.kind == 2:
                self.check_motors(packet, states)
                if packet.source in anchors:
                    last = previous[packet.source]
                    gap_ms = (packet.received_at - last.received_at) * 1000
                    check(gap_ms <= last.duration,
                          f"Renewal exceeded decoded lease: source={packet.source}, "
                          f"gap_ms={gap_ms:.3f}, lease_ms={last.duration}, "
                          f"seq={last.sequence}->{packet.sequence}; receiver timestamps are upper bounds")
                    gaps[packet.source].append(round(gap_ms, 3))
                    previous[packet.source] = packet
                seen.add(packet.source)

        packets = self.collect(seconds)
        for packet in packets:
            validate(packet)
        missing = set(require) - seen
        extended = bool(missing)
        while missing:
            # Use each ORIGINAL command's deadline, never now + 1500 ms. One
            # fast source must not extend another source's missing renewal.
            deadline = min(anchors[s].received_at + anchors[s].duration / 1000 for s in missing)
            packet = self.receive(deadline)
            if packet is None:
                details = {s: {"anchor_seq": anchors[s].sequence,
                               "age_ms": round((time.monotonic() - anchors[s].received_at) * 1000, 3),
                               "lease_ms": anchors[s].duration} for s in missing}
                self.record("lease_expired", missing=sorted(missing), details=details)
                raise Failure(f"Missing autonomous renewal before decoded lease expired: {details}")
            packets.append(packet)
            check(len(packets) <= 4096, "UDP flood while waiting for a leased renewal")
            validate(packet)
            missing = set(require) - seen
        self.record("observe_end", elapsed_ms=round((time.monotonic() - started) * 1000, 3),
                    extended_to_lease=extended, renewal_gaps_ms=gaps)
        return packets


class Snapshot:
    def __init__(self, path, token, port):
        self.file = path.open("w+b")
        self.file.truncate(256)
        self.view = mmap.mmap(self.file.fileno(), 256, access=mmap.ACCESS_WRITE)
        struct.pack_into("<III4xQI", self.view, 0, 0x31504D43, 1, 3, token, port)
        struct.pack_into("<IIIHBBhhhh", self.view, 64, 0, 1, *INITIAL)

    def publish(self, values=INITIAL, connected=1, flags=None):
        # Publish odd -> payload -> even, without truncating the mapped file.
        sequence = struct.unpack_from("<I", self.view, 64)[0]
        odd = ((sequence + 1) | 1) & 0xFFFFFFFF
        struct.pack_into("<I", self.view, 64, odd)
        if flags is not None:
            struct.pack_into("<I", self.view, 8, flags)
        struct.pack_into("<IIHBBhhhh", self.view, 68, connected, *values)
        struct.pack_into("<I", self.view, 64, (odd + 1) & 0xFFFFFFFF)

    def flags(self, value):
        current = struct.unpack_from("<IHBBhhhh", self.view, 72)
        values = ((current[0] + 1) & 0xFFFFFFFF, *current[1:])
        connected = struct.unpack_from("<I", self.view, 68)[0]
        self.publish(values, connected=connected, flags=value)
        return values

    def token(self, value):
        struct.pack_into("<Q", self.view, 16, value)

    def close(self):
        self.view.close()
        self.file.close()


def load_own_dll(path, kernel):
    dll = ct.WinDLL(str(path), use_last_error=True)
    module_path = ct.create_unicode_buffer(32768)
    check(kernel.GetModuleFileNameW(dll._handle, module_path, len(module_path)),
          f"GetModuleFileNameW failed for {path}")
    check(os.path.normcase(os.path.realpath(module_path.value)) == os.path.normcase(str(path)),
          f"Wrong DLL loaded: {module_path.value}; requested {path}")
    return dll


def read_state(dll, expected, expected_buttons):
    state = State()
    status(dll.XInputGetState(0, ct.byref(state)), SUCCESS, "XInputGetState")
    actual = (state.packet, state.pad.buttons, state.pad.lt, state.pad.rt,
              state.pad.lx, state.pad.ly, state.pad.rx, state.pad.ry)
    wanted = (expected[0], expected_buttons, *expected[2:])
    check(actual == wanted, f"XInput state: {actual}, expected {wanted}")
    return state


def set_motors(dll, capture, low, high, **expect_options):
    motors = Motors(low, high)
    capture.record("set_begin", dll=Path(dll._name).name, low=low, high=high)
    status(dll.XInputSetState(0, ct.byref(motors)), SUCCESS, "XInputSetState")
    capture.record("set_return", low=low, high=high)
    return capture.expect(low, high, **expect_options)


def bind_xinput(dll):
    dll.XInputGetState.argtypes = [U32, ct.POINTER(State)]
    dll.XInputGetState.restype = U32
    dll.XInputSetState.argtypes = [U32, ct.POINTER(Motors)]
    dll.XInputSetState.restype = U32
    dll.XInputGetCapabilities.argtypes = [U32, U32, ct.POINTER(Capabilities)]
    dll.XInputGetCapabilities.restype = U32
    dll.XInputEnable.argtypes = [I32]
    dll.XInputEnable.restype = None


def enable_xinput(dll, capture, enabled):
    capture.record("enable_begin", dll=Path(dll._name).name, enabled=enabled)
    dll.XInputEnable(enabled)
    capture.record("enable_return", enabled=enabled)


def test_xinput(dll, snapshot, capture, kernel):
    check((ct.sizeof(Gamepad), ct.sizeof(State), ct.sizeof(Motors), ct.sizeof(Capabilities))
          == (12, 16, 4, 20), "Wrong ctypes XInput ABI sizes")
    bind_xinput(dll)
    read_state(dll, INITIAL, 0x9129)
    initial_packets = capture.collect(0.15)
    check(any(p.kind == 1 and p.source == 1 for p in initial_packets), "No XInput HELLO")
    check(not any(p.kind == 2 for p in initial_packets), "GetState generated RUMBLE")
    passed("XInputGetState: exact snapshot, signed axes, unsigned packet, HELLO is not RUMBLE")

    caps = Capabilities()
    status(dll.XInputGetCapabilities(0, 1, ct.byref(caps)), SUCCESS, "GetCapabilities")
    check((caps.type, caps.subtype) == (1, 1) and caps.flags & 1,
          "GetCapabilities must advertise gamepad + force feedback")
    check(caps.pad.buttons == 0xF3FF and (caps.pad.lt, caps.pad.rt) == (255, 255)
          and (caps.motors.low, caps.motors.high) == (65535, 65535),
          "GetCapabilities: wrong button/trigger/motor limits")
    passed("XInputGetCapabilities: gamepad, FFB and full unsigned motor range")

    for ordinal, name in ((2, "XInputGetState"), (3, "XInputSetState"), (4, "XInputGetCapabilities")):
        address = kernel.GetProcAddress(dll._handle, PTR(ordinal))
        check(address and address == ct.cast(getattr(dll, name), PTR).value,
              f"Ordinal {ordinal} does not resolve to {name}")
    address = kernel.GetProcAddress(dll._handle, PTR(100))
    check(address, "Missing GetStateEx ordinal 100")
    get_ex = ct.WINFUNCTYPE(U32, U32, ct.POINTER(State))(address)
    extended = State()
    status(get_ex(0, ct.byref(extended)), SUCCESS, "Ordinal 100/GetStateEx")
    check(extended.pad.buttons == 0x9529 and extended.packet == INITIAL[0],
          "Ordinal 100 must expose Guide while masking reserved buttons")
    passed("GetProcAddress ordinals 2/3/4 and real GetStateEx(100) call")

    for _ in range(3):
        read_state(dll, INITIAL, 0x9129)
    changed = (0xFFFFFFFF, 0x2042, 255, 0, 32767, -32768, 3210, -4321)
    snapshot.publish(changed)
    read_state(dll, changed, 0x2042)
    wrapped = (0, 0x1000, 0, 255, 0, 0, -32768, 32767)
    snapshot.publish(wrapped)
    read_state(dll, wrapped, 0x1000)
    passed("Snapshot state changes; stable packet number; packet wrap ffffffff -> 0")

    motors = Motors(123, 456)
    for slot in (4, 0xFFFFFFFF):
        status(dll.XInputGetState(slot, ct.byref(State())), BAD_ARGUMENTS, "GetState invalid slot")
        status(dll.XInputSetState(slot, ct.byref(motors)), BAD_ARGUMENTS, "SetState invalid slot")
        status(dll.XInputGetCapabilities(slot, 0, ct.byref(caps)), BAD_ARGUMENTS, "Caps invalid slot")
    status(dll.XInputGetState(0, None), BAD_ARGUMENTS, "GetState NULL")
    status(dll.XInputSetState(0, None), BAD_ARGUMENTS, "SetState NULL")
    status(dll.XInputGetCapabilities(0, 0, None), BAD_ARGUMENTS, "Capabilities NULL")
    status(dll.XInputGetCapabilities(0, 2, ct.byref(caps)), BAD_ARGUMENTS, "Capabilities invalid flags")
    capture.quiet(0.05)
    passed("Invalid slots, NULL pointers and invalid capability flags reject without RUMBLE")

    struct.pack_into("<I", snapshot.view, 64, 7)
    # Deliberately write a different payload under the odd sequence: a valid
    # cached read must retain the previous packet/buttons/axes byte-for-byte.
    struct.pack_into("<IIHBBhhhh", snapshot.view, 68, 1, *INITIAL)
    read_state(dll, wrapped, 0x1000)
    struct.pack_into("<IIIHBBhhhh", snapshot.view, 96, 1, 1, *INITIAL)
    uncached = State()
    ct.memset(ct.byref(uncached), 0xA5, ct.sizeof(uncached))
    status(dll.XInputGetState(1, ct.byref(uncached)), DISCONNECTED, "Uncached busy slot")
    check(bytes(uncached) == bytes(16), "Uncached busy slot exposed uncommitted data")
    snapshot.view[96:128] = bytes(32)
    snapshot.publish()
    read_state(dll, INITIAL, 0x9129)
    passed("Busy seqlock retains exact stable cache, rejects uncached slot and hides partial payload")

    # Flags belong to the same transaction as packet/payload. Changing enabled
    # during an odd sequence must not neutralize the previous cached packet.
    sequence = struct.unpack_from("<I", snapshot.view, 64)[0]
    struct.pack_into("<I", snapshot.view, 64, sequence + 1)
    struct.pack_into("<I", snapshot.view, 8, 1)
    pending = (41, 0x2000, 255, 0, 32767, -32768, 123, -456)
    struct.pack_into("<IIHBBhhhh", snapshot.view, 68, 1, *pending)
    read_state(dll, INITIAL, 0x9129)
    struct.pack_into("<I", snapshot.view, 64, sequence + 2)
    neutral = (41, 0, 0, 0, 0, 0, 0, 0)
    read_state(dll, neutral, 0)
    struct.pack_into("<I", snapshot.view, 64, sequence + 3)
    struct.pack_into("<I", snapshot.view, 8, 3)
    committed = (42, *pending[1:])
    struct.pack_into("<IIHBBhhhh", snapshot.view, 68, 1, *committed)
    read_state(dll, neutral, 0)
    struct.pack_into("<I", snapshot.view, 64, sequence + 4)
    read_state(dll, committed, 0x2000)
    snapshot.publish()
    passed("Enable flags and payload commit atomically; an old packet never changes under odd seqlock")

    snapshot.publish(connected=0)
    state = State()
    ct.memset(ct.byref(state), 0xA5, ct.sizeof(state))
    status(dll.XInputGetState(0, ct.byref(state)), DISCONNECTED, "Disconnected GetState")
    check(bytes(state) == bytes(16), "Disconnected GetState left stale data")
    status(dll.XInputGetCapabilities(0, 0, ct.byref(caps)), DISCONNECTED, "Disconnected caps")
    status(dll.XInputSetState(0, ct.byref(motors)), DISCONNECTED, "Disconnected SetState")
    capture.quiet(0.08)
    snapshot.publish()
    read_state(dll, INITIAL, 0x9129)
    passed("Disconnected state/caps/set reject; reconnect restores input without fake rumble")

    disabled = snapshot.flags(1)
    read_state(dll, (disabled[0], 0, 0, 0, 0, 0, 0, 0), 0)
    status(dll.XInputSetState(0, ct.byref(motors)), SUCCESS, "Disabled input SetState")
    capture.quiet(0.08)
    enabled = snapshot.flags(3)
    read_state(dll, enabled, 0x9129)
    snapshot.publish()
    passed("Disabled snapshot is connected-neutral and suppresses positive motor commands")

    for label, low, high in (("low only", 65535, 0), ("high only", 0, 65535),
                             ("unequal two motors", 0x1234, 0xABCD), ("zero", 0, 0)):
        set_motors(dll, capture, low, high)
        passed(f"XInputSetState -> source=1 UDP RUMBLE: {label} ({low},{high})")

    first = set_motors(dll, capture, 0x2345, 0xBCDE)
    # Do not call any PE function during this window: renewal must come from
    # the bridge, retaining the original desired state rather than a test loop.
    repeats = [p for p in capture.observe(4.8, {1: (0x2345, 0xBCDE)}, require=(1,)) if p.kind == 2]
    check(repeats and any(p.received_at - first.received_at >= 0.5 for p in repeats),
          "No autonomous keepalive beyond 500 ms")
    check(7 <= len(repeats) <= 13 and all((p.source, p.slot, p.low, p.high)
          == (1, 0, 0x2345, 0xBCDE) for p in repeats),
          f"Keepalive changed/flooded state: count={len(repeats)}, first={repeats[:4]}")
    # Discard one out of three actual datagrams at the consumer. The remaining
    # arrivals must preserve a positive sequence delta and overlapping leases.
    surviving = [first] + [p for i, p in enumerate(repeats) if i % 3 != 1]
    check(len(surviving) < len(repeats) + 1, "Packet-loss fixture discarded nothing")
    for previous, packet in zip(surviving, surviving[1:]):
        delta = (packet.sequence - previous.sequence) & 0xFFFFFFFF
        check(0 < delta < 0x80000000 and
              (packet.received_at - previous.received_at) * 1000 <= previous.duration,
              "Losing a renewal broke sequence order or allowed the previous lease to expire")
    set_motors(dll, capture, 0, 0)
    capture.quiet(0.7, allow_zero=True)
    passed("One XInput SetState sustains >3 leases; dropping every third renewal preserves coverage")

    test_rapid_xinput(dll, snapshot, capture)

    set_motors(dll, capture, 20000, 50000)
    snapshot.publish(connected=0)
    capture.expect(0, 0)
    capture.quiet(0.6, allow_zero=True)
    snapshot.publish()
    read_state(dll, INITIAL, 0x9129)
    capture.quiet(0.1, allow_zero=True)
    passed("Controller detach cancels active motors; reconnect does not replay old state")

    set_motors(dll, capture, 23000, 51000)
    before = struct.unpack_from("<I", snapshot.view, 64)[0]
    struct.pack_into("<I", snapshot.view, 64, before | 1)
    capture.quiet(0.8, source=1)
    struct.pack_into("<I", snapshot.view, 64, (before + 2) & 0xFFFFFFFF)
    capture.expect(23000, 51000)
    capture.observe(0.6, {1: (23000, 51000)}, require=(1,))
    set_motors(dll, capture, 0, 0)
    passed("XInput BUSY across a renewal preserves desired state and resumes without another API call")

    set_motors(dll, capture, 27000, 49000)
    before = struct.unpack_from("<I", snapshot.view, 64)[0]
    struct.pack_into("<I", snapshot.view, 64, before | 1)
    struct.pack_into("<I", snapshot.view, 8, 1)
    try:
        read_state(dll, INITIAL, 0x9129)
        capture.quiet(0.8, source=1)
    finally:
        struct.pack_into("<I", snapshot.view, 8, 3)
        struct.pack_into("<I", snapshot.view, 64, (before + 2) & 0xFFFFFFFF)
    capture.expect(27000, 49000)
    set_motors(dll, capture, 0, 0)
    passed("Uncommitted disabled flag under BUSY never clears desired XInput motors")

    struct.pack_into("<I", snapshot.view, 64, 0xFFFFFFFE)
    wrapped = (123, 0x2000, 11, 12, -111, 222, -333, 444)
    snapshot.publish(wrapped)
    check(struct.unpack_from("<I", snapshot.view, 64)[0] == 0, "Snapshot fixture failed to wrap")
    read_state(dll, wrapped, 0x2000)
    snapshot.publish()
    passed("Actual snapshot seqlock fffffffe -> 0 commits a complete new input state")

    set_motors(dll, capture, 18000, 42000)
    snapshot.publish(connected=0)
    status(dll.XInputSetState(0, ct.byref(Motors(0, 0))), DISCONNECTED,
           "Zero SetState during brief disconnect")
    snapshot.publish()
    capture.expect(0, 0, previous=((18000, 42000),))
    capture.quiet(0.65, allow_zero=True)
    passed("Zero SetState cancels old rumble during brief disconnect even when API returns DISCONNECTED")

    set_motors(dll, capture, 18000, 42000)
    snapshot.publish(connected=0)
    status(dll.XInputGetState(0, ct.byref(State())), DISCONNECTED, "API-confirmed brief disconnect")
    snapshot.publish()
    capture.expect(0, 0, previous=((18000, 42000),))
    read_state(dll, INITIAL, 0x9129)
    enable_xinput(dll, capture, True)
    enable_xinput(dll, capture, False)
    enable_xinput(dll, capture, True)
    capture.quiet(0.65, allow_zero=True)
    passed("API-confirmed disconnect clears saved request; Enable(TRUE) and toggle cannot resurrect it")

    set_motors(dll, capture, 18000, 42000)
    before = struct.unpack_from("<I", snapshot.view, 64)[0]
    struct.pack_into("<I", snapshot.view, 64, before | 1)
    try:
        status(dll.XInputSetState(0, ct.byref(Motors(24000, 46000))), SUCCESS, "BUSY first start")
        status(dll.XInputSetState(0, ct.byref(Motors(0, 0))), SUCCESS, "BUSY zero")
        status(dll.XInputSetState(0, ct.byref(Motors(31000, 52000))), SUCCESS, "BUSY latest start")
        capture.expect(0, 0, previous=((18000, 42000),))
        capture.quiet(0.03, source=1, allow_zero=True)
    finally:
        struct.pack_into("<I", snapshot.view, 64, (before + 2) & 0xFFFFFFFF)
    committed_at = time.monotonic()
    capture.record("busy_latest_committed")
    capture.expect(31000, 52000, timeout=0.2, previous=((0, 0),))
    capture.record("busy_latest_arrived", elapsed_ms=round((time.monotonic() - committed_at) * 1000, 3))
    capture.observe(0.65, {1: (31000, 52000)}, require=(1,))
    set_motors(dll, capture, 0, 0)
    passed("BUSY start-zero-start sends only latest state promptly after commit, before old heartbeat")


def ordered_transitions(capture, source, expected, label):
    actual = []
    for packet in capture.collect(0.12):
        if packet.kind != 2 or packet.source != source:
            continue
        state = (packet.low, packet.high)
        if not actual and state == (0, 0):
            continue
        if not actual or actual[-1] != state:
            actual.append(state)
    check(actual == expected, f"{label}: transitions {actual}, expected {expected}")


def test_rapid_xinput(dll, snapshot, capture):
    for delay_ms in (1, 5, 16, 50):
        expected = []
        called_at = []
        capture.quiet(0.02, allow_zero=True)
        for _ in range(6):
            for low, high in ((23000, 51000), (0, 0), (23000, 51000),
                              (23000, 0), (0, 51000), (0, 0)):
                expected.append((low, high))
                called_at.append(time.monotonic())
                status(dll.XInputSetState(0, ct.byref(Motors(low, high))), SUCCESS,
                       "Rapid XInputSetState")
                time.sleep(delay_ms / 1000)
        ordered_transitions(capture, 1, expected, f"XInput {delay_ms} ms")
        record_cadence(capture, "XInputSetState", delay_ms, called_at)
        passed(f"XInput {delay_ms} ms: 6 start-zero-start cycles and either motor becoming zero")


def record_cadence(capture, api, requested_ms, called_at):
    gaps = [(b - a) * 1000 for a, b in zip(called_at, called_at[1:])]
    capture.record("rapid_api_cadence", api=api, requested_ms=requested_ms, calls=len(called_at),
                   min_ms=round(min(gaps), 3), max_ms=round(max(gaps), 3),
                   mean_ms=round(sum(gaps) / len(gaps), 3))


class DiInstance(ct.Structure):
    _fields_ = [("size", U32), ("instance", Guid), ("product", Guid), ("type", U32),
                ("instance_name", ct.c_char * 260), ("product_name", ct.c_char * 260),
                ("ff_driver", Guid), ("usage_page", U16), ("usage", U16)]


class DiCaps(ct.Structure):
    _fields_ = [(name, U32) for name in (
        "size", "flags", "type", "axes", "buttons", "povs", "sample_period",
        "time_resolution", "firmware", "hardware", "driver_version")]


class DiObjectFormat(ct.Structure):
    _fields_ = [("guid", ct.POINTER(Guid)), ("offset", U32), ("type", U32), ("flags", U32)]


class DiFormat(ct.Structure):
    _fields_ = [("size", U32), ("object_size", U32), ("flags", U32),
                ("data_size", U32), ("object_count", U32), ("objects", ct.POINTER(DiObjectFormat))]


class DiEffect(ct.Structure):
    _fields_ = [(name, U32) for name in (
        "size", "flags", "duration", "sample_period", "gain", "trigger", "repeat", "axis_count")]
    _fields_ += [("axes", ct.POINTER(U32)), ("direction", ct.POINTER(I32)), ("envelope", PTR),
                  ("specific_size", U32), ("specific", PTR), ("start_delay", U32)]


class DiPeriodic(ct.Structure):
    _fields_ = [("magnitude", U32), ("offset", I32), ("phase", U32), ("period", U32)]


class DiEnvelope(ct.Structure):
    _fields_ = [(name, U32) for name in ("size", "attack_level", "attack_us", "fade_level", "fade_us")]


class DiProperty(ct.Structure):
    _fields_ = [(name, U32) for name in ("size", "header_size", "object", "how", "value")]


def com_call(obj, index, result, types=(), *args):
    check(bool(obj.value), f"COM slot {index}: NULL interface")
    table = ct.cast(obj, ct.POINTER(ct.POINTER(PTR))).contents
    function = ct.WINFUNCTYPE(result, PTR, *types)(table[index])
    return function(obj, *args)


def hresult(actual, operation):
    check(actual >= 0, f"{operation}: HRESULT 0x{actual & 0xffffffff:08x}")


class ForceEffect:
    """Public IDirectInputEffect ABI, using X/Y offsets in the chosen format."""

    def __init__(self, session, guid, specific, duration=0xFFFFFFFF, gain=10000,
                 start_delay=0, sample_period=0, envelope=None):
        self.pointer = PTR()
        self.label = session.label
        effect_guid = Guid.parse(guid)
        axes, direction = (U32 * 2)(0, 4), (I32 * 2)(10000, 0)
        params = DiEffect()
        # Public SDK OBJECTOFFSETS | CARTESIAN. Expected motor values below use
        # closed-form full-cycle RMS, independent of the native tick integrator.
        params.size, params.flags, params.duration = ct.sizeof(params), 0x12, duration
        params.gain, params.trigger, params.axis_count = gain, 0xFFFFFFFF, 2
        params.start_delay, params.sample_period = start_delay, sample_period
        params.axes, params.direction = axes, direction
        params.specific_size = ct.sizeof(specific)
        params.specific = ct.cast(ct.byref(specific), PTR)
        if envelope is not None:
            params.envelope = ct.cast(ct.byref(envelope), PTR)
        self.params, self.specific = params, specific
        self.buffers = (params, axes, direction, specific, envelope)
        hresult(com_call(session.device, 18, I32,
                         (ct.POINTER(Guid), ct.POINTER(DiEffect), ct.POINTER(PTR), PTR),
                          ct.byref(effect_guid), ct.byref(params), ct.byref(self.pointer), None),
                 f"{self.label} CreateEffect")
        session.effects.append(self)

    def download(self):
        hresult(com_call(self.pointer, 10, I32), f"{self.label} Download")

    def start(self, iterations=1, flags=0):
        hresult(com_call(self.pointer, 7, I32, (U32, U32), iterations, flags), f"{self.label} Start")

    def playing(self):
        value = U32()
        hresult(com_call(self.pointer, 9, I32, (ct.POINTER(U32),), ct.byref(value)),
                f"{self.label} GetEffectStatus")
        return bool(value.value & 1)

    def change(self, flags):
        hresult(com_call(self.pointer, 6, I32, (ct.POINTER(DiEffect), U32),
                         ct.byref(self.params), flags), f"{self.label} SetParameters")

    def stop(self):
        hresult(com_call(self.pointer, 8, I32), f"{self.label} Stop")

    def unload(self):
        hresult(com_call(self.pointer, 11, I32), f"{self.label} Unload")

    def close(self):
        if self.pointer.value:
            com_call(self.pointer, 2, U32)
            self.pointer = PTR()


class ConstantForce(ForceEffect):
    def __init__(self, session, magnitude, **options):
        super().__init__(session, "13541c20-8e33-11d0-9ad0-00a0c9a06e35", I32(magnitude), **options)


class DirectInputSession:
    def __init__(self, dll, kernel, legacy=False):
        self.label = "dinput.dll/DI7" if legacy else "dinput8.dll/DI8"
        self.root, self.device, self.effects = PTR(), PTR(), []
        try:
            self.open(dll, kernel, legacy)
        except BaseException:
            self.close()
            raise

    def open(self, dll, kernel, legacy):
        check((ct.sizeof(Guid), ct.sizeof(DiInstance), ct.sizeof(DiCaps),
               ct.sizeof(DiObjectFormat), ct.sizeof(DiFormat), ct.sizeof(DiEffect))
              == (16, 580, 44, 24, 32, 80), "Wrong ctypes DirectInput x64 ABI sizes")
        # Windows SDK IIDs: legacy DI7 is requested explicitly so CreateEffect
        # is called on Device7, not beyond the older Device1 vtable contract.
        iid = Guid.parse("9a4cb684-236d-11d3-8e9d-00c04f6844ae" if legacy
                         else "bf798030-483a-4da2-aa99-5d64ed369700")
        create = dll.DirectInputCreateEx if legacy else dll.DirectInput8Create
        create.argtypes = [PTR, U32, ct.POINTER(Guid), ct.POINTER(PTR), PTR]
        create.restype = I32
        hresult(create(kernel.GetModuleHandleW(None), 0x0700 if legacy else 0x0800,
                       ct.byref(iid), ct.byref(self.root), None), f"{self.label} create root")
        own = Guid.parse("8b629074-8575-4f13-9188-246ea5da1101")
        callback_type = ct.WINFUNCTYPE(I32, ct.POINTER(DiInstance), PTR)
        found = []

        @callback_type
        def enumerate_device(instance, _context):
            info = instance.contents
            found.append((bytes(info.instance), bytes(info.instance_name)))
            return 1

        # DI8 GAMECTRL and legacy JOYSTICK both have SDK value 4. The FFB
        # filter must expose exactly our virtual pad, not real host hardware.
        hresult(com_call(self.root, 4, I32, (U32, callback_type, PTR, U32),
                         4, enumerate_device, None, 0x101), f"{self.label} EnumDevices")
        check(len(found) == 1 and found[0][0] == bytes(own) and b"CMOD" in found[0][1],
              f"{self.label} did not enumerate exactly its own joystick: {found}")
        if legacy:
            device_iid = Guid.parse("57d7c6bc-2356-11d3-8e9d-00c04f6844ae")
            hresult(com_call(self.root, 9, I32,
                             (ct.POINTER(Guid), ct.POINTER(Guid), ct.POINTER(PTR), PTR),
                             ct.byref(own), ct.byref(device_iid), ct.byref(self.device), None),
                    "DI7 CreateDeviceEx(Device7A)")
        else:
            hresult(com_call(self.root, 3, I32, (ct.POINTER(Guid), ct.POINTER(PTR), PTR),
                             ct.byref(own), ct.byref(self.device), None), "DI8 CreateDevice")
        caps = DiCaps()
        caps.size = ct.sizeof(caps)
        hresult(com_call(self.device, 3, I32, (ct.POINTER(DiCaps),), ct.byref(caps)),
                f"{self.label} GetCapabilities")
        check(caps.flags & 0x101 == 0x101 and (caps.axes, caps.buttons, caps.povs) == (6, 12, 1),
              f"{self.label} must expose attached FFB pad with 6 axes/12 buttons/1 POV")
        passed(f"{self.label}: enumerate own GUID, create device, exact FFB capabilities")

        x_guid = Guid.parse("a36d02e0-c9f3-11cf-bfc7-444553540000")
        y_guid = Guid.parse("a36d02e1-c9f3-11cf-bfc7-444553540000")
        objects = (DiObjectFormat * 2)(
            DiObjectFormat(ct.pointer(x_guid), 0, 0x0002, 0x100),
            DiObjectFormat(ct.pointer(y_guid), 4, 0x0102, 0x100))
        data_format = DiFormat(ct.sizeof(DiFormat), ct.sizeof(DiObjectFormat), 1, 8, 2, objects)
        hresult(com_call(self.device, 11, I32, (ct.POINTER(DiFormat),), ct.byref(data_format)),
                f"{self.label} SetDataFormat")
        # Exclusive background joystick access needs no foreground-window changes.
        hresult(com_call(self.device, 13, I32, (PTR, U32), None, 0x09), f"{self.label} cooperative level")
        hresult(com_call(self.device, 7, I32), f"{self.label} Acquire")

    def check_axes(self, snapshot):
        axes = (I32 * 2)()
        snapshot.publish((101, 0, 0, 0, 32767, -32768, 0, 0))
        hresult(com_call(self.device, 9, I32, (U32, PTR), ct.sizeof(axes), ct.byref(axes)),
                f"{self.label} GetDeviceState")
        check(tuple(axes) == (65535, 65535), f"{self.label} right/down axes: {tuple(axes)}")
        snapshot.publish()
        hresult(com_call(self.device, 9, I32, (U32, PTR), ct.sizeof(axes), ct.byref(axes)),
                f"{self.label} GetDeviceState")
        check(tuple(axes) == (0, 0), f"{self.label} left/up axes: {tuple(axes)}")
        passed(f"{self.label}: SDK X/Y format, real state endpoints and Y direction")

    def command(self, value):
        hresult(com_call(self.device, 22, I32, (U32,), value), f"{self.label} FFCommand({value})")

    def gain(self, value):
        prop = DiProperty(ct.sizeof(DiProperty), 16, 0, 0, value)
        hresult(com_call(self.device, 6, I32, (PTR, ct.POINTER(DiProperty)), PTR(7), ct.byref(prop)),
                f"{self.label} DIPROP_FFGAIN")

    def acquire(self):
        hresult(com_call(self.device, 7, I32), f"{self.label} Acquire")

    def close(self):
        for effect in reversed(self.effects):
            effect.close()
        if self.device.value:
            com_call(self.device, 8, I32)
            com_call(self.device, 2, U32)
            self.device = PTR()
        if self.root.value:
            com_call(self.root, 2, U32)
            self.root = PTR()

    def __enter__(self):
        return self

    def __exit__(self, *_error):
        self.close()


def test_multiple_dlls(xinput, dll_directory, snapshot, capture, kernel):
    zero = (0, 0)
    alias = load_own_dll(dll_directory / "xinput1_3.dll", kernel)
    check(alias._handle != xinput._handle, "Second XInput alias reused the first DLL module")
    bind_xinput(alias)
    read_state(alias, INITIAL, 0x9129)
    capture.quiet(0.05, allow_zero=True)
    passed("Second XInput DLL attaches without a second HELLO, sender or sequence reset")
    set_motors(xinput, capture, 11111, 22222)
    set_motors(alias, capture, 54321, 12345, previous=((11111, 22222),))
    capture.observe(0.65, {1: (54321, 12345)}, require=(1,))
    set_motors(xinput, capture, 0, 0, previous=((54321, 12345),))
    capture.quiet(0.65, allow_zero=True)
    passed("XInput aliases share one desired motor state; stop from the first cancels the second")

    set_motors(xinput, capture, 11000, 22000)
    set_motors(alias, capture, 33000, 44000, previous=((11000, 22000),))
    enable_xinput(xinput, capture, False)
    capture.expect(0, 0, previous=((33000, 44000),))
    enable_xinput(xinput, capture, True)
    capture.expect(33000, 44000, previous=(zero,))
    capture.observe(0.65, {1: (33000, 44000)}, require=(1,))
    passed("Enable via first alias restores latest request from second alias, not its older local request")

    enable_xinput(xinput, capture, False)
    capture.expect(0, 0, previous=((33000, 44000),))
    neutral = (INITIAL[0], 0, 0, 0, 0, 0, 0, 0)
    read_state(xinput, neutral, 0)
    read_state(alias, neutral, 0)
    status(alias.XInputSetState(0, ct.byref(Motors(29000, 57000))), SUCCESS, "Disabled alias SetState")
    capture.quiet(0.12, allow_zero=True)
    enable_xinput(alias, capture, True)
    capture.expect(29000, 57000, previous=(zero,))
    read_state(xinput, INITIAL, 0x9129)
    read_state(alias, INITIAL, 0x9129)
    capture.observe(0.65, {1: (29000, 57000)}, require=(1,))
    passed("Enable is common to aliases; both inputs neutral while disabled; newest disabled request restores")

    enable_xinput(alias, capture, False)
    capture.expect(0, 0, previous=((29000, 57000),))
    status(xinput.XInputSetState(0, ct.byref(Motors(0, 0))), SUCCESS, "Disabled zero clears saved request")
    capture.expect(0, 0)
    enable_xinput(xinput, capture, True)
    capture.quiet(0.65, allow_zero=True)
    passed("Zero during shared Enable(FALSE) cancels saved alias request before Enable(TRUE)")

    dinput8 = load_own_dll(dll_directory / "dinput8.dll", kernel)
    with DirectInputSession(dinput8, kernel) as di8:
        di8.check_axes(snapshot)
        capture.quiet(0.05, allow_zero=True)
        full = ConstantForce(di8, 10000)
        capture.quiet(0.1, allow_zero=True)
        full.download()
        capture.quiet(0.15, allow_zero=True)
        passed("DI8 ConstantForce CreateEffect/Download never activate motors")
        full.start()
        capture.expect(49151, 16384, source=2, previous=(zero,), other_states={1: zero})
        passed("DI8 ConstantForce Start -> exact source=2 motor mapping (49151,16384)")
        full.stop()
        capture.expect(0, 0, source=2, previous=((49151, 16384),), other_states={1: zero})
        full.unload()
        full.close()
        capture.quiet(0.65, allow_zero=True)
        passed("DI8 Stop/Unload/Release produce zero with no positive renewal")

        first = ConstantForce(di8, 3000)
        first.download()
        capture.quiet(0.1, allow_zero=True)
        legacy = load_own_dll(dll_directory / "dinput.dll", kernel)
        check(legacy._handle != dinput8._handle, "Legacy DirectInput reused the DI8 DLL module")
        with DirectInputSession(legacy, kernel, legacy=True) as di7:
            di7.check_axes(snapshot)
            second = ConstantForce(di7, 4000)
            capture.quiet(0.1, allow_zero=True)
            second.download()
            capture.quiet(0.15, allow_zero=True)
            passed("Legacy DI7 ConstantForce CreateEffect/Download never activate motors")

            # Independent numeric oracle: constant force maps 75%/25% to the
            # motors, rounded to u16. Magnitudes 3000 and 4000 have RSS amplitude
            # 5000 (3-4-5), giving these fixed expected wire values.
            a, b, combined = (14745, 4915), (19661, 6554), (24576, 8192)
            requested = (12000, 45000)
            set_motors(xinput, capture, *requested, previous=(zero,), other_states={2: zero})
            first.start()
            capture.expect(*a, source=2, previous=(zero,), other_states={1: requested})
            capture.observe(0.7, {1: requested, 2: a}, require=(1, 2))
            passed("Concurrent XInput + DI8 requests renew independently without cross-source zero")

            set_motors(alias, capture, 0, 0, previous=(requested,), other_states={2: a})
            capture.observe(0.7, {1: zero, 2: a}, require=(2,))
            passed("XInput zero leaves the active DirectInput request and renewal unchanged")
            requested = (22222, 55555)
            set_motors(alias, capture, *requested, previous=(zero,), other_states={2: a})
            first.stop()
            capture.expect(0, 0, source=2, previous=(a,), other_states={1: requested})
            capture.observe(0.7, {1: requested, 2: zero}, require=(1,))
            passed("DirectInput zero leaves the active XInput request and renewal unchanged")

            first.start()
            capture.expect(*a, source=2, previous=(zero,), other_states={1: requested})
            second.start()
            capture.expect(*combined, source=2, previous=(a,), other_states={1: requested})
            capture.observe(0.7, {1: requested, 2: combined}, require=(1, 2))
            passed("Effects from DI8 + legacy DI7 sum to exact energy-mixed motors (24576,8192)")
            first.stop()
            capture.expect(*b, source=2, previous=(combined,), other_states={1: requested})
            capture.observe(0.7, {1: requested, 2: b}, require=(1, 2))
            passed("Stopping DI8 leaves exact legacy DI7 motors (19661,6554), with no transient zero")
            first.start()
            capture.expect(*combined, source=2, previous=(b,), other_states={1: requested})
            second.stop()
            capture.expect(*a, source=2, previous=(combined,), other_states={1: requested})
            capture.observe(0.7, {1: requested, 2: a}, require=(1, 2))
            passed("Stopping legacy DI7 leaves exact DI8 motors (14745,4915), with no transient zero")
        capture.observe(0.7, {1: requested, 2: a}, require=(1, 2))
        passed("Releasing legacy DI7 effect/device/root preserves live DI8 and XInput requests")
        first.stop()
        capture.expect(0, 0, source=2, previous=(a,), other_states={1: requested})
    capture.observe(0.7, {1: requested, 2: zero}, require=(1,))
    passed("Releasing the remaining DI8 objects preserves the live XInput request")
    set_motors(xinput, capture, 0, 0, previous=(requested,), other_states={2: zero})
    capture.quiet(0.7, allow_zero=True)
    check(capture.hello_count == 1 and capture.sources == {1, 2}, "Missing shared four-DLL transport coverage")
    passed(f"Four DLLs: one UDP sender {capture.sender}, one HELLO and global monotonic sequence "
           f"through {capture.sequence} ({capture.packet_count} packets)")


def motor_pair(amplitude, high_share=0.25):
    return tuple(int(amplitude * share * 65535 + 0.5) for share in (1 - high_share, high_share))


def test_directinput_effects(dll_directory, snapshot, capture, kernel):
    """SDK API calls against real DI8 PE, with independent waveform oracles."""
    zero = (0, 0)
    dll = load_own_dll(dll_directory / "dinput8.dll", kernel)
    with DirectInputSession(dll, kernel) as session:
        capture.quiet(0.03, allow_zero=True)
        effect = ConstantForce(session, 4000)
        expected = (19661, 6554)
        for delay_ms in (1, 5, 16, 50):
            capture.quiet(0.02, allow_zero=True)
            transitions = []
            called_at = []
            for _ in range(6):
                called_at.append(time.monotonic())
                effect.start()
                transitions.append(expected)
                time.sleep(delay_ms / 1000)
                called_at.append(time.monotonic())
                effect.stop()
                transitions.append(zero)
                time.sleep(delay_ms / 1000)
                called_at.append(time.monotonic())
                effect.start()
                transitions.append(expected)
                time.sleep(delay_ms / 1000)
                called_at.append(time.monotonic())
                effect.stop()
                transitions.append(zero)
                time.sleep(delay_ms / 1000)
            ordered_transitions(capture, 2, transitions, f"DirectInput {delay_ms} ms")
            record_cadence(capture, "DirectInput Start/Stop", delay_ms, called_at)
            check(not effect.playing(), "Stopped rapid effect still reports PLAYING")
            passed(f"DirectInput {delay_ms} ms: 6 Start-Stop-Start cycles preserve every UDP transition")

        effect.start()
        capture.expect(*expected, source=2)
        capture.observe(4.8, {1: zero, 2: expected}, require=(2,))
        effect.stop()
        capture.expect(0, 0, source=2)
        capture.quiet(0.55, allow_zero=True)
        passed("Infinite DI effect sustains >3 leases without another API call; Stop cancels heartbeat")

        finite = ConstantForce(session, 4000, duration=160000)
        finite.start(iterations=3)
        capture.expect(*expected, source=2)
        packets = capture.collect(0.27)
        check(not any(p.kind == 2 and p.source == 2 and (p.low, p.high) == zero for p in packets),
              "Three-iteration finite effect expired before its second iteration")
        check(finite.playing(), "Finite effect stopped before all iterations")
        capture.expect(0, 0, source=2, timeout=0.5)
        check(not finite.playing(), "Finite effect did not expire naturally")
        finite.start()
        capture.expect(*expected, source=2)
        capture.expect(0, 0, source=2, timeout=0.5)
        passed("Finite DI iterations expire naturally; Start after expiry restarts a complete effect")

        finite.start(iterations=0xFFFFFFFF)
        capture.expect(*expected, source=2)
        capture.observe(0.6, {1: zero, 2: expected}, require=(2,))
        finite.stop()
        capture.expect(0, 0, source=2)
        passed("Finite-duration DI with INFINITE iteration count repeats until explicit Stop")

        delayed = ConstantForce(session, 4000, duration=70000, start_delay=220000)
        delayed.start()
        capture.quiet(0.12, allow_zero=True)
        capture.expect(*expected, source=2, timeout=0.4)
        capture.expect(0, 0, source=2, timeout=0.3)
        delayed.start()
        delayed.stop()
        capture.quiet(0.35, allow_zero=True)
        delayed.close()
        passed("DI start delay is silent, runs then expires; Stop during delay prevents later restart")

        paused = ConstantForce(session, 4000, duration=600000)
        paused.start()
        capture.expect(*expected, source=2)
        session.command(4)  # DISFFC_PAUSE
        capture.expect(0, 0, source=2)
        capture.quiet(0.7, allow_zero=True)
        check(paused.playing(), "Pause consumed the finite effect's remaining duration")
        session.command(8)  # DISFFC_CONTINUE
        capture.expect(*expected, source=2)
        capture.quiet(0.12, allow_zero=False)
        capture.expect(0, 0, source=2, timeout=0.7)
        check(not paused.playing(), "Continued finite effect failed to expire")
        passed("DI Pause freezes finite playback longer than its duration; Continue resumes remaining time")

        session.command(4)
        paused.start()
        capture.quiet(0.08, allow_zero=True)
        session.command(8)
        capture.expect(*expected, source=2)
        paused.stop()
        capture.expect(0, 0, source=2)
        paused.close()
        passed("DI Start while paused stays silent and starts at Continue")

        effect.start()
        capture.expect(*expected, source=2)
        effect.params.gain = 5000
        effect.change(4)  # DIEP_GAIN, update playing effect without another Start.
        capture.expect(*motor_pair(0.2), source=2)
        effect.params.gain = 0
        effect.change(4)
        capture.expect(0, 0, source=2)
        capture.quiet(0.1, allow_zero=True)
        check(effect.playing(), "Zero effect gain destroyed playback state")
        effect.params.gain = 10000
        effect.change(4)
        capture.expect(*expected, source=2)
        session.gain(5000)
        capture.expect(*motor_pair(0.2), source=2)
        session.gain(0)
        capture.expect(0, 0, source=2)
        check(effect.playing(), "Zero device gain destroyed playback state")
        session.gain(10000)
        capture.expect(*expected, source=2)
        passed("DI effect and device gain: full -> half -> zero -> full resumes without Start")

        effect.specific.value = 0
        effect.change(0x100 | 0x40000000)  # TYPESPECIFICPARAMS | NORESTART
        capture.expect(0, 0, source=2)
        effect.specific.value = 4000
        effect.change(0x100 | 0x40000000)
        capture.expect(*expected, source=2)
        passed("DI dynamic magnitude zero -> positive with NORESTART resumes a playing effect")

        session.command(0x20)  # ACTUATORSOFF: suppress output, keep playback time.
        capture.expect(0, 0, source=2)
        check(effect.playing(), "Actuators off destroyed playback state")
        session.command(0x10)
        capture.expect(*expected, source=2)
        session.command(2)  # STOPALL does not unload effects.
        capture.expect(0, 0, source=2)
        check(not effect.playing(), "STOPALL left effect playing")
        effect.start(flags=0x80000000)
        capture.expect(*expected, source=2)
        session.command(1)  # RESET unloads all.
        capture.expect(0, 0, source=2)
        result = com_call(effect.pointer, 7, I32, (U32, U32), 1, 0x80000000)
        check(result & 0xFFFFFFFF == 0x80040203, "RESET did not unload the effect")
        effect.start()
        capture.expect(*expected, source=2)
        effect.stop()
        capture.expect(0, 0, source=2)
        passed("DI actuators off/on, STOPALL/NODOWNLOAD restart, RESET/unload and fresh Start")

        base = ConstantForce(session, 3000)
        overlay = ConstantForce(session, 4000, duration=250000)
        base.start()
        capture.expect(14745, 4915, source=2)
        overlay.start()
        capture.expect(24576, 8192, source=2, previous=((14745, 4915),))
        capture.expect(14745, 4915, source=2, previous=((24576, 8192),), timeout=0.6)
        check(not overlay.playing() and base.playing(), "Overlay expiry destroyed the infinite base effect")
        overlay.start(flags=1)  # DIES_SOLO stops only this device's other effects.
        capture.expect(*expected, source=2, previous=((14745, 4915),))
        check(not base.playing() and overlay.playing(), "DIES_SOLO did not stop the previous base effect")
        capture.expect(0, 0, source=2, timeout=0.6)
        base.close()
        overlay.close()
        passed("DI finite overlay expires to the infinite base without zero; SOLO replaces device effects")

        # For a 10 ms period the native 10 ms integration window always covers
        # a full cycle. Closed-form RMS is sqrt(offset^2 + magnitude^2 * c),
        # c=1/2 for sine, 1 for square, 1/3 for triangle and either sawtooth.
        for guid_id, label, coefficient in ((0x22, "Square", 1), (0x23, "Sine", 0.5),
                                             (0x24, "Triangle", 1 / 3),
                                             (0x25, "SawtoothUp", 1 / 3),
                                             (0x26, "SawtoothDown", 1 / 3)):
            periodic = ForceEffect(session, f"13541c{guid_id:02x}-8e33-11d0-9ad0-00a0c9a06e35",
                                   DiPeriodic(6000, -1000, 9000, 10000))
            wanted = motor_pair(math.sqrt(0.1 ** 2 + 0.6 ** 2 * coefficient), 0.85)
            periodic.start()
            packet = capture.expect(*wanted, source=2, previous=(zero,))
            capture.observe(0.12, {1: zero, 2: wanted})
            check(periodic.playing(), f"{label} unexpectedly expired")
            periodic.stop()
            capture.expect(0, 0, source=2)
            periodic.start()
            capture.expect(*wanted, source=2, previous=(zero,))
            periodic.stop()
            capture.expect(0, 0, source=2)
            periodic.close()
            passed(f"DI {label}: exact full-cycle RMS {wanted}, phase/offset and Stop/Start")

        finite_sine = ForceEffect(session, "13541c23-8e33-11d0-9ad0-00a0c9a06e35",
                                  DiPeriodic(7000, 0, 9000, 100000), duration=500000)
        finite_sine.start()
        values = [p for p in capture.collect(0.7) if p.kind == 2 and p.source == 2]
        positive = [p for p in values if p.low or p.high]
        check(len({p.low for p in positive}) >= 3 and
              all(p.low > p.high for p in positive) and
              (values[-1].low, values[-1].high) == zero and not finite_sine.playing(),
              "Finite 100 ms sine lost phase variation, heavy motor balance or natural expiry")
        finite_sine.close()
        passed("DI finite low-frequency Sine varies across ticks, favors heavy motor and expires to zero")

        ramp = ForceEffect(session, "13541c21-8e33-11d0-9ad0-00a0c9a06e35",
                           (I32 * 2)(0, 8000), duration=500000)
        ramp.start()
        values = [p for p in capture.collect(0.65) if p.kind == 2 and p.source == 2]
        positive = [p.low for p in values if p.low or p.high]
        check(len(set(positive)) >= 6 and positive[-1] > 30000,
              "DI ramp failed to grow across the finite duration")
        check(positive == sorted(positive) and (values[-1].low, values[-1].high) == zero,
              "DI ramp was nonmonotonic or failed to stop")
        check(not ramp.playing(), "Finite ramp still reports PLAYING")
        ramp.close()
        passed("DI RampForce rises monotonically over finite duration and expires to exact zero")

        envelope = DiEnvelope(20, 0, 120000, 0, 120000)
        enveloped = ConstantForce(session, 8000, duration=450000, envelope=envelope)
        enveloped.start()
        values = [p for p in capture.collect(0.6) if p.kind == 2 and p.source == 2]
        low = [p.low for p in values]
        check(low and max(low) == 39321 and low[-1] == 0 and
              any(0 < value < 39321 for value in low[:len(low) // 2]) and
              any(0 < value < 39321 for value in low[len(low) // 2:]),
              "DI envelope lost attack/fade or natural stop")
        enveloped.close()
        passed("DI envelope has intermediate attack/fade levels, exact nominal and natural zero")

        # BUSY is publication contention. It must neither unacquire DI nor
        # destroy a playing effect, even while the bridge skips a heartbeat.
        effect.start()
        capture.expect(*expected, source=2)
        before = struct.unpack_from("<I", snapshot.view, 64)[0]
        struct.pack_into("<I", snapshot.view, 64, before | 1)
        capture.quiet(0.8, source=2)
        check(effect.playing(), "DI BUSY publication destroyed playback")
        struct.pack_into("<I", snapshot.view, 64, (before + 2) & 0xFFFFFFFF)
        capture.expect(*expected, source=2)
        passed("DI BUSY across a renewal preserves acquisition/playback and resumes automatically")

        before = struct.unpack_from("<I", snapshot.view, 64)[0]
        struct.pack_into("<I", snapshot.view, 64, before | 1)
        struct.pack_into("<I", snapshot.view, 8, 1)
        try:
            capture.quiet(0.8, source=2)
            check(effect.playing(), "Uncommitted disabled flag destroyed DI playback")
        finally:
            struct.pack_into("<I", snapshot.view, 8, 3)
            struct.pack_into("<I", snapshot.view, 64, (before + 2) & 0xFFFFFFFF)
        capture.expect(*expected, source=2)
        passed("Uncommitted disabled flag under BUSY never clears desired DI motors")

        snapshot.publish(connected=0)
        capture.expect(0, 0, source=2)
        check(not effect.playing(), "DI disconnect retained stale effect playback")
        snapshot.publish()
        session.acquire()
        capture.quiet(0.12, allow_zero=True)
        effect.start()
        capture.expect(*expected, source=2)
        effect.stop()
        capture.expect(0, 0, source=2)
        passed("DI disconnect unloads and stops; reconnect/acquire/Start restores rumble without stale replay")
    capture.quiet(0.1, allow_zero=True)


def test_sequence_wrap(xinput, probe_path, capture, kernel):
    capture.quiet(0.05, allow_zero=True)
    probe = load_own_dll(probe_path, kernel)
    probe.CmodTestSeedSequence.argtypes = [U32, U32]
    probe.CmodTestSeedSequence.restype = I32
    seed = 0xFFFFFFFC
    check(probe.CmodTestSeedSequence(capture.sequence, seed) == 1,
          "Test-only bridge probe could not seed an idle matching shared runtime")
    capture.sequence = seed
    capture.trace_resets.add(len(capture.trace))
    capture.record("test_only_sequence_seed", seed=seed)
    for index, motors in enumerate(((10000, 20000), (0, 0), (20000, 10000),
                                    (20000, 0), (0, 10000), (0, 0))):
        packet = set_motors(xinput, capture, *motors)
        check(packet.sequence == (seed + index + 1) & 0xFFFFFFFF,
              f"Actual XInput UDP sender did not wrap exactly: {packet.sequence}")
    passed("Actual XInput PE sender sequence fffffffd/fffffffe/ffffffff/0/1/2; exact motor transitions")


def test_send_faults(dll, capture):
    bind_xinput(dll)
    read_state(dll, INITIAL, 0x9129)
    capture.collect(0.05)
    dll.CmodFaultSendOnce.argtypes = [I32]
    dll.CmodFaultSendOnce.restype = None
    counter = getattr(dll, "CmodFaultSendCount", None)
    if counter is not None:
        counter.argtypes, counter.restype = [], U32
    for mode, label, wanted in ((1, "zero", (0, 0)), (2, "positive", (31000, 52000))):
        set_motors(dll, capture, 18000, 42000)
        previous_sequence = capture.sequence
        previous_count = counter() if counter is not None else None
        dll.CmodFaultSendOnce(mode)
        capture.record("local_send_fault_armed", mode=label)
        started_at = time.monotonic()
        status(dll.XInputSetState(0, ct.byref(Motors(*wanted))), SUCCESS, "Faulted SetState accepted")
        packet = capture.expect(*wanted, timeout=0.25, previous=((18000, 42000),))
        delta = (packet.sequence - previous_sequence) & 0xFFFFFFFF
        check(delta >= 2, "Fault fixture did not consume the failed send's sequence number")
        if counter is not None:
            check(counter() == previous_count + 1, "Fault fixture must fail exactly one matching sendto")
        capture.record("local_send_fault_recovered", mode=label,
                       elapsed_ms=round((time.monotonic() - started_at) * 1000, 3), sequence_gap=delta)
        if mode == 1:
            capture.quiet(0.65, allow_zero=True)
        else:
            capture.observe(0.65, {1: wanted}, require=(1,))
            set_motors(dll, capture, 0, 0)
        passed(f"Failed local sendto({label}) retries pending command before old heartbeat; no private state injection")


def run_native(dll_directory, work_directory, xinput_only=False, timing=False, sequence_probe=None,
               send_faults=False):
    kernel = ct.WinDLL("kernel32", use_last_error=True)
    kernel.GetModuleFileNameW.argtypes = [PTR, ct.c_wchar_p, U32]
    kernel.GetModuleFileNameW.restype = U32
    kernel.GetModuleHandleW.argtypes = [ct.c_wchar_p]
    kernel.GetModuleHandleW.restype = PTR
    kernel.GetProcAddress.argtypes = [PTR, PTR]
    kernel.GetProcAddress.restype = PTR
    kernel.SetErrorMode.argtypes = [U32]
    kernel.SetErrorMode.restype = U32
    kernel.SetErrorMode(0x0001 | 0x0002 | 0x8000)
    token = secrets.randbits(63) | (1 << 63)
    capture = Capture(token, timing=timing)
    # Include spaces and non-ASCII characters; this is a raw absolute DOS path,
    # not a Wine Z: translation or an Android path.
    snapshot_path = (work_directory / "pad snapshot тест.bin").resolve()
    snapshot = Snapshot(snapshot_path, token, capture.port)
    os.environ.update(CMOD_INPUT_FILE=str(snapshot_path), CMOD_INPUT_TOKEN=f"{token:016x}",
                      CMOD_INPUT_PORT=str(capture.port))
    try:
        xinput = load_own_dll(dll_directory / "xinput1_4.dll", kernel)
        if send_faults:
            test_send_faults(xinput, capture)
        else:
            test_xinput(xinput, snapshot, capture, kernel)
        if not xinput_only and not send_faults:
            test_multiple_dlls(xinput, dll_directory, snapshot, capture, kernel)
            test_directinput_effects(dll_directory, snapshot, capture, kernel)
        if sequence_probe is not None:
            test_sequence_wrap(xinput, sequence_probe, capture, kernel)

        snapshot.flags(0)
        status(xinput.XInputGetState(0, ct.byref(State())), DISCONNECTED, "Dead session flags")
        status(xinput.XInputSetState(0, ct.byref(Motors(10000, 10000))), DISCONNECTED,
               "Dead session SetState")
        restored = snapshot.flags(3)
        read_state(xinput, restored, 0x9129)
        snapshot.publish()
        capture.quiet(0.1, allow_zero=True)
        passed("Dead session flags reject input/rumble; restoring flags does not replay motors")

        set_motors(xinput, capture, 33333, 44444)
        snapshot.token(0)
        status(xinput.XInputGetState(0, ct.byref(State())), DISCONNECTED, "Dead snapshot token")
        status(xinput.XInputGetCapabilities(0, 0, ct.byref(Capabilities())), DISCONNECTED, "Dead token caps")
        status(xinput.XInputSetState(0, ct.byref(Motors(65535, 65535))), DISCONNECTED, "Dead token SetState")
        capture.expect(0, 0)
        capture.quiet(0.65, allow_zero=True)
        passed("Zeroed session token rejects API calls and cancels active motors")
        capture.save(work_directory / "native-packets.txt")
    except Exception:
        capture.record("failure_snapshot", flags=struct.unpack_from("<I", snapshot.view, 8)[0],
                       seqlock=struct.unpack_from("<I", snapshot.view, 64)[0],
                       connected=struct.unpack_from("<I", snapshot.view, 68)[0],
                       snapshot_token_matches=struct.unpack_from("<Q", snapshot.view, 16)[0] == token)
        capture.dump()
        raise
    finally:
        snapshot.flags(0)
        snapshot.close()
        capture.socket.close()


def check_pe64(path):
    check(path.is_file(), f"DLL missing; build first: {path}")
    with path.open("rb") as stream:
        header = stream.read(64)
        check(len(header) == 64 and header[:2] == b"MZ", f"Not a PE DLL: {path}")
        stream.seek(struct.unpack_from("<I", header, 60)[0])
        pe = stream.read(6)
    check(len(pe) == 6 and pe[:4] == b"PE\0\0" and struct.unpack_from("<H", pe, 4)[0] == 0x8664,
          f"DLL is not Windows x64: {path}")


JAVA_REPLAY = r"""
import com.winlator.cmod.inputcontrols.GameRumbleMixer;
import com.winlator.cmod.inputcontrols.GameRumbleProtocol;
import com.winlator.cmod.inputcontrols.GameRumbleProtocol.Packet;
import java.nio.file.*;
import java.util.*;

public class NativeRumbleReplay {
    record Arrival(long at, Packet packet, boolean reset) {}
    static int port;
    static ArrayList<Arrival> arrivals = new ArrayList<>();
    static void require(boolean condition, String text) {
        if (!condition) throw new AssertionError(text);
    }
    static void state(GameRumbleMixer mixer, long now, int low, int high) {
        var state = mixer.current(now);
        require(state.low == low && state.high == high,
                "Mixer motors " + state.low + "," + state.high + " expected " + low + "," + high);
    }
    static void accept(GameRumbleMixer mixer, Packet packet, long now) {
        require(mixer.accept(packet, port, now), "Rejected actual PE packet " + Integer.toUnsignedString(packet.sequence));
    }
    static boolean positive(Packet packet) { return packet.kind == 2 && (packet.low != 0 || packet.high != 0); }
    static void replay(boolean dropThird) {
        var mixer = new GameRumbleMixer();
        var latest = new HashMap<Integer, Arrival>();
        long commandCount = 0;
        for (int i = 0; i < arrivals.size(); i++) {
            Arrival arrival = arrivals.get(i);
            if (arrival.reset) { mixer.reset(); latest.clear(); commandCount = 0; }
            if (dropThird && i % 3 == 1) continue;
            Packet packet = arrival.packet;
            accept(mixer, packet, arrival.at);
            if (packet.kind == 2) { latest.put(packet.source, arrival); commandCount++; }
            require(!mixer.accept(packet, port, arrival.at), "Duplicate actual PE packet was accepted");
            require(mixer.getReceivedCommandCount() == commandCount, "Duplicate changed game command count");
            int low = 0, high = 0;
            for (Arrival active : latest.values()) if (arrival.at < active.at + active.packet.durationMs) {
                low = Math.max(low, active.packet.low); high = Math.max(high, active.packet.high);
            }
            state(mixer, arrival.at, low, high);
        }
        System.out.println("PASS Production Java replay: " + (dropThird ? "drop every third actual PE datagram" : "all actual PE datagrams")
                + ", independent sources/leases and duplicate rejection");
    }
    static ArrayList<Packet> triple() {
        for (int i = 0; i + 2 < arrivals.size(); i++) {
            Packet a = arrivals.get(i).packet, b = arrivals.get(i + 1).packet, c = arrivals.get(i + 2).packet;
            if (positive(a) && b.kind == 2 && b.low == 0 && b.high == 0 && positive(c)
                    && a.source == b.source && b.source == c.source
                    && !arrivals.get(i + 1).reset && !arrivals.get(i + 2).reset)
                return new ArrayList<>(List.of(a, b, c));
        }
        throw new AssertionError("No actual PE start-zero-start trace");
    }
    static void transitions() {
        var packets = triple(); Packet a = packets.get(0), stop = packets.get(1), restart = packets.get(2);
        var mixer = new GameRumbleMixer();
        accept(mixer, a, 0); state(mixer, 0, a.low, a.high);
        accept(mixer, stop, 1); state(mixer, 1, 0, 0);
        accept(mixer, restart, 2); state(mixer, 2, restart.low, restart.high);
        require(!mixer.accept(stop, port, 3), "Delayed pre-restart zero stopped newer PE state");
        state(mixer, 3, restart.low, restart.high);
        System.out.println("PASS Production Java replay: actual PE start-zero-start; delayed old zero cannot stop restart");
        mixer = new GameRumbleMixer();
        accept(mixer, a, 0); accept(mixer, stop, 1);
        require(!mixer.accept(a, port, 2), "Old actual PE positive command resurrected after stop");
        state(mixer, 2, 0, 0);
        System.out.println("PASS Production Java replay: actual PE stop rejects stale positive replay");
        mixer = new GameRumbleMixer();
        accept(mixer, a, 0); accept(mixer, restart, 2); // Lost stop is a sequence gap, not a reset.
        state(mixer, 2, restart.low, restart.high);
        require(!mixer.accept(stop, port, 3), "Reordered lost zero was accepted after newer start");
        System.out.println("PASS Production Java replay: lost actual PE stop permits restart and rejects reordered stop");
        mixer = new GameRumbleMixer();
        accept(mixer, a, 0); // Simulate process death or total subsequent UDP loss.
        state(mixer, a.durationMs - 1, a.low, a.high); state(mixer, a.durationMs, 0, 0);
        System.out.println("PASS Production Java replay: loss of stop and all renewal datagrams expires exactly at decoded lease");
    }
    static void wrap() {
        var wrapped = new ArrayList<Packet>();
        boolean collect = false;
        for (Arrival arrival : arrivals) {
            if (arrival.reset) collect = true;
            if (collect && arrival.packet.kind == 2 && arrival.packet.source == 1 && wrapped.size() < 6)
                wrapped.add(arrival.packet);
        }
        if (wrapped.isEmpty()) return;
        require(wrapped.size() == 6, "Incomplete actual sender wrap trace");
        var mixer = new GameRumbleMixer();
        int[] expected = {-3, -2, -1, 0, 1, 2};
        for (int i = 0; i < expected.length; i++) {
            Packet packet = wrapped.get(i);
            require(packet.sequence == expected[i], "Wrong actual sender wrap sequence");
            accept(mixer, packet, i); state(mixer, i, packet.low, packet.high);
        }
        require(!mixer.accept(wrapped.get(2), port, 10), "Pre-wrap actual PE command resurrected after post-wrap zero");
        state(mixer, 10, 0, 0);
        System.out.println("PASS Production Java replay: actual PE sender wraps through ffffffff -> 0 and rejects pre-wrap stale data");
    }
    public static void main(String[] args) throws Exception {
        var lines = Files.readAllLines(Path.of(args[0]));
        var header = lines.get(0).split(" "); long token = Long.parseUnsignedLong(header[0], 16);
        port = Integer.parseInt(header[1]); boolean reset = false;
        for (String line : lines.subList(1, lines.size())) {
            if (line.equals("TEST_ONLY_COUNTER_SEED")) { reset = true; continue; }
            var parts = line.split(" "); var bytes = HexFormat.of().parseHex(parts[1]);
            Packet packet = GameRumbleProtocol.decode(bytes, bytes.length, token);
            require(packet != null, "Production decoder rejected actual PE datagram");
            arrivals.add(new Arrival(Long.parseLong(parts[0]), packet, reset)); reset = false;
        }
        require(arrivals.size() >= 6, "Native trace too short");
        replay(false); replay(true); transitions(); wrap();
        System.out.println("PASS Production Java decoded " + arrivals.size() + " actual PE datagrams; Android motors NOT tested");
    }
}
"""


BRIDGE_PROBE = r"""
/* Test-only translation unit. Never linked into a production input DLL. */
#include "bridge.c"
__declspec(dllexport) int WINAPI CmodTestSeedSequence(uint32_t expected, uint32_t seed)
{
    unsigned source, slot;
    int result = 0;
    if (!ensure_runtime()) return 0;
    AcquireSRWLockExclusive(&bridge_lock);
    if (bridge_stopped || bridge.sequence != expected) goto done;
    for (source = 0; source < 2; ++source)
        for (slot = 0; slot < CMOD_INPUT_SLOTS; ++slot)
            if (bridge.motors[source][slot].low || bridge.motors[source][slot].high) goto done;
    bridge.sequence = seed;
    result = 1;
done:
    ReleaseSRWLockExclusive(&bridge_lock);
    return result;
}
"""


SEND_FAULT_WRAPPER = r"""
/* Test-only sendto wrapper: no private bridge state or synchronization changes. */
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <winsock2.h>
#include <windows.h>
static volatile LONG cmod_fault_mode, cmod_fault_count;
__declspec(dllexport) void WINAPI CmodFaultSendOnce(LONG mode)
{
    InterlockedExchange(&cmod_fault_mode, mode);
}
__declspec(dllexport) DWORD WINAPI CmodFaultSendCount(void)
{
    return (DWORD)InterlockedCompareExchange(&cmod_fault_count, 0, 0);
}
static int WSAAPI cmod_fault_sendto(SOCKET socket_value, const char *buffer, int bytes,
                                    int flags, const struct sockaddr *address, int address_bytes)
{
    const unsigned char *packet = (const unsigned char *)buffer;
    if (bytes == 32 && packet[6] == 2) {
        LONG mode = packet[24] || packet[25] || packet[26] || packet[27] ? 2 : 1;
        if (InterlockedCompareExchange(&cmod_fault_mode, 0, mode) == mode) {
            InterlockedIncrement(&cmod_fault_count);
            WSASetLastError(WSAEWOULDBLOCK);
            return SOCKET_ERROR;
        }
    }
    return sendto(socket_value, buffer, bytes, flags, address, address_bytes);
}
#define sendto cmod_fault_sendto
"""


def build_send_fault_fixture(compiler, work_directory):
    compiler = compiler.resolve()
    check(compiler.is_file(), f"Fault fixture compiler missing: {compiler}")
    source_root = Path(__file__).resolve().parents[1] / "app/src/main/cpp/crony-input"
    output_directory = work_directory / "send-fault-dlls"
    output_directory.mkdir()
    (work_directory / "send-fault.h").write_text(SEND_FAULT_WRAPPER, encoding="utf-8")
    unit = work_directory / "send-fault-bridge.c"
    unit.write_text('#include "send-fault.h"\n#include "bridge.c"\n', encoding="utf-8")
    command = [str(compiler), "-std=c11", "-O2", "-g0", "-shared", "-Wall", "-Wextra", "-Werror",
               "-fno-strict-aliasing", "-Wl,--no-insert-timestamp", "-Wl,--exclude-all-symbols",
               "-I" + str(source_root), str(unit), str(source_root / "xinput.c"),
               str(source_root / "xinput1_4.def"), "-lws2_32", "-o", str(output_directory / "xinput1_4.dll")]
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding="utf-8", errors="replace", timeout=30)
    print(result.stdout, end="", flush=True)
    check(result.returncode == 0, "Building TEST-ONLY sendto fault fixture failed")
    check_pe64(output_directory / "xinput1_4.dll")
    return output_directory


def build_sequence_probe(compiler, work_directory):
    compiler = compiler.resolve()
    check(compiler.is_file(), f"Test probe compiler missing: {compiler}")
    source_root = Path(__file__).resolve().parents[1] / "app/src/main/cpp/crony-input"
    source, output = work_directory / "sequence-probe.c", work_directory / "sequence-probe.dll"
    source.write_text(BRIDGE_PROBE, encoding="utf-8")
    command = [str(compiler), "-std=c11", "-O2", "-g0", "-shared", "-Wall", "-Wextra", "-Werror",
               "-fno-strict-aliasing", "-Wl,--no-insert-timestamp", "-Wl,--exclude-all-symbols",
               "-I" + str(source_root), str(source), "-lws2_32", "-o", str(output)]
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding="utf-8", errors="replace", timeout=30)
    print(result.stdout, end="", flush=True)
    check(result.returncode == 0, "Building TEST-ONLY bridge counter probe failed")
    return output


def replay_java(java_home, work_directory):
    java_home = java_home.resolve()
    java, javac = java_home / "bin/java.exe", java_home / "bin/javac.exe"
    check(java.is_file() and javac.is_file(), f"JDK 17+ missing in {java_home}")
    source_root = Path(__file__).resolve().parents[1] / "app/src/main/java/com/winlator/cmod/inputcontrols"
    runner = work_directory / "NativeRumbleReplay.java"
    runner.write_text(JAVA_REPLAY, encoding="utf-8")
    sources = [source_root / name for name in ("GamepadState.java", "GameRumbleProtocol.java", "GameRumbleMixer.java")]
    commands = ([str(javac), "-encoding", "UTF-8", "-d", str(work_directory), *map(str, sources), str(runner)],
                [str(java), "-cp", str(work_directory), "NativeRumbleReplay", str(work_directory / "native-packets.txt")])
    for command in commands:
        result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, encoding="utf-8", errors="replace", timeout=30)
        print(result.stdout, end="", flush=True)
        check(result.returncode == 0, f"Production Java replay command failed: {Path(command[0]).name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--dll-dir", type=Path, default=Path(__file__).resolve().parents[1]
                        / "app/src/main/assets/cmod-input/x64")
    parser.add_argument("--xinput-only", action="store_true",
                        help="Run XInput/UDP cases only; default also requires DirectInput")
    parser.add_argument("--send-faults", action="store_true",
                        help="Separate mode: test-only local sendto failures and pending zero/positive retries")
    parser.add_argument("--fault-compiler", type=Path,
                        help="With --send-faults, build its test-only DLL using this x64 LLVM-MinGW clang")
    parser.add_argument("--timing", action="store_true",
                        help="Print UDP timestamps, source gaps and observation-window diagnostics")
    parser.add_argument("--java-home", type=Path,
                        help="JDK 17+; replay actual PE packets through production Java decoder/mixer")
    probe_options = parser.add_mutually_exclusive_group()
    probe_options.add_argument("--sequence-probe", type=Path,
                               help="Explicit TEST-ONLY helper exporting CmodTestSeedSequence for actual UDP wrap")
    probe_options.add_argument("--probe-compiler", type=Path,
                               help="Build the test-only sequence probe with this x64 LLVM-MinGW clang")
    parser.add_argument("--native-child", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--work-dir", type=Path, help=argparse.SUPPRESS)
    args = parser.parse_args()
    try:
        check(sys.platform == "win32" and ct.sizeof(PTR) == 8, "Requires Windows and 64-bit Python")
        check(args.fault_compiler is None or args.send_faults, "--fault-compiler requires --send-faults")
        dll_directory = args.dll_dir.resolve()
        if args.native_child:
            check(args.work_dir is not None, "Native child needs its temporary directory")
            run_native(dll_directory, args.work_dir, args.xinput_only, args.timing, args.sequence_probe,
                       args.send_faults)
            return 0
        required = (("xinput1_4.dll",) if args.xinput_only or args.send_faults else
                    ("xinput1_4.dll", "xinput1_3.dll", "dinput8.dll", "dinput.dll"))
        if args.fault_compiler is None:
            for name in required:
                check_pe64(dll_directory / name)
        temp_root = Path("C:/Temp/opencode")
        check(temp_root.is_dir(), f"Temporary root is missing: {temp_root}")
        with tempfile.TemporaryDirectory(prefix="cmod-input-host-", dir=temp_root) as directory:
            if args.fault_compiler is not None:
                dll_directory = build_send_fault_fixture(args.fault_compiler, Path(directory))
            sequence_probe = args.sequence_probe
            if args.probe_compiler is not None:
                sequence_probe = build_sequence_probe(args.probe_compiler, Path(directory))
            command = [sys.executable, "-I", "-B", "-X", "utf8", "-u", str(Path(__file__).resolve()),
                       "--native-child", "--dll-dir", str(dll_directory), "--work-dir", directory]
            if args.xinput_only:
                command.append("--xinput-only")
            if args.send_faults:
                command.append("--send-faults")
            if args.timing:
                command.append("--timing")
            if sequence_probe is not None:
                check_pe64(sequence_probe)
                command += ["--sequence-probe", str(sequence_probe.resolve())]
            try:
                result = subprocess.run(command, cwd=directory, stdout=subprocess.PIPE,
                                        stderr=subprocess.STDOUT, text=True, encoding="utf-8",
                                        errors="replace", timeout=90,
                                        env={**os.environ, "PYTHONIOENCODING": "utf-8"})
            except subprocess.TimeoutExpired as error:
                output = error.stdout or b""
                print(output.decode("utf-8", "replace") if isinstance(output, bytes) else output, end="")
                raise Failure("Native test exceeded 90 seconds (hung PE call or cleanup)") from error
            print(result.stdout, end="", flush=True)
            check(result.returncode == 0, f"Native test exited 0x{result.returncode & 0xffffffff:08x}")
            if args.java_home is not None:
                replay_java(args.java_home, Path(directory))
        scope = ("XInput sendto fault fixture" if args.send_faults else
                 "XInput only" if args.xinput_only else "Two XInput + DI8 + legacy DI7")
        passed(f"{scope}: PE API -> own bridge -> independently decoded UDP; Android hardware NOT tested")
        return 0
    except (Failure, OSError, ValueError, AttributeError, ct.ArgumentError, struct.error,
            subprocess.TimeoutExpired) as error:
        print(f"FAIL {error}", file=sys.stderr, flush=True)
        return 1


if __name__ == "__main__":
    sys.exit(main())
