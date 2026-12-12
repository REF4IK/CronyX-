"""Exercise Cross86 switching using the production registry editor and real files.

Requires Python 3.9+, JDK 17 and a local org.json JAR (no network access).
"""

import argparse
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
STUBS = {
    "com/winlator/cmod/core/FileUtils.java": r"""
package com.winlator.cmod.core;
import java.io.*;
import java.nio.file.*;
public final class FileUtils {
    public static File createTempFile(File parent, String prefix) {
        return new File(parent, prefix + "-" + java.util.UUID.randomUUID() + ".tmp");
    }
    public static String getBasename(String path) { return new File(path).getName().replaceFirst("\\.[^\\.]+$", ""); }
    public static boolean copy(File from, File to) {
        try { Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING); return true; }
        catch (IOException e) { throw new RuntimeException(e); }
    }
}
""",
    "com/winlator/cmod/core/StreamUtils.java": "package com.winlator.cmod.core; public final class StreamUtils { public static final int BUFFER_SIZE = 8192; }",
    "com/winlator/cmod/math/Mathf.java": "package com.winlator.cmod.math; public final class Mathf { public static float roundTo(float x, float n) { return (float)Math.ceil(x / n) * n; } }",
}

HARNESS = r"""
import com.winlator.cmod.core.Cross86WineRegistry;
import com.winlator.cmod.core.WineRegistryEditor;
import java.nio.file.*;
import java.util.*;

public final class Cross86RegistryHarness {
    static final String KEY = "Software\\Microsoft\\Wow64\\amd64";
    static final String MODULE = "cross86-arm64ec.dll";
    static int passed;

    static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    static Path prefix(Path root, String name, String previous) throws Exception {
        Path prefix = Files.createDirectory(root.resolve(name));
        String value = previous == null ? "" : "@=\"" + previous + "\"\n";
        Files.writeString(prefix.resolve("system.reg"), "WINE REGISTRY Version 2\n\n[Software\\\\Microsoft\\\\Wow64\\\\amd64] 0\n"
            + value + "\"OtherValue\"=\"preserve\"\n\n[Unrelated] 0\n\"Keep\"=\"yes\"\n\n");
        return prefix;
    }
    static String value(Path prefix, String name) {
        try (WineRegistryEditor registry = new WineRegistryEditor(prefix.resolve("system.reg").toFile())) {
            return registry.getStringValue(KEY, name);
        }
    }
    static void checkOtherValues(Path prefix) {
        equal("preserve", value(prefix, "OtherValue"));
        try (WineRegistryEditor registry = new WineRegistryEditor(prefix.resolve("system.reg").toFile())) {
            equal("yes", registry.getStringValue("Unrelated", "Keep"));
            equal(null, registry.getDwordValue(KEY, "CronyXCross86Override"));
            equal(null, registry.getStringValue(KEY, "CronyXCross86PreviousEmulator"));
        }
    }
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        for (String previous : new String[] {null, "libarm64ecfex.dll", "custom-translator.dll", ""}) {
            Path p = prefix(root, "switch-" + passed, previous);
            Cross86WineRegistry.reconcile(p.toFile(), true);
            equal(MODULE, value(p, null));
            Cross86WineRegistry.reconcile(p.toFile(), true);
            Cross86WineRegistry.reconcile(p.toFile(), false);
            equal(previous, value(p, null));
            checkOtherValues(p);
            byte[] restored = Files.readAllBytes(p.resolve("system.reg"));
            Cross86WineRegistry.reconcile(p.toFile(), false);
            if (!Arrays.equals(restored, Files.readAllBytes(p.resolve("system.reg")))) throw new AssertionError("Changed an unrelated launch");
            passed++;
        }
        Path untouched = prefix(root, "untouched", "another.dll");
        byte[] before = Files.readAllBytes(untouched.resolve("system.reg"));
        Cross86WineRegistry.reconcile(untouched.toFile(), false);
        if (!Arrays.equals(before, Files.readAllBytes(untouched.resolve("system.reg")))) throw new AssertionError("Changed an existing emulator");
        passed++;
        Path edited = prefix(root, "manual-edit", "libarm64ecfex.dll");
        Cross86WineRegistry.reconcile(edited.toFile(), true);
        try (WineRegistryEditor registry = new WineRegistryEditor(edited.resolve("system.reg").toFile())) {
            registry.setStringValue(KEY, null, "manual.dll");
        }
        Cross86WineRegistry.reconcile(edited.toFile(), false);
        equal("manual.dll", value(edited, null));
        checkOtherValues(edited);
        passed++;
        Path fresh = Files.createDirectory(root.resolve("no-amd64-key"));
        Files.writeString(fresh.resolve("system.reg"), "WINE REGISTRY Version 2\n\n[Unrelated] 0\n\"Keep\"=\"yes\"\n\n");
        Cross86WineRegistry.reconcile(fresh.toFile(), true);
        equal(MODULE, value(fresh, null));
        Cross86WineRegistry.reconcile(fresh.toFile(), false);
        equal(null, value(fresh, null));
        passed++;
        Path missing = Files.createDirectory(root.resolve("missing"));
        Cross86WineRegistry.reconcile(missing.toFile(), false);
        try {
            Cross86WineRegistry.reconcile(missing.toFile(), true);
            throw new AssertionError("Accepted uninitialized Wine prefix");
        } catch (IllegalStateException expected) { passed++; }
        System.out.println("PASS: " + passed + " Cross86 registry switching scenarios");
    }
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", required=True, type=Path)
    parser.add_argument("--json-jar", required=True, type=Path)
    args = parser.parse_args()
    work = Path(tempfile.mkdtemp(prefix="cross86-registry-", dir="C:/Temp/opencode"))
    sources = []
    for relative, content in STUBS.items():
        path = work / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        sources.append(str(path))
    harness = work / "Cross86RegistryHarness.java"
    harness.write_text(HARNESS, encoding="utf-8")
    production = ROOT / "app/src/main/java/com/winlator/cmod/core"
    classes = work / "classes"
    classes.mkdir()
    subprocess.run([
        str(args.java_home / "bin/javac.exe"), "-encoding", "UTF-8", "-cp", str(args.json_jar),
        "-d", str(classes), *sources, str(harness), str(production / "Cross86WineRegistry.java"),
        str(production / "WineRegistryEditor.java"),
    ], check=True)
    subprocess.run([
        str(args.java_home / "bin/java.exe"), "-cp", f"{classes};{args.json_jar}",
        "Cross86RegistryHarness", str(work),
    ], check=True)
    print(f"Files retained in {work}")


if __name__ == "__main__":
    main()
