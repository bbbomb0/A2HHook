#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""100% offline deterministic builder for A2HHook Full helper.dex."""
from __future__ import annotations

import hashlib
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]          # .../A2HHook_Full
WORKSPACE = ROOT.parent                              # .../K80UU
SDK = WORKSPACE / ".tools/android-sdk"
ANDROID_JAR = SDK / "platforms/android-37.0/android.jar"
D8_JAR = SDK / "build-tools/37.0.0/lib/d8.jar"
JDK_BIN = Path(r"D:\Program Files\Java\jdk-21\bin")
JAVAC = JDK_BIN / ("javac.exe" if os.name == "nt" else "javac")
JAVA = JDK_BIN / ("java.exe" if os.name == "nt" else "java")
OUT_DEX = ROOT / "build/stage/bin/helper.dex"


def build_helper_dex(out_dex: Path = OUT_DEX) -> Path:
    for req in (ANDROID_JAR, D8_JAR, JAVAC, JAVA):
        if not req.is_file():
            raise FileNotFoundError(f"Missing toolchain file: {req}")

    helper_dir = ROOT / "helper"
    sources = sorted(helper_dir.rglob("*.java"))
    if not sources:
        raise RuntimeError(f"No .java sources found under {helper_dir}")

    out_dex.parent.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory(prefix="a2h-helper-dex-") as tmp_str:
        tmp = Path(tmp_str)
        classes_dir = tmp / "classes"
        dex_out = tmp / "dex"
        classes_dir.mkdir()
        dex_out.mkdir()

        javac_cmd = [
            str(JAVAC),
            "-encoding", "UTF-8",
            "--release", "8",
            "-Xlint:all",
            "-Xlint:-options",
            "-Werror",
            "-cp", str(ANDROID_JAR),
            "-d", str(classes_dir),
            *[str(s) for s in sources],
        ]
        subprocess.run(javac_cmd, check=True)

        # Strip compile-only android.* framework stubs BEFORE D8!
        stub_dir = classes_dir / "android"
        if stub_dir.is_dir():
            shutil.rmtree(stub_dir)

        class_files = sorted(classes_dir.rglob("*.class"))
        d8_cmd = [
            str(JAVA),
            "-cp", str(D8_JAR),
            "com.android.tools.r8.D8",
            "--release",
            "--min-api", "33",
            "--lib", str(ANDROID_JAR),
            "--output", str(dex_out),
            *[str(c) for c in class_files],
        ]
        subprocess.run(d8_cmd, check=True)

        dex_file = dex_out / "classes.dex"
        if not dex_file.is_file():
            raise RuntimeError("D8 failed to produce classes.dex")

        shutil.copyfile(dex_file, out_dex)

    sha = hashlib.sha256(out_dex.read_bytes()).hexdigest()
    print(f"Built {out_dex} ({out_dex.stat().st_size} B, sha256={sha})")
    return out_dex


if __name__ == "__main__":
    target = Path(sys.argv[1]) if len(sys.argv) > 1 else OUT_DEX
    build_helper_dex(target)
