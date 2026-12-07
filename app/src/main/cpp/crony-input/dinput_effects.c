#include "dinput_effects.h"
#include <math.h>
#include <string.h>

#define CMOD_PI 3.14159265358979323846

int cmod_effect_kind(REFGUID guid)
{
    if (IsEqualGUID(guid, &GUID_ConstantForce)) return CMOD_EFFECT_CONSTANT;
    if (IsEqualGUID(guid, &GUID_RampForce)) return CMOD_EFFECT_RAMP;
    if (IsEqualGUID(guid, &GUID_Sine)) return CMOD_EFFECT_SINE;
    if (IsEqualGUID(guid, &GUID_Square)) return CMOD_EFFECT_SQUARE;
    if (IsEqualGUID(guid, &GUID_Triangle)) return CMOD_EFFECT_TRIANGLE;
    if (IsEqualGUID(guid, &GUID_SawtoothUp)) return CMOD_EFFECT_SAW_UP;
    if (IsEqualGUID(guid, &GUID_SawtoothDown)) return CMOD_EFFECT_SAW_DOWN;
    return CMOD_EFFECT_NONE;
}

const GUID *cmod_effect_guid(int kind)
{
    switch (kind) {
    case CMOD_EFFECT_CONSTANT: return &GUID_ConstantForce;
    case CMOD_EFFECT_RAMP: return &GUID_RampForce;
    case CMOD_EFFECT_SINE: return &GUID_Sine;
    case CMOD_EFFECT_SQUARE: return &GUID_Square;
    case CMOD_EFFECT_TRIANGLE: return &GUID_Triangle;
    case CMOD_EFFECT_SAW_UP: return &GUID_SawtoothUp;
    case CMOD_EFFECT_SAW_DOWN: return &GUID_SawtoothDown;
    default: return NULL;
    }
}

DWORD cmod_effect_category(int kind)
{
    if (kind == CMOD_EFFECT_CONSTANT) return DIEFT_CONSTANTFORCE;
    if (kind == CMOD_EFFECT_RAMP) return DIEFT_RAMPFORCE;
    return kind >= CMOD_EFFECT_SINE && kind <= CMOD_EFFECT_SAW_DOWN
            ? DIEFT_PERIODIC : 0;
}

DWORD cmod_effect_data_size(int kind)
{
    if (kind == CMOD_EFFECT_CONSTANT) return sizeof(DICONSTANTFORCE);
    if (kind == CMOD_EFFECT_RAMP) return sizeof(DIRAMPFORCE);
    return cmod_effect_category(kind) == DIEFT_PERIODIC ? sizeof(DIPERIODIC) : 0;
}

void cmod_effect_defaults(CmodEffectParams *p)
{
    memset(p, 0, sizeof(*p));
    p->flags = DIEFF_OBJECTIDS | DIEFF_CARTESIAN;
    p->gain = DI_FFNOMINALMAX;
    p->duration = INFINITE;
    p->trigger = DIEB_NOTRIGGER;
}

BOOL cmod_effect_complete(int kind, const CmodEffectParams *p)
{
    DWORD required = DIEP_AXES | DIEP_DIRECTION | DIEP_TYPESPECIFICPARAMS;
    if ((p->present & required) != required || !p->axes_count) return FALSE;
    /* An indefinitely long ramp has no defined endpoint in this renderer. */
    return kind != CMOD_EFFECT_RAMP || p->duration != INFINITE;
}

static double clamp01(double x)
{
    return x < 0 ? 0 : (x > 1 ? 1 : x);
}

/* Primitive of (offset + magnitude * waveform(phase))^2. Phase is in cycles.
 * Integrating rather than sampling also handles periods shorter than a tick. */
static double periodic_primitive(int kind, double phase, double offset, double magnitude)
{
    double cycles = floor(phase), u = phase - cycles;
    double first, second, mean_square;
    switch (kind) {
    case CMOD_EFFECT_SINE:
        first = (1 - cos(2 * CMOD_PI * u)) / (2 * CMOD_PI);
        second = u / 2 - sin(4 * CMOD_PI * u) / (8 * CMOD_PI);
        mean_square = 0.5;
        break;
    case CMOD_EFFECT_SQUARE:
        first = u <= 0.5 ? u : 1 - u;
        second = u;
        mean_square = 1;
        break;
    case CMOD_EFFECT_TRIANGLE:
        if (u <= 0.5) {
            first = 2 * u * u - u;
            second = 16 * u * u * u / 3 - 4 * u * u + u;
        } else {
            first = 3 * u - 2 * u * u - 1;
            second = 9 * u - 12 * u * u + 16 * u * u * u / 3 - 2;
        }
        mean_square = 1.0 / 3;
        break;
    default:
        first = u * u - u;
        if (kind == CMOD_EFFECT_SAW_DOWN) first = -first;
        second = 4 * u * u * u / 3 - 2 * u * u + u;
        mean_square = 1.0 / 3;
        break;
    }
    return cycles * (offset * offset + magnitude * magnitude * mean_square)
            + offset * offset * u + 2 * offset * magnitude * first
            + magnitude * magnitude * second;
}

static double envelope_level(const CmodEffectParams *p, double nominal, ULONGLONG t)
{
    double level = nominal;
    const DIENVELOPE *e = &p->envelope;
    if (!p->has_envelope) return level;
    if (e->dwAttackTime && t < e->dwAttackTime)
        level = e->dwAttackLevel + (nominal - e->dwAttackLevel)
                * ((double)t / e->dwAttackTime);
    if (p->duration != INFINITE && e->dwFadeTime && t < p->duration) {
        ULONGLONG remaining = p->duration - t;
        if (remaining < e->dwFadeTime) {
            double fade = e->dwFadeLevel + (nominal - e->dwFadeLevel)
                    * ((double)remaining / e->dwFadeTime);
            if (fade < level) level = fade;
        }
    }
    return level;
}

void cmod_effect_sample(int kind, const CmodEffectParams *p,
        CmodEffectPlayback *s, ULONGLONG now, double *low, double *high)
{
    ULONGLONG elapsed, local, window = CMOD_DI_TICK_US, sample;
    double amplitude, high_share = 0.25;
    *low = *high = 0;
    if (!s->playing || now < s->started_us) return;
    elapsed = now - s->started_us;
    if (elapsed < p->start_delay) return;
    elapsed -= p->start_delay;
    if (p->duration != INFINITE) {
        if (!p->duration || (s->iterations != INFINITE
                && elapsed / p->duration >= s->iterations)) {
            s->playing = FALSE;
            return;
        }
        local = elapsed % p->duration;
        if (window > p->duration - local) window = p->duration - local;
    } else local = elapsed;
    sample = p->sample_period > CMOD_DI_TICK_US ? p->sample_period : CMOD_DI_TICK_US;
    local = local / sample * sample;
    if (kind == CMOD_EFFECT_CONSTANT) {
        amplitude = envelope_level(p, fabs((double)p->data.constant.lMagnitude), local);
    } else if (kind == CMOD_EFFECT_RAMP) {
        double start = p->data.ramp.lStart, end = p->data.ramp.lEnd;
        double nominal = start + (end - start) * ((double)local / p->duration);
        amplitude = envelope_level(p, fabs(nominal), local);
    } else {
        double period = p->data.periodic.dwPeriod;
        double begin = (double)local / period + (double)p->data.periodic.dwPhase / 36000;
        double finish = begin + (double)window / period;
        double magnitude = envelope_level(p, p->data.periodic.dwMagnitude, local);
        double offset = p->data.periodic.lOffset;
        double energy = (periodic_primitive(kind, finish, offset, magnitude)
                - periodic_primitive(kind, begin, offset, magnitude)) / (finish - begin);
        amplitude = sqrt(energy > 0 ? energy : 0);
        /* Frequency is mapped to the heavy/light motor balance. */
        high_share = 0.15 + 0.7 * clamp01((100000 - period) / 90000);
    }
    amplitude = clamp01(amplitude / DI_FFNOMINALMAX) * p->gain / DI_FFNOMINALMAX;
    *low = amplitude * (1 - high_share);
    *high = amplitude * high_share;
}
