"""Check that the actual APK contains the complete game-vibration bridge."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import zipfile


ROOT = Path(__file__).resolve().parents[1]
MODULES = ("xinput1_1", "xinput1_2", "xinput1_3", "xinput1_4", "xinput9_1_0",
           "xinputuap", "dinput", "dinput8")
MACHINES = {"x86": 0x14C, "x64": 0x8664, "arm64x": 0xAA64}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def find_aapt():
    sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    if not sdk:
        properties = (ROOT / "local.properties").read_text(encoding="utf-8")
        match = re.search(r"^sdk\.dir=(.+)$", properties, re.MULTILINE)
        require(match, "Cannot find Android SDK")
        sdk = match[1].strip().replace("\\:", ":").replace("\\\\", "\\")
    executable = "aapt.exe" if os.name == "nt" else "aapt"
    candidates = sorted((Path(sdk) / "build-tools").glob("*/" + executable))
    require(candidates, "Cannot find aapt")
    return candidates[-1]


def verify(apk, aapt):
    source_assets = ROOT / "app/src/main/assets/cmod-input"
    with zipfile.ZipFile(apk) as archive:
        manifest = json.loads(archive.read("assets/cmod-input/manifest.json"))
        require(manifest.get("version") == 1, "Wrong bridge manifest version")
        records = manifest.get("files", [])
        expected = {f"{arch}/{module}.dll" for arch in MACHINES for module in MODULES}
        require(len(records) == len(expected), "Incomplete or duplicate bridge manifest")
        require({item["path"] for item in records} == expected, "Wrong bridge DLL suite")
        packaged_files = {name.removeprefix("assets/cmod-input/") for name in archive.namelist()
                          if name.startswith("assets/cmod-input/") and not name.endswith("/")}
        require(packaged_files == expected | {"manifest.json"},
                "Unexpected or missing bridge assets (possibly interrupted publication): "
                + ", ".join(sorted(packaged_files ^ (expected | {"manifest.json"}))))
        for item in records:
            relative = item["path"]
            data = archive.read("assets/cmod-input/" + relative)
            digest = hashlib.sha256(data).hexdigest()
            require(digest == item["sha256"], "APK hash mismatch: " + relative)
            require(data == (source_assets / relative).read_bytes(), "APK has an outdated DLL: " + relative)
            require(data[:2] == b"MZ", "Not a Windows DLL: " + relative)
            header = struct.unpack_from("<I", data, 0x3C)[0]
            require(data[header:header + 4] == b"PE\0\0", "Invalid PE: " + relative)
            machine = struct.unpack_from("<H", data, header + 4)[0]
            require(machine == MACHINES[relative.split("/")[0]], "Wrong ABI: " + relative)
        print("PASS APK: 24 PE DLLs, architectures and SHA256 match the built assets")

        native = archive.read("lib/arm64-v8a/libcmodinput.so")
        require(native[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", native, 18)[0] == 183,
                "Snapshot writer is not an arm64 ELF library")
        for method in ("nativeCreate", "nativePublish", "nativeClose"):
            name = "Java_com_winlator_cmod_inputcontrols_GameRumbleSession_" + method
            require(name.encode() in native, "JNI method missing: " + method)
        print("PASS APK: arm64 snapshot writer and all JNI entry points")

        dex_files = [archive.read(name) for name in archive.namelist()
                     if re.fullmatch(r"classes\d*\.dex", name)]
        for name in ("GameRumbleSession", "GameRumbleDispatcher", "GameRumbleOutput",
                     "GameRumbleProtocol", "GameRumbleMixer"):
            descriptor = ("Lcom/winlator/cmod/inputcontrols/" + name + ";").encode()
            require(any(descriptor in data for data in dex_files), "Android class missing: " + name)
        for name in ("GameInputBridgeInstaller", "GameLocalInputBridge"):
            descriptor = ("Lcom/winlator/cmod/core/" + name + ";").encode()
            require(any(descriptor in data for data in dex_files), "Installer missing: " + name)
        print("PASS APK: session, dispatch, protocol, mixer and both installers in DEX")

    result = subprocess.run([str(aapt), "dump", "badging", str(apk)],
                            check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, encoding="utf-8")
    require("package: name='com.winlator.cmod'" in result.stdout, "Package changed")
    require("targetSdkVersion:'28'" in result.stdout, "targetSdk changed")
    require("uses-permission: name='android.permission.VIBRATE'" in result.stdout, "VIBRATE permission missing")
    print("PASS APK: com.winlator.cmod, targetSdk 28, VIBRATE permission")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt", type=Path)
    arguments = parser.parse_args()
    try:
        verify(arguments.apk.resolve(), arguments.aapt or find_aapt())
    except (OSError, ValueError, KeyError, struct.error, RuntimeError, subprocess.CalledProcessError) as error:
        print("FAIL " + str(error), file=sys.stderr)
        return 1
    print("OK: game-vibration bridge is packaged in " + str(arguments.apk.resolve()))
    return 0


if __name__ == "__main__":
    sys.exit(main())
