#ifndef CMOD_DINPUT_EFFECTS_H
#define CMOD_DINPUT_EFFECTS_H

#ifndef DIRECTINPUT_VERSION
#define DIRECTINPUT_VERSION 0x0800
#endif
#include <windows.h>
#include <dinput.h>

#define CMOD_DI_MAX_EFFECTS 64
#define CMOD_DI_TICK_US 10000

enum CmodEffectKind {
    CMOD_EFFECT_NONE,
    CMOD_EFFECT_CONSTANT,
    CMOD_EFFECT_RAMP,
    CMOD_EFFECT_SINE,
    CMOD_EFFECT_SQUARE,
    CMOD_EFFECT_TRIANGLE,
    CMOD_EFFECT_SAW_UP,
    CMOD_EFFECT_SAW_DOWN
};

/* Owned values only. No application pointers survive SetParameters. */
typedef struct CmodEffectParams {
    DWORD present, flags, duration, sample_period, gain;
    DWORD trigger, trigger_repeat, start_delay;
    DWORD axes_count;
    int axes[2];
    LONG direction[2];
    BOOL has_envelope;
    DIENVELOPE envelope;
    union {
        DICONSTANTFORCE constant;
        DIRAMPFORCE ramp;
        DIPERIODIC periodic;
    } data;
} CmodEffectParams;

typedef struct CmodEffectPlayback {
    BOOL downloaded, playing;
    DWORD iterations;
    ULONGLONG started_us;
} CmodEffectPlayback;

int cmod_effect_kind(REFGUID guid);
const GUID *cmod_effect_guid(int kind);
DWORD cmod_effect_category(int kind);
DWORD cmod_effect_data_size(int kind);
void cmod_effect_defaults(CmodEffectParams *params);
BOOL cmod_effect_complete(int kind, const CmodEffectParams *params);
/* Returns nonnegative motor contributions in [0,1]. Updates natural expiry.
 * Directional forces become vibration energy; this is not steering torque.
 * Periodic waveforms use the RMS of a tick, avoiding sampling aliases. */
void cmod_effect_sample(int kind, const CmodEffectParams *params,
        CmodEffectPlayback *playback, ULONGLONG now_us,
        double *low, double *high);

#endif
