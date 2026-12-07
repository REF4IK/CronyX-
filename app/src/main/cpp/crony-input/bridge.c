/* Windows PE <-> Android CMP1/CHR1 transport. No SDL, HID, or Wine private ABI. */
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef _WIN32_WINNT
#define _WIN32_WINNT 0x0600
#endif
#include <winsock2.h>
#include <windows.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include "bridge.h"

typedef WCHAR *(__cdecl *CmodWineDosName)(const char *);

typedef struct CmodMotor {
    uint16_t low, high;
    ULONGLONG sent_at;
    int pending;
} CmodMotor;

typedef struct CmodMotorRequest {
    uint16_t low, high;
} CmodMotorRequest;

typedef enum CmodReadStatus {
    CMOD_PAD_DISCONNECTED,
    CMOD_PAD_READY,
    CMOD_PAD_BUSY
} CmodReadStatus;

typedef struct CmodBridge {
    HANDLE file, mapping, wake;
    const volatile unsigned char *view;
    SOCKET socket;
    struct sockaddr_in destination;
    uint64_t token;
    uint32_t sequence;
    unsigned port;
    unsigned used_sources;
    int wsa_ready, hello_sent, worker_running;
    ULONGLONG retry_at;
    CmodMotor motors[2][CMOD_INPUT_SLOTS];
    CmodMotorRequest xinput_requests[CMOD_INPUT_SLOTS];
    int xinput_enabled;
    CmodPad cached_pads[CMOD_INPUT_SLOTS];
    unsigned cached_mask, cached_enabled_mask;
} CmodBridge;

/* Multiple versions of XInput and DirectInput can coexist in one process.
 * Their separately linked copies of bridge.c share one private runtime,
 * including the ordering counter, source/slot requests and one lazy worker.
 * This control mapping is Windows-process-local and is NOT the CMP1 file.
 * All modules use the canonical address: SRW lock waiters must use the same
 * virtual address, not several aliases of the same physical mapping. */
typedef struct CmodProcessBridge {
    uintptr_t canonical_address;
    uint32_t layout_bytes;
    HANDLE control_mapping;
    SRWLOCK lock;
    LONG stopped;
    CmodBridge state;
} CmodProcessBridge;

_Static_assert(sizeof(CmodProcessBridge) <= 4096u, "CMOD process control mapping");
static INIT_ONCE runtime_once = INIT_ONCE_STATIC_INIT;
static CmodProcessBridge *process_bridge;
#define bridge_lock (process_bridge->lock)
#define bridge_stopped (process_bridge->stopped)
#define bridge (process_bridge->state)

static BOOL CALLBACK initialize_runtime(INIT_ONCE *once, void *parameter, void **context)
{
    static const WCHAR hex[] = L"0123456789abcdef";
    WCHAR name[] = L"Local\\CMOD_INPUT_CHR1_PROCESS_00000000";
    WCHAR mutex_name[] = L"Local\\CMOD_INPUT_CHR1_PROCESS_LOCK_00000000";
    DWORD pid = GetCurrentProcessId(), wait;
    HANDLE mutex = NULL, mapping = NULL;
    CmodProcessBridge *view = NULL;
    unsigned i;
    SIZE_T length = (SIZE_T)lstrlenW(name), mutex_length = (SIZE_T)lstrlenW(mutex_name);
    BOOL ready = FALSE;
    (void)once; (void)parameter; (void)context;
    for (i = 0; i < 8; ++i) {
        WCHAR digit = hex[(pid >> (4u * i)) & 15u];
        name[length - i - 1u] = digit;
        mutex_name[mutex_length - i - 1u] = digit;
    }
    mutex = CreateMutexW(NULL, FALSE, mutex_name);
    if (!mutex) return FALSE;
    wait = WaitForSingleObject(mutex, 1000u);
    if (wait != WAIT_OBJECT_0 && wait != WAIT_ABANDONED) goto done;
    mapping = CreateFileMappingW(INVALID_HANDLE_VALUE, NULL, PAGE_READWRITE, 0, 4096u, name);
    if (!mapping) goto unlock;
    view = (CmodProcessBridge *)MapViewOfFile(mapping, FILE_MAP_READ | FILE_MAP_WRITE, 0, 0, 4096u);
    if (!view) goto unlock;
    if (!view->canonical_address) {
        view->layout_bytes = sizeof(*view);
        InitializeSRWLock(&view->lock);
        view->state.socket = INVALID_SOCKET;
        view->state.xinput_enabled = 1;
        /* A mapped view alone does not preserve the Windows object name after
         * the last handle closes. Later DLLs must open this same runtime. */
        view->control_mapping = mapping;
        mapping = NULL;
        view->canonical_address = (uintptr_t)view;
        process_bridge = view;
        view = NULL; /* Keep this canonical view alive until process exit. */
    } else if (view->layout_bytes == sizeof(*view)) {
        process_bridge = (CmodProcessBridge *)view->canonical_address;
    }
    ready = process_bridge != NULL;
unlock:
    ReleaseMutex(mutex);
done:
    if (view) UnmapViewOfFile(view);
    if (mapping) CloseHandle(mapping);
    CloseHandle(mutex);
    return ready;
}

static int ensure_runtime(void)
{
    return InitOnceExecuteOnce(&runtime_once, initialize_runtime, NULL, NULL) != FALSE;
}

/* The mapped file is read-only: an Interlocked read/modify/write would fault.
 * All synchronization words are aligned u32. The Android writer publishes with
 * NDK atomics. Compiler acquire loads and fences also cover ARM64EC/ARM64X.
 * Payload is explicitly copied from volatile bytes inside the bounded seqlock. */
static uint32_t load_acquire_u32(const volatile unsigned char *p)
{
#if defined(__GNUC__) || defined(__clang__)
    return __atomic_load_n((const volatile uint32_t *)(const volatile void *)p, __ATOMIC_ACQUIRE);
#else
    uint32_t value = *(const volatile uint32_t *)(const volatile void *)p;
    MemoryBarrier();
    return value;
#endif
}

static void read_fence(void)
{
#if defined(__GNUC__) || defined(__clang__)
    __atomic_thread_fence(__ATOMIC_SEQ_CST);
#else
    MemoryBarrier();
#endif
}

static uint16_t read_u16(const volatile unsigned char *p)
{
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static uint32_t read_u32(const volatile unsigned char *p)
{
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
           ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint64_t read_u64(const volatile unsigned char *p)
{
    return (uint64_t)read_u32(p) | ((uint64_t)read_u32(p + 4) << 32);
}

static void write_u16(unsigned char *p, unsigned value)
{
    p[0] = (unsigned char)value;
    p[1] = (unsigned char)(value >> 8);
}

static void write_u32(unsigned char *p, uint32_t value)
{
    unsigned i;
    for (i = 0; i < 4; ++i) p[i] = (unsigned char)(value >> (8u * i));
}

static void write_u64(unsigned char *p, uint64_t value)
{
    write_u32(p, (uint32_t)value);
    write_u32(p + 4, (uint32_t)(value >> 32));
}

static WCHAR *environment(const WCHAR *name)
{
    DWORD count = GetEnvironmentVariableW(name, NULL, 0);
    WCHAR *value;
    if (!count || count > 32768u) return NULL;
    value = (WCHAR *)HeapAlloc(GetProcessHeap(), 0, (SIZE_T)count * sizeof(WCHAR));
    if (!value) return NULL;
    if (!GetEnvironmentVariableW(name, value, count) ||
        GetEnvironmentVariableW(name, NULL, 0) != count) {
        HeapFree(GetProcessHeap(), 0, value);
        return NULL;
    }
    return value;
}

static int parse_token(const WCHAR *text, uint64_t *token)
{
    unsigned i, digit;
    uint64_t value = 0;
    if (!text) return 0;
    for (i = 0; i < 16; ++i) {
        WCHAR c = text[i];
        if (c >= L'0' && c <= L'9') digit = (unsigned)(c - L'0');
        else if (c >= L'a' && c <= L'f') digit = (unsigned)(c - L'a') + 10u;
        else if (c >= L'A' && c <= L'F') digit = (unsigned)(c - L'A') + 10u;
        else return 0;
        value = (value << 4) | digit;
    }
    if (text[16]) return 0;
    *token = value;
    return 1;
}

static int parse_port(const WCHAR *text, unsigned *port)
{
    unsigned value = 0, i;
    if (!text || !text[0]) return 0;
    for (i = 0; text[i]; ++i) {
        if (i == 5 || text[i] < L'0' || text[i] > L'9') return 0;
        value = value * 10u + (unsigned)(text[i] - L'0');
        if (value > 65535u) return 0;
    }
    if (!value) return 0;
    *port = value;
    return 1;
}

static HANDLE open_file(const WCHAR *path)
{
    return CreateFileW(path, GENERIC_READ,
                       FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                       NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
}

static HANDLE open_snapshot(const WCHAR *unix_path)
{
    HMODULE kernel = GetModuleHandleW(L"kernel32.dll");
    CmodWineDosName dos_name = NULL;
    HANDLE file = INVALID_HANDLE_VALUE;
    SIZE_T length, i, prefix_length;
    WCHAR *path;

    if (!unix_path || !unix_path[0]) return INVALID_HANDLE_VALUE;
    /* Native Windows host tests may supply an absolute DOS path. Android uses
     * an absolute Unix path; no assumption about the prefix's Z: drive is made. */
    if (unix_path[0] != L'/') {
        if (lstrlenW(unix_path) >= 3 && unix_path[1] == L':' &&
            (unix_path[2] == L'\\' || unix_path[2] == L'/')) return open_file(unix_path);
        return INVALID_HANDLE_VALUE;
    }
    if (kernel) dos_name = (CmodWineDosName)(uintptr_t)GetProcAddress(kernel, "wine_get_dos_file_name");
    if (dos_name) {
        int bytes = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, unix_path, -1, NULL, 0, NULL, NULL);
        char *utf8 = bytes ? (char *)HeapAlloc(GetProcessHeap(), 0, (SIZE_T)bytes) : NULL;
        if (utf8) {
            if (WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, unix_path, -1, utf8, bytes, NULL, NULL)) {
                WCHAR *dos = dos_name(utf8); /* cdecl, including on x86 */
                if (dos) {
                    file = open_file(dos);
                    HeapFree(GetProcessHeap(), 0, dos);
                }
            }
            HeapFree(GetProcessHeap(), 0, utf8);
        }
        if (file != INVALID_HANDLE_VALUE) return file;
    }
    length = (SIZE_T)lstrlenW(unix_path);
    path = (WCHAR *)HeapAlloc(GetProcessHeap(), 0, (length + 10u) * sizeof(WCHAR));
    if (!path) return INVALID_HANDLE_VALUE;
    /* Appending /data/... to \\?\unix produces \\?\unix\data\... . */
    lstrcpyW(path, L"\\\\?\\unix");
    prefix_length = (SIZE_T)lstrlenW(path);
    for (i = 0; i <= length; ++i) path[prefix_length + i] = unix_path[i] == L'/' ? L'\\' : unix_path[i];
    file = open_file(path);
    if (file == INVALID_HANDLE_VALUE) {
        path[0] = L'Z'; path[1] = L':';
        for (i = 0; i <= length; ++i) path[2 + i] = unix_path[i] == L'/' ? L'\\' : unix_path[i];
        file = open_file(path);
    }
    HeapFree(GetProcessHeap(), 0, path);
    return file;
}

/* Header fields other than flags are immutable for the lifetime of one file.
 * A new launch must use a new file/token, never truncate an active mapping. */
static int valid_header_locked(void)
{
    const volatile unsigned char *p = bridge.view;
    WCHAR token_text[17];
    uint64_t expected_token;
    uint32_t flags;
    if (!p) return 0;
    if (GetEnvironmentVariableW(L"CMOD_INPUT_TOKEN", token_text, 17) != 16 ||
        !parse_token(token_text, &expected_token) || expected_token != bridge.token) return 0;
    flags = load_acquire_u32(p + 8);
    return (flags & CMOD_INPUT_SESSION_ALIVE) && read_u32(p) == CMOD_INPUT_MAGIC &&
           read_u32(p + 4) == CMOD_INPUT_VERSION && read_u64(p + 16) == bridge.token;
}

static void close_mapping_locked(void)
{
    if (bridge.view) UnmapViewOfFile((const void *)bridge.view);
    if (bridge.mapping) CloseHandle(bridge.mapping);
    if (bridge.file && bridge.file != INVALID_HANDLE_VALUE) CloseHandle(bridge.file);
    bridge.view = NULL;
    bridge.mapping = bridge.file = NULL;
    bridge.cached_mask = bridge.cached_enabled_mask = 0;
}

static int send_locked(unsigned kind, unsigned slot, unsigned low, unsigned high, unsigned source)
{
    unsigned char packet[CMOD_RUMBLE_BYTES] = {0};
    int sent;
    if (bridge.socket == INVALID_SOCKET) return 0;
    write_u32(packet, CMOD_RUMBLE_MAGIC);
    write_u16(packet + 4, CMOD_RUMBLE_VERSION);
    packet[6] = (unsigned char)kind;
    packet[7] = (unsigned char)slot;
    write_u64(packet + 8, bridge.token);
    write_u32(packet + 16, GetCurrentProcessId());
    write_u32(packet + 20, ++bridge.sequence);
    write_u16(packet + 24, low);
    write_u16(packet + 26, high);
    write_u16(packet + 28, CMOD_RUMBLE_DURATION_MS);
    write_u16(packet + 30, source);
    sent = sendto(bridge.socket, (const char *)packet, sizeof(packet), 0,
                  (const struct sockaddr *)&bridge.destination, sizeof(bridge.destination));
    return sent == (int)sizeof(packet);
}

static int connect_socket_locked(unsigned port)
{
    WSADATA wsa;
    u_long nonblocking = 1;
    if (bridge.socket != INVALID_SOCKET) return 1;
    if (!bridge.wsa_ready) {
        if (WSAStartup(MAKEWORD(2, 2), &wsa)) return 0;
        bridge.wsa_ready = 1;
    }
    bridge.socket = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (bridge.socket == INVALID_SOCKET) return 0;
    if (ioctlsocket(bridge.socket, FIONBIO, &nonblocking) == SOCKET_ERROR) {
        closesocket(bridge.socket);
        bridge.socket = INVALID_SOCKET;
        return 0;
    }
    memset(&bridge.destination, 0, sizeof(bridge.destination));
    bridge.destination.sin_family = AF_INET;
    bridge.destination.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    bridge.destination.sin_port = htons((u_short)port);
    return 1;
}

static void stop_motor_locked(unsigned slot, unsigned source, int force)
{
    CmodMotor *motor = &bridge.motors[source - 1u][slot];
    int active = motor->low || motor->high || motor->pending;
    motor->low = motor->high = 0;
    if (active || force) {
        /* Retain a failed local send for the worker. UDP delivery still has no
         * acknowledgement; the receiver's lease bounds a lost final packet. */
        motor->pending = bridge.socket != INVALID_SOCKET &&
                         !send_locked(CMOD_RUMBLE_SET, slot, 0, 0, source);
    }
}

static void discard_slot_locked(unsigned slot)
{
    unsigned source;
    memset(&bridge.xinput_requests[slot], 0, sizeof(bridge.xinput_requests[slot]));
    for (source = 1; source <= 2; ++source) stop_motor_locked(slot, source, 0);
}

static void discard_all_slots_locked(void)
{
    unsigned slot;
    for (slot = 0; slot < CMOD_INPUT_SLOTS; ++slot) discard_slot_locked(slot);
}

static int attach_locked(void)
{
    WCHAR *path = NULL, *token_text = NULL, *port_text = NULL;
    uint64_t token;
    unsigned port, env_port = 0;
    LARGE_INTEGER size;
    ULONGLONG now = GetTickCount64();
    int ok = 0;
    if (bridge_stopped) return 0;
    if (bridge.view) return valid_header_locked();
    if (now < bridge.retry_at) return 0;
    bridge.retry_at = now + 250u;
    port_text = environment(L"CMOD_INPUT_PORT");
    if (port_text && !parse_port(port_text, &env_port)) goto done;
    token_text = environment(L"CMOD_INPUT_TOKEN");
    if (!parse_token(token_text, &token)) goto done;
    path = environment(L"CMOD_INPUT_FILE");
    bridge.file = open_snapshot(path);
    if (bridge.file == INVALID_HANDLE_VALUE || !bridge.file) goto failed;
    if (!GetFileSizeEx(bridge.file, &size) || size.QuadPart != CMOD_INPUT_BYTES) goto failed;
    bridge.mapping = CreateFileMappingW(bridge.file, NULL, PAGE_READONLY, 0, 0, NULL);
    if (!bridge.mapping) goto failed;
    bridge.view = (const volatile unsigned char *)MapViewOfFile(bridge.mapping, FILE_MAP_READ, 0, 0, CMOD_INPUT_BYTES);
    bridge.token = token;
    if (!valid_header_locked()) goto failed;
    port = env_port ? env_port : read_u32(bridge.view + 24);
    if (!port || port > 65535u) goto failed;
    bridge.port = port;
    bridge.destination.sin_port = htons((u_short)port);
    ok = 1;
    /* A temporarily unavailable rumble socket must not disable working input.
     * Later rumble/read calls retry socket creation and HELLO. */
    if (connect_socket_locked(port) && !bridge.hello_sent)
        bridge.hello_sent = send_locked(CMOD_RUMBLE_HELLO, 0, 0, 0, CMOD_BRIDGE_SOURCE);
    goto done;
failed:
    close_mapping_locked();
done:
    if (path) HeapFree(GetProcessHeap(), 0, path);
    if (token_text) HeapFree(GetProcessHeap(), 0, token_text);
    if (port_text) HeapFree(GetProcessHeap(), 0, port_text);
    return ok;
}

static CmodReadStatus read_pad_locked(unsigned slot, CmodPad *pad, int *input_enabled)
{
    const volatile unsigned char *p;
    unsigned char copy[CMOD_INPUT_SLOT_STRIDE];
    unsigned attempt, i;
    uint32_t before, flags;
    *input_enabled = 0;
    if (slot >= CMOD_INPUT_SLOTS) return CMOD_PAD_DISCONNECTED;
    if (!attach_locked()) {
        bridge.cached_mask = bridge.cached_enabled_mask = 0;
        discard_all_slots_locked();
        return CMOD_PAD_DISCONNECTED;
    }
    p = bridge.view + CMOD_INPUT_SLOT_OFFSET + slot * CMOD_INPUT_SLOT_STRIDE;
    for (attempt = 0; attempt < 8; ++attempt) {
        before = load_acquire_u32(p);
        if (before & 1u) continue;
        for (i = 4; i < sizeof(copy); ++i) copy[i] = p[i];
        flags = load_acquire_u32(bridge.view + 8);
        read_fence();
        if (before != load_acquire_u32(p)) continue;
        if (read_u32(copy + 4) != 1u || !(flags & CMOD_INPUT_SESSION_ALIVE) || !valid_header_locked()) {
            bridge.cached_mask &= ~(1u << slot);
            bridge.cached_enabled_mask &= ~(1u << slot);
            discard_slot_locked(slot);
            return CMOD_PAD_DISCONNECTED;
        }
        pad->packet = read_u32(copy + 8);
        pad->buttons = read_u16(copy + 12);
        pad->lt = copy[14]; pad->rt = copy[15];
        pad->lx = (int16_t)read_u16(copy + 16);
        pad->ly = (int16_t)read_u16(copy + 18);
        pad->rx = (int16_t)read_u16(copy + 20);
        pad->ry = (int16_t)read_u16(copy + 22);
        if (!(flags & CMOD_INPUT_ENABLED)) {
            uint32_t packet = pad->packet;
            memset(pad, 0, sizeof(*pad));
            pad->packet = packet;
            bridge.cached_enabled_mask &= ~(1u << slot);
            discard_slot_locked(slot);
        } else {
            bridge.cached_enabled_mask |= 1u << slot;
            *input_enabled = 1;
        }
        bridge.cached_pads[slot] = *pad;
        bridge.cached_mask |= 1u << slot;
        return CMOD_PAD_READY;
    }
    /* Busy is not a disconnect. In particular, do not permanently discard an
     * XInput request which the game issued once and expects to remain active.
     * A held odd sequence suppresses renewals, allowing the host lease to expire. */
    if (!valid_header_locked()) {
        bridge.cached_mask = bridge.cached_enabled_mask = 0;
        discard_all_slots_locked();
        return CMOD_PAD_DISCONNECTED;
    }
    *input_enabled = (bridge.cached_enabled_mask & (1u << slot)) != 0;
    return CMOD_PAD_BUSY;
}

static int read_public_pad(unsigned slot, CmodPad *pad, int xinput)
{
    DWORD last_error = GetLastError();
    int connected = 0;
    if (pad) {
        memset(pad, 0, sizeof(*pad));
        if (!ensure_runtime()) { SetLastError(last_error); return 0; }
        AcquireSRWLockExclusive(&bridge_lock);
        if (!bridge_stopped && slot < CMOD_INPUT_SLOTS) {
            int input_enabled;
            CmodReadStatus status = read_pad_locked(slot, pad, &input_enabled);
            connected = status == CMOD_PAD_READY;
            if (status == CMOD_PAD_BUSY && (bridge.cached_mask & (1u << slot)) && valid_header_locked()) {
                *pad = bridge.cached_pads[slot];
                connected = 1;
            }
            if (connected && xinput && !bridge.xinput_enabled) {
                uint32_t packet = pad->packet;
                memset(pad, 0, sizeof(*pad));
                pad->packet = packet;
            }
        }
        if (!bridge_stopped && bridge.view && valid_header_locked() && !bridge.hello_sent) {
            if (connect_socket_locked(bridge.port))
                bridge.hello_sent = send_locked(CMOD_RUMBLE_HELLO, 0, 0, 0, CMOD_BRIDGE_SOURCE);
        }
        ReleaseSRWLockExclusive(&bridge_lock);
    }
    SetLastError(last_error);
    return connected;
}

int cmod_read_pad(unsigned slot, CmodPad *pad)
{
    return read_public_pad(slot, pad, 0);
}

int cmod_xinput_read_pad(unsigned slot, CmodPad *pad)
{
    return read_public_pad(slot, pad, 1);
}

static void stop_motors_locked(void)
{
    unsigned source, slot;
    for (source = 0; source < 2; ++source) {
        for (slot = 0; slot < CMOD_INPUT_SLOTS; ++slot) {
            CmodMotor *motor = &bridge.motors[source][slot];
            if (motor->low || motor->high) send_locked(CMOD_RUMBLE_SET, slot, 0, 0, source + 1u);
            memset(motor, 0, sizeof(*motor));
        }
    }
}

static void close_transport_locked(void)
{
    close_mapping_locked();
    if (bridge.socket != INVALID_SOCKET) closesocket(bridge.socket);
    bridge.socket = INVALID_SOCKET;
    if (bridge.wsa_ready) WSACleanup();
    bridge.wsa_ready = 0;
    if (bridge.wake) CloseHandle(bridge.wake);
    bridge.wake = NULL;
}

static DWORD WINAPI rumble_worker(void *unused)
{
    (void)unused;
    for (;;) {
        unsigned source, slot;
        DWORD delay = INFINITE;
        int socket_checked = 0, socket_ready = 0;
        HANDLE wake;
        ULONGLONG now;
        AcquireSRWLockExclusive(&bridge_lock);
        if (bridge_stopped) {
            close_transport_locked();
            bridge.worker_running = 0;
            ReleaseSRWLockExclusive(&bridge_lock);
            return 0;
        }
        now = GetTickCount64();
        for (source = 0; source < 2; ++source) {
            for (slot = 0; slot < CMOD_INPUT_SLOTS; ++slot) {
                CmodMotor *motor = &bridge.motors[source][slot];
                CmodPad pad = {0};
                CmodReadStatus status;
                int input_enabled;
                ULONGLONG age;
                if (!motor->low && !motor->high) {
                    if (motor->pending) {
                        stop_motor_locked(slot, source + 1u, 0);
                        if (motor->pending && delay > 50u) delay = 50u;
                    }
                    continue;
                }
                status = read_pad_locked(slot, &pad, &input_enabled);
                if (status == CMOD_PAD_DISCONNECTED ||
                    (status == CMOD_PAD_READY && !input_enabled)) {
                    if (motor->pending && delay > 50u) delay = 50u;
                    continue;
                }
                if (delay > CMOD_RUMBLE_KEEPALIVE_MS) delay = CMOD_RUMBLE_KEEPALIVE_MS;
                if (status == CMOD_PAD_BUSY) {
                    if (delay > 25u) delay = 25u;
                    continue;
                }
                if (!socket_checked) {
                    socket_checked = 1;
                    socket_ready = connect_socket_locked(bridge.port);
                    if (socket_ready && !bridge.hello_sent)
                        bridge.hello_sent = send_locked(CMOD_RUMBLE_HELLO, 0, 0, 0, CMOD_BRIDGE_SOURCE);
                }
                if (!socket_ready) {
                    if (delay > 50u) delay = 50u;
                    continue;
                }
                age = now - motor->sent_at;
                if (motor->pending || age >= CMOD_RUMBLE_KEEPALIVE_MS) {
                    if (send_locked(CMOD_RUMBLE_SET, slot, motor->low, motor->high, source + 1u)) {
                        motor->sent_at = now;
                        motor->pending = 0;
                    } else if (delay > 50u) delay = 50u;
                } else if (CMOD_RUMBLE_KEEPALIVE_MS - age < delay) {
                    delay = (DWORD)(CMOD_RUMBLE_KEEPALIVE_MS - age);
                }
            }
        }
        wake = bridge.wake;
        ReleaseSRWLockExclusive(&bridge_lock);
        WaitForSingleObject(wake, delay ? delay : 1u);
    }
}

static void start_worker_locked(void)
{
    HMODULE module;
    HANDLE thread;
    if (bridge.worker_running) return;
    /* Games often unload/reload XInput. Keep the worker's code mapped until
     * process exit; never join a worker from DllMain under the loader lock. */
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_PIN,
                           (LPCWSTR)(uintptr_t)&rumble_worker, &module)) return;
    if (!bridge.wake) bridge.wake = CreateEventW(NULL, FALSE, FALSE, NULL);
    if (!bridge.wake) return;
    thread = CreateThread(NULL, 0, rumble_worker, NULL, 0, NULL);
    if (!thread) return;
    bridge.worker_running = 1;
    CloseHandle(thread);
}

static void request_motor_locked(unsigned slot, unsigned low, unsigned high, unsigned source,
                                 CmodReadStatus status)
{
    CmodMotor *motor = &bridge.motors[source - 1u][slot];
    bridge.used_sources |= 1u << (source - 1u);
    motor->low = (uint16_t)low;
    motor->high = (uint16_t)high;
    motor->pending = 1;
    if (status == CMOD_PAD_READY && connect_socket_locked(bridge.port)) {
        if (!bridge.hello_sent) bridge.hello_sent = send_locked(CMOD_RUMBLE_HELLO, 0, 0, 0, CMOD_BRIDGE_SOURCE);
        if (send_locked(CMOD_RUMBLE_SET, slot, low, high, source)) {
            motor->sent_at = GetTickCount64();
            motor->pending = 0;
        }
    }
    start_worker_locked();
}

void cmod_rumble(unsigned slot, unsigned low, unsigned high, unsigned source)
{
    DWORD last_error = GetLastError();
    CmodPad pad = {0};
    CmodReadStatus status;
    int input_enabled;
    if (slot >= CMOD_INPUT_SLOTS || source < 1u || source > 2u) return;
    if (!ensure_runtime()) { SetLastError(last_error); return; }
    if (low > 65535u) low = 65535u;
    if (high > 65535u) high = 65535u;
    AcquireSRWLockExclusive(&bridge_lock);
    if (bridge_stopped) goto done;
    /* Clear the desired state even if the host/file disappeared, so it can
     * never be replayed onto a later controller/session. */
    if (!low && !high) {
        /* Stopping must work even after a disconnect or session disable.
         * Use the already attached endpoint; the host validates its token. */
        bridge.used_sources |= 1u << (source - 1u);
        stop_motor_locked(slot, source, 1);
        if (bridge.motors[source - 1u][slot].pending) start_worker_locked();
        goto done;
    }
    status = read_pad_locked(slot, &pad, &input_enabled);
    if (status == CMOD_PAD_DISCONNECTED || !input_enabled) goto done;
    if (status == CMOD_PAD_BUSY && !(bridge.cached_mask & (1u << slot))) goto done;
    request_motor_locked(slot, low, high, source, status);
done:
    if (bridge.wake) SetEvent(bridge.wake);
    ReleaseSRWLockExclusive(&bridge_lock);
    SetLastError(last_error);
}

int cmod_xinput_set_state(unsigned slot, unsigned low, unsigned high)
{
    DWORD last_error = GetLastError();
    CmodPad pad = {0};
    CmodReadStatus status;
    int connected = 0, input_enabled;
    if (slot >= CMOD_INPUT_SLOTS || !ensure_runtime()) { SetLastError(last_error); return 0; }
    AcquireSRWLockExclusive(&bridge_lock);
    if (bridge_stopped) goto done;
    status = read_pad_locked(slot, &pad, &input_enabled);
    connected = status == CMOD_PAD_READY ||
                (status == CMOD_PAD_BUSY && (bridge.cached_mask & (1u << slot)));
    if (!low && !high) {
        /* Zero must cancel even when SetState returns NOT_CONNECTED. A brief
         * detach can finish before the renewal worker observes the snapshot. */
        memset(&bridge.xinput_requests[slot], 0, sizeof(bridge.xinput_requests[slot]));
        bridge.used_sources |= 1u << (CMOD_SOURCE_XINPUT - 1u);
        stop_motor_locked(slot, CMOD_SOURCE_XINPUT, 1);
        if (bridge.motors[CMOD_SOURCE_XINPUT - 1u][slot].pending) start_worker_locked();
    } else if (connected && input_enabled) {
        CmodMotorRequest *request = &bridge.xinput_requests[slot];
        request->low = (uint16_t)low;
        request->high = (uint16_t)high;
        if (bridge.xinput_enabled) request_motor_locked(slot, low, high, CMOD_SOURCE_XINPUT, status);
    }
done:
    if (bridge.wake) SetEvent(bridge.wake);
    ReleaseSRWLockExclusive(&bridge_lock);
    SetLastError(last_error);
    return connected;
}

void cmod_xinput_enable(int enable)
{
    DWORD last_error = GetLastError();
    unsigned slot;
    if (!ensure_runtime()) { SetLastError(last_error); return; }
    AcquireSRWLockExclusive(&bridge_lock);
    enable = enable != 0;
    if (bridge_stopped || bridge.xinput_enabled == enable) goto done;
    bridge.xinput_enabled = enable;
    for (slot = 0; slot < CMOD_INPUT_SLOTS; ++slot) {
        CmodMotorRequest *request = &bridge.xinput_requests[slot];
        CmodPad pad = {0};
        CmodReadStatus status;
        int input_enabled;
        if (!enable) {
            stop_motor_locked(slot, CMOD_SOURCE_XINPUT, 0);
            if (bridge.motors[CMOD_SOURCE_XINPUT - 1u][slot].pending) start_worker_locked();
            continue;
        }
        if (!request->low && !request->high) continue;
        status = read_pad_locked(slot, &pad, &input_enabled);
        if (status == CMOD_PAD_DISCONNECTED || !input_enabled ||
            (status == CMOD_PAD_BUSY && !(bridge.cached_mask & (1u << slot)))) continue;
        request_motor_locked(slot, request->low, request->high, CMOD_SOURCE_XINPUT, status);
    }
done:
    if (bridge.wake) SetEvent(bridge.wake);
    ReleaseSRWLockExclusive(&bridge_lock);
    SetLastError(last_error);
}

void cmod_shutdown(void)
{
    DWORD last_error = GetLastError();
    unsigned source;
    if (!ensure_runtime()) { SetLastError(last_error); return; }
    AcquireSRWLockExclusive(&bridge_lock);
    if (!bridge_stopped) {
        InterlockedExchange(&bridge_stopped, 1);
        stop_motors_locked();
        for (source = 0; source < 2; ++source)
            if (bridge.used_sources & (1u << source)) send_locked(CMOD_RUMBLE_BYE, 0, 0, 0, source + 1u);
        if (bridge.worker_running) SetEvent(bridge.wake);
        else close_transport_locked();
    }
    ReleaseSRWLockExclusive(&bridge_lock);
    SetLastError(last_error);
}
