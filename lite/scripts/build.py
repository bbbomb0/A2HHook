#!/usr/bin/env python3
"""Unified build, signing, and deterministic KernelSU module packager for A2HHook Lite v2.0."""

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
ZIP_TIMESTAMP = (1980, 1, 1, 0, 0, 0)
DEFAULT_ZIP_NAME = "a2h_hook_v2.0.0-lite.zip"

# Canonical ZIP entry order: (zip_path, source_kind, relative_path_in_source, unix_mode, is_text)
# source_kind: "module" -> ROOT/module, "webroot" -> ROOT/webroot, "stage" -> stage_dir
MANIFEST: tuple[tuple[str, str, str, int, bool], ...] = (
    ("META-INF/com/google/android/update-binary", "module", "META-INF/com/google/android/update-binary", 0o755, True),
    ("META-INF/com/google/android/updater-script", "module", "META-INF/com/google/android/updater-script", 0o644, True),
    ("module.prop", "module", "module.prop", 0o644, True),
    ("LICENSE", "module", "LICENSE", 0o644, True),
    ("THIRD_PARTY_NOTICES.md", "module", "THIRD_PARTY_NOTICES.md", 0o644, True),
    ("licenses/Apache-2.0.txt", "module", "licenses/Apache-2.0.txt", 0o644, True),
    ("licenses/Lucide.txt", "module", "licenses/Lucide.txt", 0o644, True),
    ("webui.png", "module", "webui.png", 0o644, False),
    ("customize.sh", "module", "customize.sh", 0o755, True),
    ("post-fs-data.sh", "module", "post-fs-data.sh", 0o755, True),
    ("service.sh", "module", "service.sh", 0o755, True),
    ("action.sh", "module", "action.sh", 0o755, True),
    ("uninstall.sh", "module", "uninstall.sh", 0o755, True),
    ("bin/a2hd", "stage", "bin/a2hd", 0o755, False),
    ("bin/a2hctl", "stage", "bin/a2hctl", 0o755, False),
    ("bin/helper.dex", "stage", "bin/helper.dex", 0o700, False),
    ("companion/a2h_companion.apk", "stage", "companion/a2h_companion.apk", 0o644, False),
    ("companion/apk-identity", "stage", "companion/apk-identity", 0o644, True),
    ("webroot/index.html", "webroot", "index.html", 0o644, True),
)


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def select_compression(data: bytes) -> int:
    comp = zlib.compressobj(9, zlib.DEFLATED, -15)
    compressed = comp.compress(data) + comp.flush()
    return zipfile.ZIP_DEFLATED if len(compressed) < len(data) else zipfile.ZIP_STORED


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
    if not re.fullmatch(r"v[0-9A-Za-z][0-9A-Za-z._-]*", props.get("version", "")):
        raise ValueError(f"Invalid version: {props.get('version')!r}")
    if not re.fullmatch(r"[1-9][0-9]*", props.get("versionCode", "")):
        raise ValueError(f"Invalid versionCode: {props.get('versionCode')!r}")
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


def verify_elf_16kb_alignment(elf_bytes: bytes, label: str) -> None:
    if len(elf_bytes) < 64 or not elf_bytes.startswith(b"\x7fELF\x02\x01\x01"):
        raise ValueError(f"{label} is not a 64-bit little-endian ELF binary")
    e_machine = struct.unpack_from("<H", elf_bytes, 18)[0]
    if e_machine != 183:
        raise ValueError(f"{label} is not AArch64 (e_machine={e_machine})")
    e_phoff = struct.unpack_from("<Q", elf_bytes, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", elf_bytes, 54)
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
            if p_align < 16384 or (p_align & (p_align - 1)) != 0:
                raise ValueError(f"{label} PT_LOAD #{idx} p_align=0x{p_align:x} (< 0x4000 / 16KB)")
    if loads == 0:
        raise ValueError(f"{label} contains zero PT_LOAD segments")


def verify_apk_identity(apk_bytes: bytes, identity_bytes: bytes, expected_version_code: str) -> None:
    if identity_bytes.startswith(b"\xef\xbb\xbf") or b"\r" in identity_bytes:
        raise ValueError("companion/apk-identity must be ASCII LF-only without BOM")
    lines = identity_bytes.decode("ascii").splitlines()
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


def verify_zip(zip_path: Path, expected_version_code: str = "2000") -> None:
    expected_names = [entry[0] for entry in MANIFEST]
    mode_map = {entry[0]: entry[3] for entry in MANIFEST}
    text_set = {entry[0] for entry in MANIFEST if entry[4]}

    with zipfile.ZipFile(zip_path, "r") as zf:
        if zf.namelist() != expected_names:
            raise ValueError(
                f"ZIP manifest mismatch.\nActual  : {zf.namelist()}\nExpected: {expected_names}"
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
        for elf_name in ("bin/a2hd", "bin/a2hctl"):
            elf_data = zf.read(elf_name)
            if len(elf_data) >= 256:
                verify_elf_16kb_alignment(elf_data, elf_name)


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
                    data.decode("utf-8")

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
                if not quiet:
                    method = "deflate" if comp == zipfile.ZIP_DEFLATED else "store"
                    print(f"  + {zip_name:<44} mode={unix_mode:04o} {method:<7} {len(data):>8} B")

        verify_zip(tmp, expected_version_code=version_code)
        os.replace(tmp, out)
    finally:
        tmp.unlink(missing_ok=True)

    if not quiet:
        print(f"ZIP created: {out} ({out.stat().st_size} B, sha256={sha256_bytes(out.read_bytes())})")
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
    run_cmd(["cmake", "--build", str(build_dir), "--target", "a2hd", "a2hctl", "--parallel"])
    bin_stage = stage_dir / "bin"
    bin_stage.mkdir(parents=True, exist_ok=True)
    for name in ("a2hd", "a2hctl"):
        candidates = [build_dir / name, build_dir / "bin" / name]
        src = next((c for c in candidates if c.is_file()), None)
        if src is None:
            raise FileNotFoundError(f"Compiled native binary not found for {name} in {build_dir}")
        shutil.copyfile(src, bin_stage / name)
        print(f"  staged {bin_stage / name} ({(bin_stage / name).stat().st_size} B)")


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
            str(javac), "-encoding", "UTF-8", "--release", "8", "-Xlint:-options",
            "-cp", str(android_jar), "-d", str(cls_dir), *[str(s) for s in java_sources],
        ])
        class_files = sorted(cls_dir.rglob("*.class"))
        run_cmd([
            str(java), "-cp", str(d8_jar), "com.android.tools.r8.D8",
            "--min-api", "33", "--lib", str(android_jar), "--output", str(cls_dir),
            *[str(c) for c in class_files],
        ])
        dest = stage_dir / "bin" / "helper.dex"
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(cls_dir / "classes.dex", dest)
        print(f"  staged {dest} ({dest.stat().st_size} B)")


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
            raise ValueError("Signed APK certificate SHA-256 does not match pinned baseline")
        verify_apk_alignment(tmp_apk)
        os.replace(tmp_apk, out_apk)
    finally:
        tmp_apk.unlink(missing_ok=True)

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
    parser = argparse.ArgumentParser(description="A2HHook Lite v2.0 unified build & packaging tool")
    parser.add_argument("--native", action="store_true", help="Build ARM64 a2hd & a2hctl")
    parser.add_argument("--helper", action="store_true", help="Build helper.dex")
    parser.add_argument("--companion", action="store_true", help="Build & sign companion APK (offline)")
    parser.add_argument("--package", action="store_true", help="Package deterministic KernelSU module ZIP")
    parser.add_argument("--package-only", action="store_true", help="Package already-staged build/stage artifacts")
    parser.add_argument("--test", action="store_true", help="Run available verification test suites")
    parser.add_argument("--all", action="store_true", help="Run native, helper, companion, package, and test")
    parser.add_argument("--online", action="store_true", help="Allow Gradle network access (default is --offline)")
    parser.add_argument("--ndk", type=Path, default=(tools / "android-ndk-r26d") if tools else None)
    parser.add_argument("--sdk", type=Path, default=(tools / "android-sdk") if tools else None)
    parser.add_argument("--jdk", type=Path, default=Path(os.environ.get("JAVA_HOME", r"D:\Program Files\Java\jdk-21")))
    parser.add_argument("--gradle", type=Path, default=None)
    parser.add_argument("--signing-properties", type=Path, default=(tools / "a2h-signing" / "signing.properties") if tools else None)
    parser.add_argument("--stage-dir", type=Path, default=ROOT / "build" / "stage")
    parser.add_argument("--out", type=Path, default=None)

    args = parser.parse_args(argv)
    if not any((args.native, args.helper, args.companion, args.package, args.package_only, args.test, args.all)):
        parser.print_help()
        return 2

    try:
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
        if args.all or args.test:
            run_tests()
    except (OSError, ValueError, zipfile.BadZipFile, subprocess.CalledProcessError) as exc:
        print(f"BUILD FAILED: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
