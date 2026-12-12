Cross86 is an optional experimental emulator for ARM64EC Wine containers.
FEXCore remains the default. The bundled version is `0.1.0-df58927d`, built
from https://github.com/asLody/cross86 at
`df58927d6a6534efa2ba406379bd2a71d0efd70c`.

The Android Rust X Server builds an Android ELF shared library using the NDK.
Cross86 uses the same Cargo/Rust installation but builds Windows ARM64 and
ARM64EC PE DLLs for Wine. It requires Windows target libraries and LLVM-MinGW
headers/import libraries in addition to the Android toolchain.

On Windows, prepare these prerequisites:

- Rust 1.93 or newer with Cargo and rustup.
- LLVM-MinGW `20261202-ucrt-x86_64` (Clang 23.1.7), available from
  https://github.com/mstorsjo/llvm-mingw/releases/tag/20261202.
  The ZIP SHA256 is
  `89853ceeae5863c9e69b13576d0da910b586aff5b250a3a4c2951cd71b497158`.
- Zstandard CLI, for example `zstd-v1.5.7-win64` from
  https://github.com/facebook/zstd/releases/tag/v1.5.7.
- Git and Windows `tar.exe`.

```powershell
rustup target add aarch64-pc-windows-msvc arm64ec-pc-windows-msvc aarch64-pc-windows-gnullvm
git clone https://github.com/asLody/cross86.git C:\Temp\opencode\cross86
git -C C:\Temp\opencode\cross86 checkout --detach df58927d6a6534efa2ba406379bd2a71d0efd70c

powershell -NoProfile -ExecutionPolicy Bypass -File tools\build_cross86.ps1 `
  -SourceRoot C:\Temp\opencode\cross86 `
  -ToolchainRoot C:\Temp\opencode\llvm-mingw-20261202-ucrt-x86_64 `
  -Zstd C:\Temp\opencode\zstd-v1.5.7-win64\zstd.exe
```

The script follows upstream's DLL build and links ARM64X with
`ld.lld.exe -flavor link`, so the Windows distribution does not need a separate
`lld-link.exe`. It retains upstream's `+lse` setting for ARM64EC and statically
links the cache service's C runtime. It uses `Cargo.lock` and verifies the Wine
exports and ARM64X header before packaging.

Output: `app/src/main/assets/cross86/cross86-0.1.0-df58927d.tzst` containing:

- `cross86-wow64.dll` for 32-bit x86 translation;
- `cross86-arm64ec.dll` for 64-bit x86 translation;
- `cross86-cache-service.exe` for the shared code cache.

The launcher extracts these files to Wine's `system32` only when Cross86 is
selected. It sets `HODLL=cross86-wow64.dll` and
`HODLL64=cross86-arm64ec.dll`. The bundled Wine ignores `HODLL64`, so the
launcher also selects `cross86-arm64ec.dll` through the default value of
`HKLM\Software\Microsoft\Wow64\amd64`. It preserves the previous value and
restores it when another emulator is selected. Upstream starts its cache service when needed.
Cross86's MIT license is included alongside the archive.

The registry regression test compiles `Cross86WineRegistry` and
`WineRegistryEditor` from the repository and exercises eight switching
scenarios against real registry files. It requires JDK 17, Python and a local
`org.json` JAR (the Gradle cache contains `json-20240303.jar`):

```powershell
py tools/test_cross86_registry.py --java-home C:\path\to\jdk-17 --json-jar C:\path\to\json-20240303.jar
```

For an upstream update, change the pinned revision/version in the script,
`DefaultVersion.CROSS86` and `cross86_version_entries` together, then rebuild
the archive and the APK. A successful build and PE inspection do not establish
game compatibility; validate 32-bit and 64-bit games on an ARM64 Android device.
