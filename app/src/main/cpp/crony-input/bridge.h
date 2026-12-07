/* CMOD input bridge protocol, version 1. Authored independently for this project. */
#ifndef CMOD_INPUT_BRIDGE_H
#define CMOD_INPUT_BRIDGE_H

#include <stdint.h>

#define CMOD_INPUT_MAGIC UINT32_C(0x31504d43)
#define CMOD_INPUT_VERSION 1u
#define CMOD_INPUT_BYTES 256u
#define CMOD_INPUT_SLOTS 4u
#define CMOD_INPUT_SLOT_OFFSET 64u
#define CMOD_INPUT_SLOT_STRIDE 32u
#define CMOD_INPUT_SESSION_ALIVE 1u
#define CMOD_INPUT_ENABLED 2u

#define CMOD_RUMBLE_MAGIC UINT32_C(0x31524843)
#define CMOD_RUMBLE_VERSION 1u
#define CMOD_RUMBLE_BYTES 32u
#define CMOD_RUMBLE_HELLO 1u
#define CMOD_RUMBLE_SET 2u
#define CMOD_RUMBLE_BYE 3u
#define CMOD_RUMBLE_DURATION_MS 1500u
#define CMOD_RUMBLE_KEEPALIVE_MS 500u
#define CMOD_SOURCE_XINPUT 1u
#define CMOD_SOURCE_DINPUT 2u

/* Build the DirectInput DLLs with -DCMOD_BRIDGE_SOURCE=2. This affects the
 * attach HELLO only; each rumble request carries its explicit source. */
#ifndef CMOD_BRIDGE_SOURCE
#define CMOD_BRIDGE_SOURCE CMOD_SOURCE_XINPUT
#endif

/* Fixed-width values; no native pointers, handles, or compiler packing on the wire. */
typedef struct CmodPad {
    uint32_t packet;
    uint16_t buttons;
    uint8_t lt, rt;
    int16_t lx, ly, rx, ry;
} CmodPad;

#ifdef __cplusplus
extern "C" {
#endif

/* Returns 1 for a connected pad, 0 for absent/invalid snapshots.
 * Transient seqlock contention may reuse the last stable connected pad only
 * while the session header/token remain valid; no cache means return 0.
 * An alive session with input disabled reports a connected, neutral pad.
 * Flags and payload are read within the same slot seqlock transaction, so a
 * packet number always identifies the same committed input state.
 * Failure always clears *pad. Calls preserve the Win32 last-error value. */
int cmod_read_pad(unsigned slot, CmodPad *pad);

/* XInput aliases share the enable flag and latest request under the transport
 * lock. A connected read is neutral while XInputEnable(FALSE) is in effect.
 * SetState returns connectivity, but zero always cancels an earlier request.
 * A committed detach/session disable discards requests, including saved values
 * from XInputEnable(FALSE); reconnect never replays an earlier controller. */
int cmod_xinput_read_pad(unsigned slot, CmodPad *pad);
int cmod_xinput_set_state(unsigned slot, unsigned low, unsigned high);
void cmod_xinput_enable(int enable);

/* Motors are 0..65535; source is CMOD_SOURCE_XINPUT or CMOD_SOURCE_DINPUT.
 * Sends synchronously without blocking, then renews nonzero requests every
 * 500 ms. A zero request cancels only that (source, slot). DI must send zero
 * when an effect finishes; the bridge does not invent an effect duration. */
void cmod_rumble(unsigned slot, unsigned low, unsigned high, unsigned source);

/* Final process-wide shutdown outside DllMain: sends stops/BYE and wakes the worker.
 * No thread join. Process death is covered by the host's 1500 ms expiry.
 * Device release/effect expiry must use cmod_rumble(..., 0, 0, source), not
 * shutdown: XInput and DirectInput share the process transport and worker.
 * bridge.c deliberately supplies no DllMain and needs no cmod_module global. */
void cmod_shutdown(void);

#ifdef __cplusplus
}
#endif
#endif
