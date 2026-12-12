"""Check screenshot presets, saved overrides and the Cross86 launch environment with JDK 17."""

import argparse
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
HARNESS = r"""
import com.winlator.cmod.core.EnvVars;
import com.winlator.cmod.cross86.Cross86Preset;
import java.util.Objects;

public final class Cross86PresetsHarness {
    static int passed;

    static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    static void preset(String id, String tso, String vector, String precision, String exceptions, String faults) {
        EnvVars env = Cross86Preset.getEnvVars(id, "");
        equal(tso, env.get("CROSS86_TSO_MODE"));
        equal(vector, env.get("CROSS86_VECTOR_TSO_MODE"));
        equal(precision, env.get("CROSS86_X87_PRECISION"));
        equal(exceptions, env.get("CROSS86_X87_EXCEPTIONS"));
        equal(faults, env.get("CROSS86_PRECISE_FAULTS"));
        equal(faults, env.get("CROSS86_REPRODUCE_IMUL_PARITY"));
        equal("1", env.get("CROSS86_SCALE_SMALL_TSC"));
        equal("0", env.get("CROSS86_SHARED_CODE_CACHE"));
        equal("640", env.get("CROSS86_BLOCK_INSTRUCTION_LIMIT"));
        equal("96", env.get("CROSS86_BLOCK_LIMIT"));
        equal("0", Cross86Preset.getSettings(id, "").get("BlockInstLimit"));
        equal("0", Cross86Preset.getSettings(id, "").get("BlockLimit"));
        passed++;
    }
    public static void main(String[] args) {
        // These four snapshots are the user's requested settings, not upstream's differently named presets.
        preset("maximum", "Relaxed", "Relaxed", "Double", "Ignore", "0");
        preset("performance", "AcqRel", "Relaxed", "Double", "Ignore", "0");
        preset("stability", "AcqRel", "MatchTso", "Extended", "Ignore", "0");
        preset("compatibility", "AcqRel", "MatchTso", "Extended", "StatusOnly", "1");

        String custom = "TSOMode=Barriered X87Exceptions=Precise VectorTSO=0 X87ReducedPrecision=1 "
            + "PreciseFaults=0 ReproduceIMULParity=0 ScaleSmallTSC=0 SharedCodeCache=1 BlockInstLimit=128 BlockLimit=12";
        EnvVars env = Cross86Preset.getEnvVars("compatibility", custom);
        equal("Barriered", env.get("CROSS86_TSO_MODE"));
        equal("0", env.get("CROSS86_USE_HARDWARE_TSO"));
        equal("Relaxed", env.get("CROSS86_VECTOR_TSO_MODE"));
        equal("Double", env.get("CROSS86_X87_PRECISION"));
        equal("Precise", env.get("CROSS86_X87_EXCEPTIONS"));
        equal("0", env.get("CROSS86_PRECISE_FAULTS"));
        equal("0", env.get("CROSS86_REPRODUCE_IMUL_PARITY"));
        equal("0", env.get("CROSS86_SCALE_SMALL_TSC"));
        equal("1", env.get("CROSS86_SHARED_CODE_CACHE"));
        equal("128", env.get("CROSS86_BLOCK_INSTRUCTION_LIMIT"));
        equal("12", env.get("CROSS86_BLOCK_LIMIT"));
        passed++;

        // Imported garbage must not reach the translator, where it would abort Wine initialization.
        String invalid = "oops TSOMode=Bad X87Exceptions=NaN SharedCodeCache=maybe "
            + "BlockInstLimit=-1 BlockLimit=65536 VectorTSO=2 CROSS86_CONFIG=bad "
            + "BlockInstLimit=4294967296 X87ReducedPrecision=9";
        equal(Cross86Preset.getEnvVars("stability", "").toString(), Cross86Preset.getEnvVars("stability", invalid).toString());
        equal("65535", Cross86Preset.getEnvVars("stability", "BlockInstLimit=65535 BlockLimit=65535").get("CROSS86_BLOCK_LIMIT"));
        equal("640", Cross86Preset.getEnvVars("stability", "BlockInstLimit=00000").get("CROSS86_BLOCK_INSTRUCTION_LIMIT"));
        equal(Cross86Preset.getEnvVars("stability", "").toString(), Cross86Preset.getEnvVars(null, null).toString());
        equal("stability", Cross86Preset.normalize("obsolete-preset"));
        passed++;

        System.out.println("PASS: " + passed + " Cross86 built-in and legacy setting scenarios");
    }
}
"""

PROFILE_HARNESS = r"""
import com.winlator.cmod.container.*;
import com.winlator.cmod.core.gameconfig.*;
import org.json.JSONObject;
import java.util.Objects;

public final class Cross86ProfilesHarness {
    static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    public static void main(String[] args) {
        Container source = new Container();
        source.setCross86Preset("stability");
        source.setCross86Config("VectorTSO=0");
        Shortcut game = new Shortcut(source);
        game.putExtra("cross86Preset", "stability");
        game.putExtra("cross86Config", ""); // Explicit reset, not inheritance.
        GameConfig exported = GameConfigManager.buildGameConfig(source, game, "test");
        equal("VectorTSO=0", exported.containerSettings.getString("cross86Config"));
        equal(true, exported.shortcutExtraData.has("cross86Config"));
        equal("", exported.shortcutExtraData.getString("cross86Config"));
        GameConfig imported = GameConfig.fromJsonString(exported.toJson().toString());
        Container destination = new Container();
        destination.setCross86Preset("compatibility");
        destination.setCross86Config("PreciseFaults=0");
        Shortcut installed = new Shortcut(destination);
        GameConfigManager.applyGameConfig(imported, destination, installed);
        equal("stability", installed.getExtra("cross86Preset"));
        equal("", installed.getExtra("cross86Config"));
        equal("compatibility", destination.getCross86Preset());
        equal("PreciseFaults=0", destination.getCross86Config());

        GameConfig presetOnly = new GameConfig();
        presetOnly.containerSettings = new JSONObject().put("cross86Preset", "maximum");
        installed.putExtra("cross86Config", "TSOMode=Barriered");
        GameConfigManager.applyGameConfig(presetOnly, destination, installed);
        equal("maximum", installed.getExtra("cross86Preset"));
        equal("", installed.getExtra("cross86Config"));
        GameConfigManager.applyGameConfig(presetOnly, destination, null);
        equal("maximum", destination.getCross86Preset());
        equal("", destination.getCross86Config());

        GameConfig customized = new GameConfig();
        customized.containerSettings = new JSONObject().put("cross86Preset", "performance")
            .put("cross86Config", "TSOMode=Barriered BlockLimit=12");
        GameConfigManager.applyGameConfig(customized, destination, null);
        equal("performance", destination.getCross86Preset());
        equal("TSOMode=Barriered BlockLimit=12", destination.getCross86Config());

        GameConfig legacy = new GameConfig();
        legacy.containerSettings = new JSONObject().put("screenSize", "1280x720");
        GameConfigManager.applyGameConfig(legacy, destination, null);
        equal("performance", destination.getCross86Preset());
        equal("TSOMode=Barriered BlockLimit=12", destination.getCross86Config());
        equal(true, installed.saved);
        equal(true, destination.saved);
        // Named user presets carry their data; destination custom IDs may already be occupied.
        android.content.Context context = destination.getManager().getContext();
        String custom = com.winlator.cmod.cross86.Cross86PresetManager.duplicatePreset(context, "maximum");
        source.setCross86Preset(custom);
        source.setCross86Config("");
        game.putExtra("cross86Preset", null);
        game.putExtra("cross86Config", null);
        GameConfig portable = GameConfigManager.buildGameConfig(source, game, "portable");
        equal(true, portable.containerSettings.has("cross86PresetProfile"));
        String expected = com.winlator.cmod.cross86.Cross86PresetManager.getEnvVars(context, custom).toString();
        com.winlator.cmod.core.MmkvPreferences.clearForTest();
        String occupied = com.winlator.cmod.cross86.Cross86PresetManager.duplicatePreset(context, "compatibility");
        GameConfigManager.applyGameConfig(GameConfig.fromJsonString(portable.toJson().toString()), destination, installed);
        equal(expected, com.winlator.cmod.cross86.Cross86PresetManager.getEnvVars(context, installed.getExtra("cross86Preset")).toString());
        equal("StatusOnly", com.winlator.cmod.cross86.Cross86PresetManager.getEnvVars(context, occupied).get("CROSS86_X87_EXCEPTIONS"));
        GameConfigManager.applyGameConfig(portable, destination, null);
        equal(expected, com.winlator.cmod.cross86.Cross86PresetManager.getEnvVars(context, destination.getCross86Preset()).toString());

        String shortcutPreset = com.winlator.cmod.cross86.Cross86PresetManager.duplicatePreset(context, "performance");
        game.putExtra("cross86Preset", shortcutPreset);
        game.putExtra("cross86Config", "");
        GameConfig withShortcut = GameConfigManager.buildGameConfig(source, game, "shortcut");
        equal(true, withShortcut.shortcutExtraData.has("cross86PresetProfile"));
        com.winlator.cmod.core.MmkvPreferences.clearForTest();
        GameConfigManager.applyGameConfig(GameConfig.fromJsonString(withShortcut.toJson().toString()), destination, installed);
        equal("AcqRel", com.winlator.cmod.cross86.Cross86PresetManager.getEnvVars(context, installed.getExtra("cross86Preset")).get("CROSS86_TSO_MODE"));
        equal("Double", com.winlator.cmod.cross86.Cross86PresetManager.getEnvVars(context, installed.getExtra("cross86Preset")).get("CROSS86_X87_PRECISION"));
        System.out.println("PASS: 6 Cross86 game profile import/export scenarios");
    }
}
"""

MANAGER_HARNESS = r"""
import android.content.Context;
import com.winlator.cmod.core.*;
import com.winlator.cmod.cross86.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.json.JSONObject;

public final class Cross86ManagerHarness {
    static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    public static void main(String[] args) throws Exception {
        Context context = new Context();
        equal(4, Cross86PresetManager.getPresets(context).size());
        for (Cross86Preset preset : Cross86PresetManager.getPresets(context)) {
            equal(false, preset.isCustom());
            equal(Cross86Preset.getEnvVars(preset.id, "").toString(), Cross86PresetManager.getEnvVars(context, preset.id).toString());
        }
        String original = Cross86PresetManager.getEnvVars(context, "maximum").toString();
        Cross86PresetManager.editPreset(context, "maximum", "overwrite", new EnvVars());
        Cross86PresetManager.removePreset(context, "maximum");
        equal(original, Cross86PresetManager.getEnvVars(context, "maximum").toString());

        String id = Cross86PresetManager.duplicatePreset(context, "maximum");
        equal("custom-1", id);
        equal(id, Cross86Preset.normalize(id));
        equal(true, Cross86PresetManager.getPreset(context, id).isCustom());
        equal(original, Cross86PresetManager.getEnvVars(context, id).toString());
        String second = Cross86PresetManager.duplicatePreset(context, "maximum");
        if (Cross86PresetManager.getPreset(context, id).name.equals(Cross86PresetManager.getPreset(context, second).name)) throw new AssertionError("Duplicate name");

        EnvVars edited = Cross86PresetManager.getEnvVars(context, id);
        edited.put("CROSS86_TSO_MODE", "Barriered");
        edited.put("CROSS86_X87_EXCEPTIONS", "Precise");
        edited.put("CROSS86_PRECISE_FAULTS", "1");
        edited.put("CROSS86_BLOCK_LIMIT", "12");
        Cross86PresetManager.editPreset(context, id, "Мой Cross86", edited);
        equal("Мой Cross86", Cross86PresetManager.getPreset(context, id).name);
        equal("0", Cross86PresetManager.getEnvVars(context, id).get("CROSS86_USE_HARDWARE_TSO"));
        equal("12", Cross86PresetManager.getEnvVars(context, id).get("CROSS86_BLOCK_LIMIT"));
        edited.put("CROSS86_TSO_MODE", "AcqRel");
        Cross86PresetManager.editPreset(context, id, "Мой Cross86", edited);
        equal(false, Cross86PresetManager.getEnvVars(context, id).has("CROSS86_USE_HARDWARE_TSO"));

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Cross86PresetManager.writePreset(context, id, output);
        String imported = Cross86PresetManager.importPreset(context, new ByteArrayInputStream(output.toByteArray()));
        if (id.equals(imported)) throw new AssertionError("Import replaced existing preset");
        equal("Мой Cross86", Cross86PresetManager.getPreset(context, imported).name);
        equal(Cross86PresetManager.getEnvVars(context, id).toString(), Cross86PresetManager.getEnvVars(context, imported).toString());
        try {
            Cross86PresetManager.importPreset(context, new ByteArrayInputStream("Name:Other\nEnvVars:BOX64_DYNAREC=1\n".getBytes(StandardCharsets.UTF_8)));
            throw new AssertionError("Imported non-Cross86 preset");
        } catch (IOException expected) {}

        EnvVars invalid = new EnvVars("CROSS86_TSO_MODE=invalid CROSS86_BLOCK_INSTRUCTION_LIMIT=-1 CROSS86_BLOCK_LIMIT=65536 CROSS86_SHARED_CODE_CACHE=bad");
        equal(Cross86Preset.getEnvVars("stability", "").toString(), Cross86PresetManager.normalizeEnvVars(invalid).toString());
        invalid.put("CROSS86_BLOCK_INSTRUCTION_LIMIT", "0");
        invalid.put("CROSS86_BLOCK_LIMIT", "0");
        equal("640", Cross86PresetManager.normalizeEnvVars(invalid).get("CROSS86_BLOCK_INSTRUCTION_LIMIT"));
        equal("96", Cross86PresetManager.normalizeEnvVars(invalid).get("CROSS86_BLOCK_LIMIT"));

        String migrated = Cross86PresetManager.migratePreset(context, "compatibility", "PreciseFaults=0 TSOMode=Barriered BlockLimit=10");
        equal("0", Cross86PresetManager.getEnvVars(context, migrated).get("CROSS86_PRECISE_FAULTS"));
        equal("1", Cross86PresetManager.getEnvVars(context, migrated).get("CROSS86_REPRODUCE_IMUL_PARITY"));
        equal("10", Cross86PresetManager.getEnvVars(context, migrated).get("CROSS86_BLOCK_LIMIT"));
        equal(migrated, Cross86PresetManager.migratePreset(context, "compatibility", "PreciseFaults=0 TSOMode=Barriered BlockLimit=10"));
        equal(id, Cross86PresetManager.migratePreset(context, id, ""));

        JSONObject profile = Cross86PresetManager.exportProfile(context, id);
        String savedEnv = Cross86PresetManager.getEnvVars(context, id).toString();
        MmkvPreferences.clearForTest();
        String occupied = Cross86PresetManager.duplicatePreset(context, "compatibility");
        String restored = Cross86PresetManager.importProfile(context, id, profile);
        if (restored.equals(occupied)) throw new AssertionError("Profile import overwrote another preset");
        equal(savedEnv, Cross86PresetManager.getEnvVars(context, restored).toString());
        equal(restored, Cross86PresetManager.importProfile(context, id, profile));
        Cross86PresetManager.removePreset(context, restored);
        equal(null, Cross86PresetManager.getPreset(context, restored));
        equal("StatusOnly", Cross86PresetManager.getEnvVars(context, occupied).get("CROSS86_X87_EXCEPTIONS"));

        for (String emulator : new String[] {"box64", "fexcore", "wowbox64", null}) {
            EnvVars other = new EnvVars("KEEP=1 FEX_TSOENABLED=1 BOX64_DYNAREC=1");
            String before = other.toString();
            Cross86PresetManager.applyTo(context, other, true, emulator, occupied, "");
            equal(before, other.toString());
        }
        EnvVars finalEnv = new EnvVars("KEEP=1");
        Cross86PresetManager.applyTo(context, finalEnv, false, "cross86", occupied, "");
        equal("KEEP=1", finalEnv.toString());
        Cross86PresetManager.applyTo(context, finalEnv, true, "Cross86", occupied, "");
        equal("StatusOnly", finalEnv.get("CROSS86_X87_EXCEPTIONS"));
        finalEnv.putAll(new EnvVars("CROSS86_TSO_MODE=Relaxed"));
        equal("Relaxed", finalEnv.get("CROSS86_TSO_MODE"));
        System.out.println("PASS: Cross86 named preset CRUD, duplication, file roundtrip, migration, profile collisions and launch guards");
    }
}
"""


def check_manager(work, classes, java_home, json_jar, production):
    stubs = {
        "android/content/Context.java": '''package android.content; public class Context {
            public String getString(int id) { return "label-"+id; }
            public String getString(int id, Object... args) { return getString(id)+java.util.Arrays.toString(args); }
        }''',
        "android/os/Environment.java": '''package android.os; public class Environment {
            public static final String DIRECTORY_DOWNLOADS="Download";
            public static java.io.File getExternalStoragePublicDirectory(String key) { return new java.io.File("C:/Temp/opencode"); }
        }''',
        "com/winlator/cmod/R.java": '''package com.winlator.cmod; public final class R { public static final class string {
            public static final int stability=1, compatibility=2, performance=3, cross86_maximum=4, preset=5,
                cross86_preset_export_failed=6, cross86_preset_exported=7;
        } }''',
        "com/winlator/cmod/core/AppUtils.java": '''package com.winlator.cmod.core; public class AppUtils {
            public static void showToast(android.content.Context c, String s) {}
            public static void showToast(android.content.Context c, int i) {}
        }''',
        "com/winlator/cmod/core/MmkvPreferences.java": '''package com.winlator.cmod.core; public class MmkvPreferences {
            private static final java.util.Map<String,String> values=new java.util.HashMap<>();
            public static void clearForTest() { values.clear(); }
            public String getString(String key, String fallback) { return values.getOrDefault(key,fallback); }
            public Editor edit() { return new Editor(); }
            public static class Editor {
                public Editor putString(String k, String v) { values.put(k,v); return this; } public void apply() {}
            }
        }''',
        "Cross86ManagerHarness.java": MANAGER_HARNESS,
    }
    sources = []
    for relative, content in stubs.items():
        path = work / "manager" / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        sources.append(str(path))
    classpath = f"{classes};{json_jar}"
    subprocess.run([
        str(java_home / "bin/javac.exe"), "-encoding", "UTF-8", "-cp", classpath, "-d", str(classes),
        *sources, str(production / "cross86/Cross86PresetManager.java"),
    ], check=True)
    subprocess.run([
        str(java_home / "bin/java.exe"), "-cp", classpath, "Cross86ManagerHarness",
    ], check=True)


def check_profiles(work, classes, java_home, json_jar, production):
    # Android/device services and storage are fakes; JSON and profile conversion use production code.
    properties = ["WineVersion", "ScreenSize", "DXWrapper", "DXWrapperConfig", "GraphicsDriver",
                  "GraphicsDriverConfig", "DisplayRenderer", "AudioDriver", "AudioDriverConfig",
                  "Box64Version", "Box64Preset", "FEXCoreVersion", "FEXCorePreset", "Emulator",
                  "EnvVars", "Cross86Version", "Cross86Preset", "Cross86Config", "CPUList", "CPUListWoW64"]
    methods = "\n".join(
        f'public String get{p}() {{ return values.getOrDefault("{p}", ""); }} '
        f'public void set{p}(String v) {{ values.put("{p}", v); }}' for p in properties
    )
    stubs = {
        "android/os/Build.java": 'package android.os; public class Build { public static String MANUFACTURER="test", MODEL="test", SOC_MODEL="test"; public static class VERSION { public static int SDK_INT=34; } }',
        "android/opengl/GLES20.java": 'package android.opengl; public class GLES20 { public static int GL_RENDERER=0; public static String glGetString(int i) { return "test"; } }',
        "com/winlator/cmod/core/GPUInformation.java": 'package com.winlator.cmod.core; public class GPUInformation { public static String getRenderer() { return "test"; } }',
        "com/winlator/cmod/container/Container.java": 'package com.winlator.cmod.container; public class Container { '
            'private final java.util.Map<String,String> values=new java.util.HashMap<>(); public boolean saved; '
            'public ContainerManager getManager() { return new ContainerManager(); } '
            'public void saveData() { saved=true; } public static String getFallbackCPUList() { return "0"; } '
            'public static String getFallbackCPUListWoW64() { return "0"; } ' + methods + ' }',
        "com/winlator/cmod/container/ContainerManager.java": 'package com.winlator.cmod.container; public class ContainerManager { public android.content.Context getContext() { return new android.content.Context(); } }',
        "com/winlator/cmod/container/Shortcut.java": r'''package com.winlator.cmod.container;
public class Shortcut {
    public final Container container; public String name="test"; public boolean saved;
    private final java.util.Map<String,String> extras=new java.util.LinkedHashMap<>();
    public Shortcut(Container c) { container=c; }
    public String getExtra(String key) { return extras.getOrDefault(key, ""); }
    public void putExtra(String key, String value) { if (value==null) extras.remove(key); else extras.put(key,value); }
    public java.util.Iterator<String> getExtraKeys() { return extras.keySet().iterator(); }
    public void saveData() { saved=true; }
}''',
        "Cross86ProfilesHarness.java": PROFILE_HARNESS,
    }
    sources = []
    for relative, content in stubs.items():
        path = work / "profiles" / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        sources.append(str(path))
    classpath = f"{classes};{json_jar}"
    subprocess.run([
        str(java_home / "bin/javac.exe"), "-encoding", "UTF-8", "-cp", classpath, "-d", str(classes),
        *sources, str(production / "core/gameconfig/GameConfig.java"),
        str(production / "core/gameconfig/GameConfigManager.java"),
    ], check=True)
    subprocess.run([
        str(java_home / "bin/java.exe"), "-cp", classpath, "Cross86ProfilesHarness",
    ], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", required=True, type=Path)
    parser.add_argument("--json-jar", type=Path, help="Also exercise production game profile import/export")
    args = parser.parse_args()
    work = Path(tempfile.mkdtemp(prefix="cross86-presets-", dir="C:/Temp/opencode"))
    annotation = work / "androidx/annotation/NonNull.java"
    annotation.parent.mkdir(parents=True)
    annotation.write_text("package androidx.annotation; public @interface NonNull {}", encoding="utf-8")
    harness = work / "Cross86PresetsHarness.java"
    harness.write_text(HARNESS, encoding="utf-8")
    classes = work / "classes"
    classes.mkdir()
    production = ROOT / "app/src/main/java/com/winlator/cmod"
    subprocess.run([
        str(args.java_home / "bin/javac.exe"), "-encoding", "UTF-8", "-d", str(classes),
        str(annotation), str(harness), str(production / "core/EnvVars.java"),
        str(production / "cross86/Cross86Preset.java"),
    ], check=True)
    subprocess.run([
        str(args.java_home / "bin/java.exe"), "-cp", str(classes), "Cross86PresetsHarness",
    ], check=True)
    if args.json_jar:
        check_manager(work, classes, args.java_home, args.json_jar, production)
        check_profiles(work, classes, args.java_home, args.json_jar, production)
    print(f"Files retained in {work}")


if __name__ == "__main__":
    main()
