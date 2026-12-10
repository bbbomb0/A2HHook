#!/usr/bin/env python3
"""Module scripts, WebUI JS/HTML hygiene, and deterministic ZIP integrity tests for A2HHook Lite v2.0."""

from __future__ import annotations

import hashlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import build as build_mod  # noqa: E402

MODULE_DIR = ROOT / "module"
WEBUI_PATH = ROOT / "webroot" / "index.html"
SHELL_SCRIPTS = ("customize.sh", "post-fs-data.sh", "service.sh", "action.sh", "uninstall.sh")
FORBIDDEN_LEGACY = ("OS2.0.203.0", "lite-identity.sha256", "commit-v5", "a2h_config_io", "A2HGameTileService")

VOID_ELEMENTS = frozenset({
    "area", "base", "br", "col", "embed", "hr", "img", "input",
    "link", "meta", "param", "source", "track", "wbr",
})


class HtmlStructureChecker(HTMLParser):
    """Verify balanced HTML tags and extract inline <script> blocks."""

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
    def test_module_prop_locked_contract(self) -> None:
        prop_path = MODULE_DIR / "module.prop"
        raw = prop_path.read_bytes()
        self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), "module.prop must not have UTF-8 BOM")
        self.assertNotIn(b"\r", raw, "module.prop must be LF-only")
        props = build_mod.parse_module_prop(prop_path)
        self.assertEqual(props["id"], "a2h_hook")
        self.assertEqual(props["name"], "A2H 音乐触感")
        self.assertEqual(props["version"], "v2.0.0-lite")
        self.assertEqual(props["versionCode"], "2000")
        self.assertEqual(props["author"], "bb_bomb")
        self.assertEqual(props["webui"], "webroot")
        self.assertEqual(props["webuiIcon"], "webui.png")
        self.assertEqual(props["build_id"], "2000-lite-v2-dynamic")

    def test_legal_meta_inf_and_icon_assets(self) -> None:
        self.assertEqual((MODULE_DIR / "META-INF/com/google/android/updater-script").read_bytes(), b"#MAGISK\n")
        ub = (MODULE_DIR / "META-INF/com/google/android/update-binary").read_bytes()
        self.assertNotIn(b"\r", ub)
        self.assertIn(b"install_module", ub)
        self.assertTrue((MODULE_DIR / "webui.png").read_bytes().startswith(b"\x89PNG\r\n\x1a\n"))
        for rel in ("LICENSE", "THIRD_PARTY_NOTICES.md", "licenses/Apache-2.0.txt", "licenses/Lucide.txt"):
            data = (MODULE_DIR / rel).read_bytes()
            self.assertFalse(data.startswith(b"\xef\xbb\xbf"), f"BOM in {rel}")
            self.assertNotIn(b"\r", data, f"CR in {rel}")
            data.decode("utf-8")

    def test_shell_scripts_hygiene_and_syntax(self) -> None:
        sh_exe = shutil.which("sh")
        if not sh_exe and Path(r"C:\Program Files\Git\bin\sh.exe").is_file():
            sh_exe = r"C:\Program Files\Git\bin\sh.exe"
        self.assertIsNotNone(sh_exe, "POSIX sh binary required to run sh -n syntax checks")
        total_lines = 0
        for name in SHELL_SCRIPTS:
            path = MODULE_DIR / name
            raw = path.read_bytes()
            self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), f"BOM in {name}")
            self.assertNotIn(b"\r", raw, f"CRLF/CR in {name}")
            text = raw.decode("utf-8")
            lines = text.splitlines()
            total_lines += len(lines)
            self.assertTrue(lines and lines[0] == "#!/system/bin/sh", f"{name} missing #!/system/bin/sh")
            for forbidden in FORBIDDEN_LEGACY:
                self.assertNotIn(forbidden, text, f"Forbidden legacy token {forbidden!r} in {name}")
            if sh_exe:
                res = subprocess.run([sh_exe, "-n", str(path)], capture_output=True, text=True)
                self.assertEqual(res.returncode, 0, f"sh -n failed for {name}: {res.stderr}")

        # Verify key behavioral & bulletproofing contracts in each script
        cust = (MODULE_DIR / "customize.sh").read_text(encoding="utf-8")
        self.assertIn("umask 022", cust)
        self.assertIn("--migrate-v1", cust)
        self.assertIn(build_mod.PINNED_CERT_SHA256, cust)
        self.assertIn("chmod 0700", cust)
        self.assertIn("helper.dex", cust)
        self.assertIn("config.json", cust)
        self.assertIn("pm install --user 0 -r -S", cust)

        pfd = (MODULE_DIR / "post-fs-data.sh").read_text(encoding="utf-8")
        self.assertIn("umask 022", pfd)

        svc = (MODULE_DIR / "service.sh").read_text(encoding="utf-8")
        self.assertIn("umask 022", svc)
        self.assertIn("--daemon", svc)
        self.assertIn("/data/local/tmp/a2h_v2", svc)
        self.assertIn("chmod 0700", svc)
        self.assertIn("a2hctl\" version", svc)
        self.assertIn("</dev/null >/dev/null 2>&1 &", svc)
        self.assertNotRegex(svc, r"(?m)^[^#]*\b(?:kill|killall|pkill)\b", "service.sh must never kill an already-healthy live a2hd")

        act = (MODULE_DIR / "action.sh").read_text(encoding="utf-8")
        self.assertIn("umask 022", act)
        self.assertIn("status --json", act)
        self.assertIn("toggle-mode", act)
        self.assertIn("reprobe", act)

        uni = (MODULE_DIR / "uninstall.sh").read_text(encoding="utf-8")
        self.assertIn("umask 022", uni)
        self.assertIn("rollback", uni)
        self.assertIn("shutdown", uni)
        self.assertIn("AudioWatchEvents", uni)
        self.assertIn("a2h_hook_v2_cleanup.sh", uni)
        self.assertIn("io.github.bbbomb0.a2hhook", uni)

        # Ensure drastic reduction from v1.5.9.8's 5,100 lines
        self.assertLessEqual(total_lines, 360, f"Module scripts grew too large: {total_lines} lines")

    def test_webui_html_offline_and_node_js_check(self) -> None:
        raw = WEBUI_PATH.read_bytes()
        self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), "WebUI must not have BOM")
        self.assertNotIn(b"\r", raw, "WebUI must be LF-only")
        self.assertLess(len(raw), 64 * 1024, f"WebUI exceeds 64 KB target: {len(raw)} bytes")

        html = raw.decode("utf-8")
        self.assertNotRegex(html, r"@import\s+url\(|url\(\s*['\"]?https?://", "External CSS CDN load forbidden")
        self.assertNotRegex(html, r"\bconst\s+vib\s*=|\bvib\(", "Broken legacy vib() helper must be removed")
        self.assertNotIn("cmd vibrator vibrate", html, "Blocking legacy vibrator fallback must be removed")
        self.assertNotIn("?.haptic(", html, "Non-existent ksu.haptic() call must be removed")
        for old_cyber in ("#090B0F", "#22D3EE"):
            self.assertNotIn(old_cyber, html, f"Legacy cyber-slate/neon-cyan token {old_cyber!r} must be replaced")
        for forbidden in FORBIDDEN_LEGACY:
            self.assertNotIn(forbidden, html, f"Legacy reference {forbidden!r} found in WebUI")

        # Required Authentic HyperOS / Miuix 0.9.4 design, accordions, haptics, perf, ARIA & protocol landmarks
        for token in (
            "#F7F7F7", "#000000", "#242424", "#3482FF", "#277AF7", "#8C93B0", "#787E96",
            "data-accent", "澎湃蓝", "晴空青", "松石绿", "星云紫", "落日橙",
            ".topbar", ".small-title", "scale(1.127)", "grid-template-rows:0fr",
            "aria-expanded", "aria-controls",
            "控制台", "应用", "实验室",
            "a2hctl", "commit --stdin", "base64 -d", "ksu://icon/",
            "prefers-reduced-motion", "预览模式", "backdrop-filter",
            "cmd vibrator_manager synced -f -B -u",
            "显示系统应用", "showSys=0", "完整版", "扬声器原厂触感",
            ".app-row", "content-visibility:auto", "contain-intrinsic-size:auto 66px",
            'loading="lazy" decoding="async"', "ResizeObserver", "devicePixelRatio",
            "visibilitychange", 'role="tablist"', 'role="tab"', 'aria-selected', 'aria-label',
        ):
            self.assertIn(token, html, f"WebUI missing required token: {token}")

        checker = HtmlStructureChecker()
        checker.feed(html)
        checker.close()
        self.assertEqual(checker.external_resources, [], f"External CDN resources found: {checker.external_resources}")
        self.assertEqual(checker.errors, [], f"HTML tag mismatch: {checker.errors}")
        self.assertEqual(checker.stack, [], f"Unclosed HTML tags: {checker.stack}")
        self.assertGreaterEqual(len(checker.scripts), 1, "Expected inline <script> block(s)")

        node = shutil.which("node")
        self.assertIsNotNone(node, "Node.js is required to syntax-check WebUI inline JavaScript")
        with tempfile.TemporaryDirectory(prefix="a2h-webui-check-") as td:
            for idx, script in enumerate(checker.scripts):
                js_file = Path(td) / f"inline_{idx}.js"
                js_file.write_text(script, encoding="utf-8", newline="\n")
                res = subprocess.run([node, "--check", str(js_file)], capture_output=True, text=True)
                self.assertEqual(res.returncode, 0, f"node --check failed on script #{idx}:\n{res.stderr}")

            # Verify exact native config_store.c pool byte parity (sum(len(pkg)+1), cap check +1 <= 624)
            m_pb = re.search(r"const pBytes=[^\n]+", html)
            m_pf = re.search(r"const pFit=[^\n]+", html)
            self.assertIsNotNone(m_pb, "pBytes helper missing")
            self.assertIsNotNone(m_pf, "pFit helper missing")
            probe_js = (
                "const u8=s=>new TextEncoder().encode(s).length;\n"
                f"{m_pb.group(0)}\n{m_pf.group(0)}\n"
                "const two=[{package:'com.kugou.android',enabled:true},{package:'com.tencent.qqmusic',enabled:true}];\n"
                "if(pBytes(two)!==38)throw new Error('2-app mismatch: '+pBytes(two));\n"
                "const off=['com.kugou.android','com.tencent.qqmusic','com.netease.cloudmusic','cn.kuwo.player','com.miui.player','com.luna.music'].map(p=>({package:p,enabled:true}));\n"
                "if(pBytes(off)!==107)throw new Error('6-app mismatch: '+pBytes(off));\n"
                "if(pBytes([])!==0)throw new Error('empty mismatch');\n"
                "const fit=[{package:'a'.repeat(622),enabled:true}];\n"
                "if(!pFit(fit,624))throw new Error('623 payload + 1 NUL should fit 624');\n"
                "const full=[{package:'a'.repeat(623),enabled:true}];\n"
                "if(pFit(full,624))throw new Error('624 payload + 1 NUL must exceed 624');\n"
            )
            res = subprocess.run([node, "-e", probe_js], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, f"WebUI pool byte parity check failed:\n{res.stderr}")

            # Behavioral runtime verification in Node.js VM (DPR cap, rAF/poll pause, haptics concurrency, 560-app scroll/debounce)
            runtime_test = Path(td) / "runtime_smoke.js"
            runtime_test.write_text(
                r"""
const fs = require('fs');
const vm = require('vm');
const js = fs.readFileSync(process.argv[2], 'utf8');

const els = new Map();
function makeEl(id) {
  const listeners = {}, attrs = {}, cls = new Set();
  return {
    id, hidden: false, textContent: '', value: '', checked: false,
    width: 0, height: 0, scrollTop: 0, scrollHeight: 0, offsetWidth: 100,
    dataset: { mode: 'whitelist', theme: 'dark', themeMode: 'system' },
    style: { setProperty(){}, width: '' },
    classList: { add(c){cls.add(c);}, remove(c){cls.delete(c);}, toggle(c,v){v?cls.add(c):cls.delete(c);}, contains(c){return cls.has(c);} },
    set className(v){ cls.clear(); String(v).split(/\s+/).filter(Boolean).forEach(x=>cls.add(x)); },
    get className(){ return [...cls].join(' '); },
    set innerHTML(v){ this._html = String(v); },
    get innerHTML(){ return this._html || ''; },
    setAttribute(k,v){ attrs[k] = String(v); },
    getAttribute(k){ return attrs[k]; },
    addEventListener(t,f){ (listeners[t]||(listeners[t]=[])).push(f); },
    dispatch(t, e){ (listeners[t]||[]).forEach(f=>f(e)); },
    querySelectorAll(){ return []; },
    closest(){ return null; },
    getBoundingClientRect(){ return { left: 0, top: 0, width: 380, height: 220 }; },
    getContext(){ return { setTransform(){}, clearRect(){}, createRadialGradient(){return {addColorStop(){}};}, fillRect(){}, beginPath(){}, moveTo(){}, lineTo(){}, closePath(){}, stroke(){}, arc(){} }; },
    focus(){}
  };
}
const docListeners = {};
const doc = {
  hidden: false,
  documentElement: makeEl('html'),
  body: makeEl('body'),
  getElementById(id){ if(!els.has(id)) els.set(id, makeEl(id)); return els.get(id); },
  createElement(tag){ return makeEl(tag); },
  addEventListener(t,f){ (docListeners[t]||(docListeners[t]=[])).push(f); },
  dispatch(t){ (docListeners[t]||[]).forEach(f=>f()); }
};

let rafActive = 0, rafCbs = new Map(), rafId = 0, reducedMotion = false;
let activeIntervals = new Set(), hapShellCalls = 0, hapMaxConcurrent = 0, hapCurConcurrent = 0, hapPending = [];
const mockState = {schema:2,sync_state:'verified_active',desired_revision:91,applied_revision:91,verified_revision:91,config:{schema:2,revision:91,mode:'whitelist',logging:true,whitelist:['com.kugou.android','com.tencent.qqmusic','com.netease.cloudmusic','cn.kuwo.player','com.miui.player','com.luna.music'].map(p=>({package:p,enabled:true})),routes:{speaker:{enabled:true}}},pool:{active_count:6,total_count:6,bytes_used:107,bytes_max:624,double_buffered:true},hal:{process:'audio',pid:1452,build_id:'08e7',page_size:4096,tier1_offsets_ok:true,struct_offsets:{},rollback_armed:true,restarts_recovered:0},hardware:{a2h_prop:2,haptics_source:'A2H'},playback:{playing:true},routes:{speaker:{capability:'supported',active:true,verified:true,latency_ms:12}},last_error:null};
const userPkgs = Array.from({length:251}, (_,i)=>'com.user.app'+i);
const sysPkgs = Array.from({length:309}, (_,i)=>'com.android.sys'+i);

const winListeners = {};
const ctx = {
  document: doc, console, TextEncoder,
  btoa: s => Buffer.from(s, 'binary').toString('base64'),
  localStorage: { _m:{}, getItem(k){return this._m[k]??null;}, setItem(k,v){this._m[k]=String(v);} },
  sessionStorage: { _m:{}, getItem(k){return this._m[k]??null;}, setItem(k,v){this._m[k]=String(v);} },
  performance: { now: () => Date.now() },
  devicePixelRatio: 3, scrollY: 0, innerHeight: 800,
  matchMedia: q => ({ matches: q.includes('reduce') ? reducedMotion : true, addEventListener(){} }),
  ResizeObserver: class { constructor(cb){ this.cb = cb; } observe(){} },
  requestAnimationFrame: cb => { rafActive++; const id = ++rafId; rafCbs.set(id, cb); return id; },
  cancelAnimationFrame: id => { if(rafCbs.delete(id)) rafActive--; },
  setTimeout, clearTimeout,
  setInterval: (fn, ms) => { const id = setInterval(fn, ms); activeIntervals.add(id); return id; },
  clearInterval: id => { clearInterval(id); activeIntervals.delete(id); },
  addEventListener(t,f){ (winListeners[t]||(winListeners[t]=[])).push(f); },
  dispatchWin(t){ (winListeners[t]||[]).forEach(f=>f()); },
  scrollTo(){},
  ksu: {
    listPackages: t => t === 'user' ? JSON.stringify(userPkgs) : JSON.stringify(sysPkgs),
    getPackagesInfo: arr => JSON.stringify(JSON.parse(arr).map(p => ({ packageName: p, appLabel: p.split('.').pop(), isSystem: p.startsWith('com.android.') }))),
    exec: (cmd, _opts, cbName) => {
      const m = cmd.match(/__A2H_RC_\d+__/); const mk = m ? m[0] : '';
      if (cmd.includes('cmd vibrator_manager')) {
        hapShellCalls++; hapCurConcurrent++;
        if (hapCurConcurrent > hapMaxConcurrent) hapMaxConcurrent = hapCurConcurrent;
        hapPending.push(() => { hapCurConcurrent--; ctx.window[cbName](0, '\n' + mk + '0\n', ''); });
      } else if (cmd.includes('status --json')) {
        setTimeout(() => ctx.window[cbName](0, JSON.stringify(mockState) + '\n' + mk + '0\n', ''), 5);
      } else {
        setTimeout(() => ctx.window[cbName](0, '{}\n' + mk + '0\n', ''), 5);
      }
    }
  }
};
ctx.window = ctx;
vm.runInNewContext(js, ctx);

setTimeout(async () => {
  try {
    const cv = doc.getElementById('cv');
    if (cv.width !== 760 || cv.height !== 440) throw new Error('DPR cap failed: ' + cv.width + 'x' + cv.height);
    if (rafActive !== 1) throw new Error('Expected 1 active rAF on console, got ' + rafActive);
    if (activeIntervals.size !== 1) throw new Error('Expected 1 active poll interval, got ' + activeIntervals.size);
    if (doc.getElementById('mt').content !== '#000000') throw new Error('Expected OLED #000000 theme-color in dark mode, got ' + doc.getElementById('mt').content);

    // Collapsing sticky topbar hysteresis check
    ctx.scrollY = 48; ctx.dispatchWin('scroll');
    if (!doc.getElementById('topBar').classList.contains('compact')) throw new Error('Topbar did not compact on scroll > 28');
    ctx.scrollY = 0; ctx.dispatchWin('scroll');
    if (doc.getElementById('topBar').classList.contains('compact')) throw new Error('Topbar did not restore on scroll < 10');

    const drainHap = async () => {
      for (let k = 0; k < 6; k++) {
        while (hapPending.length) hapPending.shift()();
        await new Promise(r => setTimeout(r, 8));
        if (!hapPending.length) break;
      }
      hapShellCalls = 0; hapMaxConcurrent = 0;
    };

    // Inline accordion toggle + sessionStorage persistence check
    if (doc.getElementById('acc-speaker').classList.contains('open')) throw new Error('Speaker accordion should default collapsed');
    doc.getElementById('ach-speaker').onclick();
    if (!doc.getElementById('acc-speaker').classList.contains('open') || doc.getElementById('ach-speaker').getAttribute('aria-expanded') !== 'true') {
      throw new Error('Speaker accordion did not open with aria-expanded=true');
    }
    if (!JSON.parse(ctx.sessionStorage.getItem('a2h_v2_acc')).speaker) throw new Error('Accordion state not persisted in sessionStorage');
    await drainHap();

    // Appearance sheet: light theme + accent preset persistence (no preview box)
    doc.getElementById('tb').onclick();
    doc.getElementById('sTm').onclick({ target: { closest: () => ({ dataset: { tm: 'light' } }) } });
    if (doc.getElementById('mt').content !== '#F7F7F7' || doc.documentElement.dataset.theme !== 'light') {
      throw new Error('Light mode failed: theme=' + doc.documentElement.dataset.theme + ' mt=' + doc.getElementById('mt').content);
    }
    doc.getElementById('acRow').onclick({ target: { closest: () => ({ dataset: { accC: 'purple' } }) } });
    if (doc.documentElement.dataset.accent !== 'purple' || ctx.localStorage.getItem('a2h_v2_accent') !== 'purple') {
      throw new Error('Accent persistence failed: ' + doc.documentElement.dataset.accent);
    }
    doc.getElementById('shx').onclick();
    await drainHap();

    doc.hidden = true; doc.dispatch('visibilitychange');
    if (rafActive !== 0 || activeIntervals.size !== 0) throw new Error('Failed to pause rAF/poll when hidden');

    doc.hidden = false; doc.dispatch('visibilitychange');
    if (rafActive !== 1 || activeIntervals.size !== 1) throw new Error('Failed to resume rAF/poll when visible');

    const hc = doc.getElementById('hc');
    for (let i = 0; i < 10; i++) hc.dispatch('pointerdown', { clientX: 50 + i, clientY: 50, target: { closest: () => null } });
    if (hapMaxConcurrent !== 1 || hapShellCalls !== 1) throw new Error('Haptics pileup: max=' + hapMaxConcurrent + ' calls=' + hapShellCalls);
    hapPending.shift()();
    await new Promise(r => setTimeout(r, 15));
    if (hapShellCalls !== 2 || hapMaxConcurrent !== 1) throw new Error('Coalesced ripple failed: calls=' + hapShellCalls + ' max=' + hapMaxConcurrent);
    hapPending.shift()();
    await new Promise(r => setTimeout(r, 15));

    doc.getElementById('np').onclick({ target: { closest: () => ({ dataset: { t: 'apps' } }) } });
    if (rafActive !== 0) throw new Error('rAF did not pause on Apps tab');
    await new Promise(r => setTimeout(r, 30));
    const alOff = (doc.getElementById('al').innerHTML.match(/class="app-row/g) || []).length;
    if (alOff < 251 || alOff > 265) throw new Error('showSys=0 count mismatch: ' + alOff);
    if (doc.getElementById('cb').textContent !== '107/624 B') throw new Error('Byte parity mismatch: ' + doc.getElementById('cb').textContent);

    doc.getElementById('sysT').onchange({ target: { checked: true, setAttribute(){} } });
    const alOn = (doc.getElementById('al').innerHTML.match(/class="app-row/g) || []).length;
    if (alOn < 560) throw new Error('showSys=1 count mismatch: ' + alOn);
    if (!doc.getElementById('al').innerHTML.includes('loading="lazy" decoding="async"')) throw new Error('Missing lazy+async');

    // Single-open inline per-app detail strip check
    doc.getElementById('al').onclick({ target: { closest: s => s === '[data-exp]' ? { dataset: { exp: 'com.user.app0' } } : null } });
    if (!doc.getElementById('al').innerHTML.includes('class="app-det') || !doc.getElementById('al').innerHTML.includes('复制包名')) {
      throw new Error('Inline per-app detail strip did not expand');
    }

    doc.getElementById('as').oninput({ target: { value: 'sys300' } });
    if ((doc.getElementById('al').innerHTML.match(/class="app-row/g) || []).length !== alOn) throw new Error('Search not debounced');
    await new Promise(r => setTimeout(r, 85));
    if ((doc.getElementById('al').innerHTML.match(/class="app-row/g) || []).length !== 1) throw new Error('Debounced search filter failed');

    reducedMotion = true;
    doc.getElementById('np').onclick({ target: { closest: () => ({ dataset: { t: 'console' } }) } });
    if (rafActive !== 0) throw new Error('rAF did not stay 0 with prefers-reduced-motion');

    activeIntervals.forEach(id => clearInterval(id));
  } catch (err) {
    activeIntervals.forEach(id => clearInterval(id));
    console.error(err);
    process.exit(1);
  }
}, 40);
""",
                encoding="utf-8",
                newline="\n",
            )
            res = subprocess.run([node, str(runtime_test), str(Path(td) / "inline_0.js")], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, f"WebUI Node.js runtime smoke test failed:\n{res.stderr}\n{res.stdout}")

    def test_deterministic_zip_packaging_and_tamper_rejection(self) -> None:
        with tempfile.TemporaryDirectory(prefix="a2h-stage-mock-") as td:
            td_path = Path(td)
            stage = td_path / "stage"
            (stage / "bin").mkdir(parents=True)
            (stage / "companion").mkdir(parents=True)

            # Synthetic staged artifacts for deterministic packaging unit test
            (stage / "bin" / "a2hd").write_bytes(b"\x7fELF\x02\x01\x01\x00" + b"\x00" * 56)
            (stage / "bin" / "a2hctl").write_bytes(b"\x7fELF\x02\x01\x01\x00" + b"\x00" * 56)
            (stage / "bin" / "helper.dex").write_bytes(b"dex\n035\x00" + b"\x00" * 56)
            apk_bytes = b"PK\x03\x04mock-signed-apk-payload"
            (stage / "companion" / "a2h_companion.apk").write_bytes(apk_bytes)
            apk_sha = hashlib.sha256(apk_bytes).hexdigest()
            (stage / "companion" / "apk-identity").write_text(
                f"A2H_APK_IDENTITY 1\n2000\n{build_mod.PINNED_CERT_SHA256}\n{apk_sha}\n",
                encoding="ascii",
                newline="\n",
            )

            zip1 = build_mod.package_module(ROOT, stage, td_path / "out1.zip", quiet=True)
            zip2 = build_mod.package_module(ROOT, stage, td_path / "out2.zip", quiet=True)
            self.assertEqual(zip1.read_bytes(), zip2.read_bytes(), "Packaged ZIP must be byte-for-byte deterministic")
            build_mod.verify_zip(zip1, expected_version_code="2000")

            # Tamper test: mutating APK without updating apk-identity MUST fail closed
            (stage / "companion" / "a2h_companion.apk").write_bytes(apk_bytes + b"tampered")
            with self.assertRaises(ValueError):
                build_mod.package_module(ROOT, stage, td_path / "bad.zip", quiet=True)

    def test_real_packaged_zip_if_present(self) -> None:
        real_zip = ROOT / "build" / "out" / build_mod.DEFAULT_ZIP_NAME
        if not real_zip.is_file():
            self.skipTest(f"Real release ZIP not built yet: {real_zip}")
        build_mod.verify_zip(real_zip, expected_version_code="2000")
        with zipfile.ZipFile(real_zip, "r") as zf:
            for elf_name in ("bin/a2hd", "bin/a2hctl"):
                elf = zf.read(elf_name)
                build_mod.verify_elf_16kb_alignment(elf, elf_name)
            self.assertTrue(zf.read("bin/helper.dex").startswith(b"dex\n"), "bin/helper.dex missing DEX magic")
            with tempfile.TemporaryDirectory(prefix="a2h-apk-align-") as td:
                apk_tmp = Path(td) / "a2h_companion.apk"
                apk_tmp.write_bytes(zf.read("companion/a2h_companion.apk"))
                build_mod.verify_apk_alignment(apk_tmp)


if __name__ == "__main__":
    unittest.main(verbosity=2)
