/* CMOD's application-side DirectInput bridge. No Wine/SDL driver hooks.
 * Build this source and dinput_effects.c twice, with dinput.def / dinput8.def.
 * Originals must be installed beside the system DLLs under the names below.
 * Raw input/action maps, effect files, aggregation and hardware escapes are
 * intentionally not synthesized. The virtual device is a single P1 gamepad;
 * original game controllers are hidden to avoid duplicating the UDP P1.
 * Axes: X/Y = left stick, Rx/Ry = right stick, Z/Rz = left/right trigger.
 */
#define CINTERFACE
#define COBJMACROS
#define CONST_VTABLE
#define DIRECTINPUT_VERSION 0x0800
#include <windows.h>
#include <initguid.h>
#include <dinput.h>
#include <math.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include "bridge.h"
#include "dinput_effects.h"

#define CMOD_DI_OBJECTS 19
#define CMOD_DI_AXES 6
#define CMOD_DI_BUTTONS 12
#define CMOD_DI_MAX_FORMAT 65536
#define CMOD_DI_MAX_MAP 512
#define CMOD_DI_MAX_BUFFER 4096
#define DI_CALL(iface, method, ...) ((iface)->lpVtbl->method((iface), __VA_ARGS__))

_Static_assert(sizeof(LONG) == 4 && sizeof(GUID) == 16, "DirectInput Windows ABI");
_Static_assert(sizeof(DIDEVCAPS) == 44, "DIDEVCAPS ABI");
_Static_assert(sizeof(DIEFFECT) == (sizeof(void *) == 8 ? 80 : 56), "DIEFFECT ABI");
_Static_assert(offsetof(IDirectInputDevice8AVtbl, CreateEffect) == 18 * sizeof(void *), "CreateEffect slot 18");
_Static_assert(offsetof(IDirectInputEffectVtbl, Start) == 7 * sizeof(void *), "Effect Start slot 7");
_Static_assert(sizeof(IDirectInputEffectVtbl) == 13 * sizeof(void *), "Effect vtable length");

static const GUID cmod_instance = {0x8b629074,0x8575,0x4f13,{0x91,0x88,0x24,0x6e,0xa5,0xda,0x11,0x01}};
static const GUID cmod_product = {0x8b629074,0x8575,0x4f13,{0x91,0x88,0x24,0x6e,0xa5,0xda,0x11,0x02}};
static const GUID cmod_ff_driver = {0x8b629074,0x8575,0x4f13,{0x91,0x88,0x24,0x6e,0xa5,0xda,0x11,0x03}};
static const GUID cmod_iid_unknown = {0,0,0,{0xc0,0,0,0,0,0,0,0x46}};
static const GUID cmod_iid_factory = {1,0,0,{0xc0,0,0,0,0,0,0,0x46}};
static HINSTANCE cmod_module;

typedef struct DiRoot DiRoot;
typedef struct DiDevice DiDevice;
typedef struct DiEffect DiEffect;

typedef struct DiMap {
    int object;
    DWORD offset, width;
    BOOL pov;
} DiMap;

struct DiRoot {
    IDirectInput8A a8;
    IDirectInput8W w8;
    IDirectInput7A a7;
    IDirectInput7W w7;
    LONG refs;
    BOOL is8;
    DWORD version;
    HINSTANCE instance;
    CRITICAL_SECTION original_lock;
    IUnknown *original_a, *original_w;
};

struct DiDevice {
    /* Device 1/2/7 use the ABI-compatible prefix, not a cast between roots. */
    IDirectInputDevice8A a;
    IDirectInputDevice8W w;
    LONG refs;
    DWORD version;
    BOOL is8, acquired, cooperative, baseline, paused, actuators;
    HWND window;
    DWORD cooperative_flags, gain;
    ULONGLONG pause_us;
    DiDevice *next;
    DiEffect *effects;
    unsigned effect_count;
    DiMap *map;
    DWORD map_count, data_size;
    LONG minimum[CMOD_DI_AXES], maximum[CMOD_DI_AXES];
    DWORD deadzone[CMOD_DI_AXES], saturation[CMOD_DI_AXES];
    DWORD values[CMOD_DI_OBJECTS];
    ULONG_PTR app_data[CMOD_DI_OBJECTS];
    DIDEVICEOBJECTDATA *buffer;
    DWORD buffer_size, buffer_start, buffer_count, event_sequence;
    BOOL overflow;
    HANDLE notification;
};

struct DiEffect {
    IDirectInputEffect iface;
    LONG refs;
    DiDevice *device;
    DiEffect *next;
    int kind;
    CmodEffectParams params;
    CmodEffectParams rendered;
    CmodEffectPlayback playback;
};

typedef struct DiFactory {
    IClassFactory iface;
    LONG refs;
    BOOL is8;
} DiFactory;

static const IDirectInput8AVtbl root8_a_vtbl;
static const IDirectInput8WVtbl root8_w_vtbl;
static const IDirectInput7AVtbl root7_a_vtbl;
static const IDirectInput7WVtbl root7_w_vtbl;
static const IDirectInputDevice8AVtbl device_a_vtbl;
static const IDirectInputDevice8WVtbl device_w_vtbl;
static const IDirectInputEffectVtbl effect_vtbl;
static const IClassFactoryVtbl factory_vtbl;

typedef struct DiRuntime {
    ULONG_PTR canonical;
    DWORD layout_size;
    CRITICAL_SECTION lock;
    HANDLE event, thread, mapping_handle;
    DiDevice *head;
    unsigned low, high;
    LARGE_INTEGER frequency;
} DiRuntime;
_Static_assert(sizeof(DiRuntime) <= 4096, "DirectInput private runtime mapping");

static INIT_ONCE state_once = INIT_ONCE_STATIC_INIT;
static DiRuntime fallback_runtime;
static DiRuntime *runtime = &fallback_runtime;
static LONG object_count, server_locks;
#define state_lock (runtime->lock)
#define worker_event (runtime->event)
#define worker_thread (runtime->thread)
#define devices (runtime->head)
#define last_low (runtime->low)
#define last_high (runtime->high)
#define clock_frequency (runtime->frequency)

static void *di_alloc(SIZE_T size) { return HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, size); }
static void di_free(void *ptr) { if (ptr) HeapFree(GetProcessHeap(), 0, ptr); }

static BOOL CALLBACK initialize_state(PINIT_ONCE once, PVOID parameter, PVOID *context)
{
    HANDLE mutex, mapping = NULL;
    DiRuntime *view = NULL;
    WCHAR name[80], mutex_name[80];
    DWORD wait;
    (void)once; (void)parameter; (void)context;
    /* Both proxy DLLs are compiled from this source. Share a canonical process
     * address, not two aliases: Windows critical-section wait queues are keyed
     * by address. This is private process memory, never the Android wire ABI. */
    wsprintfW(name, L"Local\\CMOD_DI_FF_V1_%08lx", GetCurrentProcessId());
    wsprintfW(mutex_name, L"Local\\CMOD_DI_FF_INIT_V1_%08lx", GetCurrentProcessId());
    mutex = CreateMutexW(NULL, FALSE, mutex_name);
    if (mutex) {
        wait = WaitForSingleObject(mutex, 1000);
        if (wait == WAIT_OBJECT_0 || wait == WAIT_ABANDONED) {
            mapping = CreateFileMappingW(INVALID_HANDLE_VALUE, NULL, PAGE_READWRITE, 0, 4096, name);
            if (mapping) view = MapViewOfFile(mapping, FILE_MAP_READ | FILE_MAP_WRITE, 0, 0, 4096);
            if (view) {
                if (!view->canonical) {
                    InitializeCriticalSection(&view->lock);
                    view->event = CreateEventW(NULL, FALSE, FALSE, NULL);
                    QueryPerformanceFrequency(&view->frequency);
                    /* A mapped view alone does not retain a Windows section's
                     * NAME after its last handle closes. Keep the first handle
                     * as well, so the other DirectInput DLL finds this runtime. */
                    view->mapping_handle = mapping;
                    mapping = NULL;
                    view->layout_size = sizeof(*view);
                    view->canonical = (ULONG_PTR)view;
                    runtime = view;
                    view = NULL; /* Canonical view lives until process exit. */
                } else if (view->layout_size == sizeof(*view)) {
                    runtime = (DiRuntime *)view->canonical;
                }
            }
            if (view) UnmapViewOfFile(view);
            if (mapping) CloseHandle(mapping);
            ReleaseMutex(mutex);
        }
        CloseHandle(mutex);
    }
    if (runtime == &fallback_runtime) {
        /* Resource exhaustion must not turn otherwise valid COM calls into an
         * access violation. The normal path shares the P1 mixer across DLLs. */
        InitializeCriticalSection(&state_lock);
        worker_event = CreateEventW(NULL, FALSE, FALSE, NULL);
        QueryPerformanceFrequency(&clock_frequency);
    }
    return TRUE;
}

static void lock_state(void)
{
    InitOnceExecuteOnce(&state_once, initialize_state, NULL, NULL);
    EnterCriticalSection(&state_lock);
}
static void unlock_state(void) { LeaveCriticalSection(&state_lock); }

static ULONGLONG time_us(void)
{
    LARGE_INTEGER value;
    if (!clock_frequency.QuadPart || !QueryPerformanceCounter(&value))
        return GetTickCount64() * 1000;
    return (ULONGLONG)(value.QuadPart / clock_frequency.QuadPart) * 1000000
            + (ULONGLONG)(value.QuadPart % clock_frequency.QuadPart) * 1000000
            / clock_frequency.QuadPart;
}

static BOOL pad_connected(void)
{
    CmodPad pad;
    return cmod_read_pad(0, &pad) != 0;
}

static BOOL foreground_ok(const DiDevice *d)
{
    HWND foreground;
    if (!(d->cooperative_flags & DISCL_FOREGROUND)) return TRUE;
    foreground = GetForegroundWindow();
    return foreground && d->window &&
            GetAncestor(foreground, GA_ROOT) == GetAncestor(d->window, GA_ROOT);
}

static void stop_device_locked(DiDevice *d, BOOL unload)
{
    DiEffect *e;
    for (e = d->effects; e; e = e->next) {
        e->playback.playing = FALSE;
        if (unload) e->playback.downloaded = FALSE;
    }
}

/* All live P1 objects share one mixer, so stopping one effect cannot erase
 * a second object's output. The bridge's source 2 is exclusively DirectInput. */
static void output_locked(ULONGLONG now, BOOL force)
{
    DiDevice *d;
    DiEffect *e;
    double low_energy = 0, high_energy = 0;
    unsigned low, high;
    for (d = devices; d; d = d->next) {
        ULONGLONG sample_time = d->paused ? d->pause_us : now;
        for (e = d->effects; e; e = e->next) {
            double l, h, gain = (double)d->gain / DI_FFNOMINALMAX;
            cmod_effect_sample(e->kind, &e->rendered, &e->playback, sample_time, &l, &h);
            if (!d->acquired || !d->actuators || d->paused) continue;
            low_energy += l * l * gain * gain;
            high_energy += h * h * gain * gain;
        }
    }
    low = low_energy >= 1 ? 65535 : (unsigned)(sqrt(low_energy) * 65535 + 0.5);
    high = high_energy >= 1 ? 65535 : (unsigned)(sqrt(high_energy) * 65535 + 0.5);
    if (force || low != last_low || high != last_high) {
        cmod_rumble(0, low, high, 2);
        last_low = low;
        last_high = high;
    }
}

static DWORD object_offset(int object)
{
    if (object < CMOD_DI_AXES) return object * sizeof(LONG);
    if (object == CMOD_DI_AXES) return DIJOFS_POV(0);
    return DIJOFS_BUTTON(object - CMOD_DI_AXES - 1);
}

static DWORD object_type(int object)
{
    if (object < CMOD_DI_AXES)
        return DIDFT_ABSAXIS | DIDFT_MAKEINSTANCE(object)
                | (object < 2 ? DIDFT_FFACTUATOR : 0);
    if (object == CMOD_DI_AXES) return DIDFT_POV | DIDFT_MAKEINSTANCE(0);
    return DIDFT_PSHBUTTON | DIDFT_MAKEINSTANCE(object - CMOD_DI_AXES - 1);
}

static const GUID *object_guid(int object)
{
    static const GUID *const axes[] = {
        &GUID_XAxis, &GUID_YAxis, &GUID_ZAxis, &GUID_RxAxis, &GUID_RyAxis, &GUID_RzAxis
    };
    if (object < CMOD_DI_AXES) return axes[object];
    return object == CMOD_DI_AXES ? &GUID_POV : &GUID_Button;
}

static DWORD mapped_offset(const DiDevice *d, int object)
{
    DWORD i;
    for (i = 0; i < d->map_count; ++i)
        if (d->map[i].object == object) return d->map[i].offset;
    return object_offset(object);
}

static int find_object(const DiDevice *d, DWORD object, DWORD how)
{
    int i;
    if (how == DIPH_BYOFFSET && d->map) {
        DWORD n;
        for (n = 0; n < d->map_count; ++n)
            if (d->map[n].offset == object) return d->map[n].object;
        return -1;
    }
    for (i = 0; i < CMOD_DI_OBJECTS; ++i) {
        if (how == DIPH_BYOFFSET && object_offset(i) == object) return i;
        if (how == DIPH_BYID && (object_type(i) & 0x00ffffff) == (object & 0x00ffffff))
            return i;
    }
    return -1;
}

static DWORD axis_value(const DiDevice *d, int axis, int value, BOOL trigger)
{
    LONGLONG normalized = trigger ? (LONGLONG)value * 10000 / 255
            : (LONGLONG)value * 10000 / (value < 0 ? 32768 : 32767);
    LONGLONG magnitude = normalized < 0 ? -normalized : normalized;
    DWORD dead = d->deadzone[axis], saturation = d->saturation[axis];
    if (magnitude <= dead) normalized = 0;
    else {
        magnitude = saturation <= dead || magnitude >= saturation ? 10000
                : (magnitude - dead) * 10000 / (saturation - dead);
        normalized = normalized < 0 ? -magnitude : magnitude;
    }
    if (!trigger) normalized = (normalized + 10000) / 2;
    return (DWORD)((LONGLONG)d->minimum[axis]
            + ((LONGLONG)d->maximum[axis] - d->minimum[axis]) * normalized / 10000);
}

static void queue_event_locked(DiDevice *d, int object, DWORD value)
{
    DWORD i;
    if (d->notification) SetEvent(d->notification);
    if (!d->buffer_size) return;
    for (i = 0; i < d->map_count; ++i) {
        DIDEVICEOBJECTDATA *event;
        DWORD position;
        if (d->map[i].object != object) continue;
        if (d->buffer_count == d->buffer_size) {
            d->buffer_start = (d->buffer_start + 1) % d->buffer_size;
            --d->buffer_count;
            d->overflow = TRUE;
        }
        position = (d->buffer_start + d->buffer_count++) % d->buffer_size;
        event = &d->buffer[position];
        event->dwOfs = d->map[i].offset;
        event->dwData = value;
        event->dwTimeStamp = GetTickCount();
        event->dwSequence = ++d->event_sequence;
        event->uAppData = d->app_data[object];
    }
}

static void update_pad_locked(DiDevice *d, const CmodPad *p)
{
    static const WORD buttons[10] = {0x1000,0x2000,0x4000,0x8000,0x0100,0x0200,0x0020,0x0010,0x0040,0x0080};
    DWORD values[CMOD_DI_OBJECTS];
    int i, x = !!(p->buttons & 8) - !!(p->buttons & 4);
    int y = !!(p->buttons & 2) - !!(p->buttons & 1);
    values[0] = axis_value(d, 0, p->lx, FALSE);
    values[1] = axis_value(d, 1, -(int)p->ly, FALSE);
    values[2] = axis_value(d, 2, p->lt, TRUE);
    values[3] = axis_value(d, 3, p->rx, FALSE);
    values[4] = axis_value(d, 4, -(int)p->ry, FALSE);
    values[5] = axis_value(d, 5, p->rt, TRUE);
    if (!x && !y) values[6] = 0xffffffff;
    else if (y < 0) values[6] = x < 0 ? 31500 : (x > 0 ? 4500 : 0);
    else if (y > 0) values[6] = x < 0 ? 22500 : (x > 0 ? 13500 : 18000);
    else values[6] = x < 0 ? 27000 : 9000;
    for (i = 0; i < 10; ++i) values[7 + i] = p->buttons & buttons[i] ? 0x80 : 0;
    values[17] = p->lt >= 128 ? 0x80 : 0;
    values[18] = p->rt >= 128 ? 0x80 : 0;
    for (i = 0; i < CMOD_DI_OBJECTS; ++i) {
        if (d->baseline && d->values[i] != values[i]) queue_event_locked(d, i, values[i]);
        d->values[i] = values[i];
    }
    d->baseline = TRUE;
}

static HRESULT refresh_locked(DiDevice *d, BOOL connected, const CmodPad *pad)
{
    if (!d->acquired) return DIERR_NOTACQUIRED;
    if (!connected || !foreground_ok(d)) {
        d->acquired = FALSE;
        d->baseline = FALSE;
        stop_device_locked(d, TRUE);
        output_locked(time_us(), TRUE);
        return DIERR_INPUTLOST;
    }
    update_pad_locked(d, pad);
    return DI_OK;
}

static DWORD WINAPI effect_worker(void *parameter)
{
    HMODULE pin = (HMODULE)parameter;
    for (;;) {
        DiDevice *d;
        CmodPad pad;
        BOOL active = FALSE, connected = cmod_read_pad(0, &pad) != 0;
        lock_state();
        if (!devices) {
            HANDLE handle = worker_thread;
            output_locked(time_us(), TRUE);
            worker_thread = NULL;
            CloseHandle(handle);
            unlock_state();
            InterlockedDecrement(&object_count);
            FreeLibraryAndExitThread(pin, 0);
            return 0;
        }
        for (d = devices; d; d = d->next) {
            DiEffect *e;
            if (!d->acquired) continue;
            refresh_locked(d, connected, &pad);
            if (!d->acquired) continue;
            if (d->buffer_size || d->notification) active = TRUE;
            if (!d->paused) for (e = d->effects; e; e = e->next)
                if (e->playback.playing) active = TRUE;
        }
        output_locked(time_us(), FALSE);
        unlock_state();
        WaitForSingleObject(worker_event, active ? CMOD_DI_TICK_US / 1000 : INFINITE);
    }
}

static HRESULT ensure_worker_locked(void)
{
    HMODULE pin;
    if (worker_thread) { SetEvent(worker_event); return DI_OK; }
    if (!worker_event) return E_OUTOFMEMORY;
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS,
            (LPCWSTR)(ULONG_PTR)effect_worker, &pin)) return HRESULT_FROM_WIN32(GetLastError());
    InterlockedIncrement(&object_count);
    worker_thread = CreateThread(NULL, 0, effect_worker, pin, 0, NULL);
    if (!worker_thread) {
        DWORD error = GetLastError();
        InterlockedDecrement(&object_count);
        FreeLibrary(pin);
        return HRESULT_FROM_WIN32(error);
    }
    return DI_OK;
}

static DiDevice *device_from_a(IDirectInputDevice8A *p) { return CONTAINING_RECORD(p, DiDevice, a); }
static DiDevice *device_from_w(IDirectInputDevice8W *p) { return CONTAINING_RECORD(p, DiDevice, w); }
static DiEffect *effect_from_iface(IDirectInputEffect *p) { return CONTAINING_RECORD(p, DiEffect, iface); }

static ULONG device_addref(DiDevice *d) { return InterlockedIncrement(&d->refs); }

static ULONG device_release(DiDevice *d)
{
    ULONG refs = InterlockedDecrement(&d->refs);
    if (!refs) {
        DiDevice **link;
        lock_state();
        for (link = &devices; *link && *link != d; link = &(*link)->next) {}
        if (*link) *link = d->next;
        output_locked(time_us(), TRUE);
        if (worker_event) SetEvent(worker_event);
        unlock_state();
        di_free(d->map);
        di_free(d->buffer);
        di_free(d);
        InterlockedDecrement(&object_count);
    }
    return refs;
}

static HRESULT device_query(DiDevice *d, REFIID iid, void **out)
{
    if (!out) return E_POINTER;
    *out = NULL;
    if (!iid) return E_POINTER;
    if (IsEqualGUID(iid, &cmod_iid_unknown)) *out = &d->a;
    else if (d->is8 && IsEqualGUID(iid, &IID_IDirectInputDevice8A)) *out = &d->a;
    else if (d->is8 && IsEqualGUID(iid, &IID_IDirectInputDevice8W)) *out = &d->w;
    else if (!d->is8 && (IsEqualGUID(iid, &IID_IDirectInputDeviceA)
            || IsEqualGUID(iid, &IID_IDirectInputDevice2A)
            || IsEqualGUID(iid, &IID_IDirectInputDevice7A))) *out = &d->a;
    else if (!d->is8 && (IsEqualGUID(iid, &IID_IDirectInputDeviceW)
            || IsEqualGUID(iid, &IID_IDirectInputDevice2W)
            || IsEqualGUID(iid, &IID_IDirectInputDevice7W))) *out = &d->w;
    if (!*out) return E_NOINTERFACE;
    device_addref(d);
    return DI_OK;
}

static DiDevice *device_new(DWORD version, BOOL is8)
{
    DiDevice *d = di_alloc(sizeof(*d));
    int i;
    if (!d) return NULL;
    d->a.lpVtbl = &device_a_vtbl;
    d->w.lpVtbl = &device_w_vtbl;
    d->refs = 1;
    d->version = version;
    d->is8 = is8;
    d->gain = DI_FFNOMINALMAX;
    d->actuators = TRUE;
    for (i = 0; i < CMOD_DI_AXES; ++i) {
        d->maximum[i] = 65535;
        d->saturation[i] = DI_FFNOMINALMAX;
    }
    for (i = 0; i < CMOD_DI_OBJECTS; ++i) d->app_data[i] = ~(ULONG_PTR)0;
    InterlockedIncrement(&object_count);
    lock_state();
    d->next = devices;
    devices = d;
    unlock_state();
    return d;
}

static DWORD device_type(BOOL is8)
{
    return is8 ? DI8DEVTYPE_GAMEPAD | (DI8DEVTYPEGAMEPAD_STANDARD << 8)
            : DIDEVTYPE_JOYSTICK | (DIDEVTYPEJOYSTICK_GAMEPAD << 8);
}

static void instance_a(DIDEVICEINSTANCEA *info, DWORD version, BOOL is8)
{
    memset(info, 0, sizeof(*info));
    info->dwSize = version < 0x0500 ? sizeof(DIDEVICEINSTANCE_DX3A) : sizeof(*info);
    info->guidInstance = cmod_instance;
    info->guidProduct = cmod_product;
    info->guidFFDriver = cmod_ff_driver;
    info->dwDevType = device_type(is8);
    lstrcpyA(info->tszInstanceName, "CMOD Virtual Force Feedback Gamepad P1");
    lstrcpyA(info->tszProductName, "CMOD Virtual Force Feedback Gamepad");
    info->wUsagePage = 1;
    info->wUsage = 5;
}

static void instance_w(DIDEVICEINSTANCEW *info, DWORD version, BOOL is8)
{
    memset(info, 0, sizeof(*info));
    info->dwSize = version < 0x0500 ? sizeof(DIDEVICEINSTANCE_DX3W) : sizeof(*info);
    info->guidInstance = cmod_instance;
    info->guidProduct = cmod_product;
    info->guidFFDriver = cmod_ff_driver;
    info->dwDevType = device_type(is8);
    lstrcpyW(info->tszInstanceName, L"CMOD Virtual Force Feedback Gamepad P1");
    lstrcpyW(info->tszProductName, L"CMOD Virtual Force Feedback Gamepad");
    info->wUsagePage = 1;
    info->wUsage = 5;
}

static BOOL object_matches(int object, DWORD flags)
{
    DWORD type = object_type(object);
    if ((flags & DIDFT_FFACTUATOR) && !(type & DIDFT_FFACTUATOR)) return FALSE;
    if (flags & (DIDFT_FFEFFECTTRIGGER | DIDFT_COLLECTION)) return FALSE;
    if (DIDFT_GETTYPE(flags) && !(DIDFT_GETTYPE(flags) & DIDFT_GETTYPE(type))) return FALSE;
    return TRUE;
}

static void object_a(const DiDevice *d, int object, DIDEVICEOBJECTINSTANCEA *info)
{
    static const char *const names[] = {"X Axis", "Y Axis", "Left Trigger", "RX Axis", "RY Axis", "Right Trigger", "POV"};
    memset(info, 0, sizeof(*info));
    info->dwSize = d->version < 0x0500 ? sizeof(DIDEVICEOBJECTINSTANCE_DX3A) : sizeof(*info);
    info->guidType = *object_guid(object);
    info->dwOfs = mapped_offset(d, object);
    info->dwType = object_type(object);
    info->dwFlags = object < CMOD_DI_AXES ? DIDOI_ASPECTPOSITION : 0;
    if (object < 2) {
        info->dwFlags |= DIDOI_FFACTUATOR;
        info->dwFFMaxForce = DI_FFNOMINALMAX;
        info->dwFFForceResolution = 1;
    }
    if (object <= CMOD_DI_AXES) lstrcpyA(info->tszName, names[object]);
    else wsprintfA(info->tszName, "Button %u", object - CMOD_DI_AXES);
}

static HRESULT device_capabilities(DiDevice *d, DIDEVCAPS *caps)
{
    DIDEVCAPS value;
    DWORD size;
    if (!caps) return E_POINTER;
    size = caps->dwSize;
    if (size != sizeof(DIDEVCAPS) && size != sizeof(DIDEVCAPS_DX3)) return DIERR_INVALIDPARAM;
    memset(&value, 0, sizeof(value));
    value.dwSize = size;
    value.dwFlags = DIDC_EMULATED | DIDC_FORCEFEEDBACK | DIDC_FFATTACK | DIDC_FFFADE;
    if (pad_connected()) value.dwFlags |= DIDC_ATTACHED;
#ifdef DIDC_STARTDELAY
    value.dwFlags |= DIDC_STARTDELAY;
#endif
    value.dwDevType = device_type(d->is8);
    value.dwAxes = CMOD_DI_AXES;
    value.dwButtons = CMOD_DI_BUTTONS;
    value.dwPOVs = 1;
    value.dwFFSamplePeriod = value.dwFFMinTimeResolution = CMOD_DI_TICK_US;
    value.dwFFDriverVersion = 0x00010000;
    memcpy(caps, &value, size);
    return DI_OK;
}

static HRESULT device_set_format(DiDevice *d, LPCDIDATAFORMAT format)
{
    DiMap *map;
    BOOL used[CMOD_DI_OBJECTS] = {FALSE};
    DWORD i, j;
    HRESULT hr = DI_OK;
    if (!format) return E_POINTER;
    if (format->dwSize != sizeof(*format) || format->dwObjSize < sizeof(DIOBJECTDATAFORMAT)
            || format->dwObjSize > 1024 || !format->dwDataSize || format->dwDataSize > CMOD_DI_MAX_FORMAT
            || !format->dwNumObjs || format->dwNumObjs > CMOD_DI_MAX_MAP || !format->rgodf)
        return DIERR_INVALIDPARAM;
    if (format->dwFlags != DIDF_ABSAXIS) return DIERR_UNSUPPORTED;
    map = di_alloc(format->dwNumObjs * sizeof(*map));
    if (!map) return E_OUTOFMEMORY;
    for (i = 0; i < format->dwNumObjs; ++i) {
        const DIOBJECTDATAFORMAT *entry = (const DIOBJECTDATAFORMAT *)
                ((const BYTE *)format->rgodf + i * format->dwObjSize);
        int object;
        DWORD type = DIDFT_GETTYPE(entry->dwType);
        DWORD instance = DIDFT_GETINSTANCE(entry->dwType);
        map[i].object = -1;
        map[i].offset = entry->dwOfs;
        map[i].pov = !!(type & DIDFT_POV);
        map[i].width = type & DIDFT_BUTTON ? 1 : 4;
        if (!type || entry->dwOfs > format->dwDataSize
                || map[i].width > format->dwDataSize - entry->dwOfs
                || (map[i].width == 4 && entry->dwOfs % 4)) { hr = DIERR_INVALIDPARAM; break; }
        for (j = 0; j < i; ++j)
            if (map[j].offset < map[i].offset + map[i].width
                    && map[i].offset < map[j].offset + map[j].width) break;
        if (j != i) { hr = DIERR_INVALIDPARAM; break; }
        for (object = 0; object < CMOD_DI_OBJECTS; ++object) {
            if (used[object] || !object_matches(object, entry->dwType)) continue;
            if (instance != DIDFT_GETINSTANCE(DIDFT_ANYINSTANCE)
                    && instance != DIDFT_GETINSTANCE(object_type(object))) continue;
            if (entry->pguid && !IsEqualGUID(entry->pguid, object_guid(object))) continue;
            if (object < CMOD_DI_AXES && (entry->dwFlags & DIDOI_ASPECTMASK)
                    && (entry->dwFlags & DIDOI_ASPECTMASK) != DIDOI_ASPECTPOSITION) continue;
            map[i].object = object;
            used[object] = TRUE;
            break;
        }
        if (map[i].object < 0 && !(entry->dwType & DIDFT_OPTIONAL)) { hr = DIERR_OBJECTNOTFOUND; break; }
    }
    lock_state();
    if (SUCCEEDED(hr) && d->acquired) hr = DIERR_ACQUIRED;
    if (SUCCEEDED(hr)) {
        di_free(d->map);
        d->map = map;
        d->map_count = format->dwNumObjs;
        d->data_size = format->dwDataSize;
        d->buffer_count = d->buffer_start = 0;
        d->overflow = d->baseline = FALSE;
        map = NULL;
    }
    unlock_state();
    di_free(map);
    return hr;
}

static HRESULT device_acquire(DiDevice *d)
{
    CmodPad pad;
    BOOL connected = cmod_read_pad(0, &pad) != 0;
    HRESULT hr = DI_OK;
    lock_state();
    if (!d->map || !d->cooperative) hr = DIERR_INVALIDPARAM;
    else if (!connected) hr = DIERR_INPUTLOST;
    else if (!foreground_ok(d)) hr = DIERR_OTHERAPPHASPRIO;
    else if (d->acquired) hr = S_FALSE;
    else {
        d->acquired = TRUE;
        d->baseline = d->overflow = FALSE;
        d->buffer_count = d->buffer_start = 0;
        update_pad_locked(d, &pad);
        if (d->buffer_size || d->notification) {
            hr = ensure_worker_locked();
            if (FAILED(hr)) d->acquired = FALSE;
        }
    }
    unlock_state();
    return hr;
}

static HRESULT device_unacquire(DiDevice *d)
{
    lock_state();
    d->acquired = d->baseline = FALSE;
    d->paused = FALSE;
    stop_device_locked(d, TRUE);
    output_locked(time_us(), TRUE);
    if (worker_event) SetEvent(worker_event);
    unlock_state();
    return DI_OK;
}

static HRESULT device_poll(DiDevice *d)
{
    CmodPad pad;
    BOOL connected = cmod_read_pad(0, &pad) != 0;
    HRESULT hr;
    lock_state();
    hr = refresh_locked(d, connected, &pad);
    unlock_state();
    return hr;
}

static HRESULT device_state(DiDevice *d, DWORD size, void *state)
{
    CmodPad pad;
    BOOL connected;
    HRESULT hr;
    DWORD i;
    if (!state) return E_POINTER;
    connected = cmod_read_pad(0, &pad) != 0;
    lock_state();
    if (!d->map || size != d->data_size) hr = DIERR_INVALIDPARAM;
    else if (SUCCEEDED(hr = refresh_locked(d, connected, &pad))) {
        memset(state, 0, size);
        for (i = 0; i < d->map_count; ++i) {
            DWORD value = d->map[i].object >= 0 ? d->values[d->map[i].object]
                    : (d->map[i].pov ? 0xffffffff : 0);
            memcpy((BYTE *)state + d->map[i].offset, &value, d->map[i].width);
        }
    }
    unlock_state();
    return hr;
}

static HRESULT device_data(DiDevice *d, DWORD stride, DIDEVICEOBJECTDATA *data, DWORD *count, DWORD flags)
{
    CmodPad pad;
    BOOL connected;
    HRESULT hr;
    DWORD n, i;
    if (!count) return E_POINTER;
    if ((stride != sizeof(DIDEVICEOBJECTDATA) && stride != 4 * sizeof(DWORD))
            || (flags & ~DIGDD_PEEK)) return DIERR_INVALIDPARAM;
    connected = cmod_read_pad(0, &pad) != 0;
    lock_state();
    if (!d->buffer_size) hr = DIERR_NOTBUFFERED;
    else if (SUCCEEDED(hr = refresh_locked(d, connected, &pad))) {
        n = *count < d->buffer_count ? *count : d->buffer_count;
        if (data) for (i = 0; i < n; ++i)
            memcpy((BYTE *)data + (SIZE_T)i * stride,
                    &d->buffer[(d->buffer_start + i) % d->buffer_size], stride);
        *count = n;
        hr = d->overflow ? DI_BUFFEROVERFLOW : DI_OK;
        if (!(flags & DIGDD_PEEK)) {
            d->buffer_start = (d->buffer_start + n) % d->buffer_size;
            d->buffer_count -= n;
            d->overflow = FALSE;
        }
    } else *count = 0;
    unlock_state();
    return hr;
}

static HRESULT device_cooperative(DiDevice *d, HWND window, DWORD flags)
{
    HRESULT hr = DI_OK;
    if ((flags & ~(DISCL_EXCLUSIVE | DISCL_NONEXCLUSIVE | DISCL_FOREGROUND | DISCL_BACKGROUND))
            || (!(flags & DISCL_EXCLUSIVE) == !(flags & DISCL_NONEXCLUSIVE))
            || (!(flags & DISCL_FOREGROUND) == !(flags & DISCL_BACKGROUND))
            || ((flags & DISCL_FOREGROUND) && !window) || (window && !IsWindow(window)))
        return DIERR_INVALIDPARAM;
    lock_state();
    if (d->acquired) hr = DIERR_ACQUIRED;
    else {
        d->window = window;
        d->cooperative_flags = flags;
        d->cooperative = TRUE;
    }
    unlock_state();
    return hr;
}

static HRESULT device_notification(DiDevice *d, HANDLE event)
{
    HRESULT hr = DI_OK;
    lock_state();
    if (d->acquired) hr = DIERR_ACQUIRED;
    else d->notification = event;
    unlock_state();
    return hr;
}

/* DIPROP_* are small integer pseudo-GUIDs, not readable GUID objects. */
static ULONG_PTR property_id(REFGUID property) { return (ULONG_PTR)property; }

static HRESULT device_property(DiDevice *d, REFGUID property, DIPROPHEADER *header, BOOL set)
{
    ULONG_PTR id = property_id(property);
    HRESULT hr = DI_OK;
    int object = -1, i;
    DWORD value = 0;
    if (!header) return E_POINTER;
    if (header->dwHeaderSize != sizeof(DIPROPHEADER)) return DIERR_INVALIDPARAM;
    if (id != 1 && id != 2 && id != 3 && id != 4 && id != 5 && id != 6
            && id != 7 && id != 8 && id != 9 && id != 22) return DIERR_UNSUPPORTED;
    if (header->dwSize != (id == 4 ? sizeof(DIPROPRANGE)
            : (id == 22 ? sizeof(DIPROPPOINTER) : sizeof(DIPROPDWORD)))) return DIERR_INVALIDPARAM;
    lock_state();
    if (header->dwHow != DIPH_DEVICE) {
        object = find_object(d, header->dwObj, header->dwHow);
        if (object < 0) hr = DIERR_OBJECTNOTFOUND;
    } else if (header->dwObj) hr = DIERR_INVALIDPARAM;
    if (SUCCEEDED(hr) && (id == 1 || id == 2 || id == 7 || id == 8 || id == 9)
            && header->dwHow != DIPH_DEVICE) hr = DIERR_INVALIDPARAM;
    if (SUCCEEDED(hr) && (id == 3 || id == 4 || id == 5 || id == 6)
            && object >= CMOD_DI_AXES) hr = DIERR_INVALIDPARAM;
    if (SUCCEEDED(hr) && id == 22 && object < 0) hr = DIERR_INVALIDPARAM;
    if (SUCCEEDED(hr) && set && d->acquired && id != 7) hr = DIERR_ACQUIRED;
    if (FAILED(hr)) { unlock_state(); return hr; }
    if (id != 4 && id != 22) value = ((DIPROPDWORD *)header)->dwData;
    if (set) switch (id) {
    case 1:
        if (value > CMOD_DI_MAX_BUFFER) hr = DIERR_INVALIDPARAM;
        else {
            DIDEVICEOBJECTDATA *buffer = value ? di_alloc(value * sizeof(*buffer)) : NULL;
            if (value && !buffer) hr = E_OUTOFMEMORY;
            else {
                di_free(d->buffer); d->buffer = buffer; d->buffer_size = value;
                d->buffer_start = d->buffer_count = 0; d->overflow = FALSE;
            }
        }
        break;
    case 2: if (value != DIPROPAXISMODE_ABS) hr = DIERR_UNSUPPORTED; break;
    case 3: case 8: hr = DIERR_UNSUPPORTED; break;
    case 4: {
        DIPROPRANGE *range = (DIPROPRANGE *)header;
        if (range->lMin >= range->lMax) hr = DIERR_INVALIDPARAM;
        else for (i = 0; i < CMOD_DI_AXES; ++i) if (object < 0 || object == i) {
            d->minimum[i] = range->lMin; d->maximum[i] = range->lMax;
        }
        break;
    }
    case 5: case 6:
        if (value > DI_FFNOMINALMAX || (id == 6 && !value)) hr = DIERR_INVALIDPARAM;
        else for (i = 0; i < CMOD_DI_AXES; ++i) if (object < 0 || object == i)
            (id == 5 ? d->deadzone : d->saturation)[i] = value;
        break;
    case 7:
        if (value > DI_FFNOMINALMAX) hr = DIERR_INVALIDPARAM;
        else { d->gain = value; output_locked(time_us(), TRUE); }
        break;
    case 9: if (value != DIPROPAUTOCENTER_OFF) hr = DIERR_UNSUPPORTED; break;
    case 22: d->app_data[object] = ((DIPROPPOINTER *)header)->uData; break;
    } else switch (id) {
    case 1: value = d->buffer_size; break;
    case 2: value = DIPROPAXISMODE_ABS; break;
    case 3: value = 1; break;
    case 4:
        ((DIPROPRANGE *)header)->lMin = d->minimum[object < 0 ? 0 : object];
        ((DIPROPRANGE *)header)->lMax = d->maximum[object < 0 ? 0 : object];
        break;
    case 5: value = d->deadzone[object < 0 ? 0 : object]; break;
    case 6: value = d->saturation[object < 0 ? 0 : object]; break;
    case 7: value = d->gain; break;
    case 8: {
        DiEffect *e;
        value = 0;
        for (e = d->effects; e; e = e->next) if (e->playback.downloaded) ++value;
        value = value * 100 / CMOD_DI_MAX_EFFECTS;
        break;
    }
    case 9: value = DIPROPAUTOCENTER_OFF; break;
    case 22: ((DIPROPPOINTER *)header)->uData = d->app_data[object]; break;
    }
    if (!set && id != 4 && id != 22 && SUCCEEDED(hr)) ((DIPROPDWORD *)header)->dwData = value;
    unlock_state();
    return hr;
}

static HRESULT effect_download_locked(DiEffect *e)
{
    DiDevice *d = e->device;
    if (!d->acquired || !(d->cooperative_flags & DISCL_EXCLUSIVE))
        return DIERR_NOTEXCLUSIVEACQUIRED;
    if (!foreground_ok(d)) return DIERR_INPUTLOST;
    if (!cmod_effect_complete(e->kind, &e->params)) return DIERR_INCOMPLETEEFFECT;
    e->rendered = e->params;
    e->playback.downloaded = TRUE;
    return DI_OK;
}

static HRESULT effect_start_locked(DiEffect *e, DWORD iterations, DWORD flags)
{
    DiEffect *other;
    HRESULT hr;
    if (!iterations || (flags & ~(DIES_SOLO | DIES_NODOWNLOAD))) return DIERR_INVALIDPARAM;
    if (!e->device->acquired || !(e->device->cooperative_flags & DISCL_EXCLUSIVE))
        return DIERR_NOTEXCLUSIVEACQUIRED;
    if (!foreground_ok(e->device)) return DIERR_INPUTLOST;
    if (flags & DIES_NODOWNLOAD) {
        if (!e->playback.downloaded) return DIERR_NOTDOWNLOADED;
    } else if (FAILED(hr = effect_download_locked(e))) return hr;
    if (FAILED(hr = ensure_worker_locked())) return hr;
    if (flags & DIES_SOLO)
        for (other = e->device->effects; other; other = other->next) other->playback.playing = FALSE;
    e->playback.iterations = iterations;
    e->playback.started_us = e->device->paused ? e->device->pause_us : time_us();
    e->playback.playing = TRUE;
    output_locked(time_us(), TRUE);
    SetEvent(worker_event);
    return DI_OK;
}

static BOOL valid_effect_size(DWORD size)
{
    return size == sizeof(DIEFFECT) || size == sizeof(DIEFFECT_DX5);
}

static HRESULT effect_parameters_locked(DiEffect *e, LPCDIEFFECT input, DWORD flags)
{
    CmodEffectParams p = e->params;
    DWORD control = flags & (DIEP_START | DIEP_NORESTART | DIEP_NODOWNLOAD);
    DWORD selected = flags & DIEP_ALLPARAMS;
    DWORD i, coordinates, object_mode;
    HRESULT hr;
    if (!input) return E_POINTER;
    if (!valid_effect_size(input->dwSize) || (flags & ~(DIEP_ALLPARAMS | DIEP_START | DIEP_NORESTART | DIEP_NODOWNLOAD))
            || (control && (control & (control - 1)))) return DIERR_INVALIDPARAM;
    if ((selected & DIEP_STARTDELAY) && input->dwSize != sizeof(DIEFFECT)) return DIERR_INVALIDPARAM;
    if (selected & (DIEP_AXES | DIEP_DIRECTION)) {
        coordinates = input->dwFlags & (DIEFF_CARTESIAN | DIEFF_POLAR | DIEFF_SPHERICAL);
        object_mode = input->dwFlags & (DIEFF_OBJECTIDS | DIEFF_OBJECTOFFSETS);
        if ((input->dwFlags & ~(DIEFF_OBJECTIDS | DIEFF_OBJECTOFFSETS | DIEFF_CARTESIAN | DIEFF_POLAR | DIEFF_SPHERICAL))
                || !coordinates || (coordinates & (coordinates - 1)) || !object_mode
                || (object_mode & (object_mode - 1)) || input->cAxes < 1 || input->cAxes > 2)
            return DIERR_INVALIDPARAM;
        if (selected & DIEP_AXES) {
            if (!input->rgdwAxes) return E_POINTER;
            if (p.axes_count != input->cAxes) p.present &= ~DIEP_DIRECTION;
            p.axes_count = input->cAxes;
            for (i = 0; i < p.axes_count; ++i) {
                p.axes[i] = find_object(e->device, input->rgdwAxes[i],
                        object_mode == DIEFF_OBJECTIDS ? DIPH_BYID : DIPH_BYOFFSET);
                if (p.axes[i] < 0 || p.axes[i] > 1 || (i && p.axes[i] == p.axes[0]))
                    return DIERR_INVALIDPARAM;
            }
            p.flags = (p.flags & ~(DIEFF_OBJECTIDS | DIEFF_OBJECTOFFSETS)) | object_mode;
        }
        if (selected & DIEP_DIRECTION) {
            if (!input->rglDirection) return E_POINTER;
            if (input->cAxes != p.axes_count) return DIERR_INVALIDPARAM;
            p.direction[0] = input->rglDirection[0];
            p.direction[1] = coordinates == DIEFF_CARTESIAN && input->cAxes == 2 ? input->rglDirection[1] : 0;
            if (coordinates != DIEFF_CARTESIAN && (p.direction[0] < 0 || p.direction[0] >= 36000))
                return DIERR_INVALIDPARAM;
            p.flags = (p.flags & ~(DIEFF_CARTESIAN | DIEFF_POLAR | DIEFF_SPHERICAL)) | coordinates;
        }
    }
    if (selected & DIEP_DURATION) p.duration = input->dwDuration;
    if (selected & DIEP_SAMPLEPERIOD) p.sample_period = input->dwSamplePeriod;
    if (selected & DIEP_GAIN) {
        if (input->dwGain > DI_FFNOMINALMAX) return DIERR_INVALIDPARAM;
        p.gain = input->dwGain;
    }
    if (selected & DIEP_TRIGGERBUTTON) {
        if (input->dwTriggerButton != DIEB_NOTRIGGER) return DIERR_UNSUPPORTED;
        p.trigger = input->dwTriggerButton;
    }
    if (selected & DIEP_TRIGGERREPEATINTERVAL) p.trigger_repeat = input->dwTriggerRepeatInterval;
    if (selected & DIEP_STARTDELAY) p.start_delay = input->dwStartDelay;
    if (selected & DIEP_ENVELOPE) {
        p.has_envelope = input->lpEnvelope != NULL;
        if (p.has_envelope) {
            if (input->lpEnvelope->dwSize != sizeof(DIENVELOPE)
                    || input->lpEnvelope->dwAttackLevel > DI_FFNOMINALMAX
                    || input->lpEnvelope->dwFadeLevel > DI_FFNOMINALMAX) return DIERR_INVALIDPARAM;
            p.envelope = *input->lpEnvelope;
        }
    }
    if (selected & DIEP_TYPESPECIFICPARAMS) {
        DWORD size = cmod_effect_data_size(e->kind);
        if (!input->lpvTypeSpecificParams) return E_POINTER;
        if (input->cbTypeSpecificParams != size) return DIERR_INVALIDPARAM;
        memcpy(&p.data, input->lpvTypeSpecificParams, size);
        if (e->kind == CMOD_EFFECT_CONSTANT) {
            if (p.data.constant.lMagnitude < -DI_FFNOMINALMAX || p.data.constant.lMagnitude > DI_FFNOMINALMAX)
                return DIERR_INVALIDPARAM;
        } else if (e->kind == CMOD_EFFECT_RAMP) {
            if (p.data.ramp.lStart < -DI_FFNOMINALMAX || p.data.ramp.lStart > DI_FFNOMINALMAX
                    || p.data.ramp.lEnd < -DI_FFNOMINALMAX || p.data.ramp.lEnd > DI_FFNOMINALMAX)
                return DIERR_INVALIDPARAM;
        } else if (p.data.periodic.dwMagnitude > DI_FFNOMINALMAX
                || p.data.periodic.lOffset < -DI_FFNOMINALMAX || p.data.periodic.lOffset > DI_FFNOMINALMAX
                || p.data.periodic.dwPhase >= 36000 || !p.data.periodic.dwPeriod) return DIERR_INVALIDPARAM;
    }
    p.present |= selected;
    if (e->kind == CMOD_EFFECT_RAMP && p.duration == INFINITE
            && (p.present & DIEP_DURATION)) return DIERR_UNSUPPORTED;
    e->params = p;
    if (control & DIEP_NODOWNLOAD) return DI_OK;
    if (control & DIEP_START) return effect_start_locked(e, 1, 0);
    hr = effect_download_locked(e);
    if (hr == (HRESULT)DIERR_NOTEXCLUSIVEACQUIRED) return DI_DOWNLOADSKIPPED;
    if (SUCCEEDED(hr)) output_locked(time_us(), TRUE);
    return hr;
}

static HRESULT WINAPI effect_query(IDirectInputEffect *iface, REFIID iid, void **out)
{
    DiEffect *e = effect_from_iface(iface);
    if (!out) return E_POINTER;
    *out = NULL;
    if (!iid) return E_POINTER;
    if (!IsEqualGUID(iid, &cmod_iid_unknown) && !IsEqualGUID(iid, &IID_IDirectInputEffect)) return E_NOINTERFACE;
    *out = iface;
    InterlockedIncrement(&e->refs);
    return DI_OK;
}

static ULONG WINAPI effect_addref(IDirectInputEffect *iface)
{
    return InterlockedIncrement(&effect_from_iface(iface)->refs);
}

static ULONG WINAPI effect_release(IDirectInputEffect *iface)
{
    DiEffect *e = effect_from_iface(iface);
    ULONG refs;
    /* The enumeration list is weak: protect the final decrement as well as
     * unlinking so EnumCreatedEffectObjects cannot resurrect a zero refcount. */
    lock_state();
    refs = InterlockedDecrement(&e->refs);
    if (!refs) {
        DiDevice *d = e->device;
        DiEffect **link;
        for (link = &d->effects; *link && *link != e; link = &(*link)->next) {}
        if (*link) { *link = e->next; --d->effect_count; }
        output_locked(time_us(), TRUE);
        unlock_state();
        di_free(e);
        InterlockedDecrement(&object_count);
        device_release(d);
    } else unlock_state();
    return refs;
}

static HRESULT WINAPI effect_initialize(IDirectInputEffect *iface, HINSTANCE instance, DWORD version, REFGUID guid)
{
    DiEffect *e = effect_from_iface(iface);
    (void)instance;
    if (!guid) return E_POINTER;
    if (version != e->device->version || !IsEqualGUID(guid, cmod_effect_guid(e->kind))) return DIERR_INVALIDPARAM;
    return DI_OK;
}

static HRESULT WINAPI effect_guid(IDirectInputEffect *iface, GUID *guid)
{
    if (!guid) return E_POINTER;
    *guid = *cmod_effect_guid(effect_from_iface(iface)->kind);
    return DI_OK;
}

static HRESULT WINAPI effect_get_parameters(IDirectInputEffect *iface, DIEFFECT *output, DWORD flags)
{
    DiEffect *e = effect_from_iface(iface);
    const CmodEffectParams *p = &e->params;
    DWORD axes_capacity, data_capacity, i, direction_flags, mode;
    BOOL more = FALSE;
    if (!output) return E_POINTER;
    if (!valid_effect_size(output->dwSize) || (flags & ~DIEP_ALLPARAMS)
            || ((flags & DIEP_STARTDELAY) && output->dwSize != sizeof(DIEFFECT))) return DIERR_INVALIDPARAM;
    lock_state();
    if ((flags & DIEP_ENVELOPE) && output->lpEnvelope
            && output->lpEnvelope->dwSize != sizeof(DIENVELOPE)) {
        unlock_state(); return DIERR_INVALIDPARAM;
    }
    axes_capacity = output->cAxes;
    data_capacity = output->cbTypeSpecificParams;
    direction_flags = output->dwFlags & (DIEFF_CARTESIAN | DIEFF_POLAR | DIEFF_SPHERICAL);
    mode = output->dwFlags & (DIEFF_OBJECTIDS | DIEFF_OBJECTOFFSETS);
    if (!direction_flags) direction_flags = p->flags & (DIEFF_CARTESIAN | DIEFF_POLAR | DIEFF_SPHERICAL);
    if (!mode) mode = p->flags & (DIEFF_OBJECTIDS | DIEFF_OBJECTOFFSETS);
    if ((direction_flags & (direction_flags - 1)) || (mode & (mode - 1))) {
        unlock_state(); return DIERR_INVALIDPARAM;
    }
    output->dwFlags = mode | direction_flags;
    if (flags & (DIEP_AXES | DIEP_DIRECTION)) {
        output->cAxes = p->axes_count;
        if (axes_capacity < p->axes_count
                || ((flags & DIEP_AXES) && p->axes_count && !output->rgdwAxes)
                || ((flags & DIEP_DIRECTION) && p->axes_count && !output->rglDirection)) more = TRUE;
    }
    if (flags & DIEP_TYPESPECIFICPARAMS) {
        output->cbTypeSpecificParams = cmod_effect_data_size(e->kind);
        if (data_capacity < output->cbTypeSpecificParams || !output->lpvTypeSpecificParams) more = TRUE;
    }
    if ((flags & DIEP_ENVELOPE) && p->has_envelope && !output->lpEnvelope) more = TRUE;
    if (more) { unlock_state(); return DIERR_MOREDATA; }
    if (flags & DIEP_AXES) for (i = 0; i < p->axes_count; ++i)
        output->rgdwAxes[i] = mode == DIEFF_OBJECTIDS ? object_type(p->axes[i]) : mapped_offset(e->device, p->axes[i]);
    if ((flags & DIEP_DIRECTION) && p->axes_count) {
        DWORD stored = p->flags & (DIEFF_CARTESIAN | DIEFF_POLAR | DIEFF_SPHERICAL);
        if (direction_flags == stored || (direction_flags != DIEFF_CARTESIAN && stored != DIEFF_CARTESIAN)) {
            output->rglDirection[0] = p->direction[0];
            if (direction_flags == DIEFF_CARTESIAN && p->axes_count == 2) output->rglDirection[1] = p->direction[1];
        } else if (direction_flags == DIEFF_CARTESIAN) {
            double angle = p->direction[0] * 3.14159265358979323846 / 18000;
            output->rglDirection[0] = (LONG)(sin(angle) * 10000);
            if (p->axes_count == 2) output->rglDirection[1] = (LONG)(-cos(angle) * 10000);
        } else {
            double angle = atan2((double)p->direction[0], p->axes_count == 2 ? -(double)p->direction[1] : 0);
            LONG value = (LONG)(angle * 18000 / 3.14159265358979323846);
            output->rglDirection[0] = value < 0 ? value + 36000 : value;
        }
    }
    if (flags & DIEP_DURATION) output->dwDuration = p->duration;
    if (flags & DIEP_SAMPLEPERIOD) output->dwSamplePeriod = p->sample_period;
    if (flags & DIEP_GAIN) output->dwGain = p->gain;
    if (flags & DIEP_TRIGGERBUTTON) output->dwTriggerButton = p->trigger;
    if (flags & DIEP_TRIGGERREPEATINTERVAL) output->dwTriggerRepeatInterval = p->trigger_repeat;
    if (flags & DIEP_STARTDELAY) output->dwStartDelay = p->start_delay;
    if (flags & DIEP_ENVELOPE) {
        if (p->has_envelope) *output->lpEnvelope = p->envelope;
        else output->lpEnvelope = NULL;
    }
    if (flags & DIEP_TYPESPECIFICPARAMS)
        memcpy(output->lpvTypeSpecificParams, &p->data, cmod_effect_data_size(e->kind));
    unlock_state();
    return DI_OK;
}

static HRESULT WINAPI effect_set_parameters(IDirectInputEffect *iface, LPCDIEFFECT input, DWORD flags)
{
    HRESULT hr;
    lock_state();
    hr = effect_parameters_locked(effect_from_iface(iface), input, flags);
    unlock_state();
    return hr;
}

static HRESULT WINAPI effect_start(IDirectInputEffect *iface, DWORD iterations, DWORD flags)
{
    HRESULT hr;
    lock_state();
    hr = effect_start_locked(effect_from_iface(iface), iterations, flags);
    unlock_state();
    return hr;
}

static HRESULT WINAPI effect_stop(IDirectInputEffect *iface)
{
    lock_state();
    effect_from_iface(iface)->playback.playing = FALSE;
    output_locked(time_us(), TRUE);
    unlock_state();
    return DI_OK;
}

static HRESULT WINAPI effect_status(IDirectInputEffect *iface, DWORD *status)
{
    DiEffect *e = effect_from_iface(iface);
    if (!status) return E_POINTER;
    lock_state();
    output_locked(time_us(), FALSE);
    *status = e->playback.playing ? DIEGES_PLAYING | DIEGES_EMULATED : 0;
    unlock_state();
    return DI_OK;
}

static HRESULT WINAPI effect_download(IDirectInputEffect *iface)
{
    HRESULT hr;
    lock_state();
    hr = effect_download_locked(effect_from_iface(iface));
    unlock_state();
    return hr;
}

static HRESULT WINAPI effect_unload(IDirectInputEffect *iface)
{
    DiEffect *e = effect_from_iface(iface);
    lock_state();
    e->playback.playing = e->playback.downloaded = FALSE;
    output_locked(time_us(), TRUE);
    unlock_state();
    return DI_OK;
}

static HRESULT WINAPI effect_escape(IDirectInputEffect *iface, DIEFFESCAPE *escape)
{
    (void)iface; (void)escape;
    return DIERR_UNSUPPORTED;
}

static const IDirectInputEffectVtbl effect_vtbl = {
    effect_query, effect_addref, effect_release, effect_initialize, effect_guid,
    effect_get_parameters, effect_set_parameters, effect_start, effect_stop,
    effect_status, effect_download, effect_unload, effect_escape
};

static HRESULT device_create_effect(DiDevice *d, REFGUID guid, LPCDIEFFECT params,
        IDirectInputEffect **out, IUnknown *outer)
{
    DiEffect *e;
    HRESULT hr = DI_OK;
    int kind;
    if (!out) return E_POINTER;
    *out = NULL;
    if (outer) return CLASS_E_NOAGGREGATION;
    if (!guid) return E_POINTER;
    if (!(kind = cmod_effect_kind(guid))) return DIERR_UNSUPPORTED;
    e = di_alloc(sizeof(*e));
    if (!e) return E_OUTOFMEMORY;
    e->iface.lpVtbl = &effect_vtbl;
    e->refs = 1;
    e->device = d;
    e->kind = kind;
    cmod_effect_defaults(&e->params);
    lock_state();
    if (d->effect_count >= CMOD_DI_MAX_EFFECTS) hr = DIERR_DEVICEFULL;
    else if (params) {
        if (!valid_effect_size(params->dwSize)) hr = DIERR_INVALIDPARAM;
        else hr = effect_parameters_locked(e, params,
                (params->dwSize == sizeof(DIEFFECT) ? DIEP_ALLPARAMS : DIEP_ALLPARAMS_DX5) | DIEP_NODOWNLOAD);
    }
    if (SUCCEEDED(hr)) {
        e->next = d->effects;
        d->effects = e;
        ++d->effect_count;
        device_addref(d);
        InterlockedIncrement(&object_count);
        /* CreateEffect succeeds without an automatic download when unacquired. */
        if (params && d->acquired && (d->cooperative_flags & DISCL_EXCLUSIVE))
            effect_download_locked(e);
        *out = &e->iface;
    }
    unlock_state();
    if (FAILED(hr)) di_free(e);
    return hr;
}

static HRESULT device_ff_state(DiDevice *d, DWORD *state)
{
    DiEffect *e;
    BOOL any = FALSE, playing = FALSE;
    if (!state) return E_POINTER;
    lock_state();
    if (!d->acquired || !(d->cooperative_flags & DISCL_EXCLUSIVE)) {
        unlock_state(); return DIERR_NOTEXCLUSIVEACQUIRED;
    }
    output_locked(time_us(), FALSE);
    for (e = d->effects; e; e = e->next) {
        if (e->playback.downloaded) any = TRUE;
        if (e->playback.playing) playing = TRUE;
    }
    *state = DIGFFS_POWERON | DIGFFS_USERFFSWITCHON | DIGFFS_SAFETYSWITCHOFF
            | (d->actuators ? DIGFFS_ACTUATORSON : DIGFFS_ACTUATORSOFF)
            | (d->paused ? DIGFFS_PAUSED : 0) | (!any ? DIGFFS_EMPTY : 0)
            | (!playing ? DIGFFS_STOPPED : 0);
    unlock_state();
    return DI_OK;
}

static HRESULT device_ff_command(DiDevice *d, DWORD command)
{
    HRESULT hr = DI_OK;
    ULONGLONG now;
    lock_state();
    if (!d->acquired || !(d->cooperative_flags & DISCL_EXCLUSIVE)) {
        unlock_state(); return DIERR_NOTEXCLUSIVEACQUIRED;
    }
    now = time_us();
    switch (command) {
    case DISFFC_RESET:
        stop_device_locked(d, TRUE); d->paused = FALSE; d->actuators = TRUE; break;
    case DISFFC_STOPALL: stop_device_locked(d, FALSE); break;
    case DISFFC_PAUSE:
        if (!d->paused) { d->paused = TRUE; d->pause_us = now; }
        break;
    case DISFFC_CONTINUE:
        if (d->paused) {
            DiEffect *e;
            for (e = d->effects; e; e = e->next)
                if (e->playback.playing) e->playback.started_us += now - d->pause_us;
            d->paused = FALSE;
        }
        break;
    case DISFFC_SETACTUATORSON: d->actuators = TRUE; break;
    case DISFFC_SETACTUATORSOFF: d->actuators = FALSE; break;
    default: hr = DIERR_INVALIDPARAM; break;
    }
    if (SUCCEEDED(hr)) {
        output_locked(now, TRUE);
        if (worker_event) SetEvent(worker_event);
    }
    unlock_state();
    return hr;
}

static HRESULT device_enum_created(DiDevice *d, LPDIENUMCREATEDEFFECTOBJECTSCALLBACK callback, void *context, DWORD flags)
{
    IDirectInputEffect *snapshot[CMOD_DI_MAX_EFFECTS];
    DiEffect *e;
    unsigned count = 0, i;
    if (!callback || flags) return DIERR_INVALIDPARAM;
    lock_state();
    for (e = d->effects; e && count < CMOD_DI_MAX_EFFECTS; e = e->next) {
        snapshot[count++] = &e->iface;
        effect_addref(&e->iface);
    }
    unlock_state();
    for (i = 0; i < count; ++i)
        if (callback(snapshot[i], context) == DIENUM_STOP) break;
    for (i = 0; i < count; ++i) effect_release(snapshot[i]);
    return DI_OK;
}

static void effect_info_a(int kind, DIEFFECTINFOA *info)
{
    static const char *const names[] = {"", "Constant Force", "Ramp Force", "Sine", "Square", "Triangle", "Sawtooth Up", "Sawtooth Down"};
    memset(info, 0, sizeof(*info));
    info->dwSize = sizeof(*info);
    info->guid = *cmod_effect_guid(kind);
    info->dwEffType = cmod_effect_category(kind) | DIEFT_FFATTACK | DIEFT_FFFADE | DIEFT_STARTDELAY;
    info->dwStaticParams = info->dwDynamicParams = DIEP_ALLPARAMS & ~(DIEP_TRIGGERBUTTON | DIEP_TRIGGERREPEATINTERVAL);
    lstrcpyA(info->tszName, names[kind]);
}

static void effect_info_w(int kind, DIEFFECTINFOW *info)
{
    DIEFFECTINFOA ansi;
    effect_info_a(kind, &ansi);
    memset(info, 0, sizeof(*info));
    info->dwSize = sizeof(*info);
    info->guid = ansi.guid;
    info->dwEffType = ansi.dwEffType;
    info->dwStaticParams = ansi.dwStaticParams;
    info->dwDynamicParams = ansi.dwDynamicParams;
    MultiByteToWideChar(CP_ACP, 0, ansi.tszName, -1, info->tszName, MAX_PATH);
}

static void object_w(const DiDevice *d, int object, DIDEVICEOBJECTINSTANCEW *info)
{
    DIDEVICEOBJECTINSTANCEA ansi;
    object_a(d, object, &ansi);
    memset(info, 0, sizeof(*info));
    info->dwSize = d->version < 0x0500 ? sizeof(DIDEVICEOBJECTINSTANCE_DX3W) : sizeof(*info);
    info->guidType = ansi.guidType;
    info->dwOfs = ansi.dwOfs;
    info->dwType = ansi.dwType;
    info->dwFlags = ansi.dwFlags;
    info->dwFFMaxForce = ansi.dwFFMaxForce;
    info->dwFFForceResolution = ansi.dwFFForceResolution;
    MultiByteToWideChar(CP_ACP, 0, ansi.tszName, -1, info->tszName, MAX_PATH);
}

#define DEFINE_DEVICE_COMMON(suffix, Interface, from) \
static HRESULT WINAPI dev_##suffix##_query(Interface *p, REFIID iid, void **out) \
    { return device_query(from(p), iid, out); } \
static ULONG WINAPI dev_##suffix##_addref(Interface *p) { return device_addref(from(p)); } \
static ULONG WINAPI dev_##suffix##_release(Interface *p) { return device_release(from(p)); } \
static HRESULT WINAPI dev_##suffix##_caps(Interface *p, DIDEVCAPS *caps) \
    { return device_capabilities(from(p), caps); } \
static HRESULT WINAPI dev_##suffix##_getprop(Interface *p, REFGUID guid, DIPROPHEADER *header) \
    { return device_property(from(p), guid, header, FALSE); } \
static HRESULT WINAPI dev_##suffix##_setprop(Interface *p, REFGUID guid, const DIPROPHEADER *header) \
    { return device_property(from(p), guid, (DIPROPHEADER *)header, TRUE); } \
static HRESULT WINAPI dev_##suffix##_acquire(Interface *p) { return device_acquire(from(p)); } \
static HRESULT WINAPI dev_##suffix##_unacquire(Interface *p) { return device_unacquire(from(p)); } \
static HRESULT WINAPI dev_##suffix##_state(Interface *p, DWORD size, void *state) \
    { return device_state(from(p), size, state); } \
static HRESULT WINAPI dev_##suffix##_data(Interface *p, DWORD size, DIDEVICEOBJECTDATA *data, DWORD *count, DWORD flags) \
    { return device_data(from(p), size, data, count, flags); } \
static HRESULT WINAPI dev_##suffix##_format(Interface *p, const DIDATAFORMAT *format) \
    { return device_set_format(from(p), format); } \
static HRESULT WINAPI dev_##suffix##_event(Interface *p, HANDLE event) { return device_notification(from(p), event); } \
static HRESULT WINAPI dev_##suffix##_coop(Interface *p, HWND window, DWORD flags) \
    { return device_cooperative(from(p), window, flags); } \
static HRESULT WINAPI dev_##suffix##_panel(Interface *p, HWND window, DWORD flags) \
    { (void)p; (void)window; (void)flags; return DIERR_UNSUPPORTED; } \
static HRESULT WINAPI dev_##suffix##_initialize(Interface *p, HINSTANCE instance, DWORD version, REFGUID guid) \
    { DiDevice *d = from(p); (void)instance; if (!guid) return E_POINTER; \
      return version == d->version && IsEqualGUID(guid, &cmod_instance) ? DI_OK : DIERR_INVALIDPARAM; } \
static HRESULT WINAPI dev_##suffix##_create(Interface *p, REFGUID guid, const DIEFFECT *params, IDirectInputEffect **out, IUnknown *outer) \
    { return device_create_effect(from(p), guid, params, out, outer); } \
static HRESULT WINAPI dev_##suffix##_ffstate(Interface *p, DWORD *state) { return device_ff_state(from(p), state); } \
static HRESULT WINAPI dev_##suffix##_ffcommand(Interface *p, DWORD command) { return device_ff_command(from(p), command); } \
static HRESULT WINAPI dev_##suffix##_created(Interface *p, LPDIENUMCREATEDEFFECTOBJECTSCALLBACK callback, void *context, DWORD flags) \
    { return device_enum_created(from(p), callback, context, flags); } \
static HRESULT WINAPI dev_##suffix##_escape(Interface *p, DIEFFESCAPE *escape) \
    { (void)p; (void)escape; return DIERR_UNSUPPORTED; } \
static HRESULT WINAPI dev_##suffix##_poll(Interface *p) { return device_poll(from(p)); } \
static HRESULT WINAPI dev_##suffix##_send(Interface *p, DWORD size, const DIDEVICEOBJECTDATA *data, DWORD *count, DWORD flags) \
    { (void)p; (void)size; (void)data; (void)flags; if (count) *count = 0; return DIERR_UNSUPPORTED; }

DEFINE_DEVICE_COMMON(a, IDirectInputDevice8A, device_from_a)
DEFINE_DEVICE_COMMON(w, IDirectInputDevice8W, device_from_w)

#define DEFINE_DEVICE_TEXT(suffix, Letter, Interface, from) \
static HRESULT WINAPI dev_##suffix##_objects(Interface *p, LPDIENUMDEVICEOBJECTSCALLBACK##Letter callback, void *context, DWORD flags) \
{ \
    DiDevice *d = from(p); \
    DIDEVICEOBJECTINSTANCE##Letter snapshot[CMOD_DI_OBJECTS]; \
    int i, count = 0; \
    if (!callback) return DIERR_INVALIDPARAM; \
    lock_state(); \
    for (i = 0; i < CMOD_DI_OBJECTS; ++i) if (object_matches(i, flags)) \
        object_##suffix(d, i, &snapshot[count++]); \
    unlock_state(); \
    for (i = 0; i < count; ++i) if (callback(&snapshot[i], context) == DIENUM_STOP) break; \
    return DI_OK; \
} \
static HRESULT WINAPI dev_##suffix##_object(Interface *p, DIDEVICEOBJECTINSTANCE##Letter *info, DWORD object, DWORD how) \
{ \
    DiDevice *d = from(p); DIDEVICEOBJECTINSTANCE##Letter value; int found; DWORD size; \
    if (!info) return E_POINTER; \
    size = info->dwSize; \
    if (size != sizeof(value) && size != sizeof(DIDEVICEOBJECTINSTANCE_DX3##Letter)) return DIERR_INVALIDPARAM; \
    lock_state(); found = find_object(d, object, how); \
    if (found >= 0) object_##suffix(d, found, &value); \
    unlock_state(); \
    if (found < 0) return DIERR_OBJECTNOTFOUND; \
    value.dwSize = size; memcpy(info, &value, size); return DI_OK; \
} \
static HRESULT WINAPI dev_##suffix##_info(Interface *p, DIDEVICEINSTANCE##Letter *info) \
{ \
    DiDevice *d = from(p); DIDEVICEINSTANCE##Letter value; DWORD size; \
    if (!info) return E_POINTER; size = info->dwSize; \
    if (size != sizeof(value) && size != sizeof(DIDEVICEINSTANCE_DX3##Letter)) return DIERR_INVALIDPARAM; \
    instance_##suffix(&value, d->version, d->is8); value.dwSize = size; memcpy(info, &value, size); return DI_OK; \
} \
static HRESULT WINAPI dev_##suffix##_effects(Interface *p, LPDIENUMEFFECTSCALLBACK##Letter callback, void *context, DWORD type) \
{ \
    int kind; (void)p; if (!callback) return DIERR_INVALIDPARAM; \
    for (kind = CMOD_EFFECT_CONSTANT; kind <= CMOD_EFFECT_SAW_DOWN; ++kind) \
        if (!DIEFT_GETTYPE(type) || DIEFT_GETTYPE(type) == cmod_effect_category(kind)) { \
            DIEFFECTINFO##Letter value; effect_info_##suffix(kind, &value); \
            if (callback(&value, context) == DIENUM_STOP) break; \
        } \
    return DI_OK; \
} \
static HRESULT WINAPI dev_##suffix##_effectinfo(Interface *p, DIEFFECTINFO##Letter *info, REFGUID guid) \
{ \
    int kind; (void)p; if (!info || !guid) return E_POINTER; \
    if (info->dwSize != sizeof(*info)) return DIERR_INVALIDPARAM; \
    if (!(kind = cmod_effect_kind(guid))) return DIERR_UNSUPPORTED; \
    effect_info_##suffix(kind, info); return DI_OK; \
}

DEFINE_DEVICE_TEXT(a, A, IDirectInputDevice8A, device_from_a)
DEFINE_DEVICE_TEXT(w, W, IDirectInputDevice8W, device_from_w)

#define DEFINE_DEVICE_UNSUPPORTED(suffix, Interface, String, Action, Image) \
static HRESULT WINAPI dev_##suffix##_enumfile(Interface *p, String path, LPDIENUMEFFECTSINFILECALLBACK callback, void *context, DWORD flags) \
    { (void)p; (void)path; (void)callback; (void)context; (void)flags; return DIERR_UNSUPPORTED; } \
static HRESULT WINAPI dev_##suffix##_writefile(Interface *p, String path, DWORD count, DIFILEEFFECT *effects, DWORD flags) \
    { (void)p; (void)path; (void)count; (void)effects; (void)flags; return DIERR_UNSUPPORTED; } \
static HRESULT WINAPI dev_##suffix##_buildmap(Interface *p, Action *action, String user, DWORD flags) \
    { (void)p; (void)action; (void)user; (void)flags; return DIERR_UNSUPPORTED; } \
static HRESULT WINAPI dev_##suffix##_setmap(Interface *p, Action *action, String user, DWORD flags) \
    { (void)p; (void)action; (void)user; (void)flags; return DIERR_UNSUPPORTED; } \
static HRESULT WINAPI dev_##suffix##_image(Interface *p, Image *image) \
    { (void)p; (void)image; return DIERR_UNSUPPORTED; }

DEFINE_DEVICE_UNSUPPORTED(a, IDirectInputDevice8A, LPCSTR, DIACTIONFORMATA, DIDEVICEIMAGEINFOHEADERA)
DEFINE_DEVICE_UNSUPPORTED(w, IDirectInputDevice8W, LPCWSTR, DIACTIONFORMATW, DIDEVICEIMAGEINFOHEADERW)

#define DEVICE_VTABLE(s) { \
    dev_##s##_query, dev_##s##_addref, dev_##s##_release, dev_##s##_caps, dev_##s##_objects, \
    dev_##s##_getprop, dev_##s##_setprop, dev_##s##_acquire, dev_##s##_unacquire, \
    dev_##s##_state, dev_##s##_data, dev_##s##_format, dev_##s##_event, dev_##s##_coop, \
    dev_##s##_object, dev_##s##_info, dev_##s##_panel, dev_##s##_initialize, \
    dev_##s##_create, dev_##s##_effects, dev_##s##_effectinfo, dev_##s##_ffstate, \
    dev_##s##_ffcommand, dev_##s##_created, dev_##s##_escape, dev_##s##_poll, dev_##s##_send, \
    dev_##s##_enumfile, dev_##s##_writefile, dev_##s##_buildmap, dev_##s##_setmap, dev_##s##_image \
}
static const IDirectInputDevice8AVtbl device_a_vtbl = DEVICE_VTABLE(a);
static const IDirectInputDevice8WVtbl device_w_vtbl = DEVICE_VTABLE(w);

typedef HRESULT (WINAPI *CreateInput)(HINSTANCE, DWORD, REFIID, void **, IUnknown *);
typedef struct DiOriginal {
    INIT_ONCE once;
    BOOL is8;
    HMODULE module;
    CreateInput create;
    DWORD error;
} DiOriginal;
static DiOriginal original8 = {INIT_ONCE_STATIC_INIT, TRUE, NULL, NULL, 0};
static DiOriginal original7 = {INIT_ONCE_STATIC_INIT, FALSE, NULL, NULL, 0};

static BOOL CALLBACK load_original(PINIT_ONCE once, void *parameter, void **context)
{
    DiOriginal *original = parameter;
    WCHAR path[MAX_PATH];
    UINT length;
    const WCHAR *name = original->is8 ? L"\\cmod_dinput8_original.dll" : L"\\cmod_dinput_original.dll";
    (void)once; (void)context;
    length = GetSystemDirectoryW(path, MAX_PATH);
    if (!length || length >= MAX_PATH || length + lstrlenW(name) >= MAX_PATH) {
        original->error = ERROR_PATH_NOT_FOUND; return TRUE;
    }
    lstrcatW(path, name);
    original->module = LoadLibraryExW(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
    if (!original->module) { original->error = GetLastError(); return TRUE; }
    if (original->module == cmod_module) { original->error = ERROR_INVALID_DLL; return TRUE; }
    original->create = (CreateInput)(ULONG_PTR)GetProcAddress(original->module,
            original->is8 ? "DirectInput8Create" : "DirectInputCreateEx");
    if (!original->create) original->error = ERROR_PROC_NOT_FOUND;
    return TRUE;
}

static HRESULT original_root(DiRoot *r, BOOL wide, IUnknown **out)
{
    DiOriginal *original = r->is8 ? &original8 : &original7;
    IUnknown **stored = wide ? &r->original_w : &r->original_a;
    const GUID *iid = r->is8 ? (wide ? &IID_IDirectInput8W : &IID_IDirectInput8A)
            : (wide ? &IID_IDirectInput7W : &IID_IDirectInput7A);
    HRESULT hr = DI_OK;
    *out = NULL;
    if (!r->version) return DIERR_NOTINITIALIZED;
    InitOnceExecuteOnce(&original->once, load_original, original, NULL);
    if (!original->create) return HRESULT_FROM_WIN32(original->error ? original->error : ERROR_MOD_NOT_FOUND);
    EnterCriticalSection(&r->original_lock);
    if (!*stored) hr = original->create(r->instance, r->version, iid, (void **)stored, NULL);
    if (SUCCEEDED(hr) && *stored) {
        IUnknown_AddRef(*stored);
        *out = *stored;
    } else if (SUCCEEDED(hr)) hr = E_UNEXPECTED;
    LeaveCriticalSection(&r->original_lock);
    return hr;
}

static ULONG root_addref(DiRoot *r) { return InterlockedIncrement(&r->refs); }
static ULONG root_release(DiRoot *r)
{
    ULONG refs = InterlockedDecrement(&r->refs);
    if (!refs) {
        if (r->original_a) IUnknown_Release(r->original_a);
        if (r->original_w) IUnknown_Release(r->original_w);
        DeleteCriticalSection(&r->original_lock);
        di_free(r);
        InterlockedDecrement(&object_count);
    }
    return refs;
}

static HRESULT root_query(DiRoot *r, REFIID iid, void **out)
{
    if (!out) return E_POINTER;
    *out = NULL;
    if (!iid) return E_POINTER;
    if (IsEqualGUID(iid, &cmod_iid_unknown)) *out = r->is8 ? (void *)&r->a8 : (void *)&r->a7;
    else if (r->is8 && IsEqualGUID(iid, &IID_IDirectInput8A)) *out = &r->a8;
    else if (r->is8 && IsEqualGUID(iid, &IID_IDirectInput8W)) *out = &r->w8;
    else if (!r->is8 && (IsEqualGUID(iid, &IID_IDirectInputA)
            || IsEqualGUID(iid, &IID_IDirectInput2A) || IsEqualGUID(iid, &IID_IDirectInput7A))) *out = &r->a7;
    else if (!r->is8 && (IsEqualGUID(iid, &IID_IDirectInputW)
            || IsEqualGUID(iid, &IID_IDirectInput2W) || IsEqualGUID(iid, &IID_IDirectInput7W))) *out = &r->w7;
    if (!*out) return E_NOINTERFACE;
    root_addref(r);
    return DI_OK;
}

static HRESULT root_initialize(DiRoot *r, HINSTANCE instance, DWORD version)
{
    if (!instance) return DIERR_INVALIDPARAM;
    if (version < (r->is8 ? 0x0800 : 0x0300)) return DIERR_OLDDIRECTINPUTVERSION;
    if (version > (r->is8 ? 0x0800 : 0x0700)) return DIERR_BETADIRECTINPUTVERSION;
    EnterCriticalSection(&r->original_lock);
    if (r->version && r->version != version) {
        LeaveCriticalSection(&r->original_lock); return DIERR_INVALIDPARAM;
    }
    r->version = version;
    r->instance = instance;
    LeaveCriticalSection(&r->original_lock);
    return DI_OK;
}

static DiRoot *root_new(BOOL is8)
{
    DiRoot *r = di_alloc(sizeof(*r));
    if (!r) return NULL;
    r->a8.lpVtbl = &root8_a_vtbl; r->w8.lpVtbl = &root8_w_vtbl;
    r->a7.lpVtbl = &root7_a_vtbl; r->w7.lpVtbl = &root7_w_vtbl;
    r->refs = 1; r->is8 = is8;
    InitializeCriticalSection(&r->original_lock);
    InterlockedIncrement(&object_count);
    return r;
}

static BOOL original_is_game_controller(BOOL is8, DWORD type)
{
    type = LOBYTE(type);
    if (!is8) return type == DIDEVTYPE_JOYSTICK;
    return type != DIDEVTYPE_MOUSE && type != DIDEVTYPE_KEYBOARD
            && type != DI8DEVTYPE_MOUSE && type != DI8DEVTYPE_KEYBOARD
            && type != DI8DEVTYPE_SCREENPOINTER && type != DI8DEVTYPE_DEVICE;
}

static BOOL game_controller_filter(const DiRoot *r, DWORD type)
{
    if (!r->is8) return type == DIDEVTYPE_JOYSTICK;
    if (type == DI8DEVCLASS_GAMECTRL) return TRUE;
    return type >= DI8DEVTYPE_DEVICE && type <= DI8DEVTYPE_SUPPLEMENTAL
            && original_is_game_controller(TRUE, type);
}

static HRESULT reject_original_game_controller(DiRoot *r, BOOL wide, void **out)
{
    IUnknown *probe = NULL;
    const GUID *iid = r->is8 ? (wide ? &IID_IDirectInputDevice8W : &IID_IDirectInputDevice8A)
            : (wide ? &IID_IDirectInputDeviceW : &IID_IDirectInputDeviceA);
    HRESULT hr = IUnknown_QueryInterface((IUnknown *)*out, iid, (void **)&probe);
    BOOL game = FALSE;
    if (SUCCEEDED(hr)) {
        if (wide) {
            DIDEVICEINSTANCEW info;
            memset(&info, 0, sizeof(info));
            info.dwSize = r->version < 0x0500 ? sizeof(DIDEVICEINSTANCE_DX3W) : sizeof(info);
            hr = DI_CALL((IDirectInputDevice8W *)probe, GetDeviceInfo, &info);
            game = SUCCEEDED(hr) && original_is_game_controller(r->is8, info.dwDevType);
        } else {
            DIDEVICEINSTANCEA info;
            memset(&info, 0, sizeof(info));
            info.dwSize = r->version < 0x0500 ? sizeof(DIDEVICEINSTANCE_DX3A) : sizeof(info);
            hr = DI_CALL((IDirectInputDevice8A *)probe, GetDeviceInfo, &info);
            game = SUCCEEDED(hr) && original_is_game_controller(r->is8, info.dwDevType);
        }
        IUnknown_Release(probe);
    }
    if (FAILED(hr) || game) {
        IUnknown_Release((IUnknown *)*out);
        *out = NULL;
        return game ? DIERR_DEVICENOTREG : hr;
    }
    return DI_OK;
}

static HRESULT root_create_device(DiRoot *r, BOOL wide, REFGUID guid, REFIID iid, void **out, IUnknown *outer)
{
    IUnknown *original;
    HRESULT hr;
    if (!out) return E_POINTER;
    *out = NULL;
    if (!guid || !iid) return E_POINTER;
    if (!r->version) return DIERR_NOTINITIALIZED;
    if (outer) return CLASS_E_NOAGGREGATION;
    if (IsEqualGUID(guid, &cmod_instance)) {
        DiDevice *d;
        if (!pad_connected()) return DIERR_DEVICENOTREG;
        d = device_new(r->version, r->is8);
        if (!d) return E_OUTOFMEMORY;
        hr = device_query(d, iid, out);
        device_release(d);
        return hr;
    }
    if (FAILED(hr = original_root(r, wide, &original))) return hr;
    if (r->is8) {
        if (wide) hr = DI_CALL((IDirectInput8W *)original, CreateDevice, guid, (IDirectInputDevice8W **)out, outer);
        else hr = DI_CALL((IDirectInput8A *)original, CreateDevice, guid, (IDirectInputDevice8A **)out, outer);
    } else {
        if (wide) hr = DI_CALL((IDirectInput7W *)original, CreateDeviceEx, guid, iid, out, outer);
        else hr = DI_CALL((IDirectInput7A *)original, CreateDeviceEx, guid, iid, out, outer);
    }
    IUnknown_Release(original);
    if (SUCCEEDED(hr) && *out && !IsEqualGUID(guid, &GUID_SysMouse) && !IsEqualGUID(guid, &GUID_SysKeyboard))
        hr = reject_original_game_controller(r, wide, out);
    return hr;
}

static BOOL virtual_filter(const DiRoot *r, DWORD type)
{
    if (!r->is8) return !type || type == DIDEVTYPE_JOYSTICK;
    return type == DI8DEVCLASS_ALL || type == DI8DEVCLASS_GAMECTRL || type == DI8DEVTYPE_GAMEPAD;
}

static BOOL valid_enum_filter(const DiRoot *r, DWORD type, DWORD flags)
{
    if (flags & ~(DIEDFL_ATTACHEDONLY | DIEDFL_FORCEFEEDBACK | DIEDFL_INCLUDEALIASES
            | DIEDFL_INCLUDEPHANTOMS | DIEDFL_INCLUDEHIDDEN)) return FALSE;
    if (!r->is8) return type <= DIDEVTYPE_JOYSTICK;
    return type <= DI8DEVCLASS_GAMECTRL || (type >= DI8DEVTYPE_DEVICE && type <= DI8DEVTYPE_SUPPLEMENTAL);
}

typedef struct EnumA {
    LPDIENUMDEVICESCALLBACKA callback;
    void *context;
    BOOL stopped;
    BOOL is8;
} EnumA;
typedef struct EnumW {
    LPDIENUMDEVICESCALLBACKW callback;
    void *context;
    BOOL stopped;
    BOOL is8;
} EnumW;

static BOOL CALLBACK original_enum_a(const DIDEVICEINSTANCEA *info, void *parameter)
{
    EnumA *e = parameter;
    if (e->stopped) return DIENUM_STOP;
    if (IsEqualGUID(&info->guidInstance, &cmod_instance)
            || original_is_game_controller(e->is8, info->dwDevType)) return DIENUM_CONTINUE;
    if (e->callback(info, e->context) == DIENUM_STOP) { e->stopped = TRUE; return DIENUM_STOP; }
    return DIENUM_CONTINUE;
}
static BOOL CALLBACK original_enum_w(const DIDEVICEINSTANCEW *info, void *parameter)
{
    EnumW *e = parameter;
    if (e->stopped) return DIENUM_STOP;
    if (IsEqualGUID(&info->guidInstance, &cmod_instance)
            || original_is_game_controller(e->is8, info->dwDevType)) return DIENUM_CONTINUE;
    if (e->callback(info, e->context) == DIENUM_STOP) { e->stopped = TRUE; return DIENUM_STOP; }
    return DIENUM_CONTINUE;
}

static HRESULT root_enum_a(DiRoot *r, DWORD type, LPDIENUMDEVICESCALLBACKA callback, void *context, DWORD flags)
{
    IUnknown *original;
    EnumA wrapper = {callback, context, FALSE, r->is8};
    HRESULT hr;
    if (!r->version) return DIERR_NOTINITIALIZED;
    if (!callback || !valid_enum_filter(r, type, flags)) return DIERR_INVALIDPARAM;
    if ((flags & DIEDFL_FORCEFEEDBACK) || game_controller_filter(r, type)) {
        if (virtual_filter(r, type) && pad_connected()) {
            DIDEVICEINSTANCEA info;
            instance_a(&info, r->version, r->is8);
            callback(&info, context);
        }
        return DI_OK;
    }
    hr = original_root(r, FALSE, &original);
    if (SUCCEEDED(hr)) {
        hr = r->is8 ? DI_CALL((IDirectInput8A *)original, EnumDevices, type, original_enum_a, &wrapper, flags)
                : DI_CALL((IDirectInput7A *)original, EnumDevices, type, original_enum_a, &wrapper, flags);
        IUnknown_Release(original);
    }
    if (FAILED(hr)) {
        /* A game-controller-only request can still use our device. For ALL,
         * mouse or keyboard enumeration, missing originals remain an error. */
        if (!virtual_filter(r, type) || (!type && !(flags & DIEDFL_FORCEFEEDBACK))) return hr;
    }
    if (!wrapper.stopped && virtual_filter(r, type) && pad_connected()) {
        DIDEVICEINSTANCEA info;
        instance_a(&info, r->version, r->is8);
        callback(&info, context);
    }
    return DI_OK;
}

static HRESULT root_enum_w(DiRoot *r, DWORD type, LPDIENUMDEVICESCALLBACKW callback, void *context, DWORD flags)
{
    IUnknown *original;
    EnumW wrapper = {callback, context, FALSE, r->is8};
    HRESULT hr;
    if (!r->version) return DIERR_NOTINITIALIZED;
    if (!callback || !valid_enum_filter(r, type, flags)) return DIERR_INVALIDPARAM;
    if ((flags & DIEDFL_FORCEFEEDBACK) || game_controller_filter(r, type)) {
        if (virtual_filter(r, type) && pad_connected()) {
            DIDEVICEINSTANCEW info;
            instance_w(&info, r->version, r->is8);
            callback(&info, context);
        }
        return DI_OK;
    }
    hr = original_root(r, TRUE, &original);
    if (SUCCEEDED(hr)) {
        hr = r->is8 ? DI_CALL((IDirectInput8W *)original, EnumDevices, type, original_enum_w, &wrapper, flags)
                : DI_CALL((IDirectInput7W *)original, EnumDevices, type, original_enum_w, &wrapper, flags);
        IUnknown_Release(original);
    }
    if (FAILED(hr) && (!virtual_filter(r, type) || (!type && !(flags & DIEDFL_FORCEFEEDBACK)))) return hr;
    if (!wrapper.stopped && virtual_filter(r, type) && pad_connected()) {
        DIDEVICEINSTANCEW info;
        instance_w(&info, r->version, r->is8);
        callback(&info, context);
    }
    return DI_OK;
}

static HRESULT root_status(DiRoot *r, BOOL wide, REFGUID guid)
{
    IUnknown *original;
    HRESULT hr;
    if (!guid) return E_POINTER;
    if (!r->version) return DIERR_NOTINITIALIZED;
    if (IsEqualGUID(guid, &cmod_instance)) return pad_connected() ? DI_OK : DI_NOTATTACHED;
    if (!IsEqualGUID(guid, &GUID_SysMouse) && !IsEqualGUID(guid, &GUID_SysKeyboard)) {
        void *device = NULL;
        const GUID *iid = r->is8 ? (wide ? &IID_IDirectInputDevice8W : &IID_IDirectInputDevice8A)
                : (wide ? &IID_IDirectInputDeviceW : &IID_IDirectInputDeviceA);
        hr = root_create_device(r, wide, guid, iid, &device, NULL);
        if (device) IUnknown_Release((IUnknown *)device);
        return hr;
    }
    if (FAILED(hr = original_root(r, wide, &original))) return hr;
    if (r->is8) hr = wide ? DI_CALL((IDirectInput8W *)original, GetDeviceStatus, guid)
            : DI_CALL((IDirectInput8A *)original, GetDeviceStatus, guid);
    else hr = wide ? DI_CALL((IDirectInput7W *)original, GetDeviceStatus, guid)
            : DI_CALL((IDirectInput7A *)original, GetDeviceStatus, guid);
    IUnknown_Release(original);
    return hr;
}

static HRESULT root_panel(DiRoot *r, BOOL wide, HWND window, DWORD flags)
{
    IUnknown *original;
    HRESULT hr;
    if (FAILED(hr = original_root(r, wide, &original))) return hr;
    if (r->is8) hr = wide ? DI_CALL((IDirectInput8W *)original, RunControlPanel, window, flags)
            : DI_CALL((IDirectInput8A *)original, RunControlPanel, window, flags);
    else hr = wide ? DI_CALL((IDirectInput7W *)original, RunControlPanel, window, flags)
            : DI_CALL((IDirectInput7A *)original, RunControlPanel, window, flags);
    IUnknown_Release(original);
    return hr;
}

static HRESULT root_find_a(DiRoot *r, REFGUID guid, const char *name, GUID *instance)
{
    IUnknown *original;
    HRESULT hr;
    if (!guid || !instance) return E_POINTER;
    if (!r->version) return DIERR_NOTINITIALIZED;
    if ((IsEqualGUID(guid, &cmod_product) || IsEqualGUID(guid, &cmod_instance)
            || (IsEqualGUID(guid, &GUID_Joystick) && !name)
            || (name && (!lstrcmpiA(name, "CMOD Virtual Force Feedback Gamepad")
                    || !lstrcmpiA(name, "CMOD Virtual Force Feedback Gamepad P1")))) && pad_connected()) {
        *instance = cmod_instance; return DI_OK;
    }
    if (FAILED(hr = original_root(r, FALSE, &original))) return hr;
    hr = r->is8 ? DI_CALL((IDirectInput8A *)original, FindDevice, guid, name, instance)
            : DI_CALL((IDirectInput7A *)original, FindDevice, guid, name, instance);
    IUnknown_Release(original);
    if (SUCCEEDED(hr)) {
        void *device = NULL;
        hr = root_create_device(r, FALSE, instance,
                r->is8 ? &IID_IDirectInputDevice8A : &IID_IDirectInputDeviceA, &device, NULL);
        if (device) IUnknown_Release((IUnknown *)device);
        if (FAILED(hr)) memset(instance, 0, sizeof(*instance));
    }
    return hr;
}

static HRESULT root_find_w(DiRoot *r, REFGUID guid, const WCHAR *name, GUID *instance)
{
    IUnknown *original;
    HRESULT hr;
    if (!guid || !instance) return E_POINTER;
    if (!r->version) return DIERR_NOTINITIALIZED;
    if ((IsEqualGUID(guid, &cmod_product) || IsEqualGUID(guid, &cmod_instance)
            || (IsEqualGUID(guid, &GUID_Joystick) && !name)
            || (name && (!lstrcmpiW(name, L"CMOD Virtual Force Feedback Gamepad")
                    || !lstrcmpiW(name, L"CMOD Virtual Force Feedback Gamepad P1")))) && pad_connected()) {
        *instance = cmod_instance; return DI_OK;
    }
    if (FAILED(hr = original_root(r, TRUE, &original))) return hr;
    hr = r->is8 ? DI_CALL((IDirectInput8W *)original, FindDevice, guid, name, instance)
            : DI_CALL((IDirectInput7W *)original, FindDevice, guid, name, instance);
    IUnknown_Release(original);
    if (SUCCEEDED(hr)) {
        void *device = NULL;
        hr = root_create_device(r, TRUE, instance,
                r->is8 ? &IID_IDirectInputDevice8W : &IID_IDirectInputDeviceW, &device, NULL);
        if (device) IUnknown_Release((IUnknown *)device);
        if (FAILED(hr)) memset(instance, 0, sizeof(*instance));
    }
    return hr;
}

static DiRoot *root_from_a8(IDirectInput8A *p) { return CONTAINING_RECORD(p, DiRoot, a8); }
static DiRoot *root_from_w8(IDirectInput8W *p) { return CONTAINING_RECORD(p, DiRoot, w8); }
static DiRoot *root_from_a7(IDirectInput7A *p) { return CONTAINING_RECORD(p, DiRoot, a7); }
static DiRoot *root_from_w7(IDirectInput7W *p) { return CONTAINING_RECORD(p, DiRoot, w7); }

#define DEFINE_ROOT_COMMON(suffix, Interface, from, wide) \
static HRESULT WINAPI root_##suffix##_query(Interface *p, REFIID iid, void **out) \
    { return root_query(from(p), iid, out); } \
static ULONG WINAPI root_##suffix##_addref(Interface *p) { return root_addref(from(p)); } \
static ULONG WINAPI root_##suffix##_release(Interface *p) { return root_release(from(p)); } \
static HRESULT WINAPI root_##suffix##_status(Interface *p, REFGUID guid) { return root_status(from(p), wide, guid); } \
static HRESULT WINAPI root_##suffix##_panel(Interface *p, HWND window, DWORD flags) \
    { return root_panel(from(p), wide, window, flags); } \
static HRESULT WINAPI root_##suffix##_initialize(Interface *p, HINSTANCE instance, DWORD version) \
    { return root_initialize(from(p), instance, version); }

DEFINE_ROOT_COMMON(a8, IDirectInput8A, root_from_a8, FALSE)
DEFINE_ROOT_COMMON(w8, IDirectInput8W, root_from_w8, TRUE)
DEFINE_ROOT_COMMON(a7, IDirectInput7A, root_from_a7, FALSE)
DEFINE_ROOT_COMMON(w7, IDirectInput7W, root_from_w7, TRUE)

static HRESULT WINAPI root_a8_create(IDirectInput8A *p, REFGUID guid, IDirectInputDevice8A **out, IUnknown *outer)
    { return root_create_device(root_from_a8(p), FALSE, guid, &IID_IDirectInputDevice8A, (void **)out, outer); }
static HRESULT WINAPI root_w8_create(IDirectInput8W *p, REFGUID guid, IDirectInputDevice8W **out, IUnknown *outer)
    { return root_create_device(root_from_w8(p), TRUE, guid, &IID_IDirectInputDevice8W, (void **)out, outer); }
static HRESULT WINAPI root_a7_create(IDirectInput7A *p, REFGUID guid, IDirectInputDeviceA **out, IUnknown *outer)
    { return root_create_device(root_from_a7(p), FALSE, guid, &IID_IDirectInputDeviceA, (void **)out, outer); }
static HRESULT WINAPI root_w7_create(IDirectInput7W *p, REFGUID guid, IDirectInputDeviceW **out, IUnknown *outer)
    { return root_create_device(root_from_w7(p), TRUE, guid, &IID_IDirectInputDeviceW, (void **)out, outer); }
static HRESULT WINAPI root_a7_create_ex(IDirectInput7A *p, REFGUID guid, REFIID iid, void **out, IUnknown *outer)
    { return root_create_device(root_from_a7(p), FALSE, guid, iid, out, outer); }
static HRESULT WINAPI root_w7_create_ex(IDirectInput7W *p, REFGUID guid, REFIID iid, void **out, IUnknown *outer)
    { return root_create_device(root_from_w7(p), TRUE, guid, iid, out, outer); }

static HRESULT WINAPI root_a8_enum(IDirectInput8A *p, DWORD type, LPDIENUMDEVICESCALLBACKA callback, void *context, DWORD flags)
    { return root_enum_a(root_from_a8(p), type, callback, context, flags); }
static HRESULT WINAPI root_w8_enum(IDirectInput8W *p, DWORD type, LPDIENUMDEVICESCALLBACKW callback, void *context, DWORD flags)
    { return root_enum_w(root_from_w8(p), type, callback, context, flags); }
static HRESULT WINAPI root_a7_enum(IDirectInput7A *p, DWORD type, LPDIENUMDEVICESCALLBACKA callback, void *context, DWORD flags)
    { return root_enum_a(root_from_a7(p), type, callback, context, flags); }
static HRESULT WINAPI root_w7_enum(IDirectInput7W *p, DWORD type, LPDIENUMDEVICESCALLBACKW callback, void *context, DWORD flags)
    { return root_enum_w(root_from_w7(p), type, callback, context, flags); }

static HRESULT WINAPI root_a8_find(IDirectInput8A *p, REFGUID guid, const char *name, GUID *out)
    { return root_find_a(root_from_a8(p), guid, name, out); }
static HRESULT WINAPI root_w8_find(IDirectInput8W *p, REFGUID guid, const WCHAR *name, GUID *out)
    { return root_find_w(root_from_w8(p), guid, name, out); }
static HRESULT WINAPI root_a7_find(IDirectInput7A *p, REFGUID guid, const char *name, GUID *out)
    { return root_find_a(root_from_a7(p), guid, name, out); }
static HRESULT WINAPI root_w7_find(IDirectInput7W *p, REFGUID guid, const WCHAR *name, GUID *out)
    { return root_find_w(root_from_w7(p), guid, name, out); }

/* Action-map enumeration is forwarded intact for native keyboards/mice.
 * The virtual pad is exposed by EnumDevices; BuildActionMap is unsupported. */
typedef struct SemanticsA {
    LPDIENUMDEVICESBYSEMANTICSCBA callback;
    void *context;
} SemanticsA;
typedef struct SemanticsW {
    LPDIENUMDEVICESBYSEMANTICSCBW callback;
    void *context;
} SemanticsW;

static BOOL CALLBACK original_semantics_a(const DIDEVICEINSTANCEA *info, IDirectInputDevice8A *device,
        DWORD flags, DWORD remaining, void *parameter)
{
    SemanticsA *s = parameter;
    if (original_is_game_controller(TRUE, info->dwDevType)) return DIENUM_CONTINUE;
    return s->callback(info, device, flags, remaining, s->context);
}
static BOOL CALLBACK original_semantics_w(const DIDEVICEINSTANCEW *info, IDirectInputDevice8W *device,
        DWORD flags, DWORD remaining, void *parameter)
{
    SemanticsW *s = parameter;
    if (original_is_game_controller(TRUE, info->dwDevType)) return DIENUM_CONTINUE;
    return s->callback(info, device, flags, remaining, s->context);
}

static HRESULT WINAPI root_a8_semantics(IDirectInput8A *p, const char *user, DIACTIONFORMATA *format,
        LPDIENUMDEVICESBYSEMANTICSCBA callback, void *context, DWORD flags)
{
    IUnknown *original;
    SemanticsA wrapper = {callback, context};
    HRESULT hr;
    if (!callback) return DIERR_INVALIDPARAM;
    hr = original_root(root_from_a8(p), FALSE, &original);
    if (FAILED(hr)) return hr;
    hr = DI_CALL((IDirectInput8A *)original, EnumDevicesBySemantics, user, format, original_semantics_a, &wrapper, flags);
    IUnknown_Release(original);
    return hr;
}

static HRESULT WINAPI root_w8_semantics(IDirectInput8W *p, const WCHAR *user, DIACTIONFORMATW *format,
        LPDIENUMDEVICESBYSEMANTICSCBW callback, void *context, DWORD flags)
{
    IUnknown *original;
    SemanticsW wrapper = {callback, context};
    HRESULT hr;
    if (!callback) return DIERR_INVALIDPARAM;
    hr = original_root(root_from_w8(p), TRUE, &original);
    if (FAILED(hr)) return hr;
    hr = DI_CALL((IDirectInput8W *)original, EnumDevicesBySemantics, user, format, original_semantics_w, &wrapper, flags);
    IUnknown_Release(original);
    return hr;
}

static HRESULT WINAPI root_a8_configure(IDirectInput8A *p, LPDICONFIGUREDEVICESCALLBACK callback,
        DICONFIGUREDEVICESPARAMSA *params, DWORD flags, void *context)
{
    IUnknown *original;
    HRESULT hr = original_root(root_from_a8(p), FALSE, &original);
    if (FAILED(hr)) return hr;
    hr = DI_CALL((IDirectInput8A *)original, ConfigureDevices, callback, params, flags, context);
    IUnknown_Release(original);
    return hr;
}

static HRESULT WINAPI root_w8_configure(IDirectInput8W *p, LPDICONFIGUREDEVICESCALLBACK callback,
        DICONFIGUREDEVICESPARAMSW *params, DWORD flags, void *context)
{
    IUnknown *original;
    HRESULT hr = original_root(root_from_w8(p), TRUE, &original);
    if (FAILED(hr)) return hr;
    hr = DI_CALL((IDirectInput8W *)original, ConfigureDevices, callback, params, flags, context);
    IUnknown_Release(original);
    return hr;
}

static const IDirectInput8AVtbl root8_a_vtbl = {
    root_a8_query, root_a8_addref, root_a8_release, root_a8_create, root_a8_enum,
    root_a8_status, root_a8_panel, root_a8_initialize, root_a8_find, root_a8_semantics, root_a8_configure
};
static const IDirectInput8WVtbl root8_w_vtbl = {
    root_w8_query, root_w8_addref, root_w8_release, root_w8_create, root_w8_enum,
    root_w8_status, root_w8_panel, root_w8_initialize, root_w8_find, root_w8_semantics, root_w8_configure
};
static const IDirectInput7AVtbl root7_a_vtbl = {
    root_a7_query, root_a7_addref, root_a7_release, root_a7_create, root_a7_enum,
    root_a7_status, root_a7_panel, root_a7_initialize, root_a7_find, root_a7_create_ex
};
static const IDirectInput7WVtbl root7_w_vtbl = {
    root_w7_query, root_w7_addref, root_w7_release, root_w7_create, root_w7_enum,
    root_w7_status, root_w7_panel, root_w7_initialize, root_w7_find, root_w7_create_ex
};

static HRESULT create_root(BOOL is8, HINSTANCE instance, DWORD version, REFIID iid, void **out, IUnknown *outer)
{
    DiRoot *r;
    HRESULT hr;
    if (!out) return E_POINTER;
    *out = NULL;
    if (!iid) return E_POINTER;
    if (outer) return CLASS_E_NOAGGREGATION;
    r = root_new(is8);
    if (!r) return E_OUTOFMEMORY;
    hr = root_initialize(r, instance, version);
    if (SUCCEEDED(hr)) hr = root_query(r, iid, out);
    root_release(r);
    return hr;
}

HRESULT WINAPI DirectInput8Create(HINSTANCE instance, DWORD version, REFIID iid, void **out, IUnknown *outer)
{
    return create_root(TRUE, instance, version, iid, out, outer);
}

HRESULT WINAPI DirectInputCreateA(HINSTANCE instance, DWORD version, IDirectInputA **out, IUnknown *outer)
{
    return create_root(FALSE, instance, version, &IID_IDirectInputA, (void **)out, outer);
}

HRESULT WINAPI DirectInputCreateW(HINSTANCE instance, DWORD version, IDirectInputW **out, IUnknown *outer)
{
    return create_root(FALSE, instance, version, &IID_IDirectInputW, (void **)out, outer);
}

HRESULT WINAPI DirectInputCreateEx(HINSTANCE instance, DWORD version, REFIID iid, void **out, IUnknown *outer)
{
    return create_root(FALSE, instance, version, iid, out, outer);
}

static DiFactory *factory_from_iface(IClassFactory *p) { return CONTAINING_RECORD(p, DiFactory, iface); }

static HRESULT WINAPI factory_query(IClassFactory *iface, REFIID iid, void **out)
{
    if (!out) return E_POINTER;
    *out = NULL;
    if (!iid) return E_POINTER;
    if (!IsEqualGUID(iid, &cmod_iid_unknown) && !IsEqualGUID(iid, &cmod_iid_factory)) return E_NOINTERFACE;
    *out = iface;
    InterlockedIncrement(&factory_from_iface(iface)->refs);
    return DI_OK;
}

static ULONG WINAPI factory_addref(IClassFactory *iface)
{
    return InterlockedIncrement(&factory_from_iface(iface)->refs);
}

static ULONG WINAPI factory_release(IClassFactory *iface)
{
    DiFactory *factory = factory_from_iface(iface);
    ULONG refs = InterlockedDecrement(&factory->refs);
    if (!refs) { di_free(factory); InterlockedDecrement(&object_count); }
    return refs;
}

static HRESULT WINAPI factory_create(IClassFactory *iface, IUnknown *outer, REFIID iid, void **out)
{
    DiRoot *r;
    HRESULT hr;
    if (!out) return E_POINTER;
    *out = NULL;
    if (!iid) return E_POINTER;
    if (outer) return CLASS_E_NOAGGREGATION;
    r = root_new(factory_from_iface(iface)->is8);
    if (!r) return E_OUTOFMEMORY;
    /* COM activation returns an uninitialized object, as the SDK requires. */
    hr = root_query(r, iid, out);
    root_release(r);
    return hr;
}

static HRESULT WINAPI factory_lock(IClassFactory *iface, BOOL lock)
{
    LONG current;
    (void)iface;
    if (lock) InterlockedIncrement(&server_locks);
    else do {
        current = InterlockedCompareExchange(&server_locks, 0, 0);
        if (!current) return E_UNEXPECTED;
    } while (InterlockedCompareExchange(&server_locks, current - 1, current) != current);
    return S_OK;
}

static const IClassFactoryVtbl factory_vtbl = {
    factory_query, factory_addref, factory_release, factory_create, factory_lock
};

HRESULT WINAPI DllGetClassObject(REFCLSID clsid, REFIID iid, void **out)
{
    DiFactory *factory;
    BOOL is8;
    HRESULT hr;
    if (!out) return E_POINTER;
    *out = NULL;
    if (!clsid || !iid) return E_POINTER;
    if (IsEqualGUID(clsid, &CLSID_DirectInput8)) is8 = TRUE;
    else if (IsEqualGUID(clsid, &CLSID_DirectInput)) is8 = FALSE;
    else return CLASS_E_CLASSNOTAVAILABLE;
    factory = di_alloc(sizeof(*factory));
    if (!factory) return E_OUTOFMEMORY;
    factory->iface.lpVtbl = &factory_vtbl;
    factory->refs = 1;
    factory->is8 = is8;
    InterlockedIncrement(&object_count);
    hr = factory_query(&factory->iface, iid, out);
    factory_release(&factory->iface);
    return hr;
}

HRESULT WINAPI DllCanUnloadNow(void)
{
    return !InterlockedCompareExchange(&object_count, 0, 0)
            && !InterlockedCompareExchange(&server_locks, 0, 0) ? S_OK : S_FALSE;
}

/* A game-local proxy does not register COM classes system-wide. */
HRESULT WINAPI DllRegisterServer(void) { return E_NOTIMPL; }
HRESULT WINAPI DllUnregisterServer(void) { return E_NOTIMPL; }

BOOL WINAPI DllMain(HINSTANCE instance, DWORD reason, void *reserved)
{
    (void)reserved;
    if (reason == DLL_PROCESS_ATTACH) {
        cmod_module = instance;
        DisableThreadLibraryCalls(instance);
    }
    /* No loading, socket calls, joins, or worker shutdown under loader lock. */
    return TRUE;
}
