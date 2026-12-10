#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""100% offline deterministic build, signing, and KernelSU module packager for A2H 音乐触感 (A2HHook) v3.0.0."""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PINNED_CERT_SHA256 = "a720807dc0eed98fee8d0d86ace7d4648551b174e574e9dc78294c47af1ae7db"
EXPECTED_NAME = "A2H 音乐触感"
EXPECTED_VERSION = "v3.0.0"
EXPECTED_VERSION_CODE = "3000"
EXPECTED_BUILD_ID = "3000-v3-hybrid-dsp"
ZIP_TIMESTAMP = (1980, 1, 1, 0, 0, 0)
DEFAULT_ZIP_NAME = "a2h_hook_v3.0.0.zip"
NATIVE_TARGETS = ("a2hd", "a2hctl", "a2h_dsp")

# Canonical ZIP entry order: (zip_path, source_kind, relative_path_in_source, unix_mode, is_text)
# Zero system/ or vendor/ overlay directories!
MANIFEST: tuple[tuple[str, str, str, int, bool], ...] = (
    ("META-INF/com/google/android/update-binary", "module", "META-INF/com/google/android/update-binary", 0o755, True),
    ("META-INF/com/google/android/updater-script", "module", "META-INF/com/google/android/updater-script", 0o644, True),
    ("module.prop", "module", "module.prop", 0o644, True),
    ("LICENSE", "module", "LICENSE", 0o644, True),
    ("THIRD_PARTY_NOTICES.md", "module", "THIRD_PARTY_NOTICES.md", 0o644, True),
    ("licenses/Apache-2.0.txt", "module", "licenses/Apache-2.0.txt", 0o644, True),
    ("licenses/MIT-MaterialKolor.txt", "module", "licenses/MIT-MaterialKolor.txt", 0o644, True),
    ("licenses/Lucide.txt", "module", "licenses/Lucide.txt", 0o644, True),
    ("webui.png", "module", "webui.png", 0o644, False),
    ("customize.sh", "module", "customize.sh", 0o755, True),
    ("post-fs-data.sh", "module", "post-fs-data.sh", 0o755, True),
    ("service.sh", "module", "service.sh", 0o755, True),
    ("action.sh", "module", "action.sh", 0o755, True),
    ("uninstall.sh", "module", "uninstall.sh", 0o755, True),
    ("hotinstall.sh", "module", "hotinstall.sh", 0o755, True),
    ("bin/a2hd", "stage", "bin/a2hd", 0o755, False),
    ("bin/a2hctl", "stage", "bin/a2hctl", 0o755, False),
    ("bin/a2h_dsp", "stage", "bin/a2h_dsp", 0o755, False),
    ("bin/helper.dex", "stage", "bin/helper.dex", 0o700, False),
    ("companion/a2h_companion.apk", "stage", "companion/a2h_companion.apk", 0o644, False),
    ("companion/apk-identity", "stage", "companion/apk-identity", 0o644, True),
    ("webroot/index.html", "webroot", "index.html", 0o644, True),
)

HASH_FUNC_RE = re.compile(r"(?m)^\s*(?:function\s+)?hash\s*\(\s*\)")
KEYSTORE_SHA256 = "a611a369d0ba83fe0aa2d7c01483893e6a356e839dff736d27770385f4f2e638"
KEYSTORE_SIZE = 3526
HYGIENE_TEXT_EXTS = frozenset({
    ".c", ".h", ".java", ".kt", ".kts", ".sh", ".py", ".html", ".css", ".js",
    ".xml", ".json", ".md", ".txt", ".prop", ".properties", ".cmake", ".pro",
})
HYGIENE_SPDX_EXTS = frozenset({".c", ".h", ".java", ".kt", ".sh", ".py"})
HYGIENE_SKIP_DIRS = frozenset({".gradle", "build", "__pycache__", ".git", ".idea"})


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def clean_stale_artifacts(root: Path = ROOT, quiet: bool = False) -> list[Path]:
    """Remove stale pre-R2 build/out/a2h_hook_v3.0.0-full.zip and any leftover *.zip.tmp files."""
    out_dir = root / "build" / "out"
    removed: list[Path] = []
    if not out_dir.is_dir():
        return removed
    candidates = [out_dir / "a2h_hook_v3.0.0-full.zip", *sorted(out_dir.glob("*.zip.tmp"))]
    for p in candidates:
        if p.is_file():
            sz = p.stat().st_size
            p.unlink()
            removed.append(p)
            if not quiet:
                print(f"  - removed stale artifact: {p.relative_to(root)} ({sz} B)")
    if not removed and not quiet:
        print("  = no stale build/out artifacts found")
    return removed


def run_hygiene_checks(root: Path = ROOT, check_v2_baseline: bool = True, quiet: bool = False) -> dict[str, object]:
    """Run static repository hygiene, SPDX, branding, keystore, and A2HHook_v2 baseline checks."""
    errors: list[str] = []
    checked_files = 0
    spdx_checked = 0

    scan_roots = ("native", "helper", "companion", "module", "webroot", "scripts", "tests")
    for rel_dir in scan_roots:
        base = root / rel_dir
        if not base.is_dir():
            continue
        for dirpath, dirnames, filenames in os.walk(base):
            dirnames[:] = sorted(d for d in dirnames if d not in HYGIENE_SKIP_DIRS)
            for fname in sorted(filenames):
                fpath = Path(dirpath) / fname
                rel = fpath.relative_to(root).as_posix()
                ext = fpath.suffix.lower()
                is_text = ext in HYGIENE_TEXT_EXTS or fname in ("CMakeLists.txt", "LICENSE", "update-binary", "updater-script")
                if not is_text:
                    continue
                checked_files += 1
                raw = fpath.read_bytes()
                if raw.startswith(b"\xef\xbb\xbf"):
                    errors.append(f"UTF-8 BOM found: {rel}")
                if fname not in ("gradlew", "gradlew.bat") and b"\r" in raw:
                    errors.append(f"CRLF/CR found: {rel}")
                try:
                    text = raw.decode("utf-8")
                except UnicodeDecodeError as exc:
                    errors.append(f"Invalid UTF-8 in {rel}: {exc}")
                    continue
                if ext in HYGIENE_SPDX_EXTS:
                    spdx_checked += 1
                    head = "\n".join(text.splitlines()[:10])
                    if not re.search(r"SPDX-License-Identifier:\s*(?:GPL-3\.0-or-later|Apache-2\.0)", head):
                        errors.append(f"Missing SPDX-License-Identifier header: {rel}")
                if ext == ".sh" and HASH_FUNC_RE.search(text):
                    errors.append(f"Forbidden mksh hash() function: {rel}")
                if rel.startswith("companion/app/src/main/") and ext == ".kt":
                    for lineno, line in enumerate(text.splitlines(), 1):
                        code_part = line.split("//", 1)[0]
                        if "!!" in code_part:
                            errors.append(f"Forbidden Kotlin '!!' operator in {rel}:{lineno}")

    # Zero visible "Full" branding & zero removed default_custom_bg references
    for rel, strip_token in (
        ("module/module.prop", None),
        ("module/THIRD_PARTY_NOTICES.md", None),
        ("companion/app/src/main/assets/THIRD_PARTY_NOTICES.txt", None),
        ("webroot/index.html", "replace(/-full$/i,'')"),
    ):
        p = root / rel
        if p.is_file():
            txt = p.read_text(encoding="utf-8")
            if strip_token:
                txt = txt.replace(strip_token, "")
            if re.search(r"\bFull\b|-full", txt):
                errors.append(f"Stray visible 'Full' branding in {rel}")
            if re.search(r"default_custom_bg|1708187102721", txt):
                errors.append(f"Removed default_custom_bg reference in {rel}")

    if (root / "companion" / "app" / "src" / "main" / "assets" / "default_custom_bg.webp").exists():
        errors.append("Removed companion/app/src/main/assets/default_custom_bg.webp still exists")

    # Verify signing keystore untouched
    workspace = root.parent
    ks_path = workspace / ".tools" / "a2h-signing" / "a2h-companion.jks"
    if not ks_path.is_file():
        errors.append(f"Missing signing keystore: {ks_path}")
    else:
        ks_bytes = ks_path.read_bytes()
        if len(ks_bytes) != KEYSTORE_SIZE or sha256_bytes(ks_bytes) != KEYSTORE_SHA256:
            errors.append("Signing keystore a2h-companion.jks size or SHA-256 mismatch")

    # Verify A2HHook_v2/ baseline untouched (2,490 files)
    v2_files_verified = 0
    if check_v2_baseline:
        ledger_path = root / ".work" / "v2_baseline_sha256.txt"
        v2_root = workspace / "A2HHook_v2"
        if not ledger_path.is_file() or not v2_root.is_dir():
            errors.append("Missing A2HHook_v2 directory or .work/v2_baseline_sha256.txt ledger")
        else:
            expected: dict[str, tuple[str, int]] = {}
            for line in ledger_path.read_text(encoding="utf-8").splitlines():
                if not line or line.startswith("#"):
                    continue
                parts = line.split("  ", 2)
                if len(parts) != 3:
                    errors.append(f"Malformed v2 baseline ledger line: {line}")
                    break
                expected[parts[2]] = (parts[0], int(parts[1]))
            actual_files = sorted(p for p in v2_root.rglob("*") if p.is_file())
            if len(actual_files) != len(expected):
                errors.append(f"A2HHook_v2 file count mismatch: {len(actual_files)} vs {len(expected)}")
            else:
                for fpath in actual_files:
                    rel = fpath.relative_to(v2_root).as_posix()
                    exp = expected.get(rel)
                    if exp is None:
                        errors.append(f"Unexpected file in A2HHook_v2: {rel}")
                        break
                    if fpath.stat().st_size != exp[1] or sha256_file(fpath) != exp[0]:
                        errors.append(f"A2HHook_v2 modified file: {rel}")
                        break
                    v2_files_verified += 1

    if errors:
        detail = "\n  - ".join(errors[:25])
        extra = f"\n  ... and {len(errors) - 25} more" if len(errors) > 25 else ""
        raise ValueError(f"Repository hygiene check failed ({len(errors)} issue(s)):\n  - {detail}{extra}")

    summary = {
        "checked_text_files": checked_files,
        "spdx_checked": spdx_checked,
        "v2_baseline_files_verified": v2_files_verified,
        "keystore_verified": True,
    }
    if not quiet:
        print(
            f"  [hygiene] PASS ({checked_files} text files, {spdx_checked} SPDX headers, "
            f"0 BOM/CRLF/hash()/!!, keystore OK, A2HHook_v2 {v2_files_verified} files untouched)"
        )
    return summary


def select_compression(data: bytes) -> int:
    comp = zlib.compressobj(9, zlib.DEFLATED, -15)
    compressed = comp.compress(data) + comp.flush()
    return zipfile.ZIP_DEFLATED if len(compressed) < len(data) else zipfile.ZIP_STORED


def compact_webui_html(text: str) -> str:
    """Deterministically strip blank lines, full-line comments, and leading indent from WebUI HTML."""
    out: list[str] = []
    in_style = False
    in_script = False
    in_pre = False
    for ln in text.splitlines():
        s = ln.strip()
        low = s.lower()
        if "<style" in low:
            in_style = True
        if "<script" in low:
            in_script = True
        if "<pre" in low:
            in_pre = True
        if in_pre:
            out.append(ln)
            if "</pre>" in low:
                in_pre = False
            continue
        if not s:
            continue
        if in_script and s.startswith("//"):
            continue
        if in_style and s.startswith("/*") and s.endswith("*/"):
            continue
        if not in_script and s.startswith("<!--") and s.endswith("-->"):
            continue
        out.append(s)
        if "</style>" in low:
            in_style = False
        if "</script>" in low:
            in_script = False
    return "\n".join(out) + "\n"


def find_tools_root(start: Path = ROOT) -> Path | None:
    cur = start.resolve()
    while True:
        cand = cur / ".tools"
        if (cand / "android-sdk").is_dir() or (cand / "android-ndk-r26d").is_dir():
            return cand
        if cur.parent == cur:
            return None
        cur = cur.parent


def parse_module_prop(path: Path) -> dict[str, str]:
    raw = path.read_bytes()
    if raw.startswith(b"\xef\xbb\xbf"):
        raise ValueError(f"UTF-8 BOM forbidden: {path}")
    if b"\r" in raw:
        raise ValueError(f"CRLF/CR forbidden: {path}")
    props: dict[str, str] = {}
    for line in raw.decode("utf-8").splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    if props.get("id") != "a2h_hook":
        raise ValueError(f"Invalid module id: {props.get('id')!r}")
    if props.get("name") != EXPECTED_NAME:
        raise ValueError(f"Invalid module name: {props.get('name')!r}, expected {EXPECTED_NAME!r}")
    if props.get("version") != EXPECTED_VERSION:
        raise ValueError(f"Invalid version: {props.get('version')!r}, expected {EXPECTED_VERSION!r}")
    if props.get("versionCode") != EXPECTED_VERSION_CODE:
        raise ValueError(f"Invalid versionCode: {props.get('versionCode')!r}, expected {EXPECTED_VERSION_CODE!r}")
    if props.get("build_id") != EXPECTED_BUILD_ID:
        raise ValueError(f"Invalid build_id: {props.get('build_id')!r}, expected {EXPECTED_BUILD_ID!r}")
    return props


def verify_apk_alignment(apk_path: Path) -> None:
    data = apk_path.read_bytes()
    with zipfile.ZipFile(apk_path, "r") as zf:
        names = zf.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate APK member")
        bad = zf.testzip()
        if bad is not None:
            raise ValueError(f"APK CRC mismatch: {bad}")
        for entry in zf.infolist():
            if entry.compress_type != zipfile.ZIP_STORED or entry.is_dir():
                continue
            off = entry.header_offset
            if data[off : off + 4] != b"PK\x03\x04":
                raise ValueError("Invalid local ZIP header in APK")
            name_len, extra_len = struct.unpack_from("<HH", data, off + 26)
            payload = off + 30 + name_len + extra_len
            align = 16384 if entry.filename.startswith("lib/") and entry.filename.endswith(".so") else 4
            if payload % align != 0:
                raise ValueError(f"Unaligned APK member {entry.filename} (needs {align}-byte alignment)")


def verify_elf_16kb_alignment(elf_bytes: bytes, label: str, require_stripped: bool = True) -> None:
    if len(elf_bytes) < 64 or not elf_bytes.startswith(b"\x7fELF\x02\x01\x01"):
        raise ValueError(f"{label} is not a 64-bit little-endian ELF binary")
    e_machine = struct.unpack_from("<H", elf_bytes, 18)[0]
    if e_machine != 183:
        raise ValueError(f"{label} is not AArch64 (e_machine={e_machine})")
    e_phoff = struct.unpack_from("<Q", elf_bytes, 32)[0]
    e_shoff = struct.unpack_from("<Q", elf_bytes, 40)[0]
    e_phentsize, e_phnum, e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHHHH", elf_bytes, 54)
    if e_phnum == 0 or e_phentsize < 56:
        raise ValueError(f"{label} has invalid ELF program headers")
    loads = 0
    for idx in range(e_phnum):
        off = e_phoff + idx * e_phentsize
        if off + 56 > len(elf_bytes):
            raise ValueError(f"{label} truncated program header #{idx}")
        p_type = struct.unpack_from("<I", elf_bytes, off)[0]
        if p_type == 1:  # PT_LOAD
            loads += 1
            p_align = struct.unpack_from("<Q", elf_bytes, off + 48)[0]
            if p_align != 0x4000:
                raise ValueError(f"{label} PT_LOAD #{idx} p_align=0x{p_align:x} (expected exact 0x4000 / 16KB)")
    if loads == 0:
        raise ValueError(f"{label} contains zero PT_LOAD segments")
    if require_stripped and e_shoff != 0 and e_shnum > 0 and e_shentsize >= 64:
        for idx in range(e_shnum):
            soff = e_shoff + idx * e_shentsize
            if soff + 64 > len(elf_bytes):
                break
            sh_type = struct.unpack_from("<I", elf_bytes, soff + 4)[0]
            if sh_type == 2:  # SHT_SYMTAB
                raise ValueError(f"{label} is not stripped (SHT_SYMTAB present)")


def verify_apk_identity(apk_bytes: bytes, identity_bytes: bytes, expected_version_code: str = EXPECTED_VERSION_CODE) -> None:
    if identity_bytes.startswith(b"\xef\xbb\xbf") or b"\r" in identity_bytes:
        raise ValueError("companion/apk-identity must be ASCII LF-only without BOM")
    text = identity_bytes.decode("ascii")
    if not text.endswith("\n"):
        raise ValueError("companion/apk-identity must end with LF")
    lines = text.splitlines()
    expected = [
        "A2H_APK_IDENTITY 1",
        expected_version_code,
        PINNED_CERT_SHA256,
        sha256_bytes(apk_bytes),
    ]
    if lines != expected:
        raise ValueError(
            "companion/apk-identity mismatch:\n"
            f"  actual  : {lines!r}\n"
            f"  expected: {expected!r}"
        )


def verify_zip(zip_path: Path, expected_version_code: str = EXPECTED_VERSION_CODE) -> None:
    expected_names = [entry[0] for entry in MANIFEST]
    mode_map = {entry[0]: entry[3] for entry in MANIFEST}
    text_set = {entry[0] for entry in MANIFEST if entry[4]}

    with zipfile.ZipFile(zip_path, "r") as zf:
        names = zf.namelist()
        for n in names:
            if n.startswith("system/") or n.startswith("vendor/"):
                raise ValueError(f"Forbidden overlay path in ZIP: {n}")
        if names != expected_names:
            raise ValueError(
                f"ZIP manifest mismatch.\nActual  : {names}\nExpected: {expected_names}"
            )
        bad = zf.testzip()
        if bad is not None:
            raise zipfile.BadZipFile(f"CRC check failed: {bad}")

        for info in zf.infolist():
            if "\\" in info.filename or info.filename.startswith("/"):
                raise ValueError(f"Non-portable ZIP path: {info.filename}")
            if info.date_time != ZIP_TIMESTAMP:
                raise ValueError(f"Non-deterministic timestamp for {info.filename}: {info.date_time}")
            actual_mode = (info.external_attr >> 16) & 0o777
            file_type = (info.external_attr >> 16) & 0o170000
            if info.create_system != 3 or file_type != 0o100000 or actual_mode != mode_map[info.filename]:
                raise ValueError(
                    f"Invalid UNIX mode for {info.filename}: {actual_mode:o}, expected {mode_map[info.filename]:o}"
                )
            if info.compress_size > info.file_size:
                raise ValueError(f"Inefficient compression for {info.filename}")
            data = zf.read(info.filename)
            if info.filename in text_set:
                if data.startswith(b"\xef\xbb\xbf"):
                    raise ValueError(f"UTF-8 BOM forbidden in {info.filename}")
                if b"\r" in data:
                    raise ValueError(f"CRLF/CR forbidden in {info.filename}")
                decoded = data.decode("utf-8")
                if info.filename.endswith(".sh") and HASH_FUNC_RE.search(decoded):
                    raise ValueError(f"Forbidden mksh builtin conflict function hash() in {info.filename}")

        if zf.read("META-INF/com/google/android/updater-script") != b"#MAGISK\n":
            raise ValueError("Invalid META-INF updater-script")
        ub = zf.read("META-INF/com/google/android/update-binary").decode("utf-8")
        for marker in ("#!/sbin/sh", "OUTFD=$2", "ZIPFILE=$3", "install_module"):
            if marker not in ub:
                raise ValueError(f"Missing marker in update-binary: {marker}")

        verify_apk_identity(
            zf.read("companion/a2h_companion.apk"),
            zf.read("companion/apk-identity"),
            expected_version_code,
        )
        for elf_name in ("bin/a2hd", "bin/a2hctl", "bin/a2h_dsp"):
            elf_data = zf.read(elf_name)
            if len(elf_data) >= 256:
                verify_elf_16kb_alignment(elf_data, elf_name, require_stripped=True)


def package_module(
    root: Path = ROOT,
    stage_dir: Path | None = None,
    output_path: Path | None = None,
    quiet: bool = False,
) -> Path:
    root = root.resolve(strict=True)
    stage = (stage_dir or (root / "build" / "stage")).resolve()
    props = parse_module_prop(root / "module" / "module.prop")
    version = props["version"]
    version_code = props["versionCode"]

    for forbidden_dir in ("system", "vendor"):
        if (root / "module" / forbidden_dir).exists():
            raise ValueError(f"Forbidden overlay directory present: {root / 'module' / forbidden_dir}")

    out = output_path or (root / "build" / "out" / f"a2h_hook_{version}.zip")
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(".zip.tmp")
    tmp.unlink(missing_ok=True)

    sources = {
        "module": root / "module",
        "webroot": root / "webroot",
        "stage": stage,
    }

    apk_data = (stage / "companion" / "a2h_companion.apk").read_bytes()
    id_data = (stage / "companion" / "apk-identity").read_bytes()
    verify_apk_identity(apk_data, id_data, version_code)

    ledger: list[tuple[str, int, str]] = []
    try:
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
            for zip_name, kind, rel, unix_mode, is_text in MANIFEST:
                src = sources[kind] / rel
                if not src.is_file():
                    raise FileNotFoundError(f"Required package input missing: {src}")
                data = src.read_bytes()
                if is_text:
                    if data.startswith(b"\xef\xbb\xbf"):
                        raise ValueError(f"UTF-8 BOM forbidden: {src}")
                    if b"\r" in data:
                        raise ValueError(f"CRLF/CR forbidden: {src}")
                    decoded = data.decode("utf-8")
                    if zip_name.endswith(".sh") and HASH_FUNC_RE.search(decoded):
                        raise ValueError(f"Forbidden hash() function in {src}")
                    if zip_name == "webroot/index.html":
                        compacted = compact_webui_html(decoded)
                        if "<script>" in decoded and ("<script>" not in compacted or "</script>" not in compacted):
                            raise ValueError("WebUI compaction sanity check failed")
                        data = compacted.encode("utf-8")

                info = zipfile.ZipInfo(filename=zip_name, date_time=ZIP_TIMESTAMP)
                info.create_system = 3
                comp = select_compression(data)
                info.compress_type = comp
                info.external_attr = (0o100000 | unix_mode) << 16
                zf.writestr(
                    info,
                    data,
                    compress_type=comp,
                    compresslevel=9 if comp == zipfile.ZIP_DEFLATED else None,
                )
                ledger.append((zip_name, len(data), sha256_bytes(data)))
                if not quiet:
                    method = "deflate" if comp == zipfile.ZIP_DEFLATED else "store"
                    print(f"  + {zip_name:<44} mode={unix_mode:04o} {method:<7} {len(data):>9} B")

        verify_zip(tmp, expected_version_code=version_code)
        os.replace(tmp, out)
    finally:
        tmp.unlink(missing_ok=True)

    if not quiet:
        zip_bytes = out.read_bytes()
        zip_sha = sha256_bytes(zip_bytes)
        print(f"\n=== SHA-256 Ledger ({out.name}) ===")
        for name, sz, digest in ledger:
            if name.startswith(("bin/", "companion/", "webroot/", "module.prop")):
                print(f"  {digest}  {sz:>9} B  {name}")
        print(f"  {zip_sha}  {len(zip_bytes):>9} B  {out.name}")
    return out


def run_cmd(cmd: list[str], cwd: Path = ROOT, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    print(f"$ {' '.join(cmd)}")
    return subprocess.run(cmd, cwd=cwd, env=env, check=True, text=True)


def build_native(ndk: Path, stage_dir: Path) -> None:
    toolchain = ndk / "build" / "cmake" / "android.toolchain.cmake"
    if not toolchain.is_file():
        raise FileNotFoundError(f"NDK toolchain not found: {toolchain}")
    build_dir = ROOT / "build" / "native-arm64"
    run_cmd([
        "cmake", "-S", str(ROOT / "native"), "-B", str(build_dir), "-G", "Ninja",
        f"-DCMAKE_TOOLCHAIN_FILE={toolchain}",
        "-DANDROID_ABI=arm64-v8a",
        "-DANDROID_PLATFORM=31",
        "-DCMAKE_BUILD_TYPE=Release",
    ])
    run_cmd(["cmake", "--build", str(build_dir), "--target", *NATIVE_TARGETS, "--parallel"])
    bin_stage = stage_dir / "bin"
    bin_stage.mkdir(parents=True, exist_ok=True)
    for name in NATIVE_TARGETS:
        candidates = [
            build_dir / name,
            build_dir / "bin" / name,
            build_dir / "dsp" / name,
            build_dir / "daemon" / name,
            build_dir / "cli" / name,
        ]
        src = next((c for c in candidates if c.is_file()), None)
        if src is None:
            raise FileNotFoundError(f"Compiled native binary not found for {name} in {build_dir}")
        elf_bytes = src.read_bytes()
        verify_elf_16kb_alignment(elf_bytes, f"bin/{name}", require_stripped=True)
        dest = bin_stage / name
        shutil.copyfile(src, dest)
        print(f"  staged {dest} ({len(elf_bytes)} B, sha256={sha256_bytes(elf_bytes)})")


def build_helper(sdk: Path, jdk: Path, stage_dir: Path) -> None:
    exe = ".exe" if os.name == "nt" else ""
    javac = jdk / "bin" / f"javac{exe}"
    java = jdk / "bin" / f"java{exe}"
    android_jar = sdk / "platforms" / "android-37.0" / "android.jar"
    d8_jar = sdk / "build-tools" / "37.0.0" / "lib" / "d8.jar"
    for p in (javac, java, android_jar, d8_jar):
        if not p.is_file():
            raise FileNotFoundError(f"Helper build tool missing: {p}")

    java_sources = sorted((ROOT / "helper").rglob("*.java"))
    if not java_sources:
        raise FileNotFoundError(f"No Java sources found under {ROOT / 'helper'}")

    helper_build = ROOT / "build" / "helper-classes"
    helper_build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="a2h-helper-", dir=helper_build) as tmp:
        cls_dir = Path(tmp)
        run_cmd([
            str(javac), "-encoding", "UTF-8", "--release", "8", "-Xlint:all", "-Xlint:-options", "-Werror",
            "-cp", str(android_jar), "-d", str(cls_dir), *[str(s) for s in java_sources],
        ])
        # Strip compile-only android.* framework stubs (e.g. AudioManager$VolumeGroupCallback) BEFORE D8!
        stub_dir = cls_dir / "android"
        if stub_dir.is_dir():
            shutil.rmtree(stub_dir)
        class_files = sorted(cls_dir.rglob("*.class"))
        if not class_files:
            raise FileNotFoundError("No non-stub .class files produced for helper.dex")
        run_cmd([
            str(java), "-cp", str(d8_jar), "com.android.tools.r8.D8",
            "--release", "--min-api", "33", "--lib", str(android_jar), "--output", str(cls_dir),
            *[str(c) for c in class_files],
        ])
        dex_out = cls_dir / "classes.dex"
        if not dex_out.is_file() or not dex_out.read_bytes().startswith(b"dex\n"):
            raise ValueError("D8 did not produce valid classes.dex")
        dest = stage_dir / "bin" / "helper.dex"
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(dex_out, dest)
        print(f"  staged {dest} ({dest.stat().st_size} B, sha256={sha256_bytes(dest.read_bytes())})")


def find_gradle(gradle_arg: Path | None) -> Path:
    if gradle_arg:
        return gradle_arg
    cache = Path.home() / ".gradle" / "wrapper" / "dists" / "gradle-9.7.1-bin"
    exe = "gradle.bat" if os.name == "nt" else "gradle"
    if cache.is_dir():
        for match in sorted(cache.rglob(exe)):
            if match.parent.name == "bin" and "gradle-9.7.1" in str(match):
                return match
    wrapper = ROOT / "companion" / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if wrapper.is_file():
        return wrapper
    raise FileNotFoundError("Gradle 9.7.1 not found in ~/.gradle/wrapper/dists or companion/gradlew")


def build_companion(
    sdk: Path,
    jdk: Path,
    signing_props: Path,
    stage_dir: Path,
    gradle_path: Path | None = None,
    offline: bool = True,
) -> None:
    comp_dir = ROOT / "companion"
    gradle = find_gradle(gradle_path)
    apksigner = sdk / "build-tools" / "36.0.0" / ("apksigner.bat" if os.name == "nt" else "apksigner")
    if not apksigner.is_file():
        raise FileNotFoundError(f"apksigner not found: {apksigner}")
    if not signing_props.is_file():
        raise FileNotFoundError(f"Signing properties not found: {signing_props}")

    sdk_prop = str(sdk.resolve()).replace("\\", "/").replace(":", "\\:")
    (comp_dir / "local.properties").write_text(f"sdk.dir={sdk_prop}\n", encoding="utf-8", newline="\n")

    env = {**os.environ, "JAVA_HOME": str(jdk.resolve()), "ANDROID_HOME": str(sdk.resolve())}
    g_cmd = [str(gradle), "-p", str(comp_dir), ":app:assembleRelease", "--console=plain"]
    if offline:
        g_cmd.append("--offline")
    run_cmd(g_cmd, cwd=comp_dir, env=env)

    unsigned = comp_dir / "app" / "build" / "outputs" / "apk" / "release" / "app-release-unsigned.apk"
    if not unsigned.is_file():
        signed_fallback = comp_dir / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
        if signed_fallback.is_file():
            unsigned = signed_fallback
        else:
            raise FileNotFoundError(f"Release APK not found: {unsigned}")

    verify_apk_alignment(unsigned)

    kv: dict[str, str] = {}
    for line in signing_props.read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            k, v = line.split("=", 1)
            kv[k.strip()] = v.strip()
    store = Path(kv["storeFile"])
    if not store.is_absolute():
        store = signing_props.parent / store
    if not store.is_file():
        raise FileNotFoundError(f"Keystore not found: {store}")

    comp_stage = stage_dir / "companion"
    comp_stage.mkdir(parents=True, exist_ok=True)
    out_apk = comp_stage / "a2h_companion.apk"
    tmp_apk = comp_stage / "a2h_companion.signed.tmp.apk"
    tmp_apk.unlink(missing_ok=True)

    sign_env = {**env, "A2H_STORE_PASSWORD": kv["storePassword"], "A2H_KEY_PASSWORD": kv["keyPassword"]}
    try:
        run_cmd([
            str(apksigner), "sign",
            "--ks", str(store),
            "--ks-key-alias", kv["keyAlias"],
            "--ks-pass", "env:A2H_STORE_PASSWORD",
            "--key-pass", "env:A2H_KEY_PASSWORD",
            "--out", str(tmp_apk),
            str(unsigned),
        ], env=sign_env)
        ver = subprocess.run(
            [str(apksigner), "verify", "--verbose", "--print-certs", str(tmp_apk)],
            capture_output=True, text=True, check=True, env=env,
        )
        if f"certificate sha-256 digest: {PINNED_CERT_SHA256}" not in ver.stdout.lower():
            raise ValueError("Signed APK certificate SHA-256 does not match pinned a2h-companion.jks baseline")
        verify_apk_alignment(tmp_apk)
        os.replace(tmp_apk, out_apk)
    finally:
        tmp_apk.unlink(missing_ok=True)
        tmp_apk.with_name(tmp_apk.name + ".idsig").unlink(missing_ok=True)

    props = parse_module_prop(ROOT / "module" / "module.prop")
    apk_sha = sha256_bytes(out_apk.read_bytes())
    id_text = f"A2H_APK_IDENTITY 1\n{props['versionCode']}\n{PINNED_CERT_SHA256}\n{apk_sha}\n"
    (comp_stage / "apk-identity").write_text(id_text, encoding="ascii", newline="\n")
    print(f"  staged {out_apk} ({out_apk.stat().st_size} B, sha256={apk_sha})")


def run_tests() -> None:
    tests_dir = ROOT / "tests"
    suite = [
        tests_dir / "test_module_zip.py",
        tests_dir / "test_config_migration.py",
        tests_dir / "test_hal_matrix.py",
        tests_dir / "test_policy_matrix.py",
        tests_dir / "test_dsp_unit.py",
    ]
    ran = 0
    for script in suite:
        if script.is_file():
            run_cmd([sys.executable, str(script)], cwd=ROOT)
            ran += 1
    if ran == 0:
        raise FileNotFoundError(f"No test scripts found in {tests_dir}")


def main(argv: list[str] | None = None) -> int:
    tools = find_tools_root()
    parser = argparse.ArgumentParser(description="A2H 音乐触感 (A2HHook) v3.0.0 offline build & packaging tool")
    parser.add_argument("--native", action="store_true", help="Build ARM64 a2hd, a2hctl & a2h_dsp")
    parser.add_argument("--helper", action="store_true", help="Build helper.dex")
    parser.add_argument("--companion", action="store_true", help="Build & sign companion APK (offline)")
    parser.add_argument("--package", action="store_true", help="Package deterministic KernelSU module ZIP")
    parser.add_argument("--package-only", action="store_true", help="Package already-staged build/stage artifacts")
    parser.add_argument("--test", action="store_true", help="Run available verification test suites")
    parser.add_argument("--hygiene", action="store_true", help="Run static repo hygiene, SPDX, branding, keystore & A2HHook_v2 checks")
    parser.add_argument("--clean-stale", action="store_true", help="Remove stale pre-R2 build/out/a2h_hook_v3.0.0-full.zip & *.zip.tmp")
    parser.add_argument("--all", action="store_true", help="Run native, helper, companion, package, hygiene, and test")
    parser.add_argument("--online", action="store_true", help="Allow Gradle network access (default is --offline)")
    parser.add_argument("--ndk", type=Path, default=(tools / "android-ndk-r26d") if tools else None)
    parser.add_argument("--sdk", type=Path, default=(tools / "android-sdk") if tools else None)
    parser.add_argument("--jdk", type=Path, default=Path(os.environ.get("JAVA_HOME", r"D:\Program Files\Java\jdk-21")))
    parser.add_argument("--gradle", type=Path, default=None)
    parser.add_argument("--signing-properties", type=Path, default=(tools / "a2h-signing" / "signing.properties") if tools else None)
    parser.add_argument("--stage-dir", type=Path, default=ROOT / "build" / "stage")
    parser.add_argument("--out", type=Path, default=None)

    args = parser.parse_args(argv)
    # Default to full offline build + package when invoked with no flags (python scripts/build.py)
    if not any((args.native, args.helper, args.companion, args.package, args.package_only, args.test, args.hygiene, args.clean_stale, args.all)):
        args.native = True
        args.helper = True
        args.companion = True
        args.package = True

    try:
        if args.clean_stale:
            clean_stale_artifacts(ROOT)
        if args.all or args.native:
            if not args.ndk:
                raise ValueError("NDK path required (--ndk)")
            build_native(args.ndk, args.stage_dir)
        if args.all or args.helper:
            if not args.sdk:
                raise ValueError("SDK path required (--sdk)")
            build_helper(args.sdk, args.jdk, args.stage_dir)
        if args.all or args.companion:
            if not args.sdk or not args.signing_properties:
                raise ValueError("SDK and signing properties paths required (--sdk, --signing-properties)")
            build_companion(args.sdk, args.jdk, args.signing_properties, args.stage_dir, args.gradle, offline=not args.online)
        if args.all or args.package or args.package_only:
            package_module(ROOT, args.stage_dir, args.out)
        if args.all or args.hygiene:
            run_hygiene_checks(ROOT)
        if args.all or args.test:
            run_tests()
    except (OSError, ValueError, zipfile.BadZipFile, subprocess.CalledProcessError) as exc:
        print(f"BUILD FAILED: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
