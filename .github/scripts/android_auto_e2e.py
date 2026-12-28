#!/usr/bin/env python3
"""Android Auto (Desktop Head Unit) E2E driver for the car emulator job.

Runs inside GitHub Actions while an x86_64 google_apis_playstore emulator is attached.
It installs the pinned Android Auto bundle and the debug app, provisions Android Auto
through its settings UI, starts the headless Desktop Head Unit and captures screenshots
plus logs as build artifacts.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shlex
import shutil
import signal
import subprocess
import sys
import time
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "build" / "outputs" / "car-e2e"
APK_DIR = ROOT / "build" / "android-auto-apks"
APP_APK = ROOT / "build" / "apk" / "app-debug.apk"
FIXTURE_SESSION = json.loads(
    (ROOT / "fixtures" / "bridge" / "session-with-pages.json").read_text(encoding="utf-8")
)["sessions"][0]


def log(message: str) -> None:
    print(f"[car-e2e] {message}", flush=True)


def run(cmd: list[str], timeout: int = 120, check: bool = False) -> subprocess.CompletedProcess:
    cp = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if check and cp.returncode != 0:
        raise RuntimeError(f"{' '.join(cmd)} failed ({cp.returncode}): {cp.stderr.strip() or cp.stdout.strip()}")
    return cp


def adb(*args: str, timeout: int = 120, check: bool = False) -> subprocess.CompletedProcess:
    return run(["adb", *args], timeout=timeout, check=check)


def shell(cmd: str, timeout: int = 120, check: bool = False) -> str:
    cp = adb("shell", cmd, timeout=timeout, check=check)
    return cp.stdout.strip()


def q(value: str) -> str:
    return shlex.quote(value)


def screenshot(name: str) -> None:
    target = OUT / name
    cp = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    if cp.returncode == 0 and cp.stdout:
        target.write_bytes(cp.stdout)
        log(f"screenshot {target.name} ({len(cp.stdout)} bytes)")
    else:
        log(f"screenshot {name} failed: {cp.stderr.decode('utf-8', 'replace')}")


class Ui:
    def __init__(self) -> None:
        self.seq = 0
        self.last_hash = ""

    def dump(self, tag: str = "ui") -> list[dict]:
        text = ""
        for attempt in range(3):
            adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml", timeout=40)
            cp = subprocess.run(["adb", "exec-out", "cat", "/sdcard/window_dump.xml"], capture_output=True, timeout=30)
            if cp.returncode == 0 and cp.stdout.lstrip().startswith(b"<?xml"):
                text = cp.stdout.decode("utf-8", "replace")
                break
            time.sleep(0.5)
        if not text:
            log(f"uiautomator dump failed for {tag}")
            return []
        digest = hashlib.sha256(text.encode()).hexdigest()[:12]
        if digest != self.last_hash:
            self.seq += 1
            path = OUT / f"ui-{self.seq:03d}-{tag}.xml"
            path.write_text(text, encoding="utf-8")
            self.last_hash = digest
        try:
            root = ET.fromstring(text)
        except ET.ParseError:
            return []
        nodes = []
        for elem in root.iter("node"):
            bounds = elem.attrib.get("bounds", "")
            match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
            if not match:
                continue
            x1, y1, x2, y2 = map(int, match.groups())
            nodes.append(
                {
                    "text": elem.attrib.get("text", ""),
                    "desc": elem.attrib.get("content-desc", ""),
                    "rid": elem.attrib.get("resource-id", ""),
                    "package": elem.attrib.get("package", ""),
                    "clickable": elem.attrib.get("clickable", "false") == "true",
                    "checked": elem.attrib.get("checked", ""),
                    "checkable": elem.attrib.get("checkable", "false") == "true",
                    "bounds": (x1, y1, x2, y2),
                    "center": ((x1 + x2) // 2, (y1 + y2) // 2),
                }
            )
        return nodes

    @staticmethod
    def describe(nodes: list[dict], limit: int = 80) -> str:
        lines = []
        for n in nodes:
            label = n["text"] or n["desc"] or n["rid"]
            if not label:
                continue
            lines.append(
                f"{label!r} pkg={n['package']} clickable={n['clickable']} checkable={n['checkable']} "
                f"checked={n['checked']} bounds={n['bounds']}"
            )
            if len(lines) >= limit:
                break
        return "\n".join(lines)

    def find(self, nodes: list[dict], candidates: list[str]) -> dict | None:
        wanted = [c.strip().casefold() for c in candidates if c.strip()]
        for n in nodes:
            for field in (n["text"], n["desc"]):
                if field.strip().casefold() in wanted:
                    return n
        for n in nodes:
            label = f"{n['text']} {n['desc']}".casefold()
            if any(c in label for c in wanted):
                return n
        return None

    def find_button(self, nodes: list[dict], candidates: list[str]) -> dict | None:
        """Find a dialog button by its exact label, never a sentence containing the word."""
        wanted = {c.strip().casefold() for c in candidates if c.strip()}
        for n in nodes:
            for field in (n["text"], n["desc"]):
                if field.strip().casefold() in wanted:
                    return n
        return None

    def find_text(self, candidates: list[str], timeout: float = 15, tag: str = "find") -> dict | None:
        deadline = time.time() + timeout
        while time.time() < deadline:
            nodes = self.dump(tag)
            found = self.find(nodes, candidates)
            if found:
                return found
            time.sleep(0.7)
        return None


def tap(x: int, y: int) -> None:
    shell(f"input tap {x} {y}")


def tap_node(node: dict) -> None:
    x, y = node["center"]
    log(f"tap {x},{y} ({node['text'] or node['desc'] or node['rid']!r})")
    tap(x, y)


def wait_boot() -> None:
    log("waiting for emulator boot")
    deadline = time.time() + 240
    while time.time() < deadline:
        if "1" in shell("getprop sys.boot_completed"):
            break
        time.sleep(2)
    else:
        raise RuntimeError("emulator did not boot")
    time.sleep(3)
    shell("wm dismiss-keyguard")
    shell("input keyevent 82")
    shell("settings put global window_animation_scale 0")
    shell("settings put global transition_animation_scale 0")
    shell("settings put global animator_duration_scale 0")
    shell("settings put system screen_off_timeout 2147483647")
    shell("settings put global stay_on_while_plugged_in 7")
    shell("svc power stayon true")
    shell("locksettings set-disabled true")
    shell("settings put global font_scale 1.0")
    shell("settings put global hide_error_dialogs 1")
    shell("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
    log(f"boot complete: {shell('getprop ro.build.version.release')} / {shell('getprop ro.product.cpu.abilist')}")


def install_packages() -> None:
    apks = [
        APK_DIR / "base.apk",
        APK_DIR / "split_config.x86_64.apk",
        APK_DIR / "split_config.xxhdpi.apk",
        APK_DIR / "split_config.en.apk",
    ]
    missing = [str(p) for p in apks if not p.is_file()]
    if missing:
        raise RuntimeError(f"missing Android Auto splits: {missing}")
    if not APP_APK.is_file():
        raise RuntimeError(f"missing app APK: {APP_APK}")
    log("installing Android Auto splits")
    cp = adb("install-multiple", "-r", "-d", *[str(p) for p in apks], timeout=300)
    log((cp.stdout + cp.stderr).strip())
    if cp.returncode != 0:
        raise RuntimeError("Android Auto install failed")
    log("installing debug app APK")
    cp = adb("install", "-r", str(APP_APK), timeout=180)
    log((cp.stdout + cp.stderr).strip())
    if cp.returncode != 0:
        raise RuntimeError("app install failed")
    version = shell("dumpsys package com.google.android.projection.gearhead | grep -m1 versionName")
    flags = shell("dumpsys package com.google.android.projection.gearhead | grep -m1 flags=")
    log(f"Android Auto {version} / {flags}")
    shell("settings put global ae_debug_bridge_url http://127.0.0.1:8765")
    cp = adb("reverse", "tcp:8765", "tcp:8765")
    log(f"adb reverse 8765: {(cp.stdout + cp.stderr).strip()}")


def dismiss_anr(ui: Ui) -> bool:
    nodes = ui.dump("anr-check")
    if any("isn't responding" in f"{n['text']} {n['desc']}".lower() or "reagiert nicht" in f"{n['text']} {n['desc']}".lower() for n in nodes):
        button = ui.find(nodes, ["Wait", "Close app", "Warten", "App schließen"])
        if button:
            log("dismissing ANR dialog")
            tap_node(button)
            time.sleep(1)
            return True
    return False


def open_android_auto_settings(ui: Ui) -> None:
    log("opening Android Auto settings")
    dismiss_anr(ui)
    shell("am force-stop com.google.android.projection.gearhead")
    shell("am start -W -a com.android.settings.action.IA_SETTINGS -p com.google.android.projection.gearhead")
    time.sleep(2)
    dismiss_anr(ui)
    screenshot("01-aa-settings.png")


def scroll_to_version(ui: Ui) -> dict:
    for step in range(8):
        if dismiss_anr(ui):
            continue
        nodes = ui.dump(f"settings-scroll-{step}")
        found = ui.find(nodes, ["Version"])
        if found:
            log(f"found Version row at {found['bounds']}")
            return found
        width, height = screen_size()
        shell(f"input swipe {width // 2} {int(height * 0.78)} {width // 2} {int(height * 0.28)} 300")
        time.sleep(0.8)
    raise RuntimeError("Version row not found in Android Auto settings")


def screen_size() -> tuple[int, int]:
    out = shell("wm size")
    match = re.search(r"(\d+)x(\d+)", out)
    if not match:
        return 1080, 2400
    return int(match.group(1)), int(match.group(2))


def enable_developer_mode(ui: Ui) -> None:
    log("enabling Android Auto developer mode")
    node = scroll_to_version(ui)
    screenshot("02-aa-version.png")
    accepted = False
    for i in range(12):
        tap_node(node)
        time.sleep(0.4)
        nodes = ui.dump(f"devmode-tap-{i}")
        dialog_text = ui.find(nodes, ["development settings", "You are now a developer", "Allow development"])
        confirm = ui.find_button(nodes, ["OK", "Allow", "Yes", "Agree"])
        # Only a real dialog counts: a plain substring match on "Allow" would hit the
        # notification permission row's description on the settings screen instead.
        if dialog_text and confirm:
            tap_node(confirm)
            log("accepted development settings dialog")
            accepted = True
            time.sleep(1)
            break
    if not accepted:
        log("development settings dialog did not appear while tapping Version")
    screenshot("03-aa-after-devmode.png")
    nodes = ui.dump("after-devmode")
    log("UI after developer mode:\n" + ui.describe(nodes))
    if ui.find(nodes, ["Turn off notifications", "Turn off"]):
        cancel = ui.find_button(nodes, ["Cancel", "No", "Keep on"])
        if cancel:
            log("dismissing unexpected confirmation dialog")
            tap_node(cancel)
            time.sleep(1)


def open_overflow(ui: Ui, tag: str) -> None:
    nodes = ui.dump(tag)
    node = ui.find(nodes, ["More options", "More", "Menu", "Options"])
    if node:
        tap_node(node)
    else:
        width, _ = screen_size()
        log("overflow node not found, tapping top-right")
        tap(width - 70, 170)
    time.sleep(1)
    screenshot(f"{tag}.png")


def find_overflow_item(ui: Ui, candidates: list[str], tag: str, attempts: int = 3) -> dict | None:
    for attempt in range(attempts):
        suffix = "" if attempt == 0 else f"-retry-{attempt}"
        open_overflow(ui, f"{tag}{suffix}")
        nodes = ui.dump(f"{tag}-items{suffix}")
        log(f"{tag} items{suffix}:\n" + ui.describe(nodes))
        item = ui.find(nodes, candidates)
        if item:
            return item
        time.sleep(1)
    return None


def configure_android_auto(ui: Ui) -> None:
    open_android_auto_settings(ui)
    enable_developer_mode(ui)

    log("enabling Unknown sources")
    dev = find_overflow_item(ui, ["Developer settings"], "04-overflow-menu")
    if not dev:
        raise RuntimeError("Developer settings entry not found in overflow menu")
    tap_node(dev)
    time.sleep(1.5)
    screenshot("05-developer-settings.png")
    nodes = ui.dump("developer-settings")
    log("developer settings:\n" + ui.describe(nodes))
    unknown = ui.find(nodes, ["Unknown sources", "Add new cars to Android Auto"])
    if not unknown:
        raise RuntimeError("Unknown sources toggle not found")
    log(f"unknown sources node checked={unknown['checked']} checkable={unknown['checkable']}")
    if unknown["checked"] != "true":
        tap_node(unknown)
        time.sleep(1)
        nodes = ui.dump("unknown-sources-after")
        after = ui.find(nodes, ["Unknown sources", "Add new cars to Android Auto"])
        log(f"unknown sources after click checked={after['checked'] if after else None}")
    shell("input keyevent 4")
    time.sleep(1)

    log("starting head unit server")
    server = find_overflow_item(ui, ["Start head unit server", "Head unit server"], "06-overflow-before-server")
    if not server:
        # Maybe still inside Developer settings; go back to the main settings screen.
        shell("input keyevent 4")
        time.sleep(1)
        server = find_overflow_item(
            ui, ["Start head unit server", "Head unit server"], "06b-overflow-before-server"
        )
    if not server:
        raise RuntimeError("Start head unit server entry not found")
    tap_node(server)
    time.sleep(2)
    screenshot("07-head-unit-server.png")
    for attempt in range(10):
        if port_listening(5277):
            log("head unit server is listening on 5277")
            return
        time.sleep(1)
    raise RuntimeError("port 5277 not listening after Start head unit server")


def port_listening(port: int) -> bool:
    out = shell("cat /proc/net/tcp /proc/net/tcp6")
    needle = f":{port:04X}"
    for line in out.splitlines():
        fields = line.split()
        if len(fields) > 3 and fields[1].endswith(needle) and fields[3] == "0A":
            return True
    return False


def grant_notification_listener() -> None:
    component = (
        "com.google.android.projection.gearhead/"
        "com.google.android.gearhead.notifications."
        "SharedNotificationListenerManager$ListenerService"
    )
    shell(f"cmd notification allow_listener {q(component)}")
    log("granted Android Auto notification listener")


class Dhu:
    def __init__(self, log_path: Path) -> None:
        sdk = Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or "/usr/local/lib/android/sdk")
        self.dir = sdk / "extras" / "google" / "auto"
        binary = self.dir / "desktop-head-unit"
        if not binary.is_file():
            raise RuntimeError(f"Desktop Head Unit not found at {binary}")
        binary.chmod(binary.stat().st_mode | 0o111)
        config = next(
            (self.dir / rel for rel in ("config/default_720p.ini", "config/default.ini") if (self.dir / rel).is_file()),
            None,
        )
        args = [str(binary), "--headless"]
        if config:
            args += ["-c", str(config)]
        log(f"starting DHU: {' '.join(args)} (cwd={self.dir})")
        self.log_path = log_path
        self.log_file = open(log_path, "w", encoding="utf-8")
        self.broken = False
        env = os.environ.copy()
        env.setdefault("SDL_RENDER_DRIVER", "software")
        env.setdefault("SDL_AUDIODRIVER", "dummy")
        if env.get("DISPLAY"):
            env["SDL_VIDEODRIVER"] = "x11"
        self.proc = subprocess.Popen(
            args,
            cwd=self.dir,
            env=env,
            stdin=subprocess.PIPE,
            stdout=self.log_file,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
        )

    def wait_for_tls(self, timeout: float = 45) -> bool:
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.proc.poll() is not None:
                log(f"DHU exited before TLS completed ({self.proc.returncode})")
                return False
            try:
                text = self.log_path.read_text(encoding="utf-8", errors="replace")
            except OSError:
                text = ""
            if "SSL negotiation finished successfully" in text:
                return True
            time.sleep(0.5)
        log("DHU TLS handshake did not complete")
        return False

    def alive(self) -> bool:
        return not self.broken and self.proc.poll() is None

    def send(self, *commands: str) -> bool:
        """Write commands to the DHU; False when it already exited or the pipe broke."""
        if not self.alive():
            log("DHU is not running; command skipped")
            return False
        assert self.proc.stdin is not None
        for command in commands:
            log(f"DHU> {command}")
            try:
                self.proc.stdin.write(command + "\n")
                self.proc.stdin.flush()
            except (BrokenPipeError, OSError) as exc:
                log(f"DHU write failed: {exc}")
                self.broken = True
                return False
            time.sleep(0.2)
        return True

    def screenshot(self, path: Path, timeout: float = 45) -> bool:
        if path.exists():
            path.unlink()
        try:
            offset = self.log_path.stat().st_size
        except OSError:
            offset = 0
        if not self.send(f"screenshot {path}"):
            return False
        deadline = time.time() + timeout
        while time.time() < deadline:
            if path.is_file() and path.stat().st_size > 0:
                log(f"DHU screenshot {path.name} ({path.stat().st_size} bytes)")
                return True
            if not self.alive():
                log(f"DHU exited early with {self.proc.returncode}")
                return False
            try:
                with open(self.log_path, encoding="utf-8", errors="replace") as handle:
                    handle.seek(offset)
                    fresh = handle.read()
            except OSError:
                fresh = ""
            if "Don't have video focus" in fresh:
                log(f"DHU screenshot {path.name}: no video focus yet")
                return False
            time.sleep(0.5)
        log(f"DHU screenshot {path.name} timed out")
        return False

    def stop(self) -> None:
        if self.proc.poll() is None:
            try:
                self.send("quit")
            except Exception:
                pass
            try:
                self.proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.proc.kill()
        self.log_file.close()


def restart_head_unit_server(ui: Ui) -> None:
    log("restarting Android Auto head unit server")
    dismiss_anr(ui)
    shell("am force-stop com.google.android.projection.gearhead")
    time.sleep(1)
    shell("am start -W -a com.android.settings.action.IA_SETTINGS -p com.google.android.projection.gearhead")
    time.sleep(2)
    dismiss_anr(ui)
    open_overflow(ui, "retry-overflow")
    nodes = ui.dump("retry-server-menu")
    server = ui.find(nodes, ["Start head unit server", "Head unit server"])
    if not server:
        shell("input keyevent 4")
        time.sleep(1)
        open_overflow(ui, "retry-overflow-2")
        nodes = ui.dump("retry-server-menu-2")
        server = ui.find(nodes, ["Start head unit server", "Head unit server"])
    if not server:
        raise RuntimeError("Start head unit server entry not found after restart")
    tap_node(server)
    for _ in range(20):
        if port_listening(5277):
            log("head unit server is listening on 5277 after restart")
            return
        time.sleep(1)
    raise RuntimeError("port 5277 not listening after head unit server restart")


def connect_dhu(ui: Ui, attempts: int = 5) -> Dhu:
    for attempt in range(1, attempts + 1):
        name = "dhu.log" if attempt == 1 else f"dhu-attempt-{attempt}.log"
        dhu = Dhu(OUT / name)
        if dhu.wait_for_tls(45) and dhu.send("focus video"):
            time.sleep(2)
            # The first connection usually shows Android Auto's onboarding on the phone.
            # While that dialog is up the head unit has no video focus, so accept it
            # before taking the first screenshot instead of waiting out the timeout.
            tap_visible_onboarding(ui)
            dhu.send("focus video")
            time.sleep(1)
            shot = OUT / ("09-dhu-first-connect.png" if attempt == 1 else f"09-dhu-first-connect-{attempt}.png")
            if dhu.screenshot(shot):
                return dhu
            if tap_visible_onboarding(ui):
                time.sleep(2)
                dhu.send("focus video")
                if dhu.screenshot(shot):
                    return dhu
        try:
            tail = dhu.log_path.read_text(encoding="utf-8", errors="replace").splitlines()[-5:]
            log("DHU log tail: " + " | ".join(line.strip() for line in tail if line.strip()))
        except OSError:
            pass
        log(f"DHU connection attempt {attempt} did not become ready")
        dhu.stop()
        restart_head_unit_server(ui)
        time.sleep(5)
    raise RuntimeError("DHU did not connect after retries")


def ensure_dhu(dhu: Dhu, ui: Ui) -> Dhu:
    """Reconnect the DHU when the projection dropped it, for example after onboarding.

    Accepting Android Auto's onboarding restarts the projection on the phone, which
    closes the DHU's transport; writing to it then raises BrokenPipeError. The head
    unit server is restarted and a fresh DHU connected instead.
    """
    if dhu.alive():
        return dhu
    log("DHU connection is gone; reconnecting")
    dhu.stop()
    restart_head_unit_server(ui)
    time.sleep(2)
    return connect_dhu(ui)


def onboarding_candidate(ui: Ui, nodes: list[dict]) -> dict | None:
    for label in ("Continue", "Get started", "Allow", "Agree", "Accept", "Next"):
        found = ui.find_button(nodes, [label])
        if found and (
            "gearhead" in found["package"]
            or found["package"].startswith("com.android.permissioncontroller")
            or found["package"] == "android"
        ):
            return found
    return None


def tap_visible_onboarding(ui: Ui) -> bool:
    """Tap an onboarding or permission button if one is on screen right now."""
    candidate = onboarding_candidate(ui, ui.dump("onboarding-check"))
    if not candidate:
        return False
    tap_node(candidate)
    time.sleep(2)
    screenshot("08-onboarding-quick.png")
    return True


def accept_android_auto_onboarding(ui: Ui) -> None:
    log("checking for Android Auto onboarding / permission dialogs on the phone screen")
    for attempt in range(15):
        nodes = ui.dump(f"onboarding-{attempt}")
        candidate = onboarding_candidate(ui, nodes)
        if candidate:
            tap_node(candidate)
            time.sleep(2)
            screenshot(f"08-onboarding-{attempt}.png")
            if attempt >= 2:
                break
        else:
            if attempt == 0:
                log("no onboarding button currently visible")
            time.sleep(1)


ROTARY_STEPS = 25

LAUNCHER_CANDIDATES = (
    # App carousel / tile area.
    [(x, y) for y in (100, 200, 300, 400, 500) for x in (95, 389, 683, 977, 1120)]
    # Label strip at the bottom.
    + [(x, 628) for x in range(200, 1150, 100)]
)


def bridge_request_seen(requests_log: Path, timeout: float) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            text = requests_log.read_text(encoding="utf-8")
        except OSError:
            text = ""
        if "GET /sessions" in text:
            return True
        time.sleep(0.5)
    return False


# Must match ANSWER_WATCH_JOB_ID in car/.../AnswerWatch.kt.
ANSWER_WATCH_JOB_ID = 165


def bridge_post(path: str, payload: dict) -> str:
    request = urllib.request.Request(
        f"http://127.0.0.1:8765{path}",
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=15) as response:
        return response.read().decode("utf-8", "replace")


def force_answer_watch() -> None:
    cp = adb("shell", f"cmd jobscheduler run -f de.hohlbein.agenteverywhere {ANSWER_WATCH_JOB_ID}")
    log(f"forced answer watch ({cp.returncode}): {(cp.stdout + cp.stderr).strip()}")


def answer_watch_state() -> str:
    cp = adb("shell", "run-as de.hohlbein.agenteverywhere cat files/answer-watch.json")
    return cp.stdout.strip() if cp.returncode == 0 else ""


def wait_for_answer_watch_seed(timeout: float = 30) -> bool:
    """The first poll only remembers the answers already there; wait until it wrote them."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        if answer_watch_state():
            return True
        force_answer_watch()
        time.sleep(1)
    return False


def wait_for_answer_watch_update(previous: str, timeout: float = 30) -> bool:
    """Forces the watch until its store changed, i.e. a poll ran after the answer.

    `cmd jobscheduler run -f` returns at once and is ignored while the previous run is
    still going, so one force is not enough."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        force_answer_watch()
        state = answer_watch_state()
        if state and state != previous:
            return True
        time.sleep(1)
    return False


def notification_dump() -> str:
    return shell("dumpsys notification --noredact", timeout=60)


# A heads-up is gone after a few seconds while its shade entry stays for minutes.
HUN_WINDOW = 8.0


def wait_for_answer_notification(
    text: str,
    dhu: Dhu | None = None,
    shot: Path | None = None,
    timeout: float = 60,
    posted_at: float | None = None,
) -> str:
    """Polls the notification shade and screenshots the DHU while the heads-up is fresh.

    A heads-up is gone after a few seconds while the shade entry stays for minutes, so a
    screenshot is only accepted within a short window after the entry first matched. A
    later retry would copy a frame without the heads-up although the entry still matches."""
    deadline = time.time() + timeout
    dump = ""
    iteration = 0
    wants_shot = dhu is not None and shot is not None
    first_match = None
    anchor = posted_at
    while time.time() < deadline:
        dump = notification_dump()
        if "de.hohlbein.agenteverywhere" not in dump or text not in dump:
            time.sleep(1)
            continue
        now = time.time()
        if first_match is None:
            first_match = now
            if anchor is None:
                anchor = now
            if posted_at is not None and first_match - posted_at > HUN_WINDOW:
                raise RuntimeError(
                    "the answer notification matched only after its heads-up faded; "
                    "no DHU screenshot of it can be taken"
                )
        if not wants_shot:
            return dump
        if anchor is not None and time.time() - anchor > HUN_WINDOW:
            raise RuntimeError(
                "the answer notification matched only after its heads-up faded; "
                "no DHU screenshot of it can be taken"
            )
        iteration += 1
        candidate = shot.with_name(f"{shot.stem}-{iteration:02d}{shot.suffix}")
        dhu.send("focus video")
        captured = dhu.screenshot(candidate, timeout=15)
        if captured and anchor is not None and time.time() - anchor <= HUN_WINDOW:
            shutil.copyfile(candidate, shot)
            return dump
        if anchor is not None and time.time() - anchor > HUN_WINDOW:
            raise RuntimeError(
                "the answer notification matched only after its heads-up faded; "
                "no DHU screenshot of it can be taken"
            )
        log(f"notification matched but DHU screenshot {iteration} failed; retrying")
        time.sleep(1)
    if first_match is not None:
        raise RuntimeError(
            "the answer notification was posted but no DHU screenshot could be captured"
        )
    return dump


def check_answer_notification(dhu: Dhu, ui: Ui) -> Dhu:
    """Grants notification permission, triggers an answer in the background and asserts
    the posted MessagingStyle card in `dumpsys notification --noredact`."""
    log("checking the background answer watch")
    shell("pm grant de.hohlbein.agenteverywhere android.permission.POST_NOTIFICATIONS")
    shell("run-as de.hohlbein.agenteverywhere rm -f files/answer-watch.json")
    dhu = ensure_dhu(dhu, ui)
    dhu.send("focus video")
    # The first poll only remembers the answers already there; the next one is new.
    if not wait_for_answer_watch_seed():
        raise RuntimeError("the answer watch did not write its first fingerprints")
    seeded = answer_watch_state()
    session_id = FIXTURE_SESSION["id"]
    session_title = FIXTURE_SESSION["title"]
    response = bridge_post(f"/sessions/{session_id}/say", {"text": "Is the car ready?"})
    log(f"fake bridge answered: {response}")
    answer_text = json.loads(response).get("answer", "")
    if not answer_text:
        raise RuntimeError(f"the fake bridge returned no answer text: {response}")
    if not wait_for_answer_watch_update(seeded):
        raise RuntimeError("the answer watch did not poll after the answer")
    posted_at = time.time()
    dump = wait_for_answer_notification(
        answer_text,
        dhu=dhu,
        shot=OUT / "16-dhu-notification.png",
        posted_at=posted_at,
    )
    (OUT / "dumpsys-notification.txt").write_text(dump, encoding="utf-8")
    checks = {
        "messaging style extras": "android.messages" in dump,
        "conversation title": session_title in dump,
        "answer text": answer_text in dump,
    }
    # dumpsys does not always print the action's RemoteInput; the phone E2E asserts
    # the reply action on the real Notification object.
    log(f"reply action visible in dumpsys: {'reply_text' in dump}")
    log(f"notification checks: {checks}")
    if not all(checks.values()):
        raise RuntimeError(f"answer notification missing or incomplete: {checks}")
    return dhu


def open_agent_everywhere(dhu: Dhu, ui: Ui, requests_log: Path) -> Dhu:
    """Open Agent Everywhere from the Android Auto launcher, returning the live DHU.

    The launcher order and layout change between runs, so the UI is walked instead of
    trusted coordinates: a rotary scan focuses every item in order, clicks it and checks
    the fake bridge's request log, which only Agent Everywhere talks to. `keycode back`
    returns to the launcher after every attempt. A tap scan over the usual positions is
    the fallback when the rotary scan finds nothing.
    """
    dhu = ensure_dhu(dhu, ui)
    dhu.send("keycode home")
    time.sleep(1.5)
    dhu.screenshot(OUT / "12-dhu-home.png")
    dhu.send("tap 40 678")
    time.sleep(1.5)
    dhu.screenshot(OUT / "12-dhu-apps.png")

    for step in range(ROTARY_STEPS):
        dhu.send("dpad rotate right")
        time.sleep(0.4)
        dhu.send("dpad click")
        time.sleep(1.2)
        dhu.screenshot(OUT / f"13-dhu-rotary-{step:02d}.png")
        if bridge_request_seen(requests_log, 2.5):
            log(f"Agent Everywhere opened by the rotary scan at step {step}")
            return dhu
        dhu.send("keycode back")
        time.sleep(0.8)
        if step % 10 == 9:
            dhu.send("keycode home")
            time.sleep(1.2)
            dhu.send("tap 40 678")
            time.sleep(1.2)

    for index, (x, y) in enumerate(LAUNCHER_CANDIDATES, start=1):
        dhu.send("keycode home")
        time.sleep(1.2)
        dhu.send(f"tap {x} {y}")
        time.sleep(1.2)
        dhu.screenshot(OUT / f"13-dhu-tap-{index:02d}-{x}-{y}.png")
        if bridge_request_seen(requests_log, 2.5):
            log(f"Agent Everywhere opened at ({x}, {y})")
            return dhu
        dhu.send("keycode back")
        time.sleep(0.8)
    raise RuntimeError("Agent Everywhere was not reachable in the Android Auto launcher")


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    calls = []
    ui = Ui()
    dhu = None
    try:
        log(f"output directory {OUT}")
        wait_boot()
        bridge_log = OUT / "fake-bridge.log"
        fake = subprocess.Popen(
            [
                sys.executable,
                str(ROOT / ".github" / "scripts" / "car-fake-bridge.py"),
                "--port",
                "8765",
                "--log",
                str(OUT / "fake-bridge-requests.log"),
            ],
            stdout=open(bridge_log, "w", encoding="utf-8"),
            stderr=subprocess.STDOUT,
        )
        calls.append(fake)
        time.sleep(1)
        install_packages()
        configure_android_auto(ui)
        grant_notification_listener()
        cp = adb("emu", "redir", "add", "tcp:5277:5277")
        log(f"adb emu redir: {(cp.stdout + cp.stderr).strip()}")
        # Accept onboarding before the DHU connects: tapping it restarts projection
        # and would otherwise drop the DHU connection mid-test.
        accept_android_auto_onboarding(ui)
        dhu = connect_dhu(ui)
        accept_android_auto_onboarding(ui)
        time.sleep(3)
        dhu = ensure_dhu(dhu, ui)
        dhu.send("focus video")
        time.sleep(3)
        dhu.screenshot(OUT / "10-dhu-after-onboarding.png")
        accept_android_auto_onboarding(ui)
        time.sleep(2)
        dhu = ensure_dhu(dhu, ui)
        dhu.send("focus video")
        dhu.screenshot(OUT / "11-dhu-launcher.png")
        requests_log = OUT / "fake-bridge-requests.log"
        log("opening Agent Everywhere from the Android Auto launcher")
        dhu = open_agent_everywhere(dhu, ui, requests_log)
        time.sleep(2)
        dhu.screenshot(OUT / "13-dhu-agent-sessions.png")

        deadline = time.time() + 25
        request_seen = False
        while time.time() < deadline:
            if requests_log.is_file() and "GET /sessions" in requests_log.read_text(encoding="utf-8"):
                request_seen = True
                break
            time.sleep(1)
        if not request_seen:
            content = requests_log.read_text(encoding="utf-8") if requests_log.is_file() else "<missing>"
            raise RuntimeError(f"car app did not load sessions from the fake bridge; requests log: {content!r}")
        log("car app loaded sessions from the fake bridge")
        time.sleep(2)
        dhu.screenshot(OUT / "14-dhu-agent-sessions-loaded.png")
        screenshot("15-phone-screen.png")
        dhu = check_answer_notification(dhu, ui)
        log("Android Auto car session E2E finished")
        return 0
    except Exception as exc:
        log(f"FAILED: {exc}")
        if dhu is not None:
            try:
                tail = dhu.log_path.read_text(encoding="utf-8", errors="replace").splitlines()[-15:]
                log("DHU log tail: " + " | ".join(line.strip() for line in tail if line.strip()))
            except OSError:
                pass
        try:
            screenshot("99-failure-phone.png")
        except Exception:
            pass
        return 1
    finally:
        if dhu:
            dhu.stop()
        for process in calls:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
        try:
            logcat = subprocess.run(
                ["adb", "logcat", "-d", "-b", "all"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=60,
            )
            (OUT / "logcat.txt").write_text(logcat.stdout, encoding="utf-8", errors="replace")
            log(f"saved logcat ({len(logcat.stdout.splitlines())} lines)")
        except Exception as exc:
            log(f"could not save logcat: {exc}")
        try:
            dumpsys = shell("dumpsys activity processes; dumpsys package com.google.android.projection.gearhead; dumpsys package de.hohlbein.agenteverywhere")
            (OUT / "dumpsys.txt").write_text(dumpsys, encoding="utf-8", errors="replace")
        except Exception as exc:
            log(f"could not save dumpsys: {exc}")


if __name__ == "__main__":
    sys.exit(main())
