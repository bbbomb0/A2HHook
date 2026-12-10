#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Shared offline test utilities for A2H 音乐触感 (A2HHook) v3.0.0 host verification suites."""

from __future__ import annotations

import hashlib
import os
import shutil
import subprocess
from pathlib import Path
from typing import Iterable, Mapping, Sequence

ROOT = Path(__file__).resolve().parent.parent
WORKSPACE = ROOT.parent
TOOLS_ROOT = WORKSPACE / ".tools"

PROXY_ENV_KEYS = (
    "HTTP_PROXY",
    "HTTPS_PROXY",
    "ALL_PROXY",
    "http_proxy",
    "https_proxy",
    "all_proxy",
)


def clean_proxy_env(base: Mapping[str, str] | None = None) -> dict[str, str]:
    """Return a subprocess environment with all HTTP/HTTPS/ALL proxy variables stripped."""
    env = dict(os.environ if base is None else base)
    for key in PROXY_ENV_KEYS:
        env.pop(key, None)
    return env


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def to_posix_path(path: Path | str) -> str:
    """Convert a Windows path like C:\\foo\\bar into Git-Bash/MSYS POSIX form /c/foo/bar."""
    s = str(path).replace("\\", "/")
    if len(s) >= 2 and s[1] == ":":
        return "/" + s[0].lower() + s[2:]
    return s


def find_sh() -> str | None:
    """Locate a POSIX sh executable on Windows or Unix."""
    sh_exe = shutil.which("sh")
    if sh_exe:
        return sh_exe
    for cand in (
        Path(r"C:\Program Files\Git\bin\sh.exe"),
        Path(r"C:\Program Files\Git\usr\bin\sh.exe"),
    ):
        if cand.is_file():
            return str(cand)
    return None


def find_ndk_root() -> Path | None:
    """Locate the Android NDK root inside the workspace .tools directory or environment."""
    candidates: list[Path] = []
    for env_key in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "NDK_HOME"):
        val = os.environ.get(env_key)
        if val:
            candidates.append(Path(val))
    candidates.extend([
        TOOLS_ROOT / "android-ndk-r26d",
        TOOLS_ROOT / "android-sdk" / "ndk" / "26.3.11579264",
    ])
    for cand in candidates:
        if cand.is_dir() and (cand / "toolchains" / "llvm" / "prebuilt").is_dir():
            return cand
    return None


def find_llvm_tools(ndk_root: Path | None = None) -> dict[str, Path | None]:
    """Return paths to host clang, lld, and llvm-objdump (preferring NDK prebuilt LLVM)."""
    ndk = ndk_root or find_ndk_root()
    exe = ".exe" if os.name == "nt" else ""
    host_tag = "windows-x86_64" if os.name == "nt" else "linux-x86_64"
    tools: dict[str, Path | None] = {"clang": None, "lld": None, "objdump": None}

    if ndk is not None:
        bin_dir = ndk / "toolchains" / "llvm" / "prebuilt" / host_tag / "bin"
        if bin_dir.is_dir():
            for key, name in (
                ("clang", f"clang{exe}"),
                ("lld", f"lld{exe}"),
                ("objdump", f"llvm-objdump{exe}"),
            ):
                p = bin_dir / name
                if p.is_file():
                    tools[key] = p

    for key, name in (("clang", "clang"), ("lld", "lld"), ("objdump", "llvm-objdump")):
        if tools[key] is None:
            found = shutil.which(name)
            if found:
                tools[key] = Path(found)
    return tools


def compile_host_dll(
    sources: Sequence[Path | str],
    out_dll: Path,
    include_dirs: Iterable[Path | str] = (),
    defines: Iterable[str] = (),
    extra_flags: Iterable[str] = (),
    timeout: int = 120,
) -> Path:
    """Compile C sources into a host shared library (.dll/.so) using Clang."""
    llvm = find_llvm_tools()
    clang = llvm["clang"]
    if clang is None:
        raise FileNotFoundError("Host clang compiler not found in NDK or PATH")

    out_dll = Path(out_dll)
    out_dll.parent.mkdir(parents=True, exist_ok=True)
    cmd = [str(clang), "-shared", "-O2", "-std=c17", "-Wall", "-Wextra"]
    for inc in include_dirs:
        cmd.extend(["-I", str(inc)])
    for d in defines:
        cmd.append(f"-D{d}")
    cmd.extend(str(f) for f in extra_flags)
    cmd.extend(str(s) for s in sources)
    cmd.extend(["-o", str(out_dll)])

    res = subprocess.run(
        cmd,
        cwd=ROOT,
        env=clean_proxy_env(),
        capture_output=True,
        text=True,
        timeout=timeout,
    )
    if res.returncode != 0:
        raise RuntimeError(
            f"compile_host_dll failed (rc={res.returncode}): {' '.join(cmd)}\n"
            f"STDOUT:\n{res.stdout}\nSTDERR:\n{res.stderr}"
        )
    return out_dll
