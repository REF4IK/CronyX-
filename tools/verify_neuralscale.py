#!/usr/bin/env python3
"""Read-only NeuralScale asset/API/env checks; Python standard library only.

Run: python tools/verify_neuralscale.py [--root PATH] [--compare-upstream]
Run scanner fixtures only: python tools/verify_neuralscale.py --self-test
No APK/Gradle invocation, downloads, extracted files, or on-device claims.
Native checks are bounded regression guards, not a C parser or safety proof.
Exit codes: 0 = rules passed, 1 = errors, 2 = native source shape unverified.
"""
import argparse
import hashlib
import re
import struct
import sys
from pathlib import Path


class Review:
    def __init__(self, root):
        self.root = root
        self.errors = []
        self.checks = 0
        self.unverified = []

    def require(self, condition, message):
        self.checks += 1
        if not condition:
            self.errors.append(message)
        return condition

    def text(self, path):
        target = self.root / path
        if not self.require(target.is_file(), f"missing {path}"):
            return ""
        return target.read_text(encoding="utf-8-sig")

    def binary(self, path):
        target = self.root / path
        if not self.require(target.is_file(), f"missing {path}"):
            return b""
        return target.read_bytes()


def spirv_entries(data):
    if len(data) < 20 or len(data) % 4:
        raise ValueError("invalid SPIR-V length")
    words = struct.unpack(f"<{len(data) // 4}I", data)
    if words[0] != 0x07230203:
        raise ValueError("invalid SPIR-V magic")
    entries, i = set(), 5
    while i < len(words):
        count, op = words[i] >> 16, words[i] & 0xFFFF
        if not count or i + count > len(words):
            raise ValueError("truncated SPIR-V instruction")
        if op == 15 and count >= 4:  # OpEntryPoint
            raw = struct.pack(f"<{count - 3}I", *words[i + 3:i + count])
            entries.add(raw.split(b"\0", 1)[0].decode("utf-8"))
        i += count
    if not entries:
        raise ValueError("no SPIR-V entry point")
    return entries


def validate_wpack(data):
    if len(data) < 1120:
        raise ValueError("truncated WPACK header/prepass")
    h = struct.unpack_from("<Q10I2f2I", data)
    magic, version, nt, no, in_id, out_id, payload_bytes = h[0], h[1], h[8], h[9], h[10], h[13], h[14]
    if magic != 0x314B505734525346 or version != 1:
        raise ValueError("invalid WPACK magic/version")
    if not 0 < nt <= 100000 or not 0 < no <= 100000 or max(in_id, out_id) >= nt:
        raise ValueError("invalid WPACK counts/input/output id")
    tensors_off, ops_off = 1120, 1120 + nt * 44
    payload_off = ops_off + no * 40
    if payload_off + payload_bytes != len(data):
        raise ValueError("WPACK payload size mismatch")
    for i in range(nt):
        t = struct.unpack_from("<7Ifi2I", data, tensors_off + 44 * i)
        tid, kind, rank, off, size = t[0], t[1], t[6], t[9], t[10]
        if tid != i or kind > 8 or not 1 <= rank <= 4 or not all(t[2:2 + rank]):
            raise ValueError(f"invalid WPACK tensor {i}")
        if kind in (3, 4, 8) and off + size > payload_bytes:
            raise ValueError(f"out-of-bounds WPACK tensor {i} payload")
    for i in range(no):
        op = struct.unpack_from("<10I", data, ops_off + 40 * i)
        if not 1 <= op[0] <= 9 or not 1 <= op[4] <= 3 or op[5] >= nt:
            raise ValueError(f"invalid WPACK operation {i}")
        if any(tid >= nt for tid in op[1:1 + op[4]]):
            raise ValueError(f"out-of-bounds WPACK operation {i} input")


def pe_exports(data):
    if data[:2] != b"MZ" or len(data) < 64:
        raise ValueError("not a PE DLL")
    pe = struct.unpack_from("<I", data, 60)[0]
    if data[pe:pe + 4] != b"PE\0\0":
        raise ValueError("invalid PE signature")
    machine, nsec = struct.unpack_from("<HH", data, pe + 4)
    opt_size = struct.unpack_from("<H", data, pe + 20)[0]
    optional = pe + 24
    if machine != 0x8664 or struct.unpack_from("<H", data, optional)[0] != 0x20B:
        raise ValueError(f"expected x86_64 PE32+, machine={machine:#x}")
    sections = [struct.unpack_from("<8s4I", data, optional + opt_size + 40 * i) for i in range(nsec)]

    def offset(rva):
        for _, vsize, va, size, raw in sections:
            if va <= rva < va + max(vsize, size):
                return raw + rva - va
        raise ValueError(f"unmapped PE RVA {rva:#x}")

    export_rva = struct.unpack_from("<I", data, optional + 112)[0]
    exp = offset(export_rva)
    count, names_rva = struct.unpack_from("<II", data, exp + 24)[0], struct.unpack_from("<I", data, exp + 32)[0]
    names = offset(names_rva)
    exports = set()
    for i in range(count):
        begin = offset(struct.unpack_from("<I", data, names + 4 * i)[0])
        exports.add(data[begin:data.index(b"\0", begin)].decode("ascii"))
    return exports


# Keep comments/literals as indivisible tokens: example code in a log/comment
# must not satisfy a guard or look like a write. Only two named bodies are read.
_C_TOKEN = re.compile(
    r'//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\''
    r'|[A-Za-z_]\w*|0[xX][\da-fA-F]+|\d+|->|<<=|>>=|\+\+|--'
    r'|\+=|-=|\*=|/=|%=|&=|\|=|\^=|==|!=|<=|>=|&&|\|\||[^\s]'
)


def _c_tokens(source):
    return [m.group() for m in _C_TOKEN.finditer(source)
            if not m.group().startswith(("//", "/*"))]


def _group_end(tokens, start):
    pairs = {"(": ")", "[": "]", "{": "}"}
    stack = [pairs[tokens[start]]]
    for i in range(start + 1, len(tokens)):
        token = tokens[i]
        if token in pairs:
            stack.append(pairs[token])
        elif token in pairs.values():
            if token != stack.pop():
                raise ValueError("unbalanced C group")
            if not stack:
                return i
    raise ValueError("unterminated C group")


def _c_body(tokens, name):
    found = []
    for i in range(len(tokens) - 1):
        if tokens[i:i + 2] != [name, "("]:
            continue
        end = _group_end(tokens, i + 1)
        if end + 1 < len(tokens) and tokens[end + 1] == "{":
            found.append(tokens[end + 2:_group_end(tokens, end + 1)])
    if len(found) != 1:
        raise ValueError(f"expected one definition of {name}, got {len(found)}")
    return found[0]


def _call_args(tokens, opening):
    end = _group_end(tokens, opening)
    args, start, i = [], opening + 1, opening + 1
    while i < end:
        if tokens[i] in ("(", "[", "{"):
            i = _group_end(tokens, i) + 1
            continue
        if tokens[i] == ",":
            args.append(tokens[start:i])
            start = i + 1
        i += 1
    if start < end:
        args.append(tokens[start:end])
    return args


def _heartbeat_regressions(body):
    errors, unknown, temporary, renames = [], [], set(), set()
    direct = False
    for i in range(len(body) - 1):
        name = body[i]
        if name not in ("open", "open64", "openat", "creat", "fopen", "freopen",
                        "mkstemp", "mkostemp", "rename") or body[i + 1] != "(":
            continue
        args = _call_args(body, i + 1)
        if name in ("mkstemp", "mkostemp") and args:
            temporary.add(tuple(args[0]))
        elif name == "rename" and len(args) == 2:
            renames.add(tuple(args[0]))
        elif name in ("open", "open64", "openat"):
            flag_index = 2 if name == "openat" else 1
            flags = args[flag_index] if len(args) > flag_index else []
            # Do not guess the value of a flags variable, macro or helper call.
            literal_flags = flags and all(t.startswith("O_") or t in ("|", "(", ")", "0") for t in flags)
            if not literal_flags:
                unknown.append(f"{name} flags are indirect")
            elif any(t in flags for t in ("O_WRONLY", "O_RDWR", "O_CREAT", "O_TRUNC", "O_APPEND")):
                direct = True
                if "O_NOFOLLOW" not in flags:
                    errors.append(f"{name} writer lacks O_NOFOLLOW")
        elif name in ("fopen", "freopen"):
            mode = args[1] if len(args) > 1 else []
            if len(mode) != 1 or not mode[0].startswith('"'):
                unknown.append(f"{name} mode is indirect")
            elif any(c in mode[0] for c in "wa+"):
                errors.append(f"{name} writer follows the heartbeat symlink")
        elif name == "creat":
            errors.append("creat follows the heartbeat symlink")
    if not direct and not (temporary & renames) and not errors:
        unknown.append("no direct O_NOFOLLOW writer or mkstemp+rename writer recognized; inspect delegated helper")
    return errors, unknown


def _strip_casts(expression):
    expression = list(expression)
    while expression and expression[0] == "(":
        end = _group_end(expression, 0)
        if end == len(expression) - 1:
            expression = expression[1:end]
        elif "*" in expression[1:end] and all(re.fullmatch(r"[A-Za-z_]\w*|\*", t) for t in expression[1:end]):
            expression = expression[end + 1:]
        else:
            break
    return expression


def _feature_chain_regressions(body):
    """Recognize direct aliases/shallow copies/find_pnext; never guess clone helpers.

    Track direct pointee and reachable pNext tail separately: prepending a private
    node does not make the caller-owned tail private. Loader u.pLayerInfo advance
    is the sole explicit exception. Macros, arbitrary helper side effects, casts
    of complex lvalues and general control flow need native harness coverage.
    """
    own, caller, unknown = 0, 1, 2
    aliases = {"pCreateInfo": (caller, caller)}
    tails, feature_pointers, loader_pointers = {}, set(), set()
    errors, unverified = [], []

    def state(expression):
        e = _strip_casts(expression)
        if e in (["NULL"], ["VK_NULL_HANDLE"], ["0"]):
            return own, own
        if len(e) == 1:
            return aliases.get(e[0], (unknown, unknown))
        if len(e) == 2 and e[0] == "&":
            return own, tails.get(e[1], unknown)
        if len(e) == 4 and e[0] == "&" and e[2] == "->":
            direct = aliases.get(e[1], (unknown, unknown))[0]
            return direct, direct
        if len(e) == 3 and e[1] in (".", "->"):
            if e[1] == "." and e[2] == "pNext":
                reach = tails.get(e[0], unknown)
            else:
                reach = aliases.get(e[0], (unknown, unknown))[1]
            return reach, reach
        if len(e) > 2 and e[:2] == ["find_pnext", "("]:
            args = _call_args(e, 1)
            reach = state(args[0])[1] if args else unknown
            return reach, reach
        return unknown, unknown

    assignments = {"=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=", "++", "--"}
    for i, token in enumerate(body):
        if re.fullmatch(r"[A-Za-z_]\w*", token) and i + 1 < len(body) and body[i + 1] == "(":
            args = _call_args(body, i + 1)
            if token in ("memcpy", "memmove", "memset", "free"):
                if args and state(args[0])[0] == caller:
                    errors.append(f"{token} writes/frees through caller alias {''.join(args[0])}")
                elif args and len(_strip_casts(args[0])) == 1 and args[0][0] in feature_pointers and state(args[0])[0] == unknown:
                    unverified.append(f"{token} destination ownership is unknown")
            elif token not in ("find_pnext", "next_cd", "memcmp", "sizeof", "_Alignof", "if", "for", "while", "switch"):
                for argument in args:
                    expression = _strip_casts(argument)
                    if state(expression)[1] == caller or (len(expression) == 1 and expression[0] in feature_pointers):
                        unverified.append(f"helper {token} receives a feature/caller alias; inspect helper side effects")
                        break
        if token in ("++", "--") and i + 3 < len(body) and body[i + 2] == "->":
            base = body[i + 1]
            if aliases.get(base, (unknown, unknown))[0] == caller:
                errors.append(f"prefix {token} writes through caller alias {base}")
            elif base in feature_pointers:
                unverified.append(f"prefix {token} feature ownership is unknown")
        if token not in assignments or i == 0 or not re.fullmatch(r"[A-Za-z_]\w*", body[i - 1]):
            continue
        begin = i - 1
        while begin >= 2 and body[begin - 1] in (".", "->") and re.fullmatch(r"[A-Za-z_]\w*", body[begin - 2]):
            begin -= 2
        lhs = body[begin:i]
        base = lhs[0]
        boundary = begin - 1
        while boundary >= 0 and body[boundary] not in (";", "{", "}"):
            boundary -= 1
        declaration = body[boundary + 1:begin]
        end = i + 1
        while end < len(body) and body[end] != ";":
            end += 1
        rhs = _strip_casts(body[i + 1:end]) if token == "=" else []
        if len(lhs) == 1 and begin > 0 and body[begin - 1] == "*" and (begin == 1 or body[begin - 2] in (";", "{", "}", "(", ")")):
            if aliases.get(base, (unknown, unknown))[0] == caller:
                errors.append(f"whole-struct write through caller alias *{base}")
            elif base in feature_pointers:
                unverified.append(f"whole-struct destination *{base} ownership is unknown")
        if begin > 0 and body[begin - 1] in (".", "->"):
            unverified.append("complex cast/dereference lvalue requires native harness")
        if len(lhs) > 1 and lhs[1] == "->":
            allowed_loader_write = base in loader_pointers and lhs[2:] == ["u", ".", "pLayerInfo"]
            provenance = aliases.get(base, (unknown, unknown))[0]
            if not allowed_loader_write and provenance == caller:
                errors.append(f"write through caller alias {''.join(lhs)}")
            elif not allowed_loader_write and provenance == unknown and base in feature_pointers:
                unverified.append(f"ownership of feature pointer {base} is unknown (clone/helper/control flow)")
        if token != "=":
            continue
        if len(lhs) == 3 and lhs[1:] == [".", "pNext"]:
            tails[base] = state(rhs)[1]
        if len(lhs) != 1:
            continue
        is_pointer = "*" in declaration
        is_feature = any(t.startswith("VkPhysicalDevice") and "Features" in t for t in declaration)
        if is_pointer and is_feature:
            feature_pointers.add(base)
        if "WlVkLayerDeviceCreateInfo" in declaration or "WlVkLayerDeviceCreateInfo" in body[i + 1:end]:
            loader_pointers.add(base)
        if not is_pointer and any(t.startswith("Vk") and ("Features" in t or t == "VkDeviceCreateInfo") for t in declaration):
            if len(rhs) == 2 and rhs[0] == "*":
                tails[base] = aliases.get(rhs[1], (unknown, unknown))[1]
            elif rhs and rhs[0] == "{" and "pNext" not in rhs:
                tails[base] = own  # omitted pNext in a C aggregate initializer is zero
        elif is_pointer or base in aliases:
            aliases[base] = state(rhs)
    return sorted(set(errors)), sorted(set(unverified))


def native_regressions(source):
    tokens = _c_tokens(source)
    result = []
    for name, check in (("touch_pacer_heartbeat", _heartbeat_regressions),
                        ("hook_vkCreateDevice", _feature_chain_regressions)):
        try:
            body = _c_body(tokens, name)
            errors, unknown = check(body)
            if any(body[i] == "#" and body[i + 1] in ("if", "ifdef", "ifndef", "elif", "else") for i in range(len(body) - 1)):
                unknown += ["conditional preprocessing requires the compiled native harness"] + errors
                errors = []  # Do not call an inactive preprocessor branch a confirmed defect.
        except (ValueError, IndexError) as exc:
            errors, unknown = [], [str(exc)]
        result.append((name, errors, unknown))
    return result


def scanner_self_test():
    """In-memory fixtures only: never read the working native implementation."""
    cases = [
        ("heartbeat legacy truncation", _heartbeat_regressions, 'int fd = open(p, O_WRONLY | O_CREAT | O_TRUNC, 0666);', True, False),
        ("heartbeat nofollow", _heartbeat_regressions, 'int fd = open(p, O_WRONLY | O_CREAT | O_NOFOLLOW | O_CLOEXEC, 0600);', False, False),
        ("heartbeat comment is not a guard", _heartbeat_regressions, '/* O_NOFOLLOW */ open(p, O_WRONLY | O_TRUNC, 0600);', True, False),
        ("heartbeat atomic replacement", _heartbeat_regressions, 'int fd = mkstemp(tmp); write(fd, "1\\n", 2); close(fd); rename(tmp, p);', False, False),
        ("heartbeat unrelated temp cannot hide truncation", _heartbeat_regressions, 'mkstemp(tmp); rename(tmp, p); open(p, O_WRONLY | O_TRUNC, 0600);', True, False),
        ("heartbeat fopen", _heartbeat_regressions, 'FILE *f = fopen(p, "w");', True, False),
        ("heartbeat indirect flags need review", _heartbeat_regressions, 'open(p, flags, 0600);', False, True),
        ("heartbeat delegated helper needs review", _heartbeat_regressions, 'atomic_heartbeat_write(p);', False, True),
        ("caller shallow alias", _feature_chain_regressions, 'VkDeviceCreateInfo mod_ci = *pCreateInfo; void *head = (void *)mod_ci.pNext; VkPhysicalDeviceVulkan12Features *ex = (VkPhysicalDeviceVulkan12Features *)find_pnext(head, STYPE); ex->shaderFloat16 = VK_TRUE;', True, False),
        ("private prepend retains caller tail", _feature_chain_regressions, 'void *head = (void *)pCreateInfo->pNext; add.pNext = head; head = &add; VkPhysicalDeviceVulkan12Features *ex = (VkPhysicalDeviceVulkan12Features *)find_pnext(head, STYPE); ex->shaderFloat16 = VK_TRUE;', True, False),
        ("private features permit writes", _feature_chain_regressions, 'VkPhysicalDeviceVulkan12Features local = {0}; void *head = &local; VkPhysicalDeviceVulkan12Features *ex = (VkPhysicalDeviceVulkan12Features *)find_pnext(head, STYPE); ex->shaderFloat16 = VK_TRUE;', False, False),
        ("loader protocol exception", _feature_chain_regressions, 'WlVkLayerDeviceCreateInfo *chain = (WlVkLayerDeviceCreateInfo *)pCreateInfo->pNext; chain->u.pLayerInfo = chain->u.pLayerInfo->pNext;', False, False),
        ("caller memcpy", _feature_chain_regressions, 'void *feature = (void *)pCreateInfo->pNext; memcpy(feature, &local, sizeof local);', True, False),
        ("caller field memcpy", _feature_chain_regressions, 'VkPhysicalDeviceVulkan12Features *ex = (VkPhysicalDeviceVulkan12Features *)pCreateInfo->pNext; memcpy(&ex->shaderFloat16, &value, sizeof value);', True, False),
        ("caller whole struct", _feature_chain_regressions, 'VkPhysicalDeviceVulkan12Features *ex = (VkPhysicalDeviceVulkan12Features *)pCreateInfo->pNext; *ex = local;', True, False),
        ("caller prefix mutation", _feature_chain_regressions, 'VkPhysicalDeviceVulkan12Features *ex = (VkPhysicalDeviceVulkan12Features *)pCreateInfo->pNext; ++ex->shaderFloat16;', True, False),
        ("delegated mutation needs review", _feature_chain_regressions, 'patch_features(pCreateInfo->pNext);', False, True),
        ("unknown clone needs review", _feature_chain_regressions, 'VkPhysicalDeviceVulkan12Features *ex = clone_features(pCreateInfo->pNext); ex->shaderFloat16 = VK_TRUE;', False, True),
        ("quoted writes are not code", _feature_chain_regressions, 'log("ex->shaderFloat16 = VK_TRUE; }"); /* pCreateInfo->flags = 1; */', False, False),
    ]
    for name, check, source, expect_error, expect_unknown in cases:
        errors, unknown = check(_c_tokens(source))
        if bool(errors) != expect_error or bool(unknown) != expect_unknown:
            raise AssertionError(f"{name}: errors={errors}, unverified={unknown}")
    # Definitions, nested braces and prototypes are handled without whole-file grep.
    fixture = 'static void touch_pacer_heartbeat(void); static void other(void) { open(p, O_TRUNC); } static void touch_pacer_heartbeat(void) { if (ok) { log("}"); } open(p, O_WRONLY | O_NOFOLLOW, 0600); }'
    errors, unknown = _heartbeat_regressions(_c_body(_c_tokens(fixture), "touch_pacer_heartbeat"))
    if errors or unknown:
        raise AssertionError(f"bounded function extraction: {errors}, {unknown}")
    preprocessing = 'void touch_pacer_heartbeat(void) {\n#if UNSAFE\nopen(p, O_WRONLY | O_TRUNC, 0600);\n#else\nopen(p, O_WRONLY | O_NOFOLLOW, 0600);\n#endif\n} void hook_vkCreateDevice(void) {}'
    result = native_regressions(preprocessing)
    if result[0][1] or not result[0][2]:
        raise AssertionError(f"preprocessor uncertainty must not be a confirmed defect: {result}")
    print(f"Scanner self-test: {len(cases) + 2} in-memory fixtures passed; working native sources not read.")
    return 0


def run(review, compare):
    main = "app/src/main/"
    assets = main + "assets/fsr4/"
    native = main + "cpp/fsr4npu/"
    java = main + "java/com/winlator/cmod/"
    shader_paths = [f"fsr3_{p}.spv" for p in ("prepare", "accumulate", "rcas")]
    shader_paths += [f"sgsr2_{p}.spv" for p in ("convert", "activate", "upscale")]
    shader_paths += [f"fsr412_lite/{i:04}.spv" for i in (*range(11), 13)]
    shader_paths += [f"fsr411_full/{preset}/pass-{i:02}.spv" for preset in ("performance", "quality") for i in range(28)]
    entries = {}
    for path in shader_paths:
        data = review.binary(assets + path)
        if not data:
            continue
        try:
            entries[path] = spirv_entries(data)
        except (ValueError, struct.error, UnicodeError) as exc:
            review.require(False, f"{assets + path}: {exc}")

    lite = review.text(native + "fsr412_lite.c")
    for file, entry in re.findall(r'\{\s*"(\d{4}\.spv)"\s*,\s*"([^"]+)"', lite):
        review.require(entry in entries.get("fsr412_lite/" + file, set()), f"Lite entry point {file}:{entry} missing")
    models = ["fsr412_lite/fsr412_lite_zc_s8.wpack", "fsr412_lite/fsr412_lite_zc_i8.wpack"]
    models += [f"fsr411_full/performance/fsr411_full_zc_{kind}.wpack" for kind in ("s8", "i8")]
    for path in models:
        data = review.binary(assets + path)
        if data:
            try:
                validate_wpack(data)
            except (ValueError, struct.error) as exc:
                review.require(False, f"{assets + path}: {exc}")
    review.require(len(review.binary(assets + "fsr412_lite/weights.bin")) == 27392, "Lite weights.bin must be 27392 bytes")
    for preset in ("performance", "quality"):
        data = review.binary(assets + f"fsr411_full/{preset}/initializers.bin")
        review.require(bool(data), f"empty Full {preset} initializers.bin")

    runtime = "app/src/neuralscaleRuntime/jniLibs/arm64-v8a/"
    for name in ("libQnnSystem.so", "libQnnHtp.so", "libQnnHtpPrepare.so", "libQnnHtpV79Stub.so", "libQnnHtpV81Stub.so"):
        data = review.binary(runtime + name)
        review.require(len(data) >= 64 and data[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", data, 18)[0] == 183, f"{runtime + name}: expected ELF64 AArch64")
    for arch in (79, 81):
        path = assets + f"adsp/libQnnHtpV{arch}Skel.so"
        data = review.binary(path)
        review.require(len(data) >= 52 and data[:4] == b"\x7fELF" and struct.unpack_from("<H", data, 18)[0] == 164, f"{path}: expected Hexagon ELF")

    bridges = {"libxess.dll": "libxess.def", "ffx_fsr2_api_x64.dll": "ffx_fsr2_api_x64.def", "ffx_fsr3upscaler_x64.dll": "ffx_fsr3upscaler_x64.def", "nvapi64.dll": "nvapi64.def"}
    for name in ("nvngx.dll", "_nvngx.dll", "nvngx_dlss.dll"):
        bridges[name] = "nvngx.def"
    for name in ("amd_fidelityfx_vk.dll", "amd_fidelityfx_dx12.dll", "amd_fidelityfx_upscaler_vk.dll", "amd_fidelityfx_upscaler_dx12.dll", "amd_fidelityfx_loader_dx12.dll"):
        bridges[name] = "wl_ffx_bridge.def"
    for name, definition in bridges.items():
        data = review.binary(main + "assets/fsr4_bridge/" + name)
        spec = review.text(main + "cpp/fsr4npu_win/" + definition)
        required = {line.split("=", 1)[0].split()[0] for line in spec.splitlines() if line.strip() and not line.lstrip().startswith((";", "LIBRARY", "EXPORTS"))}
        if data:
            try:
                missing = required - pe_exports(data)
                review.require(not missing, f"{name}: missing exports {sorted(missing)}")
            except (ValueError, struct.error, IndexError, UnicodeError) as exc:
                review.require(False, f"{name}: {exc}")

    manager = review.text(java + "core/Fsr4NpuManager.java")
    layer = review.text(native + "fsr4_layer.c")
    for name, errors, unknown in native_regressions(layer):
        review.require(not errors, f"{native}fsr4_layer.c::{name}: {'; '.join(errors)}")
        review.unverified.extend(f"{name}: {message}" for message in unknown)
    gradle = review.text("app/build.gradle")
    review.require("src/neuralscaleRuntime/jniLibs" in gradle, "QNN runtime sourceSet is not registered")
    cmake = review.text(native + "CMakeLists.txt")
    review.require("fsr4_builtin.c" not in cmake, "legacy standalone402 is compiled; payload is not bundled")
    for env in ("WINLATOR_FSR4_CTRL_FILE", "WINLATOR_FSR4_STATUS_FILE", "WINLATOR_PACER_HB_FILE"):
        review.require(env in manager and env in layer, f"Java/native env contract missing {env}")
    for token in ("disable_environment", "WINLATOR_FSR4_DISABLE_LAYER", "VK_ADD_IMPLICIT_LAYER_PATH", "library_path"):
        review.require(token in manager, f"layer manifest/env contract missing {token}")
    for launcher in ("GuestProgramLauncherComponent.java", "GlibcProgramLauncherComponent.java"):
        source = review.text(java + "xenvironment/components/" + launcher)
        review.require("Fsr4NpuManager.prepareAndApply(" not in source and "disableBionicFsr4Layer(envVars," in source, f"{launcher}: Bionic layer is not excluded")
    bionic = review.text(java + "xenvironment/components/BionicProgramLauncherComponent.java")
    review.require("Fsr4NpuManager.prepareAndApply(" in bionic, "Bionic launcher does not apply NeuralScale")
    review.require(bionic.rfind("Fsr4NpuManager.prepareAndApply(") > bionic.find("envVars.putAll(this.envVars)"), "NeuralScale is applied before custom env merge")
    defined = set(re.findall(r'\b(?:public|private|protected)\s+(?:(?:static|final|synchronized|native|abstract)\s+)*[\w<>\[\].]+\s+(\w+)\s*\(', manager))
    defined.update(re.findall(r'\bclass\s+(\w+)\b', manager))
    for path in (review.root / (main + "java")).rglob("*"):
        if path.suffix not in (".java", ".kt") or path.name == "Fsr4NpuManager.java":
            continue
        source = path.read_text(encoding="utf-8-sig")
        for method in set(re.findall(r'\bFsr4NpuManager\.(\w+)\s*\(', source)):
            review.require(method in defined, f"{path.relative_to(review.root)}: undefined Fsr4NpuManager.{method}()")
    if compare:
        upstream = review.root / "Winlator-NeuralScale-5.0"
        compared = 0
        for directory in (assets, main + "assets/fsr4_bridge/", runtime):
            target = review.root / directory
            if not target.is_dir():
                continue
            for path in target.rglob("*"):
                if not path.is_file() or path.suffix.lower() in (".txt", ".md"):
                    continue
                rel = path.relative_to(review.root)
                original = upstream / rel
                if directory == runtime:
                    original = upstream / main / "jniLibs/arm64-v8a" / path.name
                if original.is_file():
                    review.require(hashlib.sha256(path.read_bytes()).digest() == hashlib.sha256(original.read_bytes()).digest(), f"asset differs from upstream: {rel}")
                    compared += 1
        print(f"Compared upstream binary assets: {compared}")
    print(f"Static checks: {review.checks}; errors: {len(review.errors)}; native-unverified: {len(review.unverified)}; shaders: {len(entries)}; bridge DLLs: {len(bridges)}")
    for error in review.errors:
        print("ERROR:", error)
    for message in review.unverified:
        print("UNVERIFIED:", message)
    print("Native rules cover recognized source forms only; helper side effects, preprocessor branches, alias/control flow, parent symlinks and races require native harness tests.")
    print("Not tested: APK packaging, Vulkan loader/driver, Wine ABI, QNN/FastRPC, device runtime.")
    return 1 if review.errors else 2 if review.unverified else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--compare-upstream", action="store_true")
    parser.add_argument("--self-test", action="store_true", help="test scanner fixtures in memory; do not read project/native sources")
    args = parser.parse_args()
    if args.self_test:
        return scanner_self_test()
    return run(Review(args.root.resolve()), args.compare_upstream)


if __name__ == "__main__":
    sys.exit(main())
