/* ABI smoke test for the actual DLL exports; run an x86 build as well as x64.
 * No controller/Android endpoint needed. Network behavior belongs to
 * tools/test_cmod_input.py. Example:
 *   x86_64-w64-mingw32-clang -std=c11 -O2 xinput_abi.c -o xinput_abi.exe
 *   xinput_abi.exe C:\Temp\xinput1_3.dll C:\Temp\xinput1_4.dll
 * The invalid-argument calls repeat to expose wrong stdcall stack cleanup. */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <xinput.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

typedef DWORD (WINAPI *GetStateFn)(DWORD, XINPUT_STATE *);
typedef DWORD (WINAPI *SetStateFn)(DWORD, XINPUT_VIBRATION *);
typedef DWORD (WINAPI *CapabilitiesFn)(DWORD, DWORD, XINPUT_CAPABILITIES *);
typedef DWORD (WINAPI *GuideWaitFn)(DWORD, DWORD, void *);
typedef DWORD (WINAPI *IndexFn)(DWORD);
typedef DWORD (WINAPI *BusFn)(DWORD, void *);
typedef DWORD (WINAPI *CapsExFn)(DWORD, DWORD, DWORD, void *);

static unsigned failures, checks;

static void check(int pass, const char *path, const char *what)
{
    ++checks;
    if (!pass) { ++failures; fprintf(stderr, "FAIL %s: %s\n", path, what); }
}

static FARPROC ordinal(HMODULE module, unsigned number)
{
    return GetProcAddress(module, (LPCSTR)(uintptr_t)number);
}

static void export_pair(HMODULE module, const char *path, const char *name, unsigned number)
{
    FARPROC by_name = GetProcAddress(module, name);
    check(by_name && by_name == ordinal(module, number), path, name);
}

static void test_dll(const char *path)
{
    HMODULE module = LoadLibraryA(path);
    GetStateFn get_state, get_state_ex;
    SetStateFn set_state;
    CapabilitiesFn caps;
    XINPUT_STATE state;
    XINPUT_VIBRATION vibration = {0, 0};
    XINPUT_CAPABILITIES capabilities;
    unsigned iteration, get_ord, set_ord, caps_ord;
    int old = strstr(path, "xinput1_1") != NULL || strstr(path, "xinput1_2") != NULL;
    int legacy = strstr(path, "xinput9_1_0") != NULL;
    int uap = strstr(path, "xinputuap") != NULL;
    int modern = strstr(path, "xinput1_4") != NULL;
    int extended = modern || strstr(path, "xinput1_3") != NULL;
    check(module != NULL, path, "LoadLibrary");
    if (!module) return;
    get_ord = old ? 5u : legacy ? 4u : uap ? 7u : 2u;
    set_ord = old ? 6u : legacy ? 5u : uap ? 8u : 3u;
    caps_ord = old ? 3u : legacy ? 2u : uap ? 5u : 4u;
    export_pair(module, path, "DllMain", 1u);
    export_pair(module, path, "XInputGetState", get_ord);
    export_pair(module, path, "XInputSetState", set_ord);
    export_pair(module, path, "XInputGetCapabilities", caps_ord);
    if (!legacy) export_pair(module, path, "XInputEnable", old || uap ? 2u : 5u);
    else check(!GetProcAddress(module, "XInputEnable"), path, "9.1.0 has no Enable");
    if (!modern && !uap)
        export_pair(module, path, "XInputGetDSoundAudioDeviceGuids", old ? 4u : legacy ? 3u : 6u);
    else check(!GetProcAddress(module, "XInputGetDSoundAudioDeviceGuids"), path, "no legacy audio in 1.4/UAP");
    if (!old && !legacy) {
        export_pair(module, path, "XInputGetBatteryInformation", uap ? 4u : 7u);
        export_pair(module, path, "XInputGetKeystroke", uap ? 6u : 8u);
    }
    if (modern || uap) export_pair(module, path, "XInputGetAudioDeviceIds", uap ? 3u : 10u);
    get_state = (GetStateFn)(uintptr_t)GetProcAddress(module, "XInputGetState");
    set_state = (SetStateFn)(uintptr_t)ordinal(module, set_ord);
    caps = (CapabilitiesFn)(uintptr_t)ordinal(module, caps_ord);
    get_state_ex = (GetStateFn)(uintptr_t)ordinal(module, 100u);
    check((get_state_ex != NULL) == extended, path, "ordinal 100 availability");
    check(!GetProcAddress(module, "XInputGetStateEx"), path, "100 remains NONAME");
    if (modern) {
        check(!ordinal(module, 6u), path, "1.4 ordinal 6 remains a hole");
        check(!ordinal(module, 9u), path, "1.4 ordinal 9 remains a hole");
    }
    if (get_state && set_state && caps) {
        for (iteration = 0; iteration < 256; ++iteration) {
            DWORD value;
            SetLastError(0x76543210u);
            value = get_state(4u, &state);
            check(value == ERROR_BAD_ARGUMENTS && GetLastError() == 0x76543210u,
                  path, "GetState invalid index preserves last error");
            check(get_state(0, NULL) == ERROR_BAD_ARGUMENTS, path, "GetState null state");
            check(set_state(4u, &vibration) == ERROR_BAD_ARGUMENTS, path, "SetState stdcall ABI");
            check(caps(4u, 0, &capabilities) == ERROR_BAD_ARGUMENTS, path, "Capabilities stdcall ABI");
            if (get_state_ex) check(get_state_ex(4u, &state) == ERROR_BAD_ARGUMENTS, path, "StateEx stdcall ABI");
            if (extended) {
                unsigned char opaque[64] = {0};
                GuideWaitFn wait = (GuideWaitFn)(uintptr_t)ordinal(module, 101u);
                IndexFn cancel = (IndexFn)(uintptr_t)ordinal(module, 102u);
                IndexFn power = (IndexFn)(uintptr_t)ordinal(module, 103u);
                check(wait && wait(4u, 0, opaque) == ERROR_BAD_ARGUMENTS, path, "101 stdcall ABI");
                check(cancel && cancel(4u) == ERROR_BAD_ARGUMENTS, path, "102 stdcall ABI");
                check(power && power(4u) == ERROR_BAD_ARGUMENTS, path, "103 stdcall ABI");
                if (modern) {
                    BusFn bus = (BusFn)(uintptr_t)ordinal(module, 104u);
                    CapsExFn caps_ex = (CapsExFn)(uintptr_t)ordinal(module, 108u);
                    check(bus && bus(4u, opaque) == ERROR_BAD_ARGUMENTS, path, "104 stdcall ABI");
                    check(caps_ex && caps_ex(1u, 4u, 0, opaque) == ERROR_BAD_ARGUMENTS, path, "108 stdcall ABI");
                }
            }
        }
    }
    FreeLibrary(module);
    printf("Checked %s\n", path);
}

int main(int argc, char **argv)
{
    int i;
    if (argc < 2) { fprintf(stderr, "Usage: xinput_abi.exe <absolute-dll-path> [...]\n"); return 2; }
    for (i = 1; i < argc; ++i) test_dll(argv[i]);
    printf("%u checks, %u failures\n", checks, failures);
    return failures ? 1 : 0;
}
