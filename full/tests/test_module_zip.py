#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Module scripts, zero-Full branding, WebUI CSP/XSS/dual-layer persistence/ripple/palette/license/runtime tests, deterministic ZIP, 16KB ELF, APK cert, and A2HHook_v2 baseline integrity tests."""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from html.parser import HTMLParser
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))
import _common  # noqa: E402

ROOT = _common.ROOT
WORKSPACE = _common.WORKSPACE
if str(ROOT / "scripts") not in sys.path:
    sys.path.insert(0, str(ROOT / "scripts"))
import build as build_mod  # noqa: E402

MODULE_DIR = ROOT / "module"
WEBUI_PATH = ROOT / "webroot" / "index.html"
ROLLBACK_PATH = ROOT / "scripts" / "ROLLBACK.sh"
MODULE_SHELL_SCRIPTS = (
    "customize.sh",
    "post-fs-data.sh",
    "service.sh",
    "action.sh",
    "uninstall.sh",
    "hotinstall.sh",
)
FORBIDDEN_LEGACY = ("OS2.0.203.0", "lite-identity.sha256", "commit-v5", "a2h_config_io", "A2HGameTileService")
KEYSTORE_PATH = WORKSPACE / ".tools" / "a2h-signing" / "a2h-companion.jks"
KEYSTORE_SHA256 = "a611a369d0ba83fe0aa2d7c01483893e6a356e839dff736d27770385f4f2e638"
KEYSTORE_SIZE = 3526
V2_LEDGER_PATH = ROOT / ".work" / "v2_baseline_sha256.txt"
V2_ROOT = WORKSPACE / "A2HHook_v2"

VOID_ELEMENTS = frozenset({
    "area", "base", "br", "col", "embed", "hr", "img", "input",
    "link", "meta", "param", "source", "track", "wbr",
})


class HtmlStructureChecker(HTMLParser):
    """Verify balanced HTML tags, detect external URLs, and extract inline <script> blocks."""

    def __init__(self) -> None:
        super().__init__(convert_charrefs=False)
        self.stack: list[str] = []
        self.errors: list[str] = []
        self.scripts: list[str] = []
        self.external_resources: list[str] = []
        self._in_script = False
        self._buf: list[str] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        t = tag.lower()
        attr_map = {k.lower(): (v or "") for k, v in attrs}
        if t in ("script", "img", "iframe", "audio", "video", "source", "embed") and re.match(r"^https?://", attr_map.get("src", ""), re.I):
            self.external_resources.append(f"<{t} src={attr_map['src']}>")
        if t == "link" and re.match(r"^https?://", attr_map.get("href", ""), re.I):
            self.external_resources.append(f"<link href={attr_map['href']}>")
        if t == "script":
            self._in_script = True
            self._buf = []
        if t not in VOID_ELEMENTS:
            self.stack.append(t)

    def handle_startendtag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        t = tag.lower()
        attr_map = {k.lower(): (v or "") for k, v in attrs}
        if t in ("img", "script") and re.match(r"^https?://", attr_map.get("src", ""), re.I):
            self.external_resources.append(f"<{t} src={attr_map['src']}>")

    def handle_endtag(self, tag: str) -> None:
        t = tag.lower()
        if t in VOID_ELEMENTS:
            return
        if t == "script" and self._in_script:
            self._in_script = False
            self.scripts.append("".join(self._buf))
            self._buf = []
        if not self.stack or self.stack[-1] != t:
            self.errors.append(f"Mismatched closing tag </{t}>; stack tail={self.stack[-3:]}")
        else:
            self.stack.pop()

    def handle_data(self, data: str) -> None:
        if self._in_script:
            self._buf.append(data)


class ModuleIntegrityTests(unittest.TestCase):
    def test_module_prop_locked_contract_and_zero_full_branding(self) -> None:
        prop_path = MODULE_DIR / "module.prop"
        raw = prop_path.read_bytes()
        self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), "module.prop must not have UTF-8 BOM")
        self.assertNotIn(b"\r", raw, "module.prop must be LF-only")
        props = build_mod.parse_module_prop(prop_path)
        self.assertEqual(props["id"], "a2h_hook")
        self.assertEqual(props["name"], "A2H 音乐触感")
        self.assertEqual(props["version"], "v3.0.0")
        self.assertEqual(props["versionCode"], "3000")
        self.assertEqual(props["author"], "bb_bomb")
        self.assertEqual(props["webui"], "webroot")
        self.assertEqual(props["webuiIcon"], "webui.png")
        self.assertEqual(props["build_id"], "3000-v3-hybrid-dsp")
        self.assertNotRegex(raw.decode("utf-8"), r"\bfull\b|-full", "Zero stray 'Full' branding allowed in module.prop")

    def test_no_system_or_vendor_overlay_dirs(self) -> None:
        self.assertFalse((MODULE_DIR / "system").exists(), "module/system overlay directory is forbidden")
        self.assertFalse((MODULE_DIR / "vendor").exists(), "module/vendor overlay directory is forbidden")

    def test_legal_meta_inf_lucide_dedup_and_icon_assets(self) -> None:
        self.assertEqual((MODULE_DIR / "META-INF/com/google/android/updater-script").read_bytes(), b"#MAGISK\n")
        ub = (MODULE_DIR / "META-INF/com/google/android/update-binary").read_bytes()
        self.assertNotIn(b"\r", ub)
        self.assertIn(b"install_module", ub)
        self.assertTrue((MODULE_DIR / "webui.png").read_bytes().startswith(b"\x89PNG\r\n\x1a\n"))
        for rel in ("LICENSE", "THIRD_PARTY_NOTICES.md", "licenses/Apache-2.0.txt", "licenses/MIT-MaterialKolor.txt", "licenses/Lucide.txt"):
            data = (MODULE_DIR / rel).read_bytes()
            self.assertFalse(data.startswith(b"\xef\xbb\xbf"), f"BOM in {rel}")
            self.assertNotIn(b"\r", data, f"CR in {rel}")
            data.decode("utf-8")

        lucide_bytes = (MODULE_DIR / "licenses/Lucide.txt").read_bytes()
        lucide = lucide_bytes.decode("utf-8")
        self.assertEqual(lucide.count("ISC License"), 1, "Lucide.txt must not duplicate ISC License block")
        self.assertEqual(lucide.count("The MIT License (MIT)"), 1, "Lucide.txt must not duplicate MIT License block")
        self.assertIn("be09619c1c1124ad09c19fc3e87ee3b939409bbd", lucide)
        self.assertIn("53fab88ff9d1b48f4704b5b5b560d6b4d560bf4c", lucide)
        self.assertIn("Cole Bemis", lucide)
        self.assertIn("airplay, alert-circle", lucide)
        m_feather = re.search(r"derived from the Feather project:\s*\n\s*\n([^\n]+)", lucide)
        self.assertIsNotNone(m_feather, "Lucide.txt missing Feather icon list paragraph")
        feather_icons = [x.strip() for x in m_feather.group(1).split(",") if x.strip()]
        self.assertEqual(len(feather_icons), 115, f"Expected exact 115 Feather icons in Lucide.txt, got {len(feather_icons)}")

        comp_assets = ROOT / "companion" / "app" / "src" / "main" / "assets"
        self.assertFalse(
            (comp_assets / "default_custom_bg.webp").exists(),
            "Removed built-in default wallpaper assets/default_custom_bg.webp must NOT exist",
        )
        for mod_rel, comp_name in (
            ("LICENSE", "LICENSE.txt"),
            ("licenses/Apache-2.0.txt", "Apache-2.0.txt"),
            ("licenses/MIT-MaterialKolor.txt", "MIT-MaterialKolor.txt"),
            ("licenses/Lucide.txt", "Lucide.txt"),
        ):
            comp_file = comp_assets / comp_name
            self.assertTrue(comp_file.is_file(), f"Companion missing synced license file: {comp_file}")
            self.assertEqual(
                (MODULE_DIR / mod_rel).read_bytes(),
                comp_file.read_bytes(),
                f"module/{mod_rel} must be byte-for-byte identical to companion/assets/{comp_name}",
            )

        mit_bytes = (MODULE_DIR / "licenses/MIT-MaterialKolor.txt").read_bytes()
        mit_txt = mit_bytes.decode("utf-8")
        for req in ("com.materialkolor:material-color-utilities-android:5.0.1", "Copyright (c) Jordon de Hoog", "MIT License", "Apache-2.0.txt"):
            self.assertIn(req, mit_txt, f"MIT-MaterialKolor.txt missing {req!r}")

        notices = (MODULE_DIR / "THIRD_PARTY_NOTICES.md").read_text(encoding="utf-8")
        self.assertNotRegex(notices, r"\bFull\b|-full", "Zero stray 'Full' branding allowed in THIRD_PARTY_NOTICES.md")
        self.assertNotRegex(notices, r"default_custom_bg|1708187102721", "Removed built-in wallpaper ref forbidden in THIRD_PARTY_NOTICES.md")
        for req in (
            "A2H 音乐触感", "Miuix", "0.9.4", "39c40f99",
            "MaterialKolor", "5.0.1", "MIT-MaterialKolor.txt", "Jordon de Hoog",
            "KernelSU", "10efe664", "MikuRay", "HatsuneMikuUwU/MikuRay",
            "Kyant0 / AndroidLiquidGlass", "Magisk", "update-binary", "topjohnwu/Magisk",
            "AndroidX Compose", "2026.09.00", "NavigationEvent", "Kotlin", "2.4.20", "Poko",
            "Lucide Icons", "115", "AOSP HapticGenerator", "CS40L26",
            "商标与测试依赖声明", "100% 纯开源", "JUnit", "EPL-1.0", "商标", "webui_prefs.json",
        ):
            self.assertIn(req, notices, f"THIRD_PARTY_NOTICES.md missing {req!r}")

        comp_notices_path = comp_assets / "THIRD_PARTY_NOTICES.txt"
        self.assertTrue(comp_notices_path.is_file(), f"Missing companion notices: {comp_notices_path}")
        comp_notices_raw = comp_notices_path.read_bytes()
        self.assertFalse(comp_notices_raw.startswith(b"\xef\xbb\xbf"), "BOM in companion THIRD_PARTY_NOTICES.txt")
        self.assertNotIn(b"\r", comp_notices_raw, "CR in companion THIRD_PARTY_NOTICES.txt")
        comp_notices = comp_notices_raw.decode("utf-8")
        self.assertNotRegex(comp_notices, r"\bFull\b|-full", "Zero stray 'Full' branding allowed in companion THIRD_PARTY_NOTICES.txt")
        self.assertNotRegex(comp_notices, r"default_custom_bg|1708187102721", "Removed built-in wallpaper ref forbidden in companion THIRD_PARTY_NOTICES.txt")
        for req in (
            "A2H 音乐触感", "Miuix", "MaterialKolor", "KernelSU", "MikuRay",
            "Kyant0 / AndroidLiquidGlass", "Magisk", "AndroidX Compose", "Kotlin",
            "Lucide Icons", "115", "AOSP HapticGenerator", "JUnit", "EPL-1.0", "商标",
        ):
            self.assertIn(req, comp_notices, f"companion THIRD_PARTY_NOTICES.txt missing {req!r}")

    def test_shell_scripts_hygiene_syntax_and_no_hash_func(self) -> None:
        sh_exe = _common.find_sh()
        self.assertIsNotNone(sh_exe, "POSIX sh binary required to run sh -n syntax checks")

        all_scripts: list[tuple[str, Path]] = [(n, MODULE_DIR / n) for n in MODULE_SHELL_SCRIPTS]
        all_scripts.append(("scripts/ROLLBACK.sh", ROLLBACK_PATH))

        for label, path in all_scripts:
            self.assertTrue(path.is_file(), f"Missing shell script: {path}")
            raw = path.read_bytes()
            self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), f"BOM in {label}")
            self.assertNotIn(b"\r", raw, f"CRLF/CR in {label}")
            text = raw.decode("utf-8")
            lines = text.splitlines()
            self.assertTrue(lines and lines[0] == "#!/system/bin/sh", f"{label} missing #!/system/bin/sh")
            self.assertIsNone(
                build_mod.HASH_FUNC_RE.search(text),
                f"Forbidden mksh builtin conflict function hash() found in {label}",
            )
            for forbidden in FORBIDDEN_LEGACY:
                self.assertNotIn(forbidden, text, f"Forbidden legacy token {forbidden!r} in {label}")
            res = subprocess.run([sh_exe, "-n", str(path)], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, f"sh -n failed for {label}: {res.stderr}")
            self.assertNotRegex(
                text,
                r"(?m)(?:^|[;&|]\s*)(?:svc\s+power\s+reboot|reboot)(?:\s|$)",
                f"Auto-reboot command forbidden in {label}",
            )
            # Zero visible "Full" in ui_print / echo / log_hi / log_rb user-facing messages
            for ln in lines:
                if re.search(r"^\s*(?:ui_print|echo|log_hi|log_rb)\s+", ln):
                    self.assertNotRegex(ln, r"\bFull\b|-full", f"Stray visible 'Full' in {label}: {ln}")

        cust = (MODULE_DIR / "customize.sh").read_text(encoding="utf-8")
        for marker in (
            "umask 022", build_mod.PINNED_CERT_SHA256, ".v2_backup", "config.v2.bak.json",
            "webui_prefs.json", '[ ! -L "$OLD_MOD/config/$f" ]',
            '[ ! -L "$MODDIR/config/webui_prefs.json" ] && chmod 0644',
            "--migrate-v2", "--migrate-v1", "chmod 0700", "helper.dex", "a2h_dsp",
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE", ".apk_sig_mismatch",
            "pm install --user 0 -r -S", "KSU_HAS_HOT_INSTALL", "hotinstall.sh",
        ):
            self.assertIn(marker, cust, f"customize.sh missing {marker!r}")
        self.assertNotIn("rm -rf /data/local/tmp/a2h_v2", cust, "customize.sh must NEVER delete live rollback.bin during staging")

        svc = (MODULE_DIR / "service.sh").read_text(encoding="utf-8")
        for marker in (
            "umask 022", '[ -f "$MODDIR/update" ]', "--version", "daemon_version",
            "a2h_dsp", "--daemon", "/data/local/tmp/a2h_v2", ".apk_sig_mismatch",
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE", "</dev/null >/dev/null 2>&1 &",
        ):
            self.assertIn(marker, svc, f"service.sh missing {marker!r}")

        pfd = (MODULE_DIR / "post-fs-data.sh").read_text(encoding="utf-8")
        for marker in ("umask 022", "sys.boot_completed", "/data/local/tmp/a2h_v2", "wrap.vendor.audio-hal-aidl"):
            self.assertIn(marker, pfd, f"post-fs-data.sh missing {marker!r}")

        uni = (MODULE_DIR / "uninstall.sh").read_text(encoding="utf-8")
        for marker in (
            "umask 022", "rollback", "shutdown", "a2h_dsp", "AudioWatchEvents",
            "/system_ext/bin/tinymix", "a2h_hook_v2_cleanup.sh", "io.github.bbbomb0.a2hhook",
        ):
            self.assertIn(marker, uni, f"uninstall.sh missing {marker!r}")

        act = (MODULE_DIR / "action.sh").read_text(encoding="utf-8")
        for marker in ("umask 022", "status --json", "toggle-mode", "reprobe", "update", "A2H 音乐触感 v3.0.0"):
            self.assertIn(marker, act, f"action.sh missing {marker!r}")

        hot = (MODULE_DIR / "hotinstall.sh").read_text(encoding="utf-8")
        for marker in (
            "umask 022", "webui_prefs.json", "a2h_dsp", "rollback", "shutdown",
            "--migrate-v2", ".v2_backup", "a2h_lite_backup",
        ):
            self.assertIn(marker, hot, f"hotinstall.sh missing {marker!r}")

        # Bug regression guard: Mode 2 MUST snapshot $LIVE_MOD/config/ BEFORE executing a2hctl rollback!
        idx_cfg_copy = hot.find('cp -f "$LIVE_MOD/config/$f" "$SRC_DIR/config/$f"')
        idx_rollback = hot.find('"$LIVE_MOD/bin/a2hctl" rollback')
        idx_shutdown = hot.find('"$LIVE_MOD/bin/a2hctl" shutdown')
        idx_log_copy = hot.find('cp -f "$LIVE_MOD/a2h_v2.log" "$SRC_DIR/a2h_v2.log"')
        self.assertGreater(idx_cfg_copy, 0, "hotinstall.sh missing config snapshot copy")
        self.assertGreater(idx_rollback, idx_cfg_copy, "hotinstall.sh MUST copy LIVE_MOD/config BEFORE a2hctl rollback!")
        self.assertEqual(hot.count('cp -f "$LIVE_MOD/config/$f" "$SRC_DIR/config/$f"'), 1, "hotinstall.sh must not overwrite snapshotted config after rollback")
        self.assertGreater(idx_log_copy, idx_shutdown, "hotinstall.sh should copy a2h_v2.log after shutdown")

        # Behavioral POSIX sh execution of hotinstall.sh Mode 2 with a mock a2hctl that clobbers config.json on rollback
        with tempfile.TemporaryDirectory(prefix="a2h-hotinstall-sim-") as td:
            td_p = Path(td)
            live = td_p / "live_mod"
            staged = td_p / "staged_mod"
            bak = td_p / "bak"
            run_d = td_p / "run"
            stash_base = td_p / "stash"
            (live / "bin").mkdir(parents=True)
            (live / "config" / ".v2_backup").mkdir(parents=True)
            (live / "config" / ".v1_backup").mkdir(parents=True)
            (staged / "bin").mkdir(parents=True)
            (staged / "webroot").mkdir(parents=True)
            (staged / "companion").mkdir(parents=True)
            (staged / "licenses").mkdir(parents=True)

            orig_cfg = '{"schema":3,"revision":361,"mode":"whitelist","whitelist":[{"package":"com.kugou.android.lite","enabled":true}]}\n'
            orig_prefs = '{"schema":1,"showDiagnostics":true,"rippleFps":120,"monet":true}\n'
            (live / "module.prop").write_text("id=a2h_hook\nversionCode=3000\n", encoding="utf-8", newline="\n")
            (live / "config" / "config.json").write_text(orig_cfg, encoding="utf-8", newline="\n")
            (live / "config" / "webui_prefs.json").write_text(orig_prefs, encoding="utf-8", newline="\n")
            (live / "config" / ".v2_backup" / "config.json").write_text('{"schema":2}\n', encoding="utf-8", newline="\n")
            (live / "config" / ".v1_backup" / "state").write_text("whitelist\n", encoding="utf-8", newline="\n")
            (live / "a2h_v2.log").write_text("[INFO] pre-upgrade\n", encoding="utf-8", newline="\n")

            # Mock a2hctl simulates real rollback mutating live config.json mode -> off & rev -> 362
            mock_ctl = (
                "#!/bin/sh\n"
                'D="${0%/*}/.."\n'
                'if [ "$1" = "rollback" ]; then\n'
                '  printf \'{"schema":3,"revision":362,"mode":"off","whitelist":[]}\\n\' > "$D/config/config.json"\n'
                '  printf \'[HAL] rollback done\\n\' >> "$D/a2h_v2.log"\n'
                'elif [ "$1" = "shutdown" ]; then\n'
                '  printf \'[INFO] shutdown done\\n\' >> "$D/a2h_v2.log"\n'
                "fi\n"
                "exit 0\n"
            )
            (live / "bin" / "a2hctl").write_text(mock_ctl, encoding="utf-8", newline="\n")
            (staged / "module.prop").write_text("id=a2h_hook\nversionCode=3000\n", encoding="utf-8", newline="\n")
            for f in ("bin/a2hd", "bin/a2hctl", "bin/a2h_dsp", "action.sh", "service.sh", "post-fs-data.sh", "uninstall.sh", "hotinstall.sh"):
                (staged / f).write_text("#!/bin/sh\nexit 0\n", encoding="utf-8", newline="\n")
            (staged / "bin" / "helper.dex").write_bytes(b"dex\n035\x00")
            (staged / "webroot" / "index.html").write_text("<!doctype html>\n", encoding="utf-8", newline="\n")
            (staged / "LICENSE").write_text("GPL\n", encoding="utf-8", newline="\n")
            (staged / "THIRD_PARTY_NOTICES.md").write_text("Notices\n", encoding="utf-8", newline="\n")
            (staged / "webui.png").write_bytes(b"\x89PNG\r\n\x1a\n")
            (staged / "licenses" / "Apache-2.0.txt").write_text("Apache\n", encoding="utf-8", newline="\n")

            to_posix = _common.to_posix_path

            sim_sh = hot
            sim_sh = sim_sh.replace("#!/system/bin/sh", "#!/bin/sh", 1)
            sim_sh = sim_sh.replace("LIVE_MOD=/data/adb/modules/a2h_hook", f"LIVE_MOD='{to_posix(live)}'")
            sim_sh = sim_sh.replace("STAGED_MOD=/data/adb/modules_update/a2h_hook", f"STAGED_MOD='{to_posix(td_p / 'upd')}'")
            sim_sh = sim_sh.replace("RUN_DIR=/data/local/tmp/a2h_v2", f"RUN_DIR='{to_posix(run_d)}'")
            sim_sh = sim_sh.replace("BACKUP_DIR=/data/local/tmp/a2h_lite_backup", f"BACKUP_DIR='{to_posix(bak)}'")
            sim_sh = sim_sh.replace('STASH="/data/adb/modules/.a2h_hook_old.$$"', f'STASH="{to_posix(stash_base)}.$$"')
            sim_sh = sim_sh.replace("  reap_daemons\n", "  : # skip_reap\n")
            sim_sh = sim_sh.replace('install_companion_apk "$MODDIR"', ": # skip_apk")
            sim_sh = sim_sh.replace('if [ -x "$MODDIR/bin/a2hd" ]; then', "if false; then")
            sim_path = td_p / "hotinstall_sim.sh"
            sim_path.write_text(sim_sh, encoding="utf-8", newline="\n")
            res = subprocess.run([sh_exe, to_posix(sim_path), "--from-staged", to_posix(staged)], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, f"hotinstall.sh Mode 2 simulation failed:\n{res.stdout}\n{res.stderr}")
            self.assertEqual((live / "config" / "config.json").read_text(encoding="utf-8"), orig_cfg, "hotinstall.sh Mode 2 clobbered user config.json!")
            self.assertEqual((live / "config" / "webui_prefs.json").read_text(encoding="utf-8"), orig_prefs, "hotinstall.sh Mode 2 lost webui_prefs.json!")
            self.assertEqual((live / "config" / ".v2_backup" / "config.json").read_text(encoding="utf-8"), '{"schema":2}\n')
            self.assertEqual((live / "config" / ".v1_backup" / "state").read_text(encoding="utf-8"), "whitelist\n")
            log_after = (live / "a2h_v2.log").read_text(encoding="utf-8")
            self.assertIn("[HAL] rollback done", log_after, "Expected rollback log line preserved after shutdown")
            self.assertIn("[INFO] shutdown done", log_after, "Expected shutdown log line preserved after shutdown")

        rb = ROLLBACK_PATH.read_text(encoding="utf-8")
        for marker in (
            "umask 022", "a2h_sha256", "/system_ext/bin/tinymix", "Afe_ISR_Handle",
            "smp_affinity_list", "rollback", "shutdown", "a2h_dsp", "AudioWatchEvents",
            "--restore-lite", "--downgrade-apk", "release-keys",
        ):
            self.assertIn(marker, rb, f"ROLLBACK.sh missing {marker!r}")

    def test_webui_html_offline_csp_xss_and_node_runtime(self) -> None:
        raw = WEBUI_PATH.read_bytes()
        self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), "WebUI must not have BOM")
        self.assertNotIn(b"\r", raw, "WebUI must be LF-only")

        html = raw.decode("utf-8")
        self.assertNotRegex(html, r"@import\s+url\(|url\(\s*['\"]?https?://", "External CSS CDN load forbidden")
        self.assertNotRegex(
            html,
            r"\b(?:fetch|XMLHttpRequest|WebSocket|EventSource|sendBeacon)\s*\(|\bnew\s+(?:XMLHttpRequest|WebSocket|EventSource)\b",
            "Runtime network APIs forbidden in offline WebUI",
        )
        self.assertNotRegex(html, r"<script\b[^>]*\bsrc\s*=\s*['\"]?https?://", "External <script src> forbidden")
        self.assertNotRegex(html, r"<link\b[^>]*\bhref\s*=\s*['\"]?https?://", "External <link href> forbidden")
        # Precision URL allowlist: EVERY http(s):// literal in webroot/index.html MUST be an exact CoolApk supporter profile URL!
        found_urls = re.findall(r"https?://[^\s\"'<>`)]+", html)
        expected_supporter_urls = {
            "https://www.coolapk.com/u/31719171",
            "https://www.coolapk.com/u/22949572",
            "https://www.coolapk.com/u/12028269",
        }
        for url in found_urls:
            self.assertRegex(
                url,
                r"^https://www\.coolapk\.com/u/[0-9]+$",
                f"Disallowed external URL in offline WebUI: {url}",
            )
        self.assertEqual(set(found_urls), expected_supporter_urls, f"Unexpected supporter URL set: {found_urls}")
        # Strict CoolApk native scheme allowlist: ONLY coolmarket://u/ prefix (built strictly from numeric supporter UID)
        found_coolmarket = re.findall(r"coolmarket://[^\s\"'<>`)]*", html)
        self.assertTrue(found_coolmarket, "WebUI must construct native coolmarket://u/<uid> deep-links for CoolApk supporters")
        for dm in found_coolmarket:
            self.assertRegex(
                dm,
                r"^coolmarket://u/(?:[0-9]+)?$",
                f"Disallowed coolmarket:// URI in offline WebUI: {dm}",
            )
        self.assertNotIn("APDP", html, "Typo APDP forbidden; must be A2DP")
        self.assertNotIn(".topbar.compact", html, "Reflowing .topbar.compact forbidden (causes scroll jitter)")
        self.assertNotIn('id="topSub"', html, "Top-bar subtitle must be removed across all 4 views")
        self.assertNotIn('class="tb-s', html, "Top-bar subtitle class must be removed")
        self.assertLess(html.index('id="sp"'), html.index('id="topMini"'), "Sync status pill #sp must be left of #topMini in top bar")
        self.assertIn("Content-Security-Policy", html)
        self.assertIn("connect-src 'none'", html)
        self.assertIn("object-src 'none'", html)

        # Zero stray visible "Full" branding in WebUI (allowing only the suffix-stripping regex `/-full$/i`)
        html_no_strip_re = html.replace("replace(/-full$/i,'')", "")
        self.assertNotRegex(html_no_strip_re, r"\bFull\b|-full", "Zero stray 'Full' branding allowed in webroot/index.html")
        self.assertNotRegex(html, r"default_custom_bg|1708187102721", "Removed built-in wallpaper ref forbidden in webroot/index.html")

        for forbidden in FORBIDDEN_LEGACY:
            self.assertNotIn(forbidden, html, f"Legacy reference {forbidden!r} found in WebUI")

        for token in (
            # Local same-origin offline KSU virtual CSS
            'href="/internal/insets.css"', 'href="/internal/colors.css"',
            # WCAG-AA Light & True OLED Dark neutrals
            "#F4F5F8", "#000000", "#16171B", "#202228", "#2A2D35", "#5F687D", "#8C95A8",
            # 6 curated non-Monet KeyColor palettes + dark onPrimary
            "data-accent", "澎湃蓝", "苍山青", "琥珀金", "霞光绯", "暮云紫", "钛空灰",
            "#256EF0", "#5E9BFF", "#081833", "#0D7D74", "#3FC4B6", "#A85E00", "#E5A33E",
            "#C92A4F", "#F06B88", "#6648D6", "#9F87FF", "#4B5563", "#9CA6B5", "var(--on-ac)",
            # Monet offline toggle
            "Monet 动态取色", "data-monet",
            # Dual-layer atomic webui_prefs.json persistence
            "webui_prefs.json", ".webui_prefs.tmp.$$", "chmod 0644", "base64 -d", "[ ! -L",
            # 6-tier high-refresh-rate ripple engine & Bug 1 FPS visibility fix
            "30,45,60,90,120,144", "涟漪动画", "涟漪帧率", "同时控制背景波纹与点按涟漪",
            ".fps-wrap:not(.off)>.ai0{opacity:1}", ".fps-wrap.off{grid-template-rows:0fr;opacity:0;pointer-events:none}",
            ".fps-wrap+.pref", ".fps-th{",
            # Bug 4 3-tier offline Monet resolver
            "cmd overlay dump com.android.systemui:dynamic", "cmd overlay dump com.android.systemui:accent",
            "theme_customization_overlay_packages", "parseSysMonetDump",
            # Zero-jitter topbar & pointer-draggable Liquid Glass unclipped dock (MikuRay hyperbolic 2D stretch)
            ".topbar{position:fixed", ".tb-hero{height:54px", ".small-title", "scale(1.127)", "grid-template-rows:0fr",
            "height:64px", "overflow:visible", "touch-action:none", "setPointerCapture", "fireNavTick",
            "navRubber", "cubic-bezier(.32,1.58,.58,1)",
            # Bug 1 (R6) zero-stutter music-safe rapid-tap haptics + 8-slot pool + 128px glow sprites + trig LUT + cached doc-origin
            "SHOCK_MAX=8", "GLOW_SZ=128", "fireRippleHap", "fireRootTick", "rootTickBusy", "VIBE_GUARD", "vibe_state",
            "ensureGlowSprites", "getTrigLut", "cvDocLeft", "contain:layout paint",
            # Items 5, 6, 7, 9, 10 (collapsible 正在放啥, animated 听歌通路 detail, unified press scale, instant WebAudio Tap-Sync + tactile beat, CoolApk Supporters)
            "正在放啥", "playbackExpanded", "听歌通路", "routeDetailWrap", ".rdet-wrap{display:grid;grid-template-rows:0fr",
            ".rcard:active:not(:has(.sw:active))", ".acc:has(>.acc-head:active)",
            "ensureTapAudio", "playTapClick", "tapBeat",
            "特别鸣谢 · 支持者", "叶MiManchi", "三月未来可七", "凡a心", "am start -a android.intent.action.VIEW -d",
            "coolmarket://u/", "com.coolapk.market", "openExtUrl", "buildExtLaunchCmd",
            # Core labels & branding
            "<title>A2H 音乐触感</title>",
            "首页", "应用", "诊断", "设置", "底栏显示「诊断」",
            "扬声器原厂", "后台并发", "蓝牙音乐", "USB 设备", "蓝牙 A2DP",
            "外设/并发振感倍率", "蓝牙·USB·并发生效，单放扬声器走原厂",
            "安全回滚至原厂", "更新已暂存", "TDM DSP 自测", "踩点校准 (Tap-Sync)",
            "cs35l43_state", "零串音", "未占通道", "蓝牙待机", "USB 待机", "原厂待命",
            # Slider keypoint WCAG-AA contrast polish & capsule fill
            "--sl-kp-fg", "--sl-kp", "--sl-f", "syncRangeVisual", ".sl-kps", ".sl-fill",
            # Open-Source Licenses bottom sheet (11 entries + 5 tabs incl. MIT-MaterialKolor + pure-FOSS disclaimer)
            "开源许可", "组件署名", "GPL-3.0", "Apache-2.0", "MIT-MaterialKolor.txt", "MaterialKolor",
            "MikuRay", "Magisk", "Lucide", "商标与测试依赖声明", "原文等宽", "parseLegalDoc",
            # Native CLI & perf hygiene
            "a2hctl", "commit --stdin", "dsp-test", "ksu://icon/",
            "prefers-reduced-motion", "content-visibility:auto", "contain-intrinsic-size:auto 66px",
            "loading:'lazy'", "decoding:'async'", "ResizeObserver", "visibilitychange",
        ):
            self.assertIn(token, html, f"WebUI missing required token: {token}")
        self.assertNotRegex(html, r"HPRI\s*=\s*new\s+Set\([^)]*'ripple'", "'ripple' must be removed from HPRI to prevent shell fork storms")

        checker = HtmlStructureChecker()
        checker.feed(html)
        checker.close()
        self.assertEqual(checker.external_resources, [], f"External CDN resources found: {checker.external_resources}")
        self.assertEqual(checker.errors, [], f"HTML tag mismatch: {checker.errors}")
        self.assertEqual(checker.stack, [], f"Unclosed HTML tags: {checker.stack}")
        self.assertGreaterEqual(len(checker.scripts), 1, "Expected inline <script> block")

        # Strict zero innerHTML / insertAdjacentHTML / outerHTML check on inline JS
        for idx, script in enumerate(checker.scripts):
            self.assertNotIn("innerHTML", script, f"Forbidden innerHTML in inline script #{idx}")
            self.assertNotIn("insertAdjacentHTML", script, f"Forbidden insertAdjacentHTML in inline script #{idx}")
            self.assertNotIn("outerHTML", script, f"Forbidden outerHTML in inline script #{idx}")

        node = shutil.which("node")
        self.assertIsNotNone(node, "Node.js is required to syntax-check WebUI inline JavaScript")
        with tempfile.TemporaryDirectory(prefix="a2h-webui-check-") as td:
            for idx, script in enumerate(checker.scripts):
                js_file = Path(td) / f"inline_{idx}.js"
                js_file.write_text(script, encoding="utf-8", newline="\n")
                res = subprocess.run([node, "--check", str(js_file)], capture_output=True, text=True)
                self.assertEqual(res.returncode, 0, f"node --check failed on script #{idx}:\n{res.stderr}")

            # Verify exact native config_store.c pool byte parity
            m_pb = re.search(r"const pBytes=[^\n]+", html)
            m_pf = re.search(r"const pFit=[^\n]+", html)
            self.assertIsNotNone(m_pb, "pBytes helper missing")
            self.assertIsNotNone(m_pf, "pFit helper missing")
            probe_js = (
                "const u8=s=>new TextEncoder().encode(s).length;\n"
                f"{m_pb.group(0)}\n{m_pf.group(0)}\n"
                "const two=[{package:'com.kugou.android',enabled:true},{package:'com.tencent.qqmusic',enabled:true}];\n"
                "if(pBytes(two)!==38)throw new Error('2-app mismatch: '+pBytes(two));\n"
                "const fit=[{package:'a'.repeat(622),enabled:true}];\n"
                "if(!pFit(fit,624))throw new Error('623 payload + 1 NUL should fit 624');\n"
                "const over=[{package:'a'.repeat(623),enabled:true}];\n"
                "if(pFit(over,624))throw new Error('624 payload + 1 NUL must exceed 624');\n"
            )
            res = subprocess.run([node, "-e", probe_js], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, f"WebUI pool byte parity check failed:\n{res.stderr}")

            # Behavioral POSIX sh verification of VIBE_GUARD extracted directly from webroot/index.html:
            # vibe_state=0 (idle) or 2 (music ASP, 1.9ms seamless resume) -> vibrates; vibe_state=1 (active FF haptic) -> skips; missing -> vibrates.
            m_vg = re.search(r"const VIBE_GUARD='([^']+)';", html)
            self.assertIsNotNone(m_vg, "VIBE_GUARD constant missing in webroot/index.html")
            sh_exe = _common.find_sh()
            self.assertIsNotNone(sh_exe, "POSIX sh binary required for VIBE_GUARD test")
            vg_raw = m_vg.group(1)
            self.assertNotIn("$(", vg_raw, "VIBE_GUARD must use 0 subshell forks (shell read only)")
            self.assertNotIn("`", vg_raw, "VIBE_GUARD must use 0 subshell forks")
            vg_dir = Path(td) / "vibe_sim"
            vg_dir.mkdir()
            vg_file = vg_dir / "vibe_state"
            vg_posix = _common.to_posix_path(vg_file)
            vg_test_expr = re.sub(
                r"for p in [^;]+;",
                f"for p in '{vg_posix}';",
                vg_raw,
                count=1,
            ) + "printf FIRED || true"
            for state_val, expect_out in (("0\n", "FIRED"), ("1\n", ""), ("2\n", "FIRED"), (None, "FIRED")):
                if state_val is None:
                    vg_file.unlink(missing_ok=True)
                else:
                    vg_file.write_text(state_val, encoding="ascii", newline="\n")
                r_vg = subprocess.run([sh_exe, "-c", vg_test_expr], capture_output=True, text=True)
                self.assertEqual(r_vg.returncode, 0, f"VIBE_GUARD exited {r_vg.returncode}: {r_vg.stderr}")
                self.assertEqual(
                    r_vg.stdout,
                    expect_out,
                    f"VIBE_GUARD failed for vibe_state={state_val!r}: got {r_vg.stdout!r}, expected {expect_out!r}",
                )

            # Comprehensive Node VM behavioral suite:
            # 1) Dual-layer webui_prefs.json persistence round-trip (wiped localStorage reopen, race guard, staged writable, ZERO config.json commits)
            # 2) 6-tier high-refresh-rate ripple engine (30/45/60/90/120/144 FPS + OFF + adaptive DPR + frame gating + reduceMotion preserves FPS)
            # 3) 6 curated accent themes + legacy key migration + offline KSU Monet & cross-scheme OkLCH harmonization
            # 4) Open-Source Licenses bottom sheet (8 structured attribution cards, zero raw pipe tables, Lucide Feather collapse, verbatim mono toggle, GPL reflow)
            # 5) L2 idle Chinese pill (原厂待命, never raw path1_speaker_fast), daemon_version -full stripping, L3 tri-state, L4 STOPPED never green, BT paused honest copy
            # 6) 1px monotonic slow-scroll zero-jitter collapse (0..80..0)
            # 7) dsp-test emits zero pre-test vibrator command (avoids vibe_state=1 / ECANCELED race)
            runtime_test = Path(td) / "runtime_smoke.js"
            runtime_test.write_text(
                r"""
const fs = require('fs');
const vm = require('vm');
const js = fs.readFileSync(process.argv[2], 'utf8');
const modDir = process.argv[3];
const realGpl = fs.readFileSync(modDir + '/LICENSE', 'utf8');
const realMit = fs.readFileSync(modDir + '/licenses/MIT-MaterialKolor.txt', 'utf8');
const realLucide = fs.readFileSync(modDir + '/licenses/Lucide.txt', 'utf8');

function matchesSel(el, sel) {
  if (!el || !sel || !el.tagName) return false;
  sel = sel.trim();
  const mTagAttr = sel.match(/^([a-z]+)?\[([^\]]+)\]$/i);
  if (mTagAttr) {
    if (mTagAttr[1] && el.tagName !== mTagAttr[1].toUpperCase()) return false;
    const attr = mTagAttr[2];
    const eq = attr.indexOf('=');
    if (eq < 0) {
      if (attr.startsWith('data-')) {
        const dk = attr.slice(5).replace(/-([a-z])/g, (_, c) => c.toUpperCase());
        return el.dataset && (dk in el.dataset);
      }
      return el.getAttribute && el.getAttribute(attr) !== undefined;
    }
    const k = attr.slice(0, eq).trim();
    const v = attr.slice(eq + 1).trim().replace(/^['"]|['"]$/g, '');
    return el.getAttribute && el.getAttribute(k) === v;
  }
  if (sel.startsWith('.')) return el.classList && el.classList.contains(sel.slice(1));
  if (sel.startsWith('#')) return el.id === sel.slice(1);
  return el.tagName === sel.toUpperCase();
}

function createSession({ disk, initialLs = {}, hostCssVars = {}, staged = false, prefsReadDelayMs = 2, vibDelayMs = 12, overlayDynamicDump = '', overlayAccentDump = '', themeSettingsJson = '' }) {
  const els = new Map();
  let drawCount = 0;
  let rafCancelCount = 0;
  let cvRectCalls = 0, cvGradCalls = 0, cvDrawImageCalls = 0, cvArcCalls = 0;
  const vibrateCalls = [];
  const audioEvents = { created: 0, resumed: 0, suspended: 0, buffers: [], starts: 0 };
  const openedUrls = [];
  function makeEl(tag, id) {
    const listeners = {}, attrs = {}, cls = new Set(), children = [], vars = {};
    const el = {
      tagName: String(tag || 'DIV').toUpperCase(),
      id: id || '', parentNode: null, hidden: false, value: '', checked: false, disabled: false,
      width: 0, height: 0, scrollTop: 0, scrollHeight: 0, offsetWidth: 100,
      dataset: { mode: 'whitelist', theme: 'dark', themeMode: 'system', accent: 'blue', monet: '0', monetOk: '0', blur: 'standard' },
      style: {
        _vars: vars,
        setProperty(k, v){ vars[k] = String(v); },
        getPropertyValue(k){ return vars[k] || ''; },
        removeProperty(k){ delete vars[k]; },
        width: '', background: '', color: ''
      },
      children,
      get firstChild(){ return children[0] || null; },
      appendChild(c){ if (c) { c.parentNode = el; children.push(c); } return c; },
      removeChild(c){ const i = children.indexOf(c); if (i >= 0) { c.parentNode = null; children.splice(i, 1); } return c; },
      remove(){ if (el.parentNode) el.parentNode.removeChild(el); },
      classList: { add(...cs){cs.forEach(c=>cls.add(c));}, remove(...cs){cs.forEach(c=>cls.delete(c));}, toggle(c,v){ if (v === undefined) { cls.has(c)?cls.delete(c):cls.add(c); } else { v?cls.add(c):cls.delete(c); } }, contains(c){return cls.has(c);} },
      set className(v){ cls.clear(); String(v).split(/\s+/).filter(Boolean).forEach(x=>cls.add(x)); },
      get className(){ return [...cls].join(' '); },
      _txt: '',
      set textContent(v){ this._txt = String(v); },
      get textContent(){ return this._txt || children.map(c => c.textContent || '').join(''); },
      setAttribute(k,v){ attrs[k] = String(v); if (k === 'id' && v) { el.id = String(v); els.set(String(v), el); } },
      removeAttribute(k){ delete attrs[k]; },
      getAttribute(k){ return attrs[k]; },
      addEventListener(t,f){ (listeners[t]||(listeners[t]=[])).push(f); },
      dispatch(t, e){ (listeners[t]||[]).forEach(f=>f(e)); },
      setPointerCapture(){},
      releasePointerCapture(){},
      querySelectorAll(sel){
        const out = [];
        const walk = node => {
          for (const ch of (node.children || [])) {
            if (matchesSel(ch, sel)) out.push(ch);
            walk(ch);
          }
        };
        walk(el);
        return out;
      },
      closest(sel){
        let cur = el;
        while (cur) { if (matchesSel(cur, sel)) return cur; cur = cur.parentNode; }
        return null;
      },
      getBoundingClientRect(){
        if (el.id === 'cv') cvRectCalls++;
        if (el.id === 'np') return { left: 20, top: 700, width: cls.has('has-diag') ? 376 : 296, height: 64 };
        return { left: 0, top: 0, width: 380, height: 220 };
      },
      getContext(){
        const isMainCv = el.id === 'cv';
        return {
          globalAlpha: 1,
          setTransform(){},
          clearRect(){ if (isMainCv) drawCount++; },
          createRadialGradient(){ if (isMainCv) cvGradCalls++; return { addColorStop(){} }; },
          drawImage(){ if (isMainCv) cvDrawImageCalls++; },
          fillRect(){}, beginPath(){}, moveTo(){}, lineTo(){}, closePath(){}, stroke(){},
          arc(){ if (isMainCv) cvArcCalls++; }
        };
      },
      focus(){}
    };
    return el;
  }

  const docListeners = {}, winListeners = {};
  const doc = {
    hidden: false,
    documentElement: makeEl('html', 'html'),
    body: makeEl('body', 'body'),
    getElementById(id){ if(!els.has(id)) els.set(id, makeEl('div', id)); return els.get(id); },
    createElement(tag){ return makeEl(tag, ''); },
    createTextNode(t){ return { textContent: String(t), children: [] }; },
    addEventListener(t,f){ (docListeners[t]||(docListeners[t]=[])).push(f); },
    dispatch(t){ (docListeners[t]||[]).forEach(f=>f()); }
  };

  let fakeNow = 1000;
  let rafCbs = new Map(), rafId = 0, reducedMotion = false, activeIntervals = new Set();
  let mockStaged = staged, commitCalls = 0, prefsWrites = 0, execLog = [];
  const lsStore = { ...initialLs };
  let mockState = {
    schema: 3, daemon_version: '3.0.0-full', sync_state: 'verified_active',
    desired_revision: 313, applied_revision: 313, verified_revision: 313,
    config: {
      schema: 3, revision: 313, mode: 'whitelist', logging: true,
      whitelist: [{ package: 'com.netease.cloudmusic', enabled: true }, { package: 'com.kugou.android.lite', enabled: true }],
      routes: { speaker: { enabled: true }, background: { enabled: true, keep_on_screen_off: true, pause_when_silent: true }, bluetooth: { enabled: true, auto_codec_compensation: true, latency_offset_ms: 160 }, usb: { enabled: false, preserve_hires_direct: true, latency_offset_ms: 20 } },
      dsp: { sink_policy: 'auto', follow_media_volume: true, gain_scale: 1.0 }
    },
    pool: { active_count: 2, total_count: 2, bytes_used: 44, bytes_max: 624, double_buffered: true },
    hal: { process: 'audio', pid: 1474, build_id: '08e7', page_size: 4096, tier1_offsets_ok: true, struct_offsets: {}, rollback_armed: true, restarts_recovered: 0 },
    hardware: { a2h_prop: 2, haptics_source: 'A2H', lra_f0_hz: 130.0 },
    playback: { helper_connected: true, active_route: 'speaker', playing: true, active_players: 2, streams: [
      { uid: 10488, package: 'com.kugou.android.lite', usage: 1, active: true, foreground: false, authorized: true },
      { uid: 10298, package: 'com.ss.android.ugc.aweme', usage: 1, active: true, foreground: true, authorized: false }
    ]},
    routes: { speaker: { capability: 'supported', active: false, verified: true, latency_ms: 12 }, background: { capability: 'supported', active: true, verified: true, latency_ms: 28 }, bluetooth: { capability: 'supported', active: false, latency_ms: 160 }, usb: { capability: 'supported', active: false, latency_ms: 20 } },
    diagnostics: {
      l1_hal: { pool_magic: 'A2H2', pool_mode_effective: 'off', stock_suppressed_for_path2: true, rollback_verified_against_disk: true },
      l2_policy: { active_path: 'path2_isolated_dsp', call_blocked: false, scope_generation: 4, authorized_uids: [10488], blocked_uids: [10298], capture_state: 'capturing', capture_rate_hz: 16000, capture_channels: 1, capture_clock_stable: true, raw_zero_windows: 0 },
      l3_alsa_lease: { dsp_connected: true, dsp_pid: 4310, guardian_pid: 4312, lease_held: true, lease_owner: 'self', haptics_source: 'A2H', asp_a2h_slot: '2', cs35l43_state: 'pass', cs35l43_isolation_ok: true, cs35l43_checks_passed: 12, cs35l43_checks_total: 12 },
      l4_pcm_live: { active_sink: 'tdm_a2h_slot23', fallback_active: false, pcm_device: '/dev/snd/pcmC0D3p', pcm_state: 'RUNNING', appl_ptr: 48000, hw_ptr: 46560, queued_frames: 1440, xrun_count: 0, vibe_state: 2 }
    },
    last_error: null
  };

  const ctx = {
    document: doc, console, TextEncoder,
    btoa: s => Buffer.from(s, 'binary').toString('base64'),
    getComputedStyle: () => ({ getPropertyValue: k => hostCssVars[k] || '' }),
    localStorage: { _m: lsStore, getItem(k){ return Object.prototype.hasOwnProperty.call(this._m, k) ? this._m[k] : null; }, setItem(k,v){ this._m[k] = String(v); } },
    sessionStorage: { _m:{}, getItem(k){return this._m[k]??null;}, setItem(k,v){this._m[k]=String(v);} },
    performance: { now: () => fakeNow },
    devicePixelRatio: 3, scrollX: 0, scrollY: 0, innerHeight: 800,
    matchMedia: q => ({ matches: q.includes('reduce') ? reducedMotion : true, addEventListener(){} }),
    ResizeObserver: class { observe(){} },
    AudioContext: class {
      constructor(){
        audioEvents.created++;
        this.state = 'suspended';
        this.sampleRate = 48000;
        this.currentTime = 0;
        this.destination = {};
      }
      resume(){ this.state = 'running'; audioEvents.resumed++; return Promise.resolve(); }
      suspend(){ this.state = 'suspended'; audioEvents.suspended++; return Promise.resolve(); }
      createBuffer(ch, len, sr){
        const data = new Float32Array(len);
        const b = { numberOfChannels: ch, length: len, sampleRate: sr, getChannelData(){ return data; } };
        audioEvents.buffers.push(b);
        return b;
      }
      createBufferSource(){
        return { buffer: null, connect(){}, start(){ audioEvents.starts++; } };
      }
    },
    open(u){ openedUrls.push(u); return {}; },
    requestAnimationFrame: cb => { const id = ++rafId; rafCbs.set(id, cb); return id; },
    cancelAnimationFrame: id => { if (rafCbs.has(id)) rafCancelCount++; rafCbs.delete(id); },
    navigator: { vibrate: p => { vibrateCalls.push(p); return true; } },
    setTimeout, clearTimeout,
    setInterval: (fn, ms) => { const id = setInterval(fn, ms); activeIntervals.add(id); return id; },
    clearInterval: id => { clearInterval(id); activeIntervals.delete(id); },
    addEventListener(t,f){ (winListeners[t]||(winListeners[t]=[])).push(f); },
    dispatchWin(t){ (winListeners[t]||[]).forEach(f=>f()); },
    scrollTo(o){ ctx.scrollY = (o && typeof o.top === 'number') ? o.top : 0; },
    ksu: {
      listPackages: t => JSON.stringify(t === 'user' ? ['com.netease.cloudmusic', 'com.kugou.android.lite', 'com.tencent.tmgp.sgame'] : ['com.miui.player']),
      getPackagesInfo: arr => JSON.stringify(JSON.parse(arr).map(p => ({ packageName: p, appLabel: p.split('.').pop(), isSystem: p === 'com.miui.player' }))),
      exec: (cmd, _opts, cbName) => {
        execLog.push(cmd);
        const m = cmd.match(/__A2H_RC_\d+__/); const mk = m ? m[0] : '';
        const unq = cmd.replace(/'"'"'/g, "'");
        if (unq.includes('commit --stdin')) commitCalls++;
        if (unq.includes('.webui_prefs.tmp.$$') && unq.includes('base64 -d')) {
          if (!unq.includes('[ ! -L') || !unq.includes('chmod 0644') || !unq.includes('mv -f')) {
            throw new Error('webui_prefs.json write missing atomic symlink-safe guard: ' + unq);
          }
          const bm = unq.match(/printf '%s' '([A-Za-z0-9+/=]+)' \| base64 -d/);
          if (!bm) throw new Error('Missing base64 payload in webui_prefs.json write');
          disk.prefs = Buffer.from(bm[1], 'base64').toString('utf8');
          prefsWrites++;
          setTimeout(() => ctx.window[cbName](0, '\n' + mk + '0\n', ''), 2);
        } else if (unq.includes('head -c 4096') && unq.includes('webui_prefs.json')) {
          const out = disk.prefs || '{}';
          setTimeout(() => ctx.window[cbName](0, out + '\n' + mk + '0\n', ''), prefsReadDelayMs);
        } else if (unq.includes('head -c 65536') && unq.includes('/LICENSE')) {
          setTimeout(() => ctx.window[cbName](0, realGpl + '\n' + mk + '0\n', ''), 2);
        } else if (unq.includes('head -c 65536') && unq.includes('MIT-MaterialKolor.txt')) {
          setTimeout(() => ctx.window[cbName](0, realMit + '\n' + mk + '0\n', ''), 2);
        } else if (unq.includes('head -c 65536') && unq.includes('Lucide.txt')) {
          setTimeout(() => ctx.window[cbName](0, realLucide + '\n' + mk + '0\n', ''), 2);
        } else if (unq.includes('STAGED')) {
          setTimeout(() => ctx.window[cbName](0, (mockStaged ? 'STAGED' : '') + '\n' + mk + '0\n', ''), 2);
        } else if (unq.includes('status --json')) {
          const payload = mockStaged ? { ...mockState, schema: 2, daemon_version: '2.0.0-lite' } : mockState;
          setTimeout(() => ctx.window[cbName](0, JSON.stringify(payload) + '\n' + mk + '0\n', ''), 2);
        } else if (unq.includes('dsp-test')) {
          setTimeout(() => ctx.window[cbName](0, JSON.stringify({ ok: true, sink: 'tdm_a2h_slot23', max_vibe_state: 2 }) + '\n' + mk + '0\n', ''), 2);
        } else if (unq.includes('cmd overlay dump com.android.systemui:dynamic')) {
          let out = '';
          if (overlayDynamicDump) out = 'DYN\n' + overlayDynamicDump;
          else if (overlayAccentDump) out = 'ACC\n' + overlayAccentDump;
          else if (themeSettingsJson) out = 'SET\n' + themeSettingsJson;
          setTimeout(() => ctx.window[cbName](0, out + '\n' + mk + '0\n', ''), 2);
        } else if (unq.includes('vibrator_manager')) {
          setTimeout(() => ctx.window[cbName](0, '\n' + mk + '0\n', ''), vibDelayMs);
        } else if (unq.includes('am start -a android.intent.action.VIEW')) {
          setTimeout(() => ctx.window[cbName](0, '\n' + mk + '0\n', ''), 1);
        } else {
          setTimeout(() => ctx.window[cbName](0, JSON.stringify(mockState) + '\n' + mk + '0\n', ''), 2);
        }
      }
    }
  };
  ctx.window = ctx;
  doc.getElementById('p-apps').hidden = true;
  doc.getElementById('p-diag').hidden = true;
  doc.getElementById('p-settings').hidden = true;
  vm.runInNewContext(js, ctx);

  return {
    ctx, doc,
    get mockState(){ return mockState; },
    setStaged(v){ mockStaged = v; },
    setReducedMotion(v){ reducedMotion = v; },
    get commitCalls(){ return commitCalls; },
    get prefsWrites(){ return prefsWrites; },
    get execLog(){ return execLog; },
    get rafSize(){ return rafCbs.size; },
    get rafCancelCount(){ return rafCancelCount; },
    get cvRectCalls(){ return cvRectCalls; },
    get cvGradCalls(){ return cvGradCalls; },
    get cvDrawImageCalls(){ return cvDrawImageCalls; },
    get cvArcCalls(){ return cvArcCalls; },
    resetCvArcCalls(){ cvArcCalls = 0; },
    get audioEvents(){ return audioEvents; },
    get openedUrls(){ return openedUrls; },
    get vibrateCalls(){ return vibrateCalls; },
    get activeIntervalsSize(){ return activeIntervals.size; },
    get drawCount(){ return drawCount; },
    resetDrawCount(){ drawCount = 0; },
    advanceNow(ms){ fakeNow += ms; },
    flushRaf(){
      const list = [...rafCbs.entries()];
      rafCbs.clear();
      for (const [, fn] of list) fn(fakeNow);
    },
    destroy(){ activeIntervals.forEach(id => clearInterval(id)); }
  };
}

const sleep = ms => new Promise(r => setTimeout(r, ms));

(async () => {
  const sharedDisk = { prefs: null };
  const s1 = createSession({ disk: sharedDisk });
  try {
    await sleep(30);
    // Default DPR for 60 FPS tier = min(3, 1.75) = 1.75 -> round(380 * 1.75) = 665
    if (s1.doc.getElementById('cv').width !== 665) throw new Error('60 FPS DPR cap expected 665, got ' + s1.doc.getElementById('cv').width);
    // Item 4: Clean zero-subtitle top bar + left-aligned '就绪 313' (ZERO '#'!)
    if (s1.doc.getElementById('stx').textContent !== '就绪 313') throw new Error('Expected left sync badge 就绪 313, got ' + s1.doc.getElementById('stx').textContent);
    if (s1.doc.getElementById('stx').textContent.includes('#')) throw new Error('Sync pill must NOT contain #: ' + s1.doc.getElementById('stx').textContent);
    if (s1.doc.getElementById('topLarge').textContent !== 'A2HHook') throw new Error('Expected topLarge A2HHook');
    if (s1.doc.getElementById('stgBan').hidden !== true) throw new Error('Staged banner should be hidden');
    if (s1.doc.getElementById('streamList').children.length !== 2) throw new Error('Expected 2 concurrent streams');
    if (s1.doc.getElementById('hwStateBadge').textContent !== 'RUNNING' || !s1.doc.getElementById('hwStateBadge').classList.contains('ok')) {
      throw new Error('RUNNING badge should be green');
    }
    if (!s1.doc.getElementById('rc-background').classList.contains('live') || s1.doc.getElementById('rc-speaker').classList.contains('live')) {
      throw new Error('Route card .live state mismatch (expected background live, speaker idle)');
    }

    // Item 5: Collapsible '正在放啥' playback card defaults collapsed, toggles smoothly, persists in webui_prefs.json with 0 config.json commits!
    const pbAcc = s1.doc.getElementById('acc-playback');
    const pbHead = s1.doc.getElementById('ach-playback');
    if (pbAcc.classList.contains('open') || pbHead.getAttribute('aria-expanded') !== 'false') {
      throw new Error('正在放啥 playback card should default collapsed');
    }
    const commitsBeforePb = s1.commitCalls;
    pbHead.onclick();
    if (!pbAcc.classList.contains('open') || pbHead.getAttribute('aria-expanded') !== 'true') {
      throw new Error('正在放啥 playback card failed to expand on tap');
    }
    if (s1.commitCalls !== commitsBeforePb) throw new Error('Playback collapse toggle must never write config.json');

    // Item 6: '听歌通路' route detail card animates BOTH open and close without clearing content on close!
    const rdetWrap = s1.doc.getElementById('routeDetailWrap');
    if (rdetWrap.classList.contains('open')) throw new Error('routeDetailWrap should default closed');
    // Clicking inside .sw must NOT open route detail
    s1.doc.getElementById('routeGrid').onclick({ target: { closest: sel => sel === '.sw' ? {} : null } });
    if (rdetWrap.classList.contains('open')) throw new Error('Switch click should not open routeDetailWrap');
    // Open bluetooth detail
    s1.doc.getElementById('routeGrid').onclick({ target: { closest: sel => sel === '[data-route]' ? { dataset: { route: 'bluetooth' } } : null } });
    if (!rdetWrap.classList.contains('open') || rdetWrap.getAttribute('aria-hidden') !== 'false') {
      throw new Error('routeDetailWrap failed to open for bluetooth');
    }
    if (s1.doc.getElementById('rdetTitle').textContent !== '蓝牙音乐') throw new Error('Expected 蓝牙音乐 detail title');
    if (!s1.doc.getElementById('rc-bluetooth').classList.contains('sel')) throw new Error('Selected route card missing .sel');
    // Switch to USB detail
    s1.doc.getElementById('routeGrid').onclick({ target: { closest: sel => sel === '[data-route]' ? { dataset: { route: 'usb' } } : null } });
    if (s1.doc.getElementById('rdetTitle').textContent !== 'USB 设备') throw new Error('Expected USB 设备 detail title');
    if (s1.doc.getElementById('rc-bluetooth').classList.contains('sel') || !s1.doc.getElementById('rc-usb').classList.contains('sel')) {
      throw new Error('Route selection state mismatch after switching tile');
    }
    // Close via 收起 button -> class .open removed AND content retained during CSS collapse transition (zero snap!)
    s1.doc.getElementById('rdetClose').onclick();
    if (rdetWrap.classList.contains('open') || rdetWrap.getAttribute('aria-hidden') !== 'true') {
      throw new Error('routeDetailWrap failed to close');
    }
    if (s1.doc.getElementById('rdetTitle').textContent !== 'USB 设备') {
      throw new Error('routeDetailCard cleared content synchronously on close (causes snap!)');
    }

    // Default 3-tab bottom bar (Diagnostics hidden by default!)
    const np = s1.doc.getElementById('np');
    if (np.classList.contains('has-diag')) throw new Error('Diagnostics tab must default hidden (3-tab bar)');
    if (np.style.getPropertyValue('--tc') !== '3') throw new Error('Expected --tc=3 by default');

    // Clicking hidden diag tab must NOT navigate to diag
    np.onclick({ target: { closest: () => ({ dataset: { t: 'diag' } }) } });
    if (s1.doc.getElementById('p-diag').hidden !== true) throw new Error('Should stay off hidden diag tab');

    // 1px monotonic slow-scroll test (0..80..0) — zero oscillation!
    let prev = -1;
    for (let y = 0; y <= 80; y++) {
      s1.ctx.scrollY = y; s1.ctx.dispatchWin('scroll'); s1.flushRaf();
      const sp = parseFloat(s1.doc.getElementById('topBar').style.getPropertyValue('--sp'));
      if (sp < prev) throw new Error(`Scroll jitter upward at y=${y}: ${sp} < ${prev}`);
      prev = sp;
    }
    if (prev !== 1) throw new Error('Expected --sp=1 at y=80, got ' + prev);
    for (let y = 80; y >= 0; y--) {
      s1.ctx.scrollY = y; s1.ctx.dispatchWin('scroll'); s1.flushRaf();
      const sp = parseFloat(s1.doc.getElementById('topBar').style.getPropertyValue('--sp'));
      if (sp > prev) throw new Error(`Scroll jitter downward at y=${y}: ${sp} > ${prev}`);
      prev = sp;
    }
    if (prev !== 0) throw new Error('Expected --sp=0 at y=0, got ' + prev);

    // 6-tier ripple FPS engine: verify all 6 tiers DPR + frame-interval gating + OFF zero-rAF
    const clickFps = f => s1.doc.getElementById('fpsRow').onclick({ target: { closest: () => ({ dataset: { fps: String(f) }, disabled: false }) } });
    const expectDprW = [[30, 570], [45, 570], [60, 665], [90, 665], [120, 760], [144, 760]];
    for (const [f, w] of expectDprW) {
      clickFps(f);
      if (s1.doc.getElementById('cv').width !== w) throw new Error(`Tier ${f} FPS expected width ${w}, got ${s1.doc.getElementById('cv').width}`);
      if (s1.doc.getElementById('fpsLbl').textContent !== `${f} FPS`) throw new Error(`fpsLbl mismatch at ${f}`);
    }
    // Verify 30 FPS interval gate skips sub-period frame (+10ms) and draws after period (+36ms)
    clickFps(30);
    s1.resetDrawCount();
    s1.advanceNow(10); s1.flushRaf();
    if (s1.drawCount !== 0) throw new Error('30 FPS gate failed to skip +10ms frame');
    s1.advanceNow(26); s1.flushRaf();
    if (s1.drawCount !== 1) throw new Error('30 FPS gate failed to emit frame at +36ms');

    // Bug 1: Verify #fpsRow has animated pill (.fps-th) + all 6 buttons visible (fpsWrap NOT .off) & phase-locked 90 FPS on 120 Hz + 45 FPS on 60 Hz!
    if (s1.doc.getElementById('fpsWrap').classList.contains('off')) throw new Error('fpsWrap should not be .off when rippleEnabled=true');
    if (s1.doc.getElementById('fpsRow').querySelectorAll('.fps-th').length !== 1) throw new Error('Missing animated .fps-th pill in #fpsRow');
    if (s1.doc.getElementById('fpsRow').querySelectorAll('.fps-b').length !== 6) throw new Error('Expected 6 FPS buttons in #fpsRow');
    clickFps(90);
    if (s1.doc.getElementById('fpsRow').style.getPropertyValue('--fi') !== '3') throw new Error('Expected --fi=3 for 90 FPS');
    s1.resetDrawCount();
    for (let i = 0; i < 120; i++) { s1.advanceNow(1000 / 120); s1.flushRaf(); }
    if (s1.drawCount < 88 || s1.drawCount > 92) throw new Error('Phase-locked 90 FPS on 120 Hz collapsed! draws=' + s1.drawCount);
    clickFps(45);
    s1.resetDrawCount();
    for (let i = 0; i < 60; i++) { s1.advanceNow(1000 / 60); s1.flushRaf(); }
    if (s1.drawCount < 44 || s1.drawCount > 46) throw new Error('Phase-locked 45 FPS on 60 Hz collapsed! draws=' + s1.drawCount);

    // Bug 1 (R6): Rapid 20x consecutive taps -> 0 synchronous ksu.exec, <=1 single-flight in-flight vibe_state-guarded ksu.exec, NEVER stacked in hPend, 0 getBoundingClientRect, 0 per-frame createRadialGradient, bounded 8-slot shock pool, respects haptics=false!
    clickFps(60);
    await sleep(30); // let prior tick settle so rootTickBusy/hBusy are 0
    s1.advanceNow(200); s1.flushRaf();
    const cancelsBeforePoll = s1.rafCancelCount;
    const rectBeforePoll = s1.cvRectCalls;
    s1.doc.getElementById('sp').onclick();
    await sleep(35);
    if (s1.rafCancelCount !== cancelsBeforePoll) throw new Error('Status poll cancelled active rAF! cancels=' + (s1.rafCancelCount - cancelsBeforePoll));
    if (s1.cvRectCalls !== rectBeforePoll) throw new Error('5s status poll forced getBoundingClientRect() reflow! calls=' + (s1.cvRectCalls - rectBeforePoll));

    const execBeforeTaps = s1.execLog.length;
    const rectBeforeTaps = s1.cvRectCalls;
    const gradBeforeTaps = s1.cvGradCalls;
    const drawImgBeforeTaps = s1.cvDrawImageCalls;
    s1.resetDrawCount();
    // Fire 20 rapid taps 15ms apart across distinct points while rendering frames
    for (let i = 0; i < 20; i++) {
      s1.advanceNow(15);
      s1.doc.getElementById('hc').dispatch('pointerdown', { clientX: 30 + (i % 10) * 32, clientY: 50 + Math.floor(i / 10) * 60, target: { closest: () => null } });
      s1.flushRaf();
    }
    // Synchronously inside the tap burst: ZERO blocking ksu.exec calls!
    if (s1.execLog.length !== execBeforeTaps) {
      throw new Error('Bug 1 regression: rapid taps invoked ksu.exec synchronously instead of async setTimeout(...,0)! count=' + (s1.execLog.length - execBeforeTaps));
    }
    if (s1.cvRectCalls !== rectBeforeTaps) {
      throw new Error('Bug 1 regression: rapid taps invoked getBoundingClientRect()! count=' + (s1.cvRectCalls - rectBeforeTaps));
    }
    if (s1.cvGradCalls !== gradBeforeTaps) {
      throw new Error('Bug 1 regression: steady frames called createRadialGradient() instead of cached glow sprites! count=' + (s1.cvGradCalls - gradBeforeTaps));
    }
    if (s1.cvDrawImageCalls <= drawImgBeforeTaps) {
      throw new Error('Bug 1 regression: pre-rendered 128px offscreen glow sprites were not blitted via drawImage()');
    }
    if (s1.rafCancelCount !== cancelsBeforePoll) throw new Error('Rapid hero taps cancelled running rAF!');
    if (s1.drawCount < 15) throw new Error('Frames stalled during 20 rapid taps! drawCount=' + s1.drawCount);
    // Verify 8-slot shock pool bound: one rendered frame after 20 distinct taps MUST draw <= 16 arcs (8 dual-ring shocks)!
    s1.resetCvArcCalls();
    s1.advanceNow(18);
    s1.flushRaf();
    if (s1.cvArcCalls === 0 || s1.cvArcCalls > 16) {
      throw new Error('Shock pool exceeded 8 dual-ring slots (expected 1..16 arcs/frame), got ' + s1.cvArcCalls);
    }
    // Let setTimeout(..., 0) & vibDelayMs=12 finish -> MUST be EXACTLY 1 music-safe vibe_state-guarded vibrator_manager call (NEVER queued into hPend!)
    await sleep(35);
    const tapVibCmds = s1.execLog.slice(execBeforeTaps).filter(c => c.includes('vibrator_manager'));
    if (tapVibCmds.length !== 1) {
      throw new Error('Bug 1: expected exactly 1 single-flight non-queuing vibrator_manager across 20 rapid taps, got ' + tapVibCmds.length);
    }
    const tapVibUnq = tapVibCmds[0].replace(/'"'"'/g, "'");
    if (!tapVibUnq.includes('vibe_state') || !tapVibUnq.includes('[ "$v" != "1" ]') || !tapVibUnq.includes('waveform -a 12 140 16 0 22 215')) {
      throw new Error('Bug 1: ripple haptic missing vibe_state!=1 guard or ripple waveform: ' + tapVibUnq);
    }
    // After cooldown (>=120ms) and in-flight clear, a fresh tap fires a 2nd guarded pulse!
    s1.advanceNow(130);
    s1.doc.getElementById('hc').dispatch('pointerdown', { clientX: 90, clientY: 90, target: { closest: () => null } });
    await sleep(30);
    if (s1.execLog.slice(execBeforeTaps).filter(c => c.includes('vibrator_manager')).length !== 2) {
      throw new Error('Bug 1: fresh tap after >=120ms cooldown did not fire 2nd tactile pulse');
    }
    // Respects haptics=false: zero vibrator_manager calls!
    s1.doc.getElementById('sH').onchange({ target: { checked: false } });
    await sleep(25);
    const execHapOff = s1.execLog.length;
    s1.advanceNow(200);
    s1.doc.getElementById('hc').dispatch('pointerdown', { clientX: 110, clientY: 110, target: { closest: () => null } });
    await sleep(25);
    if (s1.execLog.slice(execHapOff).some(c => c.includes('vibrator_manager'))) {
      throw new Error('Bug 1: fireRippleHap fired while haptics=false!');
    }
    s1.doc.getElementById('sH').onchange({ target: { checked: true } });
    await sleep(30);

    // Toggle ripple OFF -> 0 Hz (rafSize === 0), preserves chosen rippleFps (144) on re-enable!
    clickFps(144);
    s1.doc.getElementById('setRipple').onchange({ target: { checked: false } });
    if (s1.rafSize !== 0) throw new Error('Ripple OFF must cancel rAF (0% CPU/GPU)');
    if (s1.doc.getElementById('cv').width !== 760) throw new Error('Ripple OFF static field should use 2x DPR (760)');
    s1.doc.getElementById('setRipple').onchange({ target: { checked: true } });
    if (s1.rafSize === 0 || s1.doc.getElementById('fpsLbl').textContent !== '144 FPS') throw new Error('Re-enabling ripple lost saved 144 FPS');

    // reduceMotion freezes rAF without overwriting rippleEnabled / rippleFps
    s1.doc.getElementById('sR').onchange({ target: { checked: true } });
    if (s1.rafSize !== 0) throw new Error('reduceMotion must stop rAF');
    s1.doc.getElementById('sR').onchange({ target: { checked: false } });
    if (s1.doc.getElementById('fpsLbl').textContent !== '144 FPS') throw new Error('reduceMotion corrupted saved rippleFps');

    // Switch to Apps tab -> rAF pauses off console, verify Apps list zero-flicker cache & in-place expand/collapse
    np.onclick({ target: { closest: () => ({ dataset: { t: 'apps' } }) } });
    if (s1.rafSize !== 0) throw new Error('rAF should pause off console');
    await sleep(20);
    if (s1.doc.getElementById('cb').textContent !== '44/624 B') throw new Error('Pool byte text mismatch');
    const alEl = s1.doc.getElementById('al');
    if (alEl.children.length < 2) throw new Error('Expected populated apps list');
    const firstRowBefore = alEl.children[0];
    const firstPkg = firstRowBefore.dataset.pkg;
    // Background refresh while on Apps tab must preserve exact DOM row identity (zero icon flicker!)
    s1.doc.getElementById('sp').onclick();
    await sleep(25);
    if (alEl.children[0] !== firstRowBefore) throw new Error('Apps list rebuilt unnecessarily on unchanged poll!');
    // Expanding a single app row patches .app-det in-place without destroying sibling DOM rows!
    alEl.onclick({ target: { closest: sel => sel === '[data-exp]' ? { dataset: { exp: firstPkg } } : null } });
    if (alEl.children[0] !== firstRowBefore || !firstRowBefore.children[1] || !firstRowBefore.children[1].classList.contains('app-det')) {
      throw new Error('Apps row expand failed to patch .app-det in-place');
    }
    alEl.onclick({ target: { closest: sel => sel === '[data-exp]' ? { dataset: { exp: firstPkg } } : null } });
    if (alEl.children[0] !== firstRowBefore || firstRowBefore.children.length !== 1) {
      throw new Error('Apps row collapse failed to remove .app-det in-place');
    }

    // Switch to Settings (index 2 in 3-tab mode)
    np.onclick({ target: { closest: () => ({ dataset: { t: 'settings' } }) } });
    if (np.style.getPropertyValue('--ti') !== '2') throw new Error('Expected settings --ti=2 in 3-tab mode');
    if (s1.doc.getElementById('topLarge').textContent !== '设置') throw new Error('Expected topLarge 设置');
    if (s1.doc.getElementById('btDelayVal').textContent !== '160 ms') throw new Error('BT delay mismatch');
    // daemon_version '-full' stripped in visible aboutGrid!
    const aboutTxt = s1.doc.getElementById('aboutGrid').textContent;
    if (/full/i.test(aboutTxt) || !aboutTxt.includes('v3.0.0')) {
      throw new Error('aboutGrid version sanitization failed: ' + aboutTxt);
    }

    // Verify slider keypoint visual percentage & capsule fraction sync (--sl-pct & --sl-f)
    if (s1.doc.getElementById('btDelay').style.getPropertyValue('--sl-pct') !== '32.00%') {
      throw new Error('Expected btDelay --sl-pct=32.00%, got ' + s1.doc.getElementById('btDelay').style.getPropertyValue('--sl-pct'));
    }
    if (s1.doc.getElementById('btDelay').style.getPropertyValue('--sl-f') !== '0.3200') {
      throw new Error('Expected btDelay --sl-f=0.3200, got ' + s1.doc.getElementById('btDelay').style.getPropertyValue('--sl-f'));
    }
    // Item 9 + Bug 1 (R6): Instant offline WebAudio Tap-Sync (24ms 880Hz buffer synchronously + async vibe_state==0 guarded tactile beat via setTimeout(...,0)!)
    await sleep(30);
    s1.advanceNow(150);
    const execBeforeTs = s1.execLog.length;
    s1.doc.getElementById('openTapSync').onclick();
    // Synchronously: ZERO shell fork blocking WebAudio beat #1!
    if (s1.execLog.slice(execBeforeTs).some(c => c.includes('vibrator_manager'))) {
      throw new Error('Tap-Sync blocked synchronous WebAudio beat #1 with vibrator_manager!');
    }
    if (s1.audioEvents.starts < 1 || s1.audioEvents.buffers.length < 1) {
      throw new Error('Tap-Sync failed to play instantaneous Beat #1 via WebAudio AudioContext!');
    }
    const clickBuf = s1.audioEvents.buffers[0];
    if (clickBuf.length !== 1152) throw new Error('Expected 24ms @ 48kHz (1152 samples) click buffer, got ' + clickBuf.length);
    const pcm = clickBuf.getChannelData(0);
    let peak = 0;
    for (let i = 0; i < pcm.length; i++) if (Math.abs(pcm[i]) > peak) peak = Math.abs(pcm[i]);
    if (peak < 0.5 || Math.abs(pcm[0]) > 1e-4) throw new Error('Expected Hanning-windowed 880Hz click waveform');
    // Asynchronously: single-flight vibe_state==0 guarded tactile beat fires!
    await sleep(30);
    const tsVibCmds = s1.execLog.slice(execBeforeTs).filter(c => c.includes('vibrator_manager'));
    if (tsVibCmds.length !== 1) throw new Error('Tap-Sync expected 1 async tactile beat, got ' + tsVibCmds.length);
    const tsVibUnq = tsVibCmds[0].replace(/'"'"'/g, "'");
    if (!tsVibUnq.includes('vibe_state') || !tsVibUnq.includes('[ "$v" != "1" ]') || !tsVibUnq.includes('oneshot -a 12 155')) {
      throw new Error('Tap-Sync tactile beat missing vibe_state!=1 guard or tapBeat pulse: ' + tsVibUnq);
    }
    s1.doc.getElementById('shx').onclick();
    if (s1.audioEvents.suspended < 1) throw new Error('Closing Tap-Sync did not suspend AudioContext');

    // Item 10 + R5 Deep-Link Fix: CoolApk Supporters card in 关于 (exact 3 supporters + native coolmarket://u/<uid> -> com.coolapk.market -> HTTPS fallback)
    const supPills = s1.doc.getElementById('supportersList').querySelectorAll('a');
    if (supPills.length !== 3) throw new Error('Expected 3 CoolApk supporter pills, got ' + supPills.length);
    const supCheck = [
      ['叶MiManchi', '31719171', 'https://www.coolapk.com/u/31719171'],
      ['三月未来可七', '22949572', 'https://www.coolapk.com/u/22949572'],
      ['凡a心', '12028269', 'https://www.coolapk.com/u/12028269'],
    ];
    for (let i = 0; i < supCheck.length; i++) {
      const [nm, uid, url] = supCheck[i];
      if (!supPills[i].textContent.includes(nm) || supPills[i].getAttribute('href') !== url) {
        throw new Error(`Supporter #${i} mismatch: text=${supPills[i].textContent} href=${supPills[i].getAttribute('href')}`);
      }
      const execBeforeSup = s1.execLog.length;
      supPills[i].onclick({ preventDefault(){} });
      await sleep(15);
      const rawSupCmd = s1.execLog.slice(execBeforeSup).find(c => c.includes('am start -a android.intent.action.VIEW'));
      if (!rawSupCmd) throw new Error(`Supporter #${i} did not invoke am start ACTION_VIEW`);
      const supCmd = rawSupCmd.replace(/'"'"'/g, "'");
      const p1 = supCmd.indexOf(`-d 'coolmarket://u/${uid}' -p com.coolapk.market`);
      const p2 = supCmd.indexOf(`-d 'coolmarket://u/${uid}' >/dev/null`);
      const p3 = supCmd.indexOf(`-d '${url}' -p com.coolapk.market`);
      const p4 = supCmd.indexOf(`-d '${url}' >/dev/null`);
      if (!(p1 >= 0 && p2 > p1 && p3 > p2 && p4 > p3)) {
        throw new Error(`Supporter #${i} native CoolApk deep-link fallback order invalid: ${supCmd}`);
      }
    }

    // Cycle all 6 curated accents & verify zero config.json commits
    const beforeCommit = s1.commitCalls;
    for (const [key, lbl] of [['blue','澎湃蓝'],['teal','苍山青'],['amber','琥珀金'],['crimson','霞光绯'],['violet','暮云紫'],['titanium','钛空灰']]) {
      s1.doc.getElementById('acRow').onclick({ target: { closest: () => ({ dataset: { accC: key } }) } });
      if (s1.doc.documentElement.dataset.accent !== key || s1.doc.getElementById('acLbl').textContent !== lbl) {
        throw new Error(`Accent switch failed for ${key}: ${s1.doc.getElementById('acLbl').textContent}`);
      }
    }
    // Set final combo to persist across close + reopen:
    s1.doc.getElementById('acRow').onclick({ target: { closest: () => ({ dataset: { accC: 'crimson' } }) } });
    s1.doc.getElementById('sTm').onclick({ target: { closest: () => ({ dataset: { tm: 'light' } }) } });
    s1.doc.getElementById('sBlur').onclick({ target: { closest: () => ({ dataset: { blur: 'subtle' } }) } });
    s1.doc.getElementById('setShowDiag').onchange({ target: { checked: true } });
    if (!np.classList.contains('has-diag') || np.style.getPropertyValue('--tc') !== '4' || np.style.getPropertyValue('--ti') !== '3') {
      throw new Error('Morph to 4-tab failed');
    }
    if (s1.commitCalls !== beforeCommit) throw new Error('UI-only toggles must NEVER commit config.json!');

    // Open-Source Licenses bottom sheet (R7 100% pure-FOSS): 11 native structured cards + 5 tabs (incl. MIT-MaterialKolor) + 115 Feather icons + pure-FOSS disclaimer!
    if (!s1.doc.getElementById('licSub').textContent.includes('11 项组件署名') || !s1.doc.getElementById('licSub').textContent.includes('MIT')) {
      throw new Error('Expected 11-entry + MIT subtitle on #licSub, got ' + s1.doc.getElementById('licSub').textContent);
    }
    s1.doc.getElementById('openLicenses').onclick();
    const licBody = s1.doc.getElementById('licBody');
    const licCards = licBody.querySelectorAll('[data-lic-card]');
    if (licCards.length !== 11) throw new Error('Expected 11 structured attribution cards, got ' + licCards.length);
    if (licBody.textContent.includes('| --- |')) throw new Error('Raw Markdown pipe table leaked into license UI!');
    for (const req of ['MaterialKolor', 'MikuRay', 'Magisk', '商标与测试依赖声明', '100% 纯开源', 'JUnit']) {
      if (!licBody.textContent.includes(req)) throw new Error('License sheet missing required attribution/disclaimer: ' + req);
    }
    if (/default_custom_bg|1708187102721/i.test(licBody.textContent)) {
      throw new Error('Removed built-in wallpaper ref leaked into license sheet!');
    }
    const licSeg = s1.doc.getElementById('licSeg');
    if (licSeg.querySelectorAll('button').length !== 5) {
      throw new Error('Expected 5 license tabs (组件署名/GPL-3.0/Apache/MIT/Lucide), got ' + licSeg.querySelectorAll('button').length);
    }
    // Switch to MIT (MaterialKolor) tab -> lazily loads real MIT-MaterialKolor.txt offline!
    licSeg.onclick({ target: { closest: () => ({ dataset: { lk: 'mit' } }) } });
    await sleep(25);
    const mitDoc = licBody.querySelectorAll('.lic-doc')[0];
    if (!mitDoc || !mitDoc.textContent.includes('Jordon de Hoog') || !mitDoc.textContent.includes('MIT License')) {
      throw new Error('MIT-MaterialKolor offline load/reflow failed');
    }
    // Switch to Lucide tab -> exact 115 Feather icon chips!
    licSeg.onclick({ target: { closest: () => ({ dataset: { lk: 'lucide' } }) } });
    await sleep(25);
    const lucideBtns = licBody.querySelectorAll('button');
    const featherBtn = lucideBtns.find(b => b.textContent.includes('Feather'));
    if (!featherBtn) throw new Error('Expected collapsible Feather icon list button in Lucide tab');
    const featherWrap = licBody.querySelectorAll('.lic-chips')[0];
    if (!featherWrap || featherWrap.hidden !== true) throw new Error('Feather icon list should default collapsed');
    featherBtn.onclick();
    if (featherWrap.hidden !== false || featherWrap.children.length !== 115) {
      throw new Error('Feather icon list expected exact 115 icons, got ' + (featherWrap ? featherWrap.children.length : 0));
    }
    // Verbatim monospace toggle
    const monoBtn = s1.doc.getElementById('licMonoBtn');
    monoBtn.onclick();
    await sleep(15);
    const monoPre = licBody.querySelectorAll('.lic-mono')[0];
    if (!monoPre || !monoPre.textContent.includes('ISC License')) throw new Error('Verbatim mono toggle failed');
    // Switch back to reflowed GPL-3.0
    monoBtn.onclick();
    licSeg.onclick({ target: { closest: () => ({ dataset: { lk: 'gpl' } }) } });
    await sleep(25);
    const gplDoc = licBody.querySelectorAll('.lic-doc')[0];
    if (!gplDoc || !gplDoc.textContent.includes('GNU GENERAL PUBLIC LICENSE')) throw new Error('GPL-3.0 reflow failed');
    s1.doc.getElementById('shx').onclick();

    // Explicit diagnostic motor bench (#swp) omits vibe_state guard so bench test always fires, while regular UI hap('tick') includes vibe_state guard!
    await sleep(30);
    const benchStart = s1.execLog.length;
    s1.doc.getElementById('swp').onclick();
    await sleep(25);
    const swpCmd = s1.execLog.slice(benchStart).find(c => c.includes('vibrator_manager'));
    if (!swpCmd) throw new Error('Bench sweep did not invoke vibrator_manager');
    if (swpCmd.replace(/'"'"'/g, "'").includes('vibe_state')) {
      throw new Error('Explicit diagnostic bench sweep should bypass vibe_state guard');
    }
    // Open Diagnostics tab: verify L2 idle pill, L3 tri-state, L4 STOPPED, and dsp-test zero pre-haptic race
    np.onclick({ target: { closest: () => ({ dataset: { t: 'diag' } }) } });
    await sleep(20);
    if (s1.doc.getElementById('bg-l3').textContent !== '12/12 零串音' || !s1.doc.getElementById('bg-l3').classList.contains('ok')) {
      throw new Error('L3 pass state failed');
    }
    // dsp-test must NOT run vibrator_manager before a2hctl dsp-test!
    const logStart = s1.execLog.length;
    s1.doc.getElementById('dspTestBtn').onclick();
    await sleep(25);
    const slice = s1.execLog.slice(logStart);
    const iDsp = slice.findIndex(c => c.includes('dsp-test'));
    const iVibBefore = slice.slice(0, iDsp).findIndex(c => c.includes('vibrator_manager'));
    if (iDsp < 0 || iVibBefore >= 0) throw new Error('dsp-test triggered pre-test vibrator haptic (vibe_state=1 race)!');

    // L2 idle speaker fast -> MUST display '原厂待命', NEVER raw 'path1_speaker_fast'!
    s1.mockState.playback.playing = false;
    s1.mockState.hardware.haptics_source = 'Off';
    s1.mockState.diagnostics.l2_policy.active_path = 'path1_speaker_fast';
    s1.mockState.diagnostics.l3_alsa_lease = { lease_held: false, haptics_source: 'Off', asp_a2h_slot: '0', cs35l43_isolation_ok: false, cs35l43_checks_passed: 0, cs35l43_checks_total: 12, cs35l43_failed_control: '' };
    s1.mockState.diagnostics.l4_pcm_live.pcm_state = 'STOPPED';
    s1.doc.getElementById('sp').onclick();
    await sleep(25);
    if (s1.doc.getElementById('bg-l2').textContent !== '原厂待命') {
      throw new Error('L2 idle speaker badge wrong: ' + s1.doc.getElementById('bg-l2').textContent);
    }
    const b3 = s1.doc.getElementById('bg-l3');
    if (b3.textContent !== '未占通道' || b3.classList.contains('er')) throw new Error('False L3 failure on standby');
    if (s1.doc.getElementById('bg-l4').textContent !== 'STOPPED' || s1.doc.getElementById('bg-l4').classList.contains('ok')) {
      throw new Error('L4 STOPPED must NEVER be green!');
    }
    // L3 real failure -> red 11/12 异常
    s1.mockState.diagnostics.l3_alsa_lease = { lease_held: true, cs35l43_state: 'fail', cs35l43_isolation_ok: false, cs35l43_checks_passed: 11, cs35l43_checks_total: 12, cs35l43_failed_control: 'B PCM Source' };
    s1.doc.getElementById('sp').onclick();
    await sleep(25);
    if (b3.textContent !== '11/12 异常' || !b3.classList.contains('er')) throw new Error('L3 fail badge wrong');

    // BT paused honesty check
    s1.mockState.playback = { helper_connected: true, active_route: 'bluetooth_a2dp', bt_codec: 'AAC', bt_device: 'AirPods 5', playing: false, active_players: 0, streams: [] };
    s1.mockState.diagnostics.l2_policy.active_path = 'none';
    s1.mockState.routes.speaker.active = true;
    np.onclick({ target: { closest: () => ({ dataset: { t: 'console' } }) } });
    s1.doc.getElementById('sp').onclick();
    await sleep(25);
    if (s1.doc.getElementById('hh').textContent.includes('原厂共振')) throw new Error('BT paused falsely showed 原厂共振');
    if (s1.doc.getElementById('rbg-speaker').classList.contains('ok')) throw new Error('Speaker badge falsely green during BT');
    if (!s1.doc.getElementById('rmeta-bluetooth').textContent.includes('AirPods 5')) throw new Error('BT device missing');

    // Toggle rippleEnabled false just before closing, wait for serialized write flush
    s1.doc.getElementById('setRipple').onchange({ target: { checked: false } });
    s1.doc.hidden = true; s1.doc.dispatch('visibilitychange');
    if (s1.rafSize !== 0 || s1.activeIntervalsSize !== 0) throw new Error('Failed to pause rAF/poll on hidden');
    await sleep(30);

    if (!sharedDisk.prefs) throw new Error('webui_prefs.json was never written to disk!');
    const saved = JSON.parse(sharedDisk.prefs);
    if (saved.showDiagnostics !== true || saved.playbackExpanded !== true || saved.accent !== 'crimson' || saved.theme !== 'light' || saved.blur !== 'subtle' || saved.rippleFps !== 144 || saved.rippleEnabled !== false) {
      throw new Error('Unexpected saved webui_prefs.json: ' + sharedDisk.prefs);
    }
    if (s1.commitCalls !== 0) throw new Error('Zero config.json commits expected during UI-only tests, got ' + s1.commitCalls);
    s1.destroy();

    // Session 2: Simulate KSU Manager close + LevelDB corruption (COMPLETELY WIPED localStorage!) -> must restore 100% from webui_prefs.json!
    const s2 = createSession({ disk: sharedDisk, initialLs: {} });
    await sleep(35);
    s2.flushRaf();
    const np2 = s2.doc.getElementById('np');
    if (!np2.classList.contains('has-diag') || np2.style.getPropertyValue('--tc') !== '4') {
      throw new Error('Session 2 failed to restore showDiagnostics=true after close & reopen!');
    }
    if (s2.doc.documentElement.dataset.accent !== 'crimson' || s2.doc.documentElement.dataset.theme !== 'light' || s2.doc.documentElement.dataset.blur !== 'subtle') {
      throw new Error('Session 2 failed to restore theme/accent/blur from webui_prefs.json');
    }
    if (s2.doc.getElementById('setRipple').checked !== false || s2.rafSize !== 0) {
      throw new Error('Session 2 failed to restore rippleEnabled=false (0 Hz)');
    }
    if (!s2.doc.getElementById('acc-playback').classList.contains('open')) {
      throw new Error('Session 2 failed to restore playbackExpanded=true from webui_prefs.json!');
    }
    // Hiding diag while viewing diag redirects cleanly to settings (3-tab)
    np2.onclick({ target: { closest: () => ({ dataset: { t: 'diag' } }) } });
    s2.doc.getElementById('setShowDiag').onchange({ target: { checked: false } });
    if (s2.doc.getElementById('p-settings').hidden !== false || np2.style.getPropertyValue('--tc') !== '3') {
      throw new Error('Hiding diag while viewing diag failed to redirect to 3-tab settings');
    }
    // Staged pre-reboot lock: audio controls locked on settings & console, BUT UI-only webui_prefs.json STILL allowed!
    s2.setStaged(true);
    s2.doc.getElementById('sp').onclick();
    await sleep(25);
    if (s2.doc.getElementById('btDelay').disabled !== true) throw new Error('Settings BT delay not locked when staged');
    const pwBefore = s2.prefsWrites;
    s2.doc.getElementById('setShowDiag').onchange({ target: { checked: true } });
    await sleep(20);
    if (s2.prefsWrites <= pwBefore) throw new Error('UI-only webui_prefs.json should remain writable when staged');
    if (s2.commitCalls !== 0) throw new Error('Staged UI toggle must never call commit --stdin');
    np2.onclick({ target: { closest: () => ({ dataset: { t: 'console' } }) } });
    if (s2.doc.getElementById('stgBan').hidden !== false) throw new Error('Staged banner missing');
    if (s2.doc.getElementById('rtog-background').disabled !== true) throw new Error('Route switch not locked when staged');
    s2.destroy();

    // Session 3: Hydration race guard (user toggles OFF before delayed disk read returns true -> user wins!)
    const s3 = createSession({ disk: { prefs: JSON.stringify({ schema: 1, showDiagnostics: true, accent: 'green' }) }, prefsReadDelayMs: 40 });
    s3.doc.getElementById('setShowDiag').onchange({ target: { checked: false } });
    await sleep(70);
    if (s3.doc.getElementById('np').classList.contains('has-diag')) {
      throw new Error('Delayed hydratePrefsFromDisk overwrote newer user toggle!');
    }
    s3.destroy();

    // Session 4: Legacy accent migration (green->teal) + Offline KSU Monet detection & cross-scheme OkLCH harmonization
    const s4 = createSession({
      disk: { prefs: JSON.stringify({ schema: 1, accent: 'green', monet: true, theme: 'light' }) },
      hostCssVars: { '--primary': '#3B6BE8', '--onPrimary': '#FFFFFF', '--surfaceContainer': '#F0F3FA' }
    });
    await sleep(30);
    if (s4.doc.documentElement.dataset.accent !== 'teal') throw new Error('Legacy green->teal migration failed');
    if (s4.doc.documentElement.dataset.monet !== '1' || s4.doc.documentElement.dataset.monetOk !== '1' || s4.doc.documentElement.dataset.monetHost !== '1') {
      throw new Error('Monet host-match detection failed in light mode');
    }
    // Force WebUI dark while host stays light -> must synthesize OLED-friendly dark Monet tokens (monetHost='0')!
    s4.doc.getElementById('sTm').onclick({ target: { closest: () => ({ dataset: { tm: 'dark' } }) } });
    if (s4.doc.documentElement.dataset.monetHost !== '0') throw new Error('Expected monetHost=0 when overriding host scheme');
    if (!s4.doc.documentElement.style.getPropertyValue('--ac').startsWith('#') || !s4.doc.documentElement.style.getPropertyValue('--card').startsWith('#')) {
      throw new Error('Cross-scheme OkLCH Monet harmonization did not synthesize --ac/--card');
    }
    s4.destroy();

    // Session 5 (Bug 4 — Real Android 17 K80U Tier 2 cmd overlay dump com.android.systemui:dynamic when /internal/colors.css is 0 bytes!)
    const k80uDynamicDump = [
      'IDMAP OF com.android.systemui:dynamic',
      'Mapping:',
      '    0x0106005e -> color 0xffffc884 (color/system_primary_container_light)',
      '    0x0106005f -> color 0xff644007 (color/system_on_primary_container_light)',
      '    0x01060060 -> color 0xff7f571f (color/system_primary_light)',
      '    0x01060061 -> color 0xfffff7f3 (color/system_on_primary_light)',
      '    0x01060064 -> color 0xff715b41 (color/system_secondary_light)',
      '    0x01060068 -> color 0xff87523d (color/system_tertiary_light)',
      '    0x01060070 -> color 0xfffbebdd (color/system_surface_container_light)',
      '    0x01060071 -> color 0xfff6e6d6 (color/system_surface_container_high_light)',
      '    0x01060072 -> color 0xfff1e0cf (color/system_surface_container_highest_light)',
      '    0x010600c0 -> color 0xffbfaf9f (color/system_outline_variant_light)',
      '    0x01060089 -> color 0xff6c4c21 (color/system_primary_container_dark)',
      '    0x0106008a -> color 0xffffdeb9 (color/system_on_primary_container_dark)',
      '    0x0106008b -> color 0xffebbf8a (color/system_primary_dark)',
      '    0x0106008c -> color 0xff583a11 (color/system_on_primary_dark)',
      '    0x0106008f -> color 0xffdec2a2 (color/system_secondary_dark)',
      '    0x01060093 -> color 0xffffccba (color/system_tertiary_dark)',
      '    0x0106009b -> color 0xff1f1810 (color/system_surface_container_dark)',
      '    0x0106009c -> color 0xff261e15 (color/system_surface_container_high_dark)',
      '    0x0106009d -> color 0xff2d2419 (color/system_surface_container_highest_dark)',
      '    0x010600c1 -> color 0xff51463a (color/system_outline_variant_dark)'
    ].join('\n');
    const s5 = createSession({
      disk: { prefs: JSON.stringify({ schema: 1, monet: false, theme: 'dark' }) },
      hostCssVars: {},
      overlayDynamicDump: k80uDynamicDump
    });
    await sleep(30);
    s5.doc.getElementById('setMonet').onchange({ target: { checked: true } });
    await sleep(30);
    if (s5.doc.documentElement.dataset.monet !== '1' || s5.doc.documentElement.dataset.monetOk !== '1' || s5.doc.documentElement.dataset.monetSource !== 'system_dynamic') {
      throw new Error('Tier 2 dynamic Monet resolver failed: ' + JSON.stringify(s5.doc.documentElement.dataset));
    }
    if (s5.doc.documentElement.style.getPropertyValue('--ac').toLowerCase() !== '#ebbf8a') {
      throw new Error('Expected K80U dark Monet primary #ebbf8a, got ' + s5.doc.documentElement.style.getPropertyValue('--ac'));
    }
    if (s5.doc.getElementById('tst').textContent.includes('宿主未提供动态色')) {
      throw new Error('False fallback toast shown on rooted K80U Tier 2 Monet!');
    }
    if (s5.doc.getElementById('monetChip').hidden !== false || s5.doc.getElementById('monetHex').textContent !== '#EBBF8A') {
      throw new Error('Live wallpaper swatch preview chip mismatch: ' + s5.doc.getElementById('monetHex').textContent);
    }
    if (!s5.doc.getElementById('monetSub').textContent.includes('已直读系统壁纸动态色')) {
      throw new Error('Unexpected monetSub copy: ' + s5.doc.getElementById('monetSub').textContent);
    }
    // Switch to Light mode -> live Android 17 light primary #7f571f!
    s5.doc.getElementById('sTm').onclick({ target: { closest: () => ({ dataset: { tm: 'light' } }) } });
    if (s5.doc.documentElement.style.getPropertyValue('--ac').toLowerCase() !== '#7f571f') {
      throw new Error('Expected K80U light Monet primary #7f571f, got ' + s5.doc.documentElement.style.getPropertyValue('--ac'));
    }
    if (s5.doc.getElementById('monetHex').textContent !== '#7F571F') {
      throw new Error('Light mode wallpaper chip hex mismatch: ' + s5.doc.getElementById('monetHex').textContent);
    }
    // 1:1 Monet seed swatch-to-theme parity: clicking any curated seed in Monet mode applies EXACT dot color!
    for (const key of ['blue', 'teal', 'amber', 'crimson', 'violet', 'titanium']) {
      const dotBtn = s5.doc.getElementById('acRow').querySelectorAll(`[data-acc-c]` ).find(b => b.dataset.accC === key);
      s5.doc.getElementById('acRow').onclick({ target: { closest: sel => sel === '[data-acc-c]' ? dotBtn : null } });
      const appliedAc = s5.doc.documentElement.style.getPropertyValue('--ac').toLowerCase();
      if (!dotBtn || !dotBtn.firstChild.style.background.toLowerCase().includes(appliedAc)) {
        throw new Error(`Monet seed swatch parity mismatch for ${key}: dot=${dotBtn?.firstChild?.style?.background} vs --ac=${appliedAc}`);
      }
    }
    // Clicking wallpaper swatch restores live #7f571f wallpaper Monet!
    const wpBtn = s5.doc.getElementById('swWallpaper');
    s5.doc.getElementById('acRow').onclick({ target: { closest: sel => sel === '[data-monet-seed]' ? wpBtn : null } });
    if (s5.doc.documentElement.style.getPropertyValue('--ac').toLowerCase() !== '#7f571f') {
      throw new Error('Wallpaper swatch did not restore #7f571f');
    }

    // Item 3 + Bug 1 (R6): MikuRay-style hyperbolic 2D draggable Liquid Glass bottom bar + Poisson stretch + vertical-play guard + async vibe_state-guarded fireNavTick + double-tap scroll-to-top
    await sleep(30);
    s5.advanceNow(150);
    const np5 = s5.doc.getElementById('np');
    const execBeforeNav = s5.execLog.length;
    np5.dispatch('pointerdown', { pointerId: 1, button: 0, clientX: 60, clientY: 732 });
    if (!np5.classList.contains('pressing')) throw new Error('Bottom bar missing .pressing on pointerdown');
    s5.advanceNow(16);
    np5.dispatch('pointermove', { pointerId: 1, clientX: 168, clientY: 716 });
    if (!np5.classList.contains('dragging')) throw new Error('Bottom bar missing .dragging on pointermove');
    if (np5.style.getPropertyValue('--bx') === '0px' || np5.style.getPropertyValue('--by') === '0px') {
      throw new Error('Missing 2D MikuRay elastic rubber-band offsets --bx/--by during drag');
    }
    // Synchronously during pointermove: ZERO blocking ksu.exec calls!
    if (s5.execLog.slice(execBeforeNav).some(c => c.includes('vibrator_manager'))) {
      throw new Error('fireNavTick blocked pointermove synchronously!');
    }
    await sleep(25);
    const navVibCmds = s5.execLog.slice(execBeforeNav).filter(c => c.includes('vibrator_manager'));
    if (navVibCmds.length !== 1 || !navVibCmds[0].replace(/'"'"'/g, "'").includes('vibe_state')) {
      throw new Error('Expected 1 async vibe_state-guarded fireNavTick on tab boundary crossing, got ' + navVibCmds.length);
    }
    // Far horizontal stretch -> smoothly travels beyond old 15px cap up to 78px with Poisson stretch
    s5.advanceNow(16);
    np5.dispatch('pointermove', { pointerId: 1, clientX: 460, clientY: 720 });
    const farBx = parseFloat(np5.style.getPropertyValue('--bx'));
    const farBsx = parseFloat(np5.style.getPropertyValue('--bsx'));
    if (!(farBx > 35 && farBx <= 78)) throw new Error('Hyperbolic X travel out of expected range (35..78): ' + farBx);
    if (!(farBsx > 1.07 && farBsx <= 1.19)) throw new Error('Expected Poisson X jelly stretch > 1.07, got ' + farBsx);
    s5.advanceNow(16);
    np5.dispatch('pointermove', { pointerId: 1, clientX: 272, clientY: 710 });
    np5.dispatch('pointerup', { pointerId: 1, type: 'pointerup' });
    if (np5.classList.contains('dragging') || np5.classList.contains('pressing')) throw new Error('Bottom bar stuck in dragging/pressing after pointerup');
    if (np5.style.getPropertyValue('--bx') !== '0px' || np5.style.getPropertyValue('--by') !== '0px') throw new Error('Elastic offsets not reset on pointerup');
    if (s5.doc.getElementById('p-settings').hidden !== false) throw new Error('Drag across bottom bar failed to switch to settings tab');

    // Purely upward pull: hyperbolic Y-up travel up to 100px + vertical-play tab guard + downward cushion <= 26px
    np5.dispatch('pointerdown', { pointerId: 3, button: 0, clientX: 272, clientY: 732 });
    s5.advanceNow(16);
    np5.dispatch('pointermove', { pointerId: 3, clientX: 276, clientY: 380 });
    const farByUp = parseFloat(np5.style.getPropertyValue('--by'));
    const farBsy = parseFloat(np5.style.getPropertyValue('--bsy'));
    if (!(farByUp < -45 && farByUp >= -100)) throw new Error('Hyperbolic Y-up travel out of expected range (-100..-45): ' + farByUp);
    if (!(farBsy > 1.09 && farBsy <= 1.22)) throw new Error('Expected Poisson Y jelly stretch > 1.09, got ' + farBsy);
    // Downward pull cushions smoothly <= 26px
    s5.advanceNow(16);
    np5.dispatch('pointermove', { pointerId: 3, clientX: 276, clientY: 1032 });
    const farByDn = parseFloat(np5.style.getPropertyValue('--by'));
    if (!(farByDn > 10 && farByDn <= 26)) throw new Error('Hyperbolic Y-down cushion out of expected range (10..26): ' + farByDn);
    np5.dispatch('pointerup', { pointerId: 3, type: 'pointerup' });
    if (s5.doc.getElementById('p-settings').hidden !== false) throw new Error('Vertical jelly play should keep current settings tab');

    // Double-tap active tab to scroll-to-top
    await sleep(130); // let suppressClick expire
    s5.ctx.scrollY = 420;
    np5.onclick({ target: { closest: () => ({ dataset: { t: 'settings' } }) } });
    if (s5.ctx.scrollY !== 420) throw new Error('Single tap on active tab should not abruptly scroll to top');
    s5.advanceNow(180);
    np5.onclick({ target: { closest: () => ({ dataset: { t: 'settings' } }) } });
    if (s5.ctx.scrollY !== 0) throw new Error('Double-tap on active tab failed to scroll to top! scrollY=' + s5.ctx.scrollY);

    // pointercancel must revert without switching away from settings
    np5.dispatch('pointerdown', { pointerId: 2, button: 0, clientX: 272, clientY: 732 });
    np5.dispatch('pointermove', { pointerId: 2, clientX: 60, clientY: 720 });
    np5.dispatch('pointercancel', { pointerId: 2, type: 'pointercancel' });
    if (s5.doc.getElementById('p-settings').hidden !== false || np5.style.getPropertyValue('--ti') !== '2') {
      throw new Error('pointercancel failed to snap back to original settings tab');
    }
    s5.destroy();

    // Session 6 (Bug 4 — Tier 2 Android 12-13 :accent fallback & settings system_palette JSON fallback)
    const s6a = createSession({
      disk: { prefs: JSON.stringify({ schema: 1, monet: true, theme: 'dark' }) },
      overlayAccentDump: '    0x010603d9 -> color 0xffebbf8a (color/system_accent1_200_dark)\n    0x010603e0 -> color 0xff9a6f34 (color/system_accent1_500_light)\n'
    });
    await sleep(30);
    if (s6a.doc.documentElement.dataset.monetOk !== '1' || s6a.doc.documentElement.dataset.monetSource !== 'system_accent') {
      throw new Error('Tier 2 :accent fallback failed: ' + JSON.stringify(s6a.doc.documentElement.dataset));
    }
    s6a.destroy();
    const s6b = createSession({
      disk: { prefs: JSON.stringify({ schema: 1, monet: true, theme: 'light' }) },
      themeSettingsJson: '{"android.theme.customization.system_palette":"5B86E5"}'
    });
    await sleep(30);
    if (s6b.doc.documentElement.dataset.monetOk !== '1' || s6b.doc.documentElement.dataset.monetSource !== 'system_settings') {
      throw new Error('Tier 2 settings system_palette fallback failed: ' + JSON.stringify(s6b.doc.documentElement.dataset));
    }
    s6b.destroy();
  } catch (err) {
    s1.destroy();
    console.error(err);
    process.exit(1);
  }
})();
""",
                encoding="utf-8",
                newline="\n",
            )
            res = subprocess.run([node, str(runtime_test), str(Path(td) / "inline_0.js"), str(MODULE_DIR)], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, f"WebUI Node.js runtime test suite failed:\n{res.stderr}\n{res.stdout}")

    def test_deterministic_zip_packaging_and_tamper_rejection(self) -> None:
        with tempfile.TemporaryDirectory(prefix="a2h-stage-mock-") as td:
            td_path = Path(td)
            stage = td_path / "stage"
            (stage / "bin").mkdir(parents=True)
            (stage / "companion").mkdir(parents=True)

            for bin_name in build_mod.NATIVE_TARGETS:
                (stage / "bin" / bin_name).write_bytes(b"\x7fELF\x02\x01\x01\x00" + b"\x00" * 56)
            (stage / "bin" / "helper.dex").write_bytes(b"dex\n035\x00" + b"\x00" * 56)
            apk_bytes = b"PK\x03\x04mock-signed-apk-payload"
            (stage / "companion" / "a2h_companion.apk").write_bytes(apk_bytes)
            apk_sha = _common.sha256_bytes(apk_bytes)
            (stage / "companion" / "apk-identity").write_text(
                f"A2H_APK_IDENTITY 1\n3000\n{build_mod.PINNED_CERT_SHA256}\n{apk_sha}\n",
                encoding="ascii",
                newline="\n",
            )

            zip1 = build_mod.package_module(ROOT, stage, td_path / "out1.zip", quiet=True)
            zip2 = build_mod.package_module(ROOT, stage, td_path / "out2.zip", quiet=True)
            self.assertEqual(zip1.read_bytes(), zip2.read_bytes(), "Packaged ZIP must be byte-for-byte deterministic")
            build_mod.verify_zip(zip1, expected_version_code="3000")
            self.assertEqual(len(build_mod.MANIFEST), 22, f"Expected 22 ZIP entries in MANIFEST, got {len(build_mod.MANIFEST)}")
            with zipfile.ZipFile(zip1, "r") as zf:
                self.assertIn("licenses/MIT-MaterialKolor.txt", zf.namelist())
                self.assertEqual(zf.read("licenses/MIT-MaterialKolor.txt"), (MODULE_DIR / "licenses/MIT-MaterialKolor.txt").read_bytes())

            # Tamper test: mutating APK without updating apk-identity MUST fail closed
            (stage / "companion" / "a2h_companion.apk").write_bytes(apk_bytes + b"tampered")
            with self.assertRaises(ValueError):
                build_mod.package_module(ROOT, stage, td_path / "bad.zip", quiet=True)

    def test_real_packaged_zip_if_present(self) -> None:
        real_zip = ROOT / "build" / "out" / build_mod.DEFAULT_ZIP_NAME
        if not real_zip.is_file():
            self.skipTest(f"Real release ZIP not built yet: {real_zip}")
        build_mod.verify_zip(real_zip, expected_version_code="3000")
        tools = build_mod.find_tools_root(ROOT)
        apksigner = None
        if tools:
            cand = tools / "android-sdk" / "build-tools" / "36.0.0" / ("apksigner.bat" if os.name == "nt" else "apksigner")
            if cand.is_file():
                apksigner = cand

        with zipfile.ZipFile(real_zip, "r") as zf:
            for n in zf.namelist():
                self.assertFalse(n.startswith("system/"), f"Forbidden system/ entry in ZIP: {n}")
                self.assertFalse(n.startswith("vendor/"), f"Forbidden vendor/ entry in ZIP: {n}")
            for elf_name in ("bin/a2hd", "bin/a2hctl", "bin/a2h_dsp"):
                elf = zf.read(elf_name)
                build_mod.verify_elf_16kb_alignment(elf, elf_name, require_stripped=True)
            self.assertTrue(zf.read("bin/helper.dex").startswith(b"dex\n"), "bin/helper.dex missing DEX magic")
            for txt_entry in ("THIRD_PARTY_NOTICES.md", "webroot/index.html"):
                self.assertNotRegex(
                    zf.read(txt_entry).decode("utf-8"),
                    r"default_custom_bg|1708187102721",
                    f"Removed built-in wallpaper ref found inside packaged ZIP entry: {txt_entry}",
                )
            with tempfile.TemporaryDirectory(prefix="a2h-apk-verify-") as td:
                apk_tmp = Path(td) / "a2h_companion.apk"
                apk_tmp.write_bytes(zf.read("companion/a2h_companion.apk"))
                build_mod.verify_apk_alignment(apk_tmp)
                with zipfile.ZipFile(apk_tmp, "r") as apk_zf:
                    apk_names = apk_zf.namelist()
                    self.assertNotIn(
                        "assets/default_custom_bg.webp",
                        apk_names,
                        "assets/default_custom_bg.webp MUST be absent from shipped companion/a2h_companion.apk!",
                    )
                    for an in apk_names:
                        self.assertNotRegex(
                            an,
                            r"default_custom_bg|1708187102721",
                            f"Forbidden removed default wallpaper entry inside APK: {an}",
                        )
                    apk_notices = apk_zf.read("assets/THIRD_PARTY_NOTICES.txt").decode("utf-8")
                    self.assertNotRegex(
                        apk_notices,
                        r"default_custom_bg|1708187102721",
                        "Removed built-in wallpaper ref found inside APK assets/THIRD_PARTY_NOTICES.txt",
                    )
                    for mod_entry, apk_entry in (
                        ("LICENSE", "assets/LICENSE.txt"),
                        ("licenses/Apache-2.0.txt", "assets/Apache-2.0.txt"),
                        ("licenses/MIT-MaterialKolor.txt", "assets/MIT-MaterialKolor.txt"),
                        ("licenses/Lucide.txt", "assets/Lucide.txt"),
                    ):
                        self.assertEqual(
                            zf.read(mod_entry),
                            apk_zf.read(apk_entry),
                            f"Packaged ZIP {mod_entry} != APK {apk_entry}",
                        )
                if apksigner:
                    jdk = Path(os.environ.get("JAVA_HOME", r"D:\Program Files\Java\jdk-21"))
                    env = {**os.environ, "JAVA_HOME": str(jdk)} if jdk.is_dir() else os.environ.copy()
                    ver = subprocess.run(
                        [str(apksigner), "verify", "--verbose", "--print-certs", str(apk_tmp)],
                        capture_output=True, text=True, check=True, env=env,
                    )
                    self.assertIn(
                        f"certificate sha-256 digest: {build_mod.PINNED_CERT_SHA256}",
                        ver.stdout.lower(),
                        "apksigner cert SHA-256 mismatch",
                    )

    def test_v2_baseline_and_keystore_untouched(self) -> None:
        self.assertTrue(KEYSTORE_PATH.is_file(), f"Signing keystore missing: {KEYSTORE_PATH}")
        ks_bytes = KEYSTORE_PATH.read_bytes()
        self.assertEqual(len(ks_bytes), KEYSTORE_SIZE, "a2h-companion.jks size changed!")
        self.assertEqual(build_mod.sha256_bytes(ks_bytes), KEYSTORE_SHA256, "a2h-companion.jks SHA-256 changed!")

        self.assertTrue(V2_LEDGER_PATH.is_file(), f"V2 baseline ledger missing: {V2_LEDGER_PATH}")
        self.assertTrue(V2_ROOT.is_dir(), f"A2HHook_v2 directory missing: {V2_ROOT}")

        expected: dict[str, tuple[str, int]] = {}
        for line in V2_LEDGER_PATH.read_text(encoding="utf-8").splitlines():
            if not line or line.startswith("#"):
                continue
            parts = line.split("  ", 2)
            self.assertEqual(len(parts), 3, f"Malformed ledger line: {line}")
            expected[parts[2]] = (parts[0], int(parts[1]))

        actual_files = sorted(p for p in V2_ROOT.rglob("*") if p.is_file())
        self.assertEqual(len(actual_files), len(expected), f"A2HHook_v2 file count changed: {len(actual_files)} vs {len(expected)}")
        total_bytes = 0
        for fpath in actual_files:
            rel = fpath.relative_to(V2_ROOT).as_posix()
            self.assertIn(rel, expected, f"Unexpected new file in A2HHook_v2: {rel}")
            exp_sha, exp_sz = expected[rel]
            sz = fpath.stat().st_size
            self.assertEqual(sz, exp_sz, f"A2HHook_v2 size mismatch for {rel}: {sz} != {exp_sz}")
            total_bytes += sz
            self.assertEqual(_common.sha256_file(fpath), exp_sha, f"A2HHook_v2 SHA-256 mismatch for {rel}")
        self.assertEqual(total_bytes, 174099704, f"A2HHook_v2 total bytes mismatch: {total_bytes}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
