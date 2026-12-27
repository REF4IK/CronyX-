#pragma once
#include <jni.h>
#include <pthread.h>
#include <time.h>

// One recorder per compositor library. No Java callbacks or allocations on the render thread.
// The sampler leases the recorder for a session; switching owners discards old timestamps.
enum { PRESENT_CAPACITY = 1024 };
static pthread_mutex_t present_lock = PTHREAD_MUTEX_INITIALIZER;
typedef struct {
    jlong owner, times[PRESENT_CAPACITY], count;
    int enabled;
} PresentRecorder;
// Independent readers: benchmarking must never drain the launch report.
static PresentRecorder launch_recorder, benchmark_recorder;

static void record_timestamp(PresentRecorder *r, jlong ns) {
    if (__atomic_load_n(&r->enabled, __ATOMIC_RELAXED)) r->times[r->count++ % PRESENT_CAPACITY] = ns;
}

// Benchmark stream only: positive output, negative generated output,
// INT64_MAX - timestamp for game surface updates. Launch reports stay unsigned.
static int benchmark_active(void) {
    return __atomic_load_n(&benchmark_recorder.enabled, __ATOMIC_RELAXED);
}

static void report_input_frame(void) {
    if (!benchmark_active()) return;
    pthread_mutex_lock(&present_lock);
    struct timespec now;
    clock_gettime(CLOCK_BOOTTIME, &now);
    record_timestamp(&benchmark_recorder, 0x7fffffffffffffffLL - ((jlong)now.tv_sec * 1000000000LL + now.tv_nsec));
    pthread_mutex_unlock(&present_lock);
}

static void report_present(int generated) {
    if (!__atomic_load_n(&launch_recorder.enabled, __ATOMIC_RELAXED) &&
        !__atomic_load_n(&benchmark_recorder.enabled, __ATOMIC_RELAXED)) return;
    pthread_mutex_lock(&present_lock);
    struct timespec now;
    clock_gettime(CLOCK_BOOTTIME, &now);
    jlong ns = (jlong)now.tv_sec * 1000000000LL + now.tv_nsec;
    record_timestamp(&launch_recorder, ns);
    record_timestamp(&benchmark_recorder, generated ? -ns : ns);
    pthread_mutex_unlock(&present_lock);
}

// [number overwritten, oldest retained CLOCK_BOOTTIME ns, ..., newest ns]
static jlongArray take_presents(JNIEnv *env, PresentRecorder *r, jlong owner, jboolean stop) {
    jlong batch[PRESENT_CAPACITY + 1];
    pthread_mutex_lock(&present_lock);
    if (owner != r->owner) {
        if (stop) { pthread_mutex_unlock(&present_lock); return NULL; }
        r->owner = owner;
        r->count = 0;
    }
    __atomic_store_n(&r->enabled, !stop, __ATOMIC_RELAXED);
    int n = r->count > PRESENT_CAPACITY ? PRESENT_CAPACITY : (int)r->count;
    batch[0] = r->count - n;
    for (int i = 0; i < n; ++i) batch[i + 1] = r->times[(batch[0] + i) % PRESENT_CAPACITY];
    r->count = 0;
    pthread_mutex_unlock(&present_lock);
#ifdef __cplusplus
    jlongArray result = env->NewLongArray(n + 1);
    if (result) env->SetLongArrayRegion(result, 0, n + 1, batch);
#else
    jlongArray result = (*env)->NewLongArray(env, n + 1);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, n + 1, batch);
#endif
    return result;
}
