#pragma once
#include <jni.h>
#include <pthread.h>
#include <time.h>

// One recorder per compositor library. No Java callbacks or allocations on the render thread.
// The sampler leases the recorder for a session; switching owners discards old timestamps.
enum { PRESENT_CAPACITY = 1024 };
static pthread_mutex_t present_lock = PTHREAD_MUTEX_INITIALIZER;
static jlong present_owner, present_times[PRESENT_CAPACITY], present_count;
static int present_enabled;

static void report_present(void) {
    if (!__atomic_load_n(&present_enabled, __ATOMIC_RELAXED)) return;
    pthread_mutex_lock(&present_lock);
    struct timespec now;
    clock_gettime(CLOCK_BOOTTIME, &now);
    present_times[present_count++ % PRESENT_CAPACITY] = (jlong)now.tv_sec * 1000000000LL + now.tv_nsec;
    pthread_mutex_unlock(&present_lock);
}

// [number overwritten, oldest retained CLOCK_BOOTTIME ns, ..., newest ns]
static jlongArray take_presents(JNIEnv *env, jlong owner, jboolean stop) {
    jlong batch[PRESENT_CAPACITY + 1];
    pthread_mutex_lock(&present_lock);
    if (owner != present_owner) {
        if (stop) { pthread_mutex_unlock(&present_lock); return NULL; }
        present_owner = owner;
        present_count = 0;
    }
    __atomic_store_n(&present_enabled, !stop, __ATOMIC_RELAXED);
    int n = present_count > PRESENT_CAPACITY ? PRESENT_CAPACITY : (int)present_count;
    batch[0] = present_count - n;
    for (int i = 0; i < n; ++i) batch[i + 1] = present_times[(batch[0] + i) % PRESENT_CAPACITY];
    present_count = 0;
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
