#include <jni.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

enum { SNAPSHOT_SIZE = 256, SLOT_OFFSET = 64, SNAPSHOT_MAGIC = 0x31504d43 };

typedef struct {
    uint8_t *map;
    uint32_t packet;
} snapshot_writer;

static void put16(uint8_t *target, uint16_t value) { memcpy(target, &value, sizeof(value)); }
static void put32(uint8_t *target, uint32_t value) { memcpy(target, &value, sizeof(value)); }

JNIEXPORT jlong JNICALL
Java_com_winlator_cmod_inputcontrols_GameRumbleSession_nativeCreate(
        JNIEnv *env, jclass type, jstring path, jlong token, jint port) {
    (void)type;
    if (!path || !token || port < 1 || port > 65535) return 0;
    const char *name = (*env)->GetStringUTFChars(env, path, NULL);
    if (!name) return 0;
    int fd = open(name, O_RDWR | O_CLOEXEC | O_NOFOLLOW);
    (*env)->ReleaseStringUTFChars(env, path, name);
    if (fd < 0) return 0;
    struct stat st;
    if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_nlink != 1 || ftruncate(fd, SNAPSHOT_SIZE)) {
        close(fd);
        return 0;
    }
    uint8_t *map = mmap(NULL, SNAPSHOT_SIZE, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    close(fd);
    if (map == MAP_FAILED) return 0;
    snapshot_writer *writer = calloc(1, sizeof(*writer));
    if (!writer) { munmap(map, SNAPSHOT_SIZE); return 0; }
    writer->map = map;
    memset(map, 0, SNAPSHOT_SIZE);
    put32(map, SNAPSHOT_MAGIC);
    put32(map + 4, 1);
    memcpy(map + 16, &token, sizeof(token));
    put32(map + 24, (uint32_t)port);
    atomic_store_explicit((_Atomic uint32_t *)(map + 8), 3, memory_order_release);
    return (jlong)(uintptr_t)writer;
}

JNIEXPORT void JNICALL
Java_com_winlator_cmod_inputcontrols_GameRumbleSession_nativePublish(
        JNIEnv *env, jclass type, jlong handle, jboolean connected, jboolean enabled,
        jint buttons, jint lt, jint rt, jint lx, jint ly, jint rx, jint ry) {
    (void)env;
    (void)type;
    snapshot_writer *writer = (snapshot_writer *)(uintptr_t)handle;
    if (!writer) return;
    uint8_t *slot = writer->map + SLOT_OFFSET;
    uint8_t next[24] = {0};
    put32(next, connected ? 1 : 0);
    /* Only real changes advance XInput's packet number. */
    if (connected && enabled) {
        put16(next + 8, (uint16_t)buttons);
        next[10] = (uint8_t)lt;
        next[11] = (uint8_t)rt;
        put16(next + 12, (uint16_t)lx);
        put16(next + 14, (uint16_t)ly);
        put16(next + 16, (uint16_t)rx);
        put16(next + 18, (uint16_t)ry);
    }
    uint8_t previous[24];
    memcpy(previous, slot + 4, sizeof(previous));
    memset(previous + 4, 0, 4);
    if (memcmp(previous, next, sizeof(next))) writer->packet++;
    put32(next + 4, writer->packet);
    _Atomic uint32_t *sequence = (_Atomic uint32_t *)slot;
    atomic_fetch_add_explicit(sequence, 1, memory_order_seq_cst);
    memcpy(slot + 4, next, sizeof(next));
    atomic_store_explicit((_Atomic uint32_t *)(writer->map + 8), enabled ? 3 : 1, memory_order_release);
    atomic_fetch_add_explicit(sequence, 1, memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_winlator_cmod_inputcontrols_GameRumbleSession_nativeClose(JNIEnv *env, jclass type, jlong handle) {
    (void)env;
    (void)type;
    snapshot_writer *writer = (snapshot_writer *)(uintptr_t)handle;
    if (!writer) return;
    atomic_store_explicit((_Atomic uint32_t *)(writer->map + 8), 0, memory_order_release);
    munmap(writer->map, SNAPSHOT_SIZE);
    free(writer);
}
