"""Проверка содержимого собранного APK; не заменяет запуск на устройстве."""

import argparse
import hashlib
from pathlib import Path
import struct
import sys
import zipfile


def digest(stream):
    result = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        result.update(block)
    return result.digest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args()
    errors = []
    asset_count = 0
    runtime_count = 0
    root = args.root.resolve()
    if not args.apk.is_file():
        parser.error(f"APK не найден: {args.apk}")

    with zipfile.ZipFile(args.apk) as apk:
        names = set(apk.namelist())
        for directory in ("fsr4", "fsr4_bridge"):
            source = root / "app/src/main/assets" / directory
            files = sorted(path for path in source.rglob("*") if path.is_file())
            if not files:
                errors.append(f"Исходные ресурсы отсутствуют: {source}")
            for path in files:
                entry = "assets/" + path.relative_to(root / "app/src/main/assets").as_posix()
                if entry not in names:
                    errors.append(f"Нет в APK: {entry}")
                    continue
                with path.open("rb") as original, apk.open(entry) as packaged:
                    if digest(original) != digest(packaged):
                        errors.append(f"Ресурс изменён при упаковке: {entry}")
                asset_count += 1
                if directory == "fsr4_bridge" and path.suffix.lower() == ".dll":
                    data = apk.read(entry)
                    if len(data) < 64 or data[:2] != b"MZ":
                        errors.append(f"Некорректный PE-мост: {entry}")
                        continue
                    offset = struct.unpack_from("<I", data, 60)[0]
                    if offset + 6 > len(data) or data[offset:offset + 4] != b"PE\0\0":
                        errors.append(f"Нет PE-заголовка: {entry}")
                    elif struct.unpack_from("<H", data, offset + 4)[0] != 0x8664:
                        errors.append(f"Мост не x86_64: {entry}")

        runtime = root / "app/src/neuralscaleRuntime/jniLibs/arm64-v8a"
        libraries = sorted(runtime.glob("*.so"))
        expected_runtime = {
            "libQnnHtp.so", "libQnnHtpNetRunExtensions.so", "libQnnHtpPrepare.so",
            "libQnnHtpV79Stub.so", "libQnnHtpV81Stub.so", "libQnnSystem.so",
        }
        missing = expected_runtime - {path.name for path in libraries}
        errors.extend(f"Нет исходной QNN-библиотеки: {name}" for name in sorted(missing))
        for path in libraries:
            entry = f"lib/arm64-v8a/{path.name}"
            if entry not in names:
                errors.append(f"Нет в APK: {entry}")
                continue
            # AGP может удалить отладочные символы; сравнивать SHA с исходным .so нельзя.
            runtime_count += 1
            with apk.open(entry) as stream:
                header = stream.read(20)
            if len(header) < 20 or header[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", header, 18)[0] != 183:
                errors.append(f"QNN-библиотека не ELF64 AArch64: {entry}")

        layer = "lib/arm64-v8a/libVkLayer_winlator_fsr4_npu.so"
        if layer not in names:
            errors.append(f"Нет Vulkan-слоя: {layer}")
        else:
            with apk.open(layer) as stream:
                header = stream.read(20)
            if len(header) < 20 or header[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", header, 18)[0] != 183:
                errors.append("Vulkan-слой не ELF64 AArch64")

        dex_names = sorted(name for name in names if name.startswith("classes") and name.endswith(".dex"))
        markers = {
            "Fsr4NpuManager": False,
            "NeuralScaleGamePanel": False,
        }
        for name in dex_names:
            data = apk.read(name)
            for marker in markers:
                markers[marker] = markers[marker] or marker.encode("utf-8") in data
        errors.extend(f"Нет кода {name} в DEX" for name, found in markers.items() if not found)

    for error in errors:
        print(f"FAIL: {error}")
    if errors:
        print(f"Ошибок: {len(errors)}")
        return 1
    print(f"OK: {asset_count} ресурсов, {runtime_count} QNN-библиотек, Vulkan-слой и код NeuralScale в APK.")
    print("Работу GPU/NPU, live-переключения и FPS нужно проверять на устройстве.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
