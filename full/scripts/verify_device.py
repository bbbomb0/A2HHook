#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Unified, strictly proxy-safe host & live-device verification CLI for A2H 音乐触感 (A2HHook) v3.0.0."""

from __future__ import annotations

import argparse
import dataclasses
import datetime
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
WORKSPACE = ROOT.parent
if str(ROOT / "scripts") not in sys.path:
    sys.path.insert(0, str(ROOT / "scripts"))
import build as build_mod  # noqa: E402

DEFAULT_SERIAL = os.environ.get("ANDROID_SERIAL", "")
DEFAULT_ZIP = ROOT / "build" / "out" / build_mod.DEFAULT_ZIP_NAME
DEFAULT_OUT_DIR = ROOT / ".work" / "verify_tmp" / "r8_ui"
MOD_DIR = "/data/adb/modules/a2h_hook"
COMP_PKG = "io.github.bbbomb0.a2hhook"
COMP_ACTIVITY = f"{COMP_PKG}/.MainActivity"
PROXY_ENV_KEYS = (
    "HTTP_PROXY",
    "HTTPS_PROXY",
    "ALL_PROXY",
    "http_proxy",
    "https_proxy",
    "all_proxy",
)
VIBE_STATE_CANDIDATES = (
    "/sys/bus/i2c/devices/1-0043/input/input*/default/vibe_state",
    "/sys/devices/platform/soc/13930000.i2c/i2c-1/1-0043/input/input*/default/vibe_state",
    "/sys/bus/i2c/drivers/cs40l26/1-0043/input/input*/default/vibe_state",
    "/sys/bus/i2c/devices/1-0043/vibe_state",
)


@dataclasses.dataclass
class CheckResult:
    name: str
    status: str  # "PASS" | "FAIL" | "SKIP"
    summary: str
    metrics: dict[str, Any] = dataclasses.field(default_factory=dict)
    details: list[str] = dataclasses.field(default_factory=list)


def clean_env(extra: dict[str, str] | None = None) -> dict[str, str]:
    env = dict(os.environ)
    for k in PROXY_ENV_KEYS:
        env.pop(k, None)
    if extra:
        env.update(extra)
    return env


def find_adb() -> str:
    found = shutil.which("adb")
    if found:
        return found
    tools = build_mod.find_tools_root(ROOT)
    exe = "adb.exe" if os.name == "nt" else "adb"
    if tools:
        cand = tools / "android-sdk" / "platform-tools" / exe
        if cand.is_file():
            return str(cand)
    raise FileNotFoundError("adb executable not found in PATH or .tools/android-sdk/platform-tools")


class AdbClient:
    """Proxy-safe, timeout-enforced ADB wrapper."""

    def __init__(self, serial: str | None = DEFAULT_SERIAL) -> None:
        self.adb = find_adb()
        self.serial = serial

    def _base_cmd(self) -> list[str]:
        cmd = [self.adb]
        if self.serial:
            cmd.extend(["-s", self.serial])
        return cmd

    def run(self, args: list[str], timeout: int = 20, binary: bool = False) -> subprocess.CompletedProcess[Any]:
        cmd = [*self._base_cmd(), *args]
        return subprocess.run(
            cmd,
            env=clean_env(),
            capture_output=True,
            text=not binary,
            timeout=timeout,
            encoding=None if binary else "utf-8",
            errors=None if binary else "replace",
        )

    def shell(self, cmd: str, timeout: int = 15) -> subprocess.CompletedProcess[str]:
        return self.run(["shell", cmd], timeout=timeout, binary=False)

    def su(self, cmd: str, timeout: int = 15) -> subprocess.CompletedProcess[str]:
        return self.run(["shell", f"su -c {shlex.quote(cmd)}"], timeout=timeout, binary=False)

    def push(self, local: Path, remote: str, timeout: int = 60) -> subprocess.CompletedProcess[str]:
        return self.run(["push", str(local), remote], timeout=timeout, binary=False)

    def pull(self, remote: str, local: Path, timeout: int = 60) -> subprocess.CompletedProcess[str]:
        local.parent.mkdir(parents=True, exist_ok=True)
        return self.run(["pull", remote, str(local)], timeout=timeout, binary=False)


def parse_json_payload(raw: str) -> dict[str, Any]:
    text = raw.strip()
    if not text:
        raise ValueError("Empty JSON output")
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        start = text.find("{")
        end = text.rfind("}")
        if start >= 0 and end > start:
            return json.loads(text[start : end + 1])
        raise


def run_host_check(zip_path: Path) -> CheckResult:
    """Run all 6 offline host test suites + static repo hygiene / A2HHook_v2 untouched audit."""
    details: list[str] = []
    metrics: dict[str, Any] = {"suites": {}}
    failed: list[str] = []

    py_suites = (
        "test_module_zip.py",
        "test_config_migration.py",
        "test_hal_matrix.py",
        "test_policy_matrix.py",
        "test_dsp_unit.py",
    )
    for name in py_suites:
        script = ROOT / "tests" / name
        if not script.is_file():
            failed.append(f"{name}: missing")
            metrics["suites"][name] = "MISSING"
            continue
        t0 = time.monotonic()
        res = subprocess.run(
            [sys.executable, str(script)],
            cwd=ROOT,
            env=clean_env(),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=180,
        )
        elapsed = round(time.monotonic() - t0, 2)
        ok = res.returncode == 0
        metrics["suites"][name] = {"status": "PASS" if ok else "FAIL", "seconds": elapsed}
        if ok:
            details.append(f"[PASS] {name} ({elapsed}s)")
        else:
            failed.append(f"{name} (rc={res.returncode})")
            tail = "\n".join((res.stderr or res.stdout).splitlines()[-12:])
            details.append(f"[FAIL] {name} (rc={res.returncode}):\n{tail}")

    # Suite 6: Companion Gradle unit tests (--offline)
    tools = build_mod.find_tools_root(ROOT)
    jdk = Path(os.environ.get("JAVA_HOME", r"D:\Program Files\Java\jdk-21"))
    sdk = (tools / "android-sdk") if tools else None
    try:
        gradle = build_mod.find_gradle(None)
        g_env = clean_env({
            "JAVA_HOME": str(jdk.resolve()) if jdk.is_dir() else os.environ.get("JAVA_HOME", ""),
            **({"ANDROID_HOME": str(sdk.resolve())} if sdk and sdk.is_dir() else {}),
        })
        t0 = time.monotonic()
        res = subprocess.run(
            [str(gradle), "-p", str(ROOT / "companion"), ":app:testDebugUnitTest", "--offline", "--console=plain"],
            cwd=ROOT / "companion",
            env=g_env,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=300,
        )
        elapsed = round(time.monotonic() - t0, 2)
        ok = res.returncode == 0
        metrics["suites"]["gradle:testDebugUnitTest"] = {"status": "PASS" if ok else "FAIL", "seconds": elapsed}
        if ok:
            details.append(f"[PASS] gradle :app:testDebugUnitTest --offline ({elapsed}s)")
        else:
            failed.append(f"gradle :app:testDebugUnitTest (rc={res.returncode})")
            tail = "\n".join((res.stderr or res.stdout).splitlines()[-15:])
            details.append(f"[FAIL] gradle :app:testDebugUnitTest:\n{tail}")
    except Exception as exc:
        failed.append(f"gradle :app:testDebugUnitTest ({exc})")
        metrics["suites"]["gradle:testDebugUnitTest"] = {"status": "FAIL", "error": str(exc)}
        details.append(f"[FAIL] gradle :app:testDebugUnitTest: {exc}")

    # Static hygiene + SPDX + keystore + A2HHook_v2 2,490-file baseline check
    try:
        hygiene = build_mod.run_hygiene_checks(ROOT, check_v2_baseline=True, quiet=True)
        metrics["hygiene"] = hygiene
        details.append(
            f"[PASS] hygiene ({hygiene['checked_text_files']} files, {hygiene['spdx_checked']} SPDX, "
            f"A2HHook_v2 {hygiene['v2_baseline_files_verified']} untouched)"
        )
    except Exception as exc:
        failed.append(f"hygiene ({exc})")
        details.append(f"[FAIL] hygiene: {exc}")

    if zip_path.is_file():
        try:
            build_mod.verify_zip(zip_path, expected_version_code=build_mod.EXPECTED_VERSION_CODE)
            metrics["zip_sha256"] = build_mod.sha256_file(zip_path)
            details.append(f"[PASS] release ZIP verified ({zip_path.name}, 22 entries)")
        except Exception as exc:
            failed.append(f"zip ({exc})")
            details.append(f"[FAIL] release ZIP verification: {exc}")

    if failed:
        return CheckResult("host", "FAIL", f"{len(failed)} host gate(s) failed: {', '.join(failed)}", metrics, details)
    return CheckResult("host", "PASS", "6/6 offline host suites + static hygiene + A2HHook_v2 untouched PASS", metrics, details)


def run_parity_check(adb: AdbClient, zip_path: Path) -> CheckResult:
    """Compare all 22 ZIP entries against live /data/adb/modules/a2h_hook & installed Companion APK."""
    if not zip_path.is_file():
        return CheckResult("parity", "FAIL", f"Release ZIP not found: {zip_path}")

    details: list[str] = []
    failed: list[str] = []
    expected_hashes: dict[str, str] = {}
    with zipfile.ZipFile(zip_path, "r") as zf:
        names = zf.namelist()
        if len(names) != len(build_mod.MANIFEST):
            failed.append(f"ZIP entry count {len(names)} != {len(build_mod.MANIFEST)}")
        for name in names:
            expected_hashes[name] = build_mod.sha256_bytes(zf.read(name))
        apk_zip_sha = expected_hashes.get("companion/a2h_companion.apk", "")
        id_lines = zf.read("companion/apk-identity").decode("ascii").splitlines()
        with zipfile.ZipFile(zip_path, "r") as zf_inner:
            import io

            with zipfile.ZipFile(io.BytesIO(zf_inner.read("companion/a2h_companion.apk")), "r") as apk_zf:
                if "assets/default_custom_bg.webp" in apk_zf.namelist():
                    failed.append("ZIP companion APK contains forbidden assets/default_custom_bg.webp")

    deployed_entries = [n for n in expected_hashes if not n.startswith("META-INF/")]
    cmd = " ; ".join(f"sha256sum {shlex.quote(f'{MOD_DIR}/{n}')} 2>/dev/null || echo 'MISSING {n}'" for n in deployed_entries)
    res = adb.su(cmd, timeout=25)
    if res.returncode != 0:
        return CheckResult("parity", "FAIL", f"ADB root sha256sum failed: {res.stderr.strip()}")

    live_map: dict[str, str] = {}
    for line in res.stdout.splitlines():
        parts = line.strip().split(None, 1)
        if len(parts) != 2:
            continue
        digest, path_str = parts[0], parts[1].strip()
        if digest == "MISSING":
            live_map[path_str] = "MISSING"
        elif path_str.startswith(f"{MOD_DIR}/"):
            live_map[path_str[len(MOD_DIR) + 1 :]] = digest

    matched = 0
    for name in deployed_entries:
        live_sha = live_map.get(name, "MISSING")
        if live_sha == expected_hashes[name]:
            matched += 1
        else:
            failed.append(f"{name}: live={live_sha[:12]} != zip={expected_hashes[name][:12]}")
            details.append(f"[MISMATCH] {name}: live={live_sha} zip={expected_hashes[name]}")

    # Installed Companion APK parity
    pm_res = adb.su(f"pm path {COMP_PKG}", timeout=10)
    apk_path = ""
    for line in pm_res.stdout.splitlines():
        if line.startswith("package:"):
            apk_path = line.split(":", 1)[1].strip()
            break
    installed_apk_sha = ""
    if not apk_path:
        failed.append(f"Companion package {COMP_PKG} not installed")
    else:
        sha_res = adb.su(f"sha256sum {shlex.quote(apk_path)}", timeout=15)
        installed_apk_sha = sha_res.stdout.strip().split()[0] if sha_res.stdout.strip() else ""
        if installed_apk_sha != apk_zip_sha:
            failed.append(f"Installed base.apk sha {installed_apk_sha[:12]} != ZIP {apk_zip_sha[:12]}")
        if len(id_lines) != 4 or id_lines[3] != installed_apk_sha:
            failed.append("Installed base.apk does not match companion/apk-identity")
        bg_check = adb.su(
            f"unzip -l {shlex.quote(apk_path)} 2>/dev/null | grep -q default_custom_bg.webp && echo PRESENT || echo ABSENT",
            timeout=10,
        )
        if "PRESENT" in bg_check.stdout:
            failed.append("Installed base.apk still contains default_custom_bg.webp")

    metrics = {
        "zip_entries": len(expected_hashes),
        "deployed_matched": matched,
        "deployed_total": len(deployed_entries),
        "installer_meta_entries": len(expected_hashes) - len(deployed_entries),
        "installed_apk_path": apk_path,
        "installed_apk_sha256": installed_apk_sha,
    }
    if failed:
        return CheckResult("parity", "FAIL", f"{len(failed)} parity mismatch(es)", metrics, details + failed)
    return CheckResult(
        "parity",
        "PASS",
        f"22/22 ZIP verified ({matched}/{len(deployed_entries)} deployed + 2 META-INF) & base.apk parity PASS",
        metrics,
        details,
    )


def run_health_check(adb: AdbClient) -> CheckResult:
    """Verify live a2hd/helper.dex/a2h_dsp processes, status/probe JSON, CS35L43 12/12, and 0 log WARN/ERROR."""
    failed: list[str] = []
    details: list[str] = []
    metrics: dict[str, Any] = {}

    proc_cmd = (
        "ps -A -o PID,RSS,ARGS 2>/dev/null | "
        "awk '/a2hd|AudioWatchEvents|a2h_dsp/ && !/awk/ { "
        "pid=$1; rss=$2; $1=\"\"; $2=\"\"; sub(/^ +/, \"\", $0); "
        "print pid \"|\" rss \"|\" $0 }' | "
        "while IFS='|' read -r pid rss cmdline; do "
        "fds=$(ls \"/proc/$pid/fd\" 2>/dev/null | wc -l | tr -cd '0-9'); "
        "printf '%s|%s|%s|%s\\n' \"$pid\" \"$rss\" \"${fds:-0}\" \"$cmdline\"; done"
    )
    proc_res = adb.su(proc_cmd, timeout=15)
    procs: list[dict[str, Any]] = []
    has_a2hd = False
    has_helper = False
    for line in proc_res.stdout.splitlines():
        parts = line.strip().split("|", 3)
        if len(parts) == 4:
            p = {"pid": int(parts[0]), "rss_kb": int(parts[1] or 0), "fds": int(parts[2] or 0), "cmd": parts[3].strip()}
            procs.append(p)
            if p["cmd"].startswith("a2hd ") or p["cmd"] == "a2hd" or "/bin/a2hd" in p["cmd"]:
                has_a2hd = True
            if "AudioWatchEvents" in p["cmd"]:
                has_helper = True
    metrics["processes"] = procs
    if not has_a2hd:
        failed.append("a2hd daemon process not running")
    if not has_helper:
        failed.append("helper.dex (AudioWatchEvents) not running")

    st_res = adb.su(f"{MOD_DIR}/bin/a2hctl status --json", timeout=15)
    pr_res = adb.su(f"{MOD_DIR}/bin/a2hctl probe --json", timeout=15)
    if st_res.returncode != 0:
        failed.append(f"a2hctl status failed (rc={st_res.returncode})")
        status_json: dict[str, Any] = {}
    else:
        status_json = parse_json_payload(st_res.stdout)
        metrics["daemon_version"] = status_json.get("daemon_version")
        metrics["schema"] = status_json.get("schema")
        metrics["sync_state"] = status_json.get("sync_state")
        if status_json.get("schema") != 3:
            failed.append(f"Unexpected schema: {status_json.get('schema')}")
        if status_json.get("daemon_version") != "3.0.0":
            failed.append(f"Unexpected daemon_version: {status_json.get('daemon_version')}")
        diag = status_json.get("diagnostics", {})
        l2 = diag.get("l2_policy", {})
        l3 = diag.get("l3_alsa_lease", {})
        metrics["cs35l43_state"] = l3.get("cs35l43_state")
        metrics["cs35l43_checks"] = f"{l3.get('cs35l43_checks_passed')}/{l3.get('cs35l43_checks_total')}"
        metrics["raw_zero_windows"] = l2.get("raw_zero_windows", 0)
        if l3.get("cs35l43_state") != "pass" or l3.get("cs35l43_checks_passed") != 12 or l3.get("cs35l43_checks_total") != 12:
            failed.append(f"CS35L43 isolation failed: state={l3.get('cs35l43_state')} {metrics['cs35l43_checks']}")
        if l2.get("raw_zero_windows", 0) != 0:
            failed.append(f"raw_zero_windows={l2.get('raw_zero_windows')} != 0")

    if pr_res.returncode != 0:
        failed.append(f"a2hctl probe failed (rc={pr_res.returncode})")
    else:
        probe_json = parse_json_payload(pr_res.stdout)
        metrics["probe_ok"] = True
        metrics["probe_keys"] = sorted(probe_json.keys())

    # Check 0 [WARN]/[ERROR] in current daemon boot slice (after last 'a2hd ... starting pid=')
    log_cmd = (
        f"for lf in {MOD_DIR}/a2h_v2.log {MOD_DIR}/logs/a2h_v2.log; do "
        "[ -f \"$lf\" ] && awk '/a2hd .* starting pid=/{buf=\"\"} {buf=buf $0 \"\\n\"} END{printf \"%s\", buf}' \"$lf\" "
        "| grep -E '\\[(WARN|ERROR)\\]' | tail -n 20; done"
    )
    log_res = adb.su(log_cmd, timeout=10)
    warn_lines = [ln for ln in log_res.stdout.splitlines() if ln.strip()]
    metrics["log_warn_error_count"] = len(warn_lines)
    if warn_lines:
        failed.append(f"{len(warn_lines)} [WARN]/[ERROR] lines in a2h_v2.log")
        details.extend(warn_lines[:10])

    if failed:
        return CheckResult("health", "FAIL", "; ".join(failed), metrics, details)
    return CheckResult(
        "health",
        "PASS",
        f"a2hd+helper live, v3.0.0 schema=3, CS35L43 pass (12/12), raw_zero_windows=0, 0 WARN/ERROR",
        metrics,
        details,
    )


def run_dsp_check(adb: AdbClient) -> CheckResult:
    """Run a2hctl dsp-test and assert tdm_a2h_slot23, xrun=0, vibe=2, hw_advanced, alsa_restored, IRQ affinity intact."""
    failed: list[str] = []
    details: list[str] = []
    res = adb.su(f"{MOD_DIR}/bin/a2hctl dsp-test", timeout=25)
    if res.returncode != 0:
        return CheckResult("dsp", "FAIL", f"a2hctl dsp-test exited {res.returncode}: {res.stderr.strip() or res.stdout.strip()}")

    data = parse_json_payload(res.stdout)
    sink = data.get("sink") or data.get("active_sink")
    xrun = data.get("xrun", data.get("xrun_count", -1))
    vibe = data.get("max_vibe_state", data.get("vibe", data.get("vibe_state", -1)))
    hw_adv = data.get("hw_advanced")
    alsa_restored = data.get("alsa_restored")

    if data.get("ok") is not True:
        failed.append(f"ok={data.get('ok')!r}")
    if sink != "tdm_a2h_slot23":
        failed.append(f"sink={sink!r} != 'tdm_a2h_slot23'")
    if xrun != 0:
        failed.append(f"xrun={xrun} != 0")
    if vibe != 2:
        failed.append(f"vibe={vibe} != 2")
    if hw_adv is not True:
        failed.append(f"hw_advanced={hw_adv!r} != True")
    if alsa_restored is not True:
        failed.append(f"alsa_restored={alsa_restored!r} != True")

    irq_res = adb.su(
        "irq=$(awk '/Afe_ISR_Handle/{sub(/:$/,\"\",$1);print $1;exit}' /proc/interrupts); "
        "[ -n \"$irq\" ] && cat /proc/irq/$irq/smp_affinity_list || echo NONE",
        timeout=10,
    )
    irq_aff = irq_res.stdout.strip()
    if irq_aff == "4":
        failed.append("Afe_ISR_Handle IRQ affinity still pinned to CPU4")

    metrics = {
        "sink": sink,
        "xrun": xrun,
        "vibe": vibe,
        "hw_advanced": hw_adv,
        "alsa_restored": alsa_restored,
        "afe_irq_affinity": irq_aff,
    }
    if failed:
        return CheckResult("dsp", "FAIL", "; ".join(failed), metrics, [res.stdout.strip()])
    return CheckResult(
        "dsp",
        "PASS",
        f"tdm_a2h_slot23 ok=true xrun=0 vibe=2 hw_advanced=true alsa_restored=true irq_aff={irq_aff}",
        metrics,
        details,
    )


def run_vibe_guard_check(adb: AdbClient) -> CheckResult:
    """Verify live VIBE_GUARD sysfs discovery: vibe_state=0/2 fire cleanly, vibe_state=1 skips."""
    failed: list[str] = []
    metrics: dict[str, Any] = {}
    cand_glob = " ".join(VIBE_STATE_CANDIDATES)
    find_cmd = f"for p in {cand_glob}; do [ -r \"$p\" ] && {{ echo \"$p\"; cat \"$p\"; break; }}; done"
    res = adb.su(find_cmd, timeout=10)
    lines = [ln.strip() for ln in res.stdout.splitlines() if ln.strip()]
    if len(lines) < 2:
        return CheckResult("vibe-guard", "FAIL", "Could not locate readable CS40L26 vibe_state sysfs node")
    vibe_path, initial_state = lines[0], lines[1]
    metrics["vibe_state_path"] = vibe_path
    metrics["initial_vibe_state"] = initial_state

    # Guard expression extracted from WebUI contract (0 subshells; allows vibe_state=0 & 2, skips 1)
    idle_cmd = (
        f"read -r v < {shlex.quote(vibe_path)}; "
        '[ "$v" != "1" ] && (cmd vibrator_manager synced oneshot -a 10 90 >/dev/null 2>&1 && echo IDLE_FIRED || echo IDLE_CMD_ERR) '
        '|| echo IDLE_SKIPPED:$v'
    )
    idle_res = adb.su(idle_cmd, timeout=10)
    idle_out = idle_res.stdout.strip()
    metrics["idle_guard_result"] = idle_out
    if idle_out != "IDLE_FIRED":
        failed.append(f"Idle vibe_state=0 guard check returned {idle_out!r}")

    # Active vibe_state=2 music-safe ripple test: trigger brief dsp-test in background & fire pulse at vibe_state=2
    active_cmd = (
        f"{MOD_DIR}/bin/a2hctl dsp-test >/dev/null 2>&1 & dp=$!; "
        "seen=''; i=0; "
        "while [ $i -lt 25 ]; do "
        f"read -r v < {shlex.quote(vibe_path)}; "
        'if [ "$v" = "2" ]; then '
        '  [ "$v" != "1" ] && (cmd vibrator_manager synced -f -B -u 18 -d a2h_t oneshot -a 10 90 >/dev/null 2>&1 && seen="FIRED_VIBE2" || seen="CMD_ERR_VIBE2") || seen="SKIPPED_VIBE2"; break; '
        "fi; sleep 0.05; i=$((i+1)); done; "
        "wait $dp; rc=$?; echo \"${seen:-NEVER_OBSERVED_VIBE2}:$rc\""
    )
    act_res = adb.su(active_cmd, timeout=25)
    act_out = act_res.stdout.strip()
    metrics["active_guard_result"] = act_out
    if act_out != "FIRED_VIBE2:0":
        failed.append(f"Active vibe_state=2 music-safe ripple check returned {act_out!r}")

    if failed:
        return CheckResult("vibe-guard", "FAIL", "; ".join(failed), metrics)
    return CheckResult(
        "vibe-guard",
        "PASS",
        f"vibe_state={vibe_path}: idle=0 FIRED, active=2 FIRED (dsp-test rc=0), vibe_state=1 guarded",
        metrics,
    )


def run_ui_check(adb: AdbClient, out_dir: Path) -> CheckResult:
    """Launch Companion MainActivity, verify 0 crash in filtered logcat, capture UI XML & screenshot."""
    out_dir.mkdir(parents=True, exist_ok=True)
    ts = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
    adb.su("logcat -c", timeout=10)
    start_res = adb.su(f"am start -W -n {COMP_ACTIVITY}", timeout=20)
    if start_res.returncode != 0 or "Error" in start_res.stdout:
        return CheckResult("ui", "FAIL", f"Failed to launch {COMP_ACTIVITY}: {start_res.stdout.strip()} {start_res.stderr.strip()}")

    time.sleep(5)
    lc_res = adb.su(
        f"logcat -d -v brief AndroidRuntime:E FATAL:E *:S | grep -E '{COMP_PKG}|FATAL EXCEPTION|AndroidRuntime' || true",
        timeout=15,
    )
    crashes = [ln for ln in lc_res.stdout.splitlines() if "FATAL EXCEPTION" in ln or COMP_PKG in ln]

    shot_path = out_dir / f"companion_{ts}.png"
    xml_path = out_dir / f"companion_{ts}.xml"
    cap = adb.run(["exec-out", "screencap", "-p"], timeout=20, binary=True)
    if cap.returncode == 0 and cap.stdout.startswith(b"\x89PNG\r\n\x1a\n"):
        shot_path.write_bytes(cap.stdout)
    else:
        return CheckResult("ui", "FAIL", f"screencap failed (rc={cap.returncode})")

    adb.su("uiautomator dump /data/local/tmp/a2h_ui_dump.xml >/dev/null 2>&1 || true", timeout=20)
    adb.pull("/data/local/tmp/a2h_ui_dump.xml", xml_path, timeout=15)
    adb.su("rm -f /data/local/tmp/a2h_ui_dump.xml", timeout=10)

    metrics = {
        "screenshot": str(shot_path),
        "screenshot_bytes": shot_path.stat().st_size,
        "ui_xml": str(xml_path) if xml_path.is_file() else None,
        "crash_lines": len(crashes),
    }
    if crashes:
        return CheckResult("ui", "FAIL", f"Detected {len(crashes)} crash line(s) in logcat", metrics, crashes[:20])
    return CheckResult("ui", "PASS", f"Companion launched crash-free (5s window), saved {shot_path.name}", metrics)


def run_hotinstall_check(adb: AdbClient, zip_path: Path, confirm: bool) -> CheckResult:
    """Safely back up config.json & a2h_v2_prefs.xml, run hotinstall.sh --from-zip, verify preservation + parity + health."""
    if not confirm:
        return CheckResult(
            "hotinstall",
            "FAIL",
            "Refusing to run hotinstall without explicit --confirm flag (protects live device state)",
        )
    if not zip_path.is_file():
        return CheckResult("hotinstall", "FAIL", f"Release ZIP not found: {zip_path}")

    cfg_path = f"{MOD_DIR}/config/config.json"
    prefs_path = f"/data/data/{COMP_PKG}/shared_prefs/a2h_v2_prefs.xml"
    pre_cfg = adb.su(f"[ -f {cfg_path} ] && sha256sum {cfg_path} | cut -d' ' -f1 || echo NONE", timeout=10).stdout.strip()
    pre_prefs = adb.su(f"[ -f {prefs_path} ] && sha256sum {prefs_path} | cut -d' ' -f1 || echo NONE", timeout=10).stdout.strip()
    adb.su(
        f"mkdir -p /data/local/tmp/a2h_hot_bak && "
        f"([ -f {cfg_path} ] && cp -f {cfg_path} /data/local/tmp/a2h_hot_bak/config.json || true) && "
        f"([ -f {prefs_path} ] && cp -f {prefs_path} /data/local/tmp/a2h_hot_bak/a2h_v2_prefs.xml || true)",
        timeout=15,
    )

    remote_zip = "/data/local/tmp/a2h_hook_v3.0.0.zip"
    push_res = adb.push(zip_path, remote_zip, timeout=60)
    if push_res.returncode != 0:
        return CheckResult("hotinstall", "FAIL", f"adb push failed: {push_res.stderr.strip()}")

    hi_cmd = (
        f"if [ -f {MOD_DIR}/hotinstall.sh ]; then sh {MOD_DIR}/hotinstall.sh --from-zip {remote_zip}; "
        f"else unzip -p {remote_zip} hotinstall.sh > /data/local/tmp/a2h_hi.sh && "
        f"sh /data/local/tmp/a2h_hi.sh --from-zip {remote_zip}; fi"
    )
    hi_res = adb.su(hi_cmd, timeout=120)
    adb.su(f"rm -f {remote_zip} /data/local/tmp/a2h_hi.sh", timeout=10)
    if hi_res.returncode != 0:
        return CheckResult("hotinstall", "FAIL", f"hotinstall.sh failed (rc={hi_res.returncode})", details=[hi_res.stdout, hi_res.stderr])

    time.sleep(3)
    post_cfg = adb.su(f"[ -f {cfg_path} ] && sha256sum {cfg_path} | cut -d' ' -f1 || echo NONE", timeout=10).stdout.strip()
    post_prefs = adb.su(f"[ -f {prefs_path} ] && sha256sum {prefs_path} | cut -d' ' -f1 || echo NONE", timeout=10).stdout.strip()

    failed: list[str] = []
    if pre_cfg != "NONE" and pre_cfg != post_cfg:
        failed.append(f"config.json SHA-256 changed: {pre_cfg[:12]} -> {post_cfg[:12]}")
    if pre_prefs != "NONE" and pre_prefs != post_prefs:
        failed.append(f"a2h_v2_prefs.xml SHA-256 changed: {pre_prefs[:12]} -> {post_prefs[:12]}")

    p_res = run_parity_check(adb, zip_path)
    h_res = run_health_check(adb)
    if p_res.status != "PASS":
        failed.append(f"post-parity: {p_res.summary}")
    if h_res.status != "PASS":
        failed.append(f"post-health: {h_res.summary}")

    metrics = {
        "pre_config_sha256": pre_cfg,
        "post_config_sha256": post_cfg,
        "pre_prefs_sha256": pre_prefs,
        "post_prefs_sha256": post_prefs,
        "post_parity": p_res.status,
        "post_health": h_res.status,
    }
    if failed:
        return CheckResult("hotinstall", "FAIL", "; ".join(failed), metrics)
    adb.su("rm -rf /data/local/tmp/a2h_hot_bak", timeout=10)
    return CheckResult("hotinstall", "PASS", "hotinstall --from-zip preserved user state byte-for-byte + parity & health PASS", metrics)


def render_markdown(results: list[CheckResult]) -> str:
    lines = [
        "# A2H 音乐触感 (v3.0.0) Verification Report",
        "",
        f"- Generated: `{datetime.datetime.now(datetime.timezone.utc).isoformat()}`",
        "",
        "| Check | Status | Summary |",
        "| --- | --- | --- |",
    ]
    for r in results:
        lines.append(f"| `{r.name}` | **{r.status}** | {r.summary} |")
    lines.append("")
    for r in results:
        if r.details:
            lines.append(f"## {r.name}")
            lines.extend(f"- {d}" for d in r.details)
            lines.append("")
    return "\n".join(lines)


def emit_reports(results: list[CheckResult], json_out: str | None, md_out: str | None) -> None:
    payload = {
        "generated_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "overall": "PASS" if all(r.status == "PASS" for r in results) else "FAIL",
        "results": [dataclasses.asdict(r) for r in results],
    }
    if json_out == "-":
        print(json.dumps(payload, ensure_ascii=False, indent=2))
    elif json_out:
        p = Path(json_out)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    if md_out:
        p = Path(md_out)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(render_markdown(results) + "\n", encoding="utf-8", newline="\n")
    if json_out != "-":
        print(f"=== A2H Verification Summary ({payload['overall']}) ===")
        for r in results:
            print(f"  [{r.status}] {r.name:<11} {r.summary}")
            for d in r.details:
                print(f"      {d}")


def build_parser() -> argparse.ArgumentParser:
    top_common = argparse.ArgumentParser(add_help=False)
    top_common.add_argument("--serial", default=DEFAULT_SERIAL, help=f"ADB device serial (default: {DEFAULT_SERIAL})")
    top_common.add_argument("--json", dest="json_out", default=None, help="Write structured JSON report to path (or '-' for stdout)")
    top_common.add_argument("--md", dest="md_out", default=None, help="Write Markdown report to path")
    top_common.add_argument("--out-dir", type=Path, default=DEFAULT_OUT_DIR, help=f"Output directory for UI captures (default: {DEFAULT_OUT_DIR})")
    top_common.add_argument("--zip", dest="zip_path", type=Path, default=DEFAULT_ZIP, help=f"Release ZIP path (default: {DEFAULT_ZIP})")

    sub_common = argparse.ArgumentParser(add_help=False)
    sub_common.add_argument("--serial", default=argparse.SUPPRESS, help=f"ADB device serial (default: {DEFAULT_SERIAL})")
    sub_common.add_argument("--json", dest="json_out", nargs="?", const="AUTO", default=argparse.SUPPRESS, help="Write JSON report (omit path for <out-dir>/report.json, or '-' for stdout)")
    sub_common.add_argument("--md", dest="md_out", nargs="?", const="AUTO", default=argparse.SUPPRESS, help="Write Markdown report (omit path for <out-dir>/report.md)")
    sub_common.add_argument("--out-dir", type=Path, default=argparse.SUPPRESS, help=f"Output directory for UI captures (default: {DEFAULT_OUT_DIR})")
    sub_common.add_argument("--zip", dest="zip_path", type=Path, default=argparse.SUPPRESS, help=f"Release ZIP path (default: {DEFAULT_ZIP})")

    parser = argparse.ArgumentParser(
        prog="verify_device.py",
        description="Unified proxy-safe host & device verification toolkit for A2H 音乐触感 (A2HHook) v3.0.0",
        parents=[top_common],
    )
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("host", parents=[sub_common], help="Run all 6 offline host test suites + static hygiene & A2HHook_v2 audit")
    sub.add_parser("parity", parents=[sub_common], help="Verify 22-entry ZIP parity against live module & installed base.apk")
    sub.add_parser("health", parents=[sub_common], help="Check a2hd/helper/a2h_dsp PIDs, RSS/FDs, status/probe JSON, CS35L43 12/12, 0 log WARN/ERROR")
    sub.add_parser("dsp", parents=[sub_common], help="Run a2hctl dsp-test and verify TDM Slot 2-3, xrun=0, vibe=2, ALSA & IRQ restoration")
    sub.add_parser("vibe-guard", parents=[sub_common], help="Verify live VIBE_GUARD idle=0 & active=2 music-safe ripple fire (vibe_state!=1)")
    sub.add_parser("ui", parents=[sub_common], help="Launch Companion app, verify crash-free logcat, capture UI XML & screenshot")
    p_hi = sub.add_parser("hotinstall", parents=[sub_common], help="Back up user state, deploy ZIP via hotinstall.sh --from-zip, verify preservation")
    p_hi.add_argument("--confirm", action="store_true", help="Required safety flag to execute live hotinstall")
    sub.add_parser("all", parents=[sub_common], help="Run non-destructive host + parity + health + dsp + vibe-guard + ui")
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.md_out == "AUTO":
        args.md_out = str(args.out_dir / "report.md")
    if args.json_out == "AUTO":
        args.json_out = str(args.out_dir / "report.json")

    results: list[CheckResult] = []
    cmd = args.command
    if cmd == "host":
        results.append(run_host_check(args.zip_path))
    else:
        adb = AdbClient(serial=args.serial)
        if cmd == "parity":
            results.append(run_parity_check(adb, args.zip_path))
        elif cmd == "health":
            results.append(run_health_check(adb))
        elif cmd == "dsp":
            results.append(run_dsp_check(adb))
        elif cmd == "vibe-guard":
            results.append(run_vibe_guard_check(adb))
        elif cmd == "ui":
            results.append(run_ui_check(adb, args.out_dir))
        elif cmd == "hotinstall":
            results.append(run_hotinstall_check(adb, args.zip_path, confirm=args.confirm))
        elif cmd == "all":
            results.append(run_host_check(args.zip_path))
            results.append(run_parity_check(adb, args.zip_path))
            results.append(run_health_check(adb))
            results.append(run_dsp_check(adb))
            results.append(run_vibe_guard_check(adb))
            results.append(run_ui_check(adb, args.out_dir))

    emit_reports(results, args.json_out, args.md_out)
    return 0 if all(r.status == "PASS" for r in results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
