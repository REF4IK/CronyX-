/* Original CMOD XInput implementation. Each .def is an explicit DLL ABI. */
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef _WIN32_WINNT
#define _WIN32_WINNT 0x0600
#endif
#include <windows.h>
#include <xinput.h>
#include <stdint.h>
#include <string.h>
#include "bridge.h"

#ifndef XINPUT_CAPS_FFB_SUPPORTED
#define XINPUT_CAPS_FFB_SUPPORTED 0x0001
#endif
#define CMOD_GUIDE_BUTTON 0x0400u
#define CMOD_BUTTON_MASK 0xf3ffu

_Static_assert(sizeof(XINPUT_GAMEPAD) == 12, "XInput gamepad ABI");
_Static_assert(sizeof(XINPUT_STATE) == 16, "XInput state ABI");
_Static_assert(sizeof(XINPUT_VIBRATION) == 4, "XInput vibration ABI");
_Static_assert(sizeof(XINPUT_CAPABILITIES) == 20, "XInput capabilities ABI");
_Static_assert(sizeof(XINPUT_KEYSTROKE) == 8, "XInput keystroke ABI");
_Static_assert(sizeof(CmodPad) == 16, "CMOD pad ABI");

/* The public SDK does not declare undocumented structures. Keep their types
 * private instead of depending on MinGW-only declarations in xinput.h. */
typedef struct CmodXInputCapabilitiesEx {
    XINPUT_CAPABILITIES capabilities;
    WORD vendor, product, version, reserved1;
    DWORD reserved2;
} CmodXInputCapabilitiesEx;

static SRWLOCK xinput_lock = SRWLOCK_INIT;

typedef struct CmodKeys {
    uint32_t reported;
    ULONGLONG repeat_at[32];
} CmodKeys;
static CmodKeys keys[CMOD_INPUT_SLOTS];

static DWORD pad_state(DWORD index, XINPUT_STATE *state, int guide)
{
    CmodPad pad;
    if (index >= CMOD_INPUT_SLOTS || !state) return ERROR_BAD_ARGUMENTS;
    memset(state, 0, sizeof(*state));
    if (!cmod_xinput_read_pad(index, &pad)) return ERROR_DEVICE_NOT_CONNECTED;
    state->dwPacketNumber = pad.packet;
    state->Gamepad.wButtons = (WORD)(pad.buttons & (CMOD_BUTTON_MASK | (guide ? CMOD_GUIDE_BUTTON : 0u)));
    state->Gamepad.bLeftTrigger = pad.lt;
    state->Gamepad.bRightTrigger = pad.rt;
    state->Gamepad.sThumbLX = pad.lx; state->Gamepad.sThumbLY = pad.ly;
    state->Gamepad.sThumbRX = pad.rx; state->Gamepad.sThumbRY = pad.ry;
    return ERROR_SUCCESS;
}

DWORD WINAPI CmodXInputGetState(DWORD index, XINPUT_STATE *state)
{
    return pad_state(index, state, 0);
}

DWORD WINAPI CmodXInputGetStateEx(DWORD index, XINPUT_STATE *state)
{
    /* Independent wrappers are intentional: Steam overlays may hook ordinal
     * 100 and invoke the ordinary GetState function from that hook. */
    return pad_state(index, state, 1);
}

DWORD WINAPI CmodXInputSetState(DWORD index, XINPUT_VIBRATION *vibration)
{
    if (index >= CMOD_INPUT_SLOTS || !vibration) return ERROR_BAD_ARGUMENTS;
    return cmod_xinput_set_state(index, vibration->wLeftMotorSpeed, vibration->wRightMotorSpeed)
           ? ERROR_SUCCESS : ERROR_DEVICE_NOT_CONNECTED;
}

void WINAPI CmodXInputEnable(BOOL enable)
{
    AcquireSRWLockExclusive(&xinput_lock);
    cmod_xinput_enable(enable != FALSE);
    if (!enable) memset(keys, 0, sizeof(keys));
    ReleaseSRWLockExclusive(&xinput_lock);
}

static DWORD capabilities(DWORD index, DWORD flags, XINPUT_CAPABILITIES *caps, int legacy)
{
    CmodPad pad;
    if (index >= CMOD_INPUT_SLOTS || !caps || (flags & ~XINPUT_FLAG_GAMEPAD)) return ERROR_BAD_ARGUMENTS;
    memset(caps, 0, sizeof(*caps));
    if (!cmod_read_pad(index, &pad)) return ERROR_DEVICE_NOT_CONNECTED;
    caps->Type = XINPUT_DEVTYPE_GAMEPAD;
    caps->SubType = XINPUT_DEVSUBTYPE_GAMEPAD;
    caps->Flags = legacy ? 0 : XINPUT_CAPS_FFB_SUPPORTED;
    caps->Gamepad.wButtons = CMOD_BUTTON_MASK;
    caps->Gamepad.bLeftTrigger = caps->Gamepad.bRightTrigger = 255;
    caps->Gamepad.sThumbLX = caps->Gamepad.sThumbLY = (SHORT)-1;
    caps->Gamepad.sThumbRX = caps->Gamepad.sThumbRY = (SHORT)-1;
    caps->Vibration.wLeftMotorSpeed = caps->Vibration.wRightMotorSpeed = 65535;
    return ERROR_SUCCESS;
}

DWORD WINAPI CmodXInputGetCapabilities(DWORD index, DWORD flags, XINPUT_CAPABILITIES *caps)
{
    return capabilities(index, flags, caps, 0);
}

DWORD WINAPI CmodXInputGetCapabilities910(DWORD index, DWORD flags, XINPUT_CAPABILITIES *caps)
{
    return capabilities(index, flags, caps, 1);
}

static DWORD unsupported(DWORD index)
{
    CmodPad pad;
    if (index >= CMOD_INPUT_SLOTS) return ERROR_BAD_ARGUMENTS;
    return cmod_read_pad(index, &pad) ? ERROR_NOT_SUPPORTED : ERROR_DEVICE_NOT_CONNECTED;
}

DWORD WINAPI CmodXInputGetDSoundAudioDeviceGuids(DWORD index, GUID *render, GUID *capture)
{
    if (!render || !capture) return ERROR_BAD_ARGUMENTS;
    memset(render, 0, sizeof(*render));
    memset(capture, 0, sizeof(*capture));
    return unsupported(index);
}

DWORD WINAPI CmodXInputGetAudioDeviceIds(DWORD index, WCHAR *render, UINT *render_count,
                                       WCHAR *capture, UINT *capture_count)
{
    /* No controller audio route is present in CMP1. Never claim a fabricated
     * Windows endpoint. Respect caller capacities before clearing buffers. */
    if (render && render_count && *render_count) render[0] = 0;
    if (capture && capture_count && *capture_count) capture[0] = 0;
    if (render_count) *render_count = 0;
    if (capture_count) *capture_count = 0;
    return unsupported(index);
}

DWORD WINAPI CmodXInputGetBatteryInformation(DWORD index, BYTE type, XINPUT_BATTERY_INFORMATION *battery)
{
    if (!battery || (type != BATTERY_DEVTYPE_GAMEPAD && type != BATTERY_DEVTYPE_HEADSET)) return ERROR_BAD_ARGUMENTS;
    memset(battery, 0, sizeof(*battery));
    return unsupported(index);
}

DWORD WINAPI CmodXInputGetCapabilitiesEx(DWORD reserved, DWORD index, DWORD flags,
                                       CmodXInputCapabilitiesEx *caps)
{
    (void)reserved;
    if (!caps || (flags & ~XINPUT_FLAG_GAMEPAD)) return ERROR_BAD_ARGUMENTS;
    memset(caps, 0, sizeof(*caps));
    /* CMP1 does not carry VID/PID/version. Do not impersonate real hardware. */
    return unsupported(index);
}

/* Microsoft exports these entries only by ordinal. Their unsupported paths
 * still have the correct argument count/stdcall cleanup, especially on x86. */
DWORD WINAPI CmodXInputWaitForGuideButton(DWORD index, DWORD flags, void *listen_state)
{
    (void)flags;
    if (!listen_state) return ERROR_BAD_ARGUMENTS;
    return unsupported(index);
}

DWORD WINAPI CmodXInputCancelGuideButtonWait(DWORD index)
{
    return unsupported(index);
}

DWORD WINAPI CmodXInputPowerOffController(DWORD index)
{
    return unsupported(index);
}

DWORD WINAPI CmodXInputGetBaseBusInformation(DWORD index, void *information)
{
    if (!information) return ERROR_BAD_ARGUMENTS;
    return unsupported(index);
}

static int stick_direction(SHORT x, SHORT y)
{
    int dx = x < -20000 ? -1 : x > 20000 ? 1 : 0;
    int dy = y < -20000 ? -1 : y > 20000 ? 1 : 0;
    if (!dx && !dy) return -1;
    if (!dy) return dx < 0 ? 3 : 2;
    if (dy > 0) return !dx ? 0 : dx < 0 ? 4 : 5;
    return !dx ? 1 : dx < 0 ? 7 : 6;
}

static uint32_t key_bits(const XINPUT_GAMEPAD *pad)
{
    static const WORD button_masks[14] = {
        XINPUT_GAMEPAD_A, XINPUT_GAMEPAD_B, XINPUT_GAMEPAD_X, XINPUT_GAMEPAD_Y,
        XINPUT_GAMEPAD_RIGHT_SHOULDER, XINPUT_GAMEPAD_LEFT_SHOULDER,
        XINPUT_GAMEPAD_DPAD_UP, XINPUT_GAMEPAD_DPAD_DOWN,
        XINPUT_GAMEPAD_DPAD_RIGHT, XINPUT_GAMEPAD_DPAD_LEFT,
        XINPUT_GAMEPAD_START, XINPUT_GAMEPAD_BACK,
        XINPUT_GAMEPAD_LEFT_THUMB, XINPUT_GAMEPAD_RIGHT_THUMB
    };
    uint32_t bits = 0;
    unsigned i;
    int direction;
    for (i = 0; i < 14; ++i) if (pad->wButtons & button_masks[i]) bits |= UINT32_C(1) << i;
    if (pad->bLeftTrigger > XINPUT_GAMEPAD_TRIGGER_THRESHOLD) bits |= UINT32_C(1) << 14;
    if (pad->bRightTrigger > XINPUT_GAMEPAD_TRIGGER_THRESHOLD) bits |= UINT32_C(1) << 15;
    direction = stick_direction(pad->sThumbLX, pad->sThumbLY);
    if (direction >= 0) bits |= UINT32_C(1) << (16u + (unsigned)direction);
    direction = stick_direction(pad->sThumbRX, pad->sThumbRY);
    if (direction >= 0) bits |= UINT32_C(1) << (24u + (unsigned)direction);
    return bits;
}

static DWORD keystroke(DWORD index, XINPUT_KEYSTROKE *key)
{
    static const WORD virtual_keys[32] = {
        VK_PAD_A, VK_PAD_B, VK_PAD_X, VK_PAD_Y, VK_PAD_RSHOULDER, VK_PAD_LSHOULDER,
        VK_PAD_DPAD_UP, VK_PAD_DPAD_DOWN, VK_PAD_DPAD_RIGHT, VK_PAD_DPAD_LEFT,
        VK_PAD_START, VK_PAD_BACK, VK_PAD_LTHUMB_PRESS, VK_PAD_RTHUMB_PRESS,
        VK_PAD_LTRIGGER, VK_PAD_RTRIGGER,
        VK_PAD_LTHUMB_UP, VK_PAD_LTHUMB_DOWN, VK_PAD_LTHUMB_RIGHT, VK_PAD_LTHUMB_LEFT,
        VK_PAD_LTHUMB_UPLEFT, VK_PAD_LTHUMB_UPRIGHT, VK_PAD_LTHUMB_DOWNRIGHT, VK_PAD_LTHUMB_DOWNLEFT,
        VK_PAD_RTHUMB_UP, VK_PAD_RTHUMB_DOWN, VK_PAD_RTHUMB_RIGHT, VK_PAD_RTHUMB_LEFT,
        VK_PAD_RTHUMB_UPLEFT, VK_PAD_RTHUMB_UPRIGHT, VK_PAD_RTHUMB_DOWNRIGHT, VK_PAD_RTHUMB_DOWNLEFT
    };
    XINPUT_STATE state;
    uint32_t current, changed, bit;
    DWORD result = pad_state(index, &state, 0);
    CmodKeys *history = &keys[index];
    ULONGLONG now;
    unsigned i;
    if (result != ERROR_SUCCESS) {
        memset(history, 0, sizeof(*history));
        return result;
    }
    current = key_bits(&state.Gamepad);
    changed = current ^ history->reported;
    now = GetTickCount64();
    for (i = 0; i < 32; ++i) {
        bit = UINT32_C(1) << i;
        if (!(changed & bit)) continue;
        key->VirtualKey = virtual_keys[i];
        key->UserIndex = (BYTE)index;
        key->Flags = (current & bit) ? XINPUT_KEYSTROKE_KEYDOWN : XINPUT_KEYSTROKE_KEYUP;
        history->reported ^= bit;
        history->repeat_at[i] = (current & bit) ? now + 500u : 0;
        return ERROR_SUCCESS;
    }
    for (i = 0; i < 32; ++i) {
        bit = UINT32_C(1) << i;
        if (!(current & bit) || now < history->repeat_at[i]) continue;
        key->VirtualKey = virtual_keys[i];
        key->UserIndex = (BYTE)index;
        key->Flags = XINPUT_KEYSTROKE_KEYDOWN | XINPUT_KEYSTROKE_REPEAT;
        history->repeat_at[i] = now + 33u;
        return ERROR_SUCCESS;
    }
    return ERROR_EMPTY;
}

DWORD WINAPI CmodXInputGetKeystroke(DWORD index, DWORD reserved, XINPUT_KEYSTROKE *key)
{
    DWORD result = ERROR_EMPTY;
    unsigned slot;
    (void)reserved;
    if (!key || (index >= CMOD_INPUT_SLOTS && index != XUSER_INDEX_ANY)) return ERROR_BAD_ARGUMENTS;
    memset(key, 0, sizeof(*key));
    AcquireSRWLockExclusive(&xinput_lock);
    if (index != XUSER_INDEX_ANY) result = keystroke(index, key);
    else {
        for (slot = 0; slot < CMOD_INPUT_SLOTS; ++slot) {
            if (keystroke(slot, key) == ERROR_SUCCESS) { result = ERROR_SUCCESS; break; }
        }
    }
    ReleaseSRWLockExclusive(&xinput_lock);
    return result;
}

BOOL WINAPI DllMain(HINSTANCE instance, DWORD reason, void *reserved)
{
    (void)reserved;
    if (reason == DLL_PROCESS_ATTACH) DisableThreadLibraryCalls(instance);
    /* No IPC, Winsock, CRT initialization work, worker creation or joining.
     * The first API call attaches; the host expires rumble after process exit. */
    return TRUE;
}
