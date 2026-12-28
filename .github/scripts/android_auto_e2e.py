#!/usr/bin/env python3
"""Android Auto (Desktop Head Unit) E2E driver for the car emulator job.

Runs inside GitHub Actions while an x86_64 google_apis_playstore emulator is attached.
It installs the pinned Android Auto bundle and the debug app, provisions Android Auto
through its settings UI, starts the headless Desktop Head Unit and captures screenshots
plus logs as build artifacts.
"""
from __future__ import annotations

import argparse
import base64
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
APP_PACKAGE = "de.hohlbein.agenteverywhere"
LOCAL_LIST_PATH = "files/local-chats.json"
DEBUG_SEARCH_QUERY_SETTING = "ae_debug_car_search_query"

# Local chat list entries seeded before the app starts so the car list has more sessions
# than one host page can show. ses_car_1..7 mirror the fake bridge; ses_car_8 ("Tire
# check") is only on the server so Add Existing adds it to the local list on pick.
SEEDED_LOCAL_SESSIONS = [
    ("ses_car_1", "Road trip notes", "general", 1_700_000_701_000, "Charger is on the list."),
    ("ses_car_2", "Build status", "work", 1_700_000_601_000, "Pipeline is green."),
    ("ses_car_3", "Decide the route", "decision", 1_700_000_501_000, "Which route should we take?"),
    ("ses_car_4", "Garden plan", "general", 1_700_000_401_000, "Beans and tomatoes first."),
    ("ses_car_5", "Nightly run", "work", 1_700_000_301_000, "All tests pass."),
    ("ses_car_6", "Invoice review", "general", 1_700_000_201_000, "The totals match."),
    ("ses_car_7", "Letter drafts", "general", 1_700_000_101_000, "Draft is ready."),
] + [
    (f"ses_car_{index}", f"Weekend market {index}", "general", 1_699_999_000_000 - index * 1000, f"Note {index}.")
    for index in range(9, 22)
]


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


def disable_play_store_updates() -> None:
    """Stop the Play Store from updating Play services while the test runs.

    The Play image can install a Play services update a couple of minutes after boot;
    that kills the Android Auto projection process and the head unit server stops
    completing the DHU TLS handshake. Android Auto and the app are installed over adb,
    so the store is not needed during the run.
    """
    log("disabling Play Store auto-updates")
    shell("settings put global auto_update_apps 0")
    out = shell("pm disable-user --user 0 com.android.vending")
    log(f"Play Store disabled: {out or 'no output'}")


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
    shell("settings put global ae_debug_vpn_connected 1")
    cp = adb("reverse", "tcp:8765", "tcp:8765")
    log(f"adb reverse 8765: {(cp.stdout + cp.stderr).strip()}")


def seed_local_sessions() -> None:
    """Write local chat entries into the debug app's files dir before it starts."""
    log(f"seeding {len(SEEDED_LOCAL_SESSIONS)} local chat entries")
    entries = [
        {
            "sessionId": session_id,
            "title": title,
            "preview": preview,
            "time": time_ms,
            "kind": kind,
        }
        for session_id, title, kind, time_ms, preview in SEEDED_LOCAL_SESSIONS
    ]
    payload = json.dumps({"entries": entries})
    encoded = base64.b64encode(payload.encode("utf-8")).decode("ascii")
    shell(f"am force-stop {APP_PACKAGE}")
    inner = (
        "mkdir -p files && printf %s " + encoded +
        " | base64 -d > " + LOCAL_LIST_PATH
    )
    cp = adb("shell", f"run-as {APP_PACKAGE} sh -c {q(inner)}")
    if cp.returncode != 0:
        raise RuntimeError(
            f"could not seed local chat list: {(cp.stderr or cp.stdout).strip()}"
        )
    check = shell(f"run-as {APP_PACKAGE} cat {LOCAL_LIST_PATH}")
    if "ses_car_1" not in check or "ses_car_21" not in check:
        raise RuntimeError("seeded local chat list was not readable through run-as")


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
        # Hybrid enables touch taps and rotary navigation: the DHU sends nothing for
        # dpad commands in its default touch-only input mode, so the list's More row
        # (below the fold) could not be reached. Placed after -c so it wins over the
        # config file's input setting.
        args += ["-i", "hybrid"]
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


def ensure_head_unit_forward() -> None:
    """Forward host port 5277 through adb to the head unit server on the emulator.

    adb forward reaches the device's listener through adbd, while ``adb emu redir``
    depends on the emulator's guest network stack: QEMU can accept the DHU's TCP
    connect on the host without ever delivering it to the guest listener, leaving the
    DHU stuck before the ServerHello until its TLS timeout (seen in #168 rounds 4 and
    28). Remove a leftover console redirect first so it cannot hold host port 5277.
    """
    adb("emu", "redir", "del", "tcp:5277")
    cp = adb("forward", "tcp:5277", "tcp:5277")
    out = (cp.stdout + cp.stderr).strip()
    if cp.returncode != 0:
        raise RuntimeError(f"adb forward tcp:5277 tcp:5277 failed: {out}")
    log(f"adb forward 5277: {out or 'ok'}")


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
        ensure_head_unit_forward()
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


def request_log_text(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8")
    except OSError:
        return ""


def request_log_since(path: Path, offset: int) -> str:
    try:
        data = path.read_bytes()[offset:]
    except OSError:
        return ""
    return data.decode("utf-8", "replace")


def wait_request_contains(path: Path, needle: str, timeout: float) -> str | None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        for line in request_log_text(path).splitlines():
            if needle in line:
                return line
        time.sleep(0.4)
    return None


def wait_new_request_contains(
    path: Path, offset: int, needle: str, timeout: float
) -> str | None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        for line in request_log_since(path, offset).splitlines():
            if needle in line:
                return line
        time.sleep(0.2)
    return None


def log_offset(path: Path) -> int:
    try:
        return path.stat().st_size
    except OSError:
        return 0


CAR_LOG_TAG = "CarE2E"


def app_log() -> str:
    cp = adb("logcat", "-d", "-v", "brief", "-s", f"{CAR_LOG_TAG}:D", timeout=30)
    return cp.stdout


def wait_app_log(needle: str, timeout: float) -> str | None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        matches = [line.strip() for line in app_log().splitlines() if needle in line]
        if matches:
            return matches[-1]
        time.sleep(0.4)
    return None


def app_log_count(needle: str) -> int:
    return sum(1 for line in app_log().splitlines() if needle in line)


def wait_new_app_log(needle: str, baseline: int, timeout: float) -> str | None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        matches = [line.strip() for line in app_log().splitlines() if needle in line]
        if len(matches) > baseline:
            return matches[-1]
        time.sleep(0.4)
    return None


def read_local_chat_list() -> str:
    return shell(f"run-as {APP_PACKAGE} cat {LOCAL_LIST_PATH}")


def wait_local_chat_list_contains(needle: str, timeout: float = 20) -> str:
    deadline = time.time() + timeout
    last = ""
    while time.time() < deadline:
        last = read_local_chat_list()
        if needle in last:
            return last
        time.sleep(0.5)
    raise RuntimeError(f"local chat list did not contain {needle!r}: {last!r}")


ADD_EXISTING_TAP_X = 400
ADD_EXISTING_ROW_Y = 199
LIST_ROW_STEP = 58


def _cleanup_stray_sessions() -> None:
    # A stray New-session tap creates a server session and adds it locally.
    # Remove any local entry not in the seeded fake-bridge set so paging stays stable.
    seeded = {f"ses_car_{i}" for i in range(1, 22)}
    raw = read_local_chat_list()
    if not raw:
        return
    try:
        data = json.loads(raw)
    except Exception:
        return
    entries = data.get("entries", []) if isinstance(data, dict) else (data if isinstance(data, list) else [])
    kept = [it for it in entries if isinstance(it, dict) and it.get("sessionId") in seeded]
    if len(kept) == len(entries):
        return
    payload = json.dumps({"entries": kept}, ensure_ascii=False)
    subprocess.run(
        ["adb", "shell", "run-as", APP_PACKAGE, "sh", "-c", f"cat > {LOCAL_LIST_PATH}"],
        input=payload,
        text=True,
        capture_output=True,
        timeout=30,
    )
    log(f"removed stray local sessions after wrong tap ({len(entries) - len(kept)})")


def _reopen_session_list_on_dhu(dhu: Dhu, requests_log: Path) -> None:
    """Reopen Agent Everywhere from the DHU launcher after a wrong root navigation."""
    dhu.send("keycode home")
    time.sleep(1.5)
    dhu.send("tap 40 678")
    time.sleep(1.5)
    for step in range(ROTARY_STEPS):
        before = log_offset(requests_log)
        dhu.send("dpad rotate right")
        time.sleep(0.4)
        dhu.send("dpad click")
        time.sleep(1.2)
        if wait_new_request_contains(requests_log, before, "GET /sessions", 2.5):
            log(f"Agent Everywhere reopened after wrong navigation at step {step}")
            return
        dhu.send("keycode back")
        time.sleep(0.8)
        if step % 10 == 9:
            dhu.send("keycode home")
            time.sleep(1.2)
            dhu.send("tap 40 678")
            time.sleep(1.2)
    raise RuntimeError("could not reopen Agent Everywhere after wrong page navigation")


def open_add_existing(dhu: Dhu, requests_log: Path) -> None:
    """Tap the Add Existing row and wait for the search picker's server lookup.

    The row position depends on status/hint rows, so scan the list column. A tap that
    opens another screen (New session, a card, delete confirm) or pages the list is
    backed out before trying the next position.
    """
    log("opening Add Existing from the car session list")

    def _back_to_list(before_list: int) -> None:
        returned = wait_new_app_log("sessionsList page=1", before_list, timeout=2)
        if returned is None:
            dhu.send("keycode back")
            wait_new_app_log("sessionsList page=1", before_list, timeout=15)
        time.sleep(0.8)

    def _try_open(before: int, screens: int, before_list: int, before_delete: int, before_page2: int) -> str:
        deadline = time.time() + 4
        while time.time() < deadline:
            if app_log_count("addExistingScreen") > screens:
                return "opened"
            if app_log_count("deleteConfirm=") > before_delete:
                return "delete"
            if app_log_count("sessionsPage=2") > before_page2:
                return "paged"
            new_text = request_log_since(requests_log, before)
            if "POST /sessions" in new_text:
                return "created"
            if "/history" in new_text or "/card" in new_text:
                return "session"
            time.sleep(0.25)
        return "timeout"

    # Scan the list column top to bottom. New session may be hit first; back out and
    # keep scanning so the Add Existing row below it is found regardless of hint rows.
    y = 160
    while y <= 500:
        before = log_offset(requests_log)
        screens = app_log_count("addExistingScreen")
        before_list = app_log_count("sessionsList page=1")
        before_delete = app_log_count("deleteConfirm=")
        before_page2 = app_log_count("sessionsPage=2")
        if not dhu.send(f"tap {ADD_EXISTING_TAP_X} {y}"):
            raise RuntimeError("DHU stopped while opening Add Existing")
        outcome = _try_open(before, screens, before_list, before_delete, before_page2)
        if outcome == "opened":
            picker_line = wait_new_request_contains(requests_log, before, "limit=20", 10)
            if picker_line is None:
                raise RuntimeError("Add Existing opened without loading server sessions")
            log(f"Add Existing picker opened: {picker_line}")
            return
        if outcome in ("created", "session", "delete"):
            time.sleep(1.0)
            _back_to_list(before_list)
            if outcome == "created":
                _cleanup_stray_sessions()
                y += 20  # New session row found; keep scanning for Add Existing below it.
                continue
            y += 20
            continue
        if outcome == "paged":
            log("paging happened while scanning for Add Existing; recovering to page 1")
            before_reopen = app_log_count("sessionsList page=1")
            dhu.send("keycode back")
            time.sleep(1.0)
            _reopen_session_list_on_dhu(dhu, requests_log)
            line = wait_new_app_log("sessionsList page=1", before_reopen, timeout=20)
            if line is None:
                raise RuntimeError("car session list did not reload after recovering from wrong page")
            time.sleep(1.0)
            y = 160
            continue
        # timeout: tapped an inert row (hint/status) or missed; keep scanning.
        y += 20

    # Rotary fallback: reset focus and walk down until Add Existing opens.
    for rotations in range(1, 10):
        before = log_offset(requests_log)
        screens = app_log_count("addExistingScreen")
        before_list = app_log_count("sessionsList page=1")
        before_delete = app_log_count("deleteConfirm=")
        before_page2 = app_log_count("sessionsPage=2")
        if not dhu.send("tap 500 70"):
            raise RuntimeError("DHU stopped while resetting rotary focus")
        time.sleep(0.4)
        for _ in range(rotations):
            if not dhu.send("dpad rotate right"):
                raise RuntimeError("DHU stopped while rotating to Add Existing")
            time.sleep(0.12)
        dhu.send("dpad click")
        outcome = _try_open(before, screens, before_list, before_delete, before_page2)
        if outcome == "opened":
            picker_line = wait_new_request_contains(requests_log, before, "limit=20", 10)
            if picker_line is None:
                raise RuntimeError("Add Existing opened without loading server sessions")
            log(f"Add Existing picker opened: {picker_line}")
            return
        if outcome in ("created", "session", "delete"):
            time.sleep(1.0)
            _back_to_list(before_list)
            if outcome == "created":
                _cleanup_stray_sessions()
            continue
        if outcome == "paged":
            log("paging happened while scanning for Add Existing; recovering to page 1")
            before_reopen = app_log_count("sessionsList page=1")
            dhu.send("keycode back")
            time.sleep(1.0)
            _reopen_session_list_on_dhu(dhu, requests_log)
            line = wait_new_app_log("sessionsList page=1", before_reopen, timeout=20)
            if line is None:
                raise RuntimeError("car session list did not reload after recovering from wrong page")
            time.sleep(1.0)
            continue
    raise RuntimeError("Add Existing row did not open from the car session list")


def return_to_session_list(dhu: Dhu) -> str:
    baseline = app_log_count("sessionsList page=1")
    if not dhu.send("keycode back"):
        raise RuntimeError("DHU stopped while returning to the session list")
    line = wait_new_app_log("sessionsList page=1", baseline, timeout=20)
    if line is None:
        raise RuntimeError("car session list did not reload after closing the screen")
    log(f"car session list reloaded: {line}")
    return line


def tap_picker_result(dhu: Dhu, session_id: str, baseline_open: int, baseline_picked: int) -> str:
    """Tap the single filtered Add Existing result row and wait for the pick log.

    The scan starts below the search field at the top of the SearchTemplate and walks
    down the result column, so it hits the first result row without tapping the search
    field first (which would open the host input UI over the rows).
    """
    log(f"tapping filtered Add Existing result {session_id}")
    for y in range(140, 480, 12):
        if not dhu.send(f"tap 640 {y}"):
            raise RuntimeError("DHU stopped while picking an Add Existing result")
        time.sleep(0.5)
        if app_log_count("addExistingPicked=") > baseline_picked:
            line = wait_app_log("addExistingPicked=", timeout=2)
            if line is None or session_id not in line:
                raise RuntimeError(f"Add Existing picked an unexpected session: {line!r}")
            return line
        if app_log_count("openSession=") > baseline_open:
            line = wait_app_log("openSession=", timeout=2)
            if line is None or session_id not in line:
                raise RuntimeError(f"Add Existing opened an unexpected session: {line!r}")
            return line
    raise RuntimeError("filtered Add Existing result row did not open when tapped")


def open_next_session_page(dhu: Dhu, requests_log: Path) -> None:
    """Tap the More row and assert the list advances to page 2.

    The More row is a plain selectable row, so a touch tap fires the list's selection
    listener just like the Add Existing row. Scanning the list column vertically avoids
    depending on the exact rotary focus count, which the DHU's ConversationItem rows
    make unreliable. A tap that opens another screen is backed out before continuing.
    """
    log("paging the car session list with More")
    baseline = app_log_count("sessionsPage=2")
    # Touch scan over the list column.
    for y in range(200, 560, 16):
        before = log_offset(requests_log)
        before_list = app_log_count("sessionsList page=1")
        before_delete = app_log_count("deleteConfirm=")
        if not dhu.send(f"tap {ADD_EXISTING_TAP_X} {y}"):
            raise RuntimeError("DHU stopped while paging the session list")
        time.sleep(1.2)
        marker = wait_new_app_log("sessionsPage=2", baseline, timeout=2.0)
        if marker:
            log(f"car session list advanced to the next page: {marker}")
            return
        if app_log_count("deleteConfirm=") > before_delete:
            dhu.send("keycode back")
            returned = wait_new_app_log("sessionsList page=1", before_list, timeout=10)
            if returned is None:
                raise RuntimeError("car session list did not reload after closing the delete prompt")
            time.sleep(0.8)
            continue
        new_text = request_log_since(requests_log, before)
        if new_text.strip():
            created_session = "POST /sessions" in new_text
            returned = wait_new_app_log("sessionsList page=1", before_list, timeout=2)
            if returned is None:
                dhu.send("keycode back")
                returned = wait_new_app_log("sessionsList page=1", before_list, timeout=15)
            if returned is None:
                raise RuntimeError("car session list did not reload after a wrong paging click")
            if created_session:
                _cleanup_stray_sessions()
            time.sleep(0.8)
            continue
    # Rotary fallback for hosts where touch taps do not reach the selection listener.
    for rotations in (6, 12, 15, 5, 11, 14, 7, 13, 16, 4, 10, 17, 3, 8, 9, 2, 1):
        before = log_offset(requests_log)
        before_list = app_log_count("sessionsList page=1")
        before_delete = app_log_count("deleteConfirm=")
        if not dhu.send("tap 500 70"):
            raise RuntimeError("DHU stopped while resetting rotary focus")
        time.sleep(0.4)
        for _ in range(rotations):
            if not dhu.send("dpad rotate right"):
                raise RuntimeError("DHU stopped while paging the session list")
            time.sleep(0.12)
        dhu.send("dpad click")
        time.sleep(1.2)
        marker = wait_new_app_log("sessionsPage=2", baseline, timeout=2.0)
        if marker:
            log(f"car session list advanced to the next page: {marker}")
            return
        if app_log_count("deleteConfirm=") > before_delete:
            dhu.send("keycode back")
            returned = wait_new_app_log("sessionsList page=1", before_list, timeout=10)
            if returned is None:
                raise RuntimeError("car session list did not reload after closing the delete prompt")
            time.sleep(0.8)
            continue
        new_text = request_log_since(requests_log, before)
        if new_text.strip():
            created_session = "POST /sessions" in new_text
            returned = wait_new_app_log("sessionsList page=1", before_list, timeout=2)
            if returned is None:
                dhu.send("keycode back")
                returned = wait_new_app_log("sessionsList page=1", before_list, timeout=15)
            if returned is None:
                raise RuntimeError("car session list did not reload after a wrong paging click")
            if created_session:
                _cleanup_stray_sessions()
            time.sleep(0.8)
            continue
    raise RuntimeError("More row did not advance the car session list")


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
    response = bridge_post("/sessions/ses_car_1/say", {"text": "Is the car ready?"})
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
        "conversation title": "Road trip notes" in dump,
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
        disable_play_store_updates()
        bridge_log = OUT / "fake-bridge.log"
        requests_log = OUT / "fake-bridge-requests.log"
        # Every attempt runs in the same emulator and output directory; a stale log would
        # make the launcher scan believe the app opened before it clicked it.
        requests_log.write_text("", encoding="utf-8")
        fake = subprocess.Popen(
            [
                sys.executable,
                str(ROOT / ".github" / "scripts" / "car-fake-bridge.py"),
                "--port",
                "8765",
                "--log",
                str(requests_log),
            ],
            stdout=open(bridge_log, "w", encoding="utf-8"),
            stderr=subprocess.STDOUT,
        )
        calls.append(fake)
        time.sleep(1)
        install_packages()
        seed_local_sessions()
        configure_android_auto(ui)
        grant_notification_listener()
        ensure_head_unit_forward()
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
        adb("logcat", "-c")
        log("opening Agent Everywhere from the Android Auto launcher")
        dhu = open_agent_everywhere(dhu, ui, requests_log)
        time.sleep(2)
        dhu.screenshot(OUT / "13-dhu-agent-sessions.png")

        request_line = wait_request_contains(
            requests_log,
            "GET /sessions?limit=10&history=5",
            timeout=25,
        )
        if not request_line:
            content = request_log_text(requests_log) or "<missing>"
            raise RuntimeError(
                f"car app did not load sessions from the fake bridge; requests log: {content!r}"
            )
        log(f"car app loaded fake-bridge sessions: {request_line}")
        limit_line = wait_app_log("getContentLimit=", timeout=20)
        if not limit_line:
            raise RuntimeError(
                "car app did not log ConstraintManager.getContentLimit; "
                f"logcat: {app_log()!r}"
            )
        log(f"car app observed host content limit: {limit_line}")
        page1_line = wait_app_log("sessionsList page=1", timeout=20)
        if not page1_line:
            raise RuntimeError(f"car session list did not log its first page: {app_log()!r}")
        if "more=true" not in page1_line or "cards=0" in page1_line:
            raise RuntimeError(f"seeded local sessions did not produce cards/More: {page1_line!r}")
        first_page_card = re.search(r"first=(\S+)", page1_line)
        log(f"car session list page 1 rendered: {page1_line}")
        time.sleep(2)
        dhu.screenshot(OUT / "14-dhu-agent-sessions-loaded.png")
        screenshot("15-phone-screen.png")

        shell(f"settings delete global {DEBUG_SEARCH_QUERY_SETTING}")
        open_add_existing(dhu, requests_log)
        picker = wait_app_log("addExistingPicker loading=false", timeout=15)
        if not picker:
            raise RuntimeError(f"Add Existing picker did not log result rows: {app_log()!r}")
        if "visible=8" not in picker or "first=ses_car_1|Road trip notes|general|" not in picker:
            raise RuntimeError(f"Add Existing picker rows are wrong: {picker!r}")
        log(f"Add Existing picker rendered result rows: {picker}")
        dhu.screenshot(OUT / "16-dhu-add-existing.png")
        list_line = return_to_session_list(dhu)
        dhu.send("focus video")
        dhu.screenshot(OUT / "17-dhu-sessions-after-picker.png")

        shell(f"settings put global {DEBUG_SEARCH_QUERY_SETTING} tire")
        picker_baseline = app_log_count("addExistingPicker loading=false")
        open_add_existing(dhu, requests_log)
        filtered = wait_new_app_log("addExistingPicker loading=false", picker_baseline, timeout=15)
        if not filtered:
            raise RuntimeError(f"filtered Add Existing picker did not log rows: {app_log()!r}")
        if (
            "query=tire" not in filtered
            or "visible=1" not in filtered
            or "first=ses_car_8|Tire check|work|1700000050000" not in filtered
        ):
            raise RuntimeError(f"Add Existing search filter did not narrow the rows: {filtered!r}")
        log(f"Add Existing search filtered the picker: {filtered}")
        dhu.screenshot(OUT / "16b-dhu-add-existing-filtered.png")

        baseline_open = app_log_count("openSession=")
        baseline_picked = app_log_count("addExistingPicked=")
        picked_line = tap_picker_result(dhu, "ses_car_8", baseline_open, baseline_picked)
        log(f"Add Existing added and opened the picked session: {picked_line}")
        history_line = wait_request_contains(requests_log, "/sessions/ses_car_8/history", timeout=15)
        if not history_line:
            card_line = wait_request_contains(requests_log, "/sessions/ses_car_8/card", timeout=5)
            if not card_line:
                raise RuntimeError(
                    "picking ses_car_8 did not open its chat or decision screen; "
                    f"requests: {request_log_text(requests_log)!r}"
                )
            history_line = card_line
        log(f"picked session opened against the bridge: {history_line}")
        local_list = wait_local_chat_list_contains("ses_car_8")
        if "Tire check" not in local_list:
            raise RuntimeError(f"picked session title missing from local list: {local_list!r}")
        log("picked session was added to the local chat list")

        shell(f"settings delete global {DEBUG_SEARCH_QUERY_SETTING}")
        return_to_session_list(dhu)
        baseline_page2 = app_log_count("sessionsList page=2")
        open_next_session_page(dhu, requests_log)
        page2_line = wait_new_app_log("sessionsList page=2", baseline_page2, timeout=10)
        if not page2_line:
            raise RuntimeError(f"car session list did not render page 2: {app_log()!r}")
        page2_card = re.search(r"first=(\S+)", page2_line)
        if "cards=0" in page2_line or (
            first_page_card and page2_card and first_page_card.group(1) == page2_card.group(1)
        ):
            raise RuntimeError(
                f"page 2 did not show different sessions: page1={page1_line!r} page2={page2_line!r}"
            )
        log(f"car session list page 2 rendered: {page2_line}")
        dhu.screenshot(OUT / "18-dhu-sessions-page-2.png")
        if "DELETE /sessions" in request_log_text(requests_log):
            raise RuntimeError("car app sent a server DELETE; removal must stay local")
        log("Android Auto car session list paging and Add Existing picker verified")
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
