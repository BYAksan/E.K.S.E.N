"""Opaque-box E2E test harness helpers for Vision Stage 9 Media Controller."""

from __future__ import annotations

import asyncio
import base64
import contextlib
import hashlib
import hmac
import http.server
import importlib
import inspect
import io
import json
import os
import re
import secrets
import shutil
import socket
import subprocess
import sys
import threading
import time
import types
import xml.etree.ElementTree as ET
from collections.abc import Callable, Iterator
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from PIL import Image

E2E_DIR = Path(__file__).resolve().parent
PROJECT_ROOT = E2E_DIR.parent.parent
ANDROID_ROOT = PROJECT_ROOT / "android-kiosk"
MEDIA_AGENT_ROOT = PROJECT_ROOT / "media-agent"
BUILD_APK_SCRIPT = PROJECT_ROOT / "scripts" / "build-apk.sh"
BRIDGE_DIR = E2E_DIR / "bridge"
BRIDGE_STUB_CONTEXT = BRIDGE_DIR / "stubs" / "android" / "content" / "Context.java"
BRIDGE_STUB_LOG = BRIDGE_DIR / "stubs" / "android" / "util" / "Log.java"
BRIDGE_RUNNER_JAVA = BRIDGE_DIR / "MediaBridgeRunner.java"

ANDROID_NS = "http://schemas.android.com/apk/res/android"

MAX_LINE_BYTES = 393_216  # 384 KB
MAX_ART_B64_BYTES = 262_144  # 256 KB
PIN_TTL_SECONDS = 300

JAVA_HOME = Path(os.environ.get("JAVA_HOME", str(Path.home() / "Android" / "jdk-17")))
ANDROID_HOME = Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Android" / "Sdk")))

ALL_FEATURE_IDS: list[str] = [f"F{i:02d}" for i in range(1, 21)]


# ---------------------------------------------------------------------------
# XML & Android resource helpers
# ---------------------------------------------------------------------------

def android_res_path(*parts: str) -> Path:
    return ANDROID_ROOT / "app" / "src" / "main" / "res" / Path(*parts)


def android_manifest_path() -> Path:
    return ANDROID_ROOT / "app" / "src" / "main" / "AndroidManifest.xml"


def read_kotlin(rel_path: str) -> str:
    path = ANDROID_ROOT / "app" / "src" / "main" / "java" / "com" / "vision" / "kiosk" / rel_path
    assert path.is_file(), f"Missing Kotlin source file: {path}"
    return path.read_text(encoding="utf-8")


def parse_xml(path: Path) -> ET.Element:
    assert path.is_file(), f"Missing XML file: {path}"
    tree = ET.parse(path)
    return tree.getroot()


def get_android_attr(elem: ET.Element, name: str) -> str | None:
    return elem.attrib.get(f"{{{ANDROID_NS}}}{name}")


def parse_manifest() -> tuple[ET.Element, list[str], list[dict[str, Any]]]:
    root = parse_xml(android_manifest_path())
    perms: list[str] = []
    for child in root:
        if child.tag == "uses-permission":
            name = get_android_attr(child, "name")
            if name:
                perms.append(name)
    activities: list[dict[str, Any]] = []
    app_elem = root.find("application")
    if app_elem is not None:
        for act in app_elem.findall("activity"):
            activities.append(
                {
                    "name": get_android_attr(act, "name"),
                    "exported": get_android_attr(act, "exported"),
                    "screenOrientation": get_android_attr(act, "screenOrientation"),
                }
            )
    return root, perms, activities


def parse_strings() -> dict[str, str]:
    out: dict[str, str] = {}
    for path in sorted(android_res_path("values").glob("strings*.xml")):
        for elem in parse_xml(path).findall("string"):
            name = elem.attrib.get("name")
            if name:
                out[name] = "".join(elem.itertext())
    return out


def parse_attrs() -> dict[str, str]:
    root = parse_xml(android_res_path("values", "attrs.xml"))
    out: dict[str, str] = {}
    for elem in root.findall("attr"):
        name = elem.attrib.get("name")
        if name:
            out[name] = elem.attrib.get("format", "")
    return out


def parse_themes() -> dict[str, dict[str, str]]:
    root = parse_xml(android_res_path("values", "themes.xml"))
    raw_items: dict[str, dict[str, str]] = {}
    explicit_parents: dict[str, str] = {}
    for style in root.findall("style"):
        sname = style.attrib.get("name")
        if not sname:
            continue
        parent_attr = (style.attrib.get("parent") or "").strip()
        if parent_attr.startswith("@style/"):
            parent_attr = parent_attr[len("@style/"):]
        explicit_parents[sname] = parent_attr
        items: dict[str, str] = {}
        for item in style.findall("item"):
            iname = item.attrib.get("name")
            if iname:
                items[iname] = "".join(item.itertext()).strip()
        raw_items[sname] = items

    resolved_cache: dict[str, dict[str, str]] = {}

    def _resolve(name: str, visiting: set[str]) -> dict[str, str]:
        if name in resolved_cache:
            return dict(resolved_cache[name])
        merged: dict[str, str] = {}
        parent_name = explicit_parents.get(name, "")
        if not parent_name and "." in name:
            candidate = name.rsplit(".", 1)[0]
            if candidate in raw_items:
                parent_name = candidate
        if parent_name and parent_name in raw_items and parent_name not in visiting:
            merged.update(_resolve(parent_name, visiting | {name}))
        merged.update(raw_items.get(name, {}))
        resolved_cache[name] = merged
        return dict(merged)

    return {sname: _resolve(sname, set()) for sname in raw_items}


def resolve_string_ref(val: str | None, strings: dict[str, str]) -> str | None:
    if not val:
        return val
    if val.startswith("@string/"):
        return strings.get(val[len("@string/"):])
    return val


def parse_dp(val: str | None) -> float | None:
    if not val:
        return None
    m = re.fullmatch(r"([0-9]+(?:\.[0-9]+)?)(?:dp|dip)", val.strip())
    return float(m.group(1)) if m else None


def parse_sp(val: str | None) -> float | None:
    if not val:
        return None
    m = re.fullmatch(r"([0-9]+(?:\.[0-9]+)?)sp", val.strip())
    return float(m.group(1)) if m else None


def collect_android_id_map(root: ET.Element) -> dict[str, ET.Element]:
    out: dict[str, ET.Element] = {}
    for elem in root.iter():
        raw_id = get_android_attr(elem, "id")
        if raw_id:
            clean = raw_id.replace("@+id/", "").replace("@id/", "")
            out[clean] = elem
    return out


# ---------------------------------------------------------------------------
# Gradle & APK helpers (cached per session)
# ---------------------------------------------------------------------------

_GRADLE_CACHE: dict[str, Any] = {}
_APK_CACHE: dict[str, Path] = {}


def android_env() -> dict[str, str]:
    env = os.environ.copy()
    env["JAVA_HOME"] = str(JAVA_HOME)
    env["ANDROID_HOME"] = str(ANDROID_HOME)
    env["ANDROID_SDK_ROOT"] = str(ANDROID_HOME)
    env["PATH"] = (
        f"{JAVA_HOME / 'bin'}:{ANDROID_HOME / 'platform-tools'}:"
        f"{ANDROID_HOME / 'cmdline-tools' / 'latest' / 'bin'}:{env.get('PATH', '')}"
    )
    return env


def parse_junit_results(results_dir: Path | None = None) -> dict[str, dict[str, Any]]:
    rdir = results_dir or (ANDROID_ROOT / "app" / "build" / "test-results" / "testDebugUnitTest")
    if not rdir.is_dir():
        return {}
    suites: dict[str, dict[str, Any]] = {}
    for xml_path in sorted(rdir.glob("TEST-*.xml")):
        root = ET.parse(xml_path).getroot()
        name = root.attrib.get("name", xml_path.stem)
        cases = []
        for tc in root.findall("testcase"):
            failure = tc.find("failure")
            error = tc.find("error")
            skipped = tc.find("skipped")
            cases.append(
                {
                    "name": tc.attrib.get("name", ""),
                    "classname": tc.attrib.get("classname", ""),
                    "failed": failure is not None or error is not None,
                    "skipped": skipped is not None,
                    "message": (
                        failure.attrib.get("message", "")
                        if failure is not None
                        else (error.attrib.get("message", "") if error is not None else "")
                    ),
                }
            )
        suites[name] = {
            "tests": int(root.attrib.get("tests", "0")),
            "failures": int(root.attrib.get("failures", "0")),
            "errors": int(root.attrib.get("errors", "0")),
            "skipped": int(root.attrib.get("skipped", "0")),
            "cases": cases,
            "path": str(xml_path),
        }
    return suites


def ensure_gradle_unit_tests(force: bool = False) -> dict[str, dict[str, Any]]:
    if not force and "results" in _GRADLE_CACHE:
        return _GRADLE_CACHE["results"]

    skip = os.environ.get("E2E_SKIP_GRADLE", "0") == "1"
    rdir = ANDROID_ROOT / "app" / "build" / "test-results" / "testDebugUnitTest"
    if not (skip and rdir.is_dir() and any(rdir.glob("TEST-*.xml"))):
        proc = subprocess.run(
            ["./gradlew", "testDebugUnitTest", "--no-daemon"],
            cwd=str(ANDROID_ROOT),
            env=android_env(),
            capture_output=True,
            text=True,
            timeout=600,
        )
        _GRADLE_CACHE["stdout"] = proc.stdout
        _GRADLE_CACHE["stderr"] = proc.stderr
        _GRADLE_CACHE["returncode"] = proc.returncode
        assert proc.returncode == 0, (
            f"Gradle testDebugUnitTest failed (rc={proc.returncode}):\n"
            f"{proc.stdout[-2000:]}\n{proc.stderr[-2000:]}"
        )

    parsed = parse_junit_results(rdir)
    assert parsed, f"No JUnit XML test results found in {rdir}"
    _GRADLE_CACHE["results"] = parsed
    return parsed


def ensure_debug_apk(force: bool = False) -> Path:
    if not force and "apk" in _APK_CACHE and _APK_CACHE["apk"].is_file():
        return _APK_CACHE["apk"]

    apk_path = ANDROID_ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    skip = os.environ.get("E2E_SKIP_GRADLE", "0") == "1"
    if not (skip and apk_path.is_file()):
        proc = subprocess.run(
            [str(BUILD_APK_SCRIPT), "debug"],
            cwd=str(PROJECT_ROOT),
            env=android_env(),
            capture_output=True,
            text=True,
            timeout=600,
        )
        assert proc.returncode == 0, (
            f"build-apk.sh debug failed (rc={proc.returncode}):\n"
            f"{proc.stdout[-2000:]}\n{proc.stderr[-2000:]}"
        )

    assert apk_path.is_file(), f"Debug APK missing at {apk_path}"
    _APK_CACHE["apk"] = apk_path
    return apk_path


def find_aapt2() -> Path:
    candidates = sorted((ANDROID_HOME / "build-tools").glob("*/aapt2"))
    assert candidates, f"aapt2 not found under {ANDROID_HOME / 'build-tools'}"
    return candidates[-1]


def aapt2_dump_permissions(apk_path: Path) -> str:
    aapt2 = find_aapt2()
    proc = subprocess.run(
        [str(aapt2), "dump", "permissions", str(apk_path)],
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert proc.returncode == 0, f"aapt2 dump permissions failed: {proc.stderr}"
    return proc.stdout


# ---------------------------------------------------------------------------
# Pillow image helpers
# ---------------------------------------------------------------------------

def make_test_image_bytes(
    width: int,
    height: int,
    mode: str = "RGB",
    fmt: str = "PNG",
    color: tuple[int, ...] = (24, 110, 210),
    noisy: bool = False,
) -> bytes:
    if noisy:
        raw = os.urandom(width * height * (4 if mode == "RGBA" else 3))
        img = Image.frombytes(mode if mode in ("RGB", "RGBA") else "RGB", (width, height), raw)
        if mode not in ("RGB", "RGBA"):
            img = img.convert(mode)
    else:
        if mode == "P":
            img = Image.new("RGB", (width, height), color[:3]).convert("P")
        elif mode == "RGBA":
            rgba_color = (*color[:3], 200) if len(color) == 3 else color
            img = Image.new("RGBA", (width, height), rgba_color)
        elif mode == "LA":
            la_color = (128, 200) if len(color) != 2 else color
            img = Image.new("LA", (width, height), la_color)
        else:
            img = Image.new(mode, (width, height), color)
    buf = io.BytesIO()
    img.save(buf, format=fmt)
    return buf.getvalue()


def inspect_jpeg_b64(art_b64: str) -> dict[str, Any]:
    b64_bytes = len(art_b64.encode("ascii"))
    raw = base64.b64decode(art_b64, validate=True)
    img = Image.open(io.BytesIO(raw))
    img.load()
    return {
        "width": img.width,
        "height": img.height,
        "format": img.format,
        "mode": img.mode,
        "sha256": hashlib.sha256(raw).hexdigest(),
        "raw_bytes": len(raw),
        "b64_bytes": b64_bytes,
    }


# ---------------------------------------------------------------------------
# Protocol-faithful Reference Asyncio NDJSON Tablet Server
# ---------------------------------------------------------------------------

def _recv_line(sock: socket.socket) -> bytes:
    """Read exactly one line without buffering past it."""
    data = bytearray()
    while not data.endswith(b"\n"):
        chunk = sock.recv(1)
        if not chunk:
            break
        data += chunk
    return bytes(data)


def unsigned(frame: dict[str, Any]) -> dict[str, Any]:
    """İmzalı ``cmd`` çerçevesinin ``seq``/``mac`` dışındaki alanları."""
    assert frame.get("seq") and frame.get("mac"), frame
    return {k: v for k, v in frame.items() if k not in ("seq", "mac")}


def send_auth(sock: socket.socket, device_id: str, device_name: str, token: str) -> None:
    """Proto v3 istemci el sıkışması; ``auth_ok`` / ``error`` yanıtını çağıran okur."""
    client = import_agent_module("client")
    client_nonce = secrets.token_hex(16)
    challenge = {"type": "auth_challenge", "device_id": device_id, "client_nonce": client_nonce, "proto": client.PROTO_VERSION}
    sock.sendall((json.dumps(challenge) + "\n").encode("utf-8"))
    resp = json.loads(_recv_line(sock).decode("utf-8"))
    assert resp.get("type") == "auth_challenge_resp", resp
    auth = {
        "type": "auth",
        "device_id": device_id,
        "device_name": device_name,
        "proof": client.compute_client_auth_proof(token, device_id, client_nonce, resp["server_nonce"]),
        "client_nonce": client_nonce,
        "server_nonce": resp["server_nonce"],
        "proto": client.PROTO_VERSION,
    }
    sock.sendall((json.dumps(auth, ensure_ascii=False) + "\n").encode("utf-8"))
    # auth_ok tüketilir; hata satırı çağıranın okuması için yerinde kalır.
    while True:
        head = sock.recv(65536, socket.MSG_PEEK)
        if not head:
            return
        if b"\n" in head:
            break
        time.sleep(0.01)
    line = head[: head.index(b"\n") + 1]
    if json.loads(line.decode("utf-8")).get("type") == "auth_ok":
        _recv_line(sock)


@dataclass
class ConnectedPeerState:
    device_id: str
    device_name: str
    writer: asyncio.StreamWriter
    last_state: dict[str, Any] | None = None
    updated_at_ms: int = 0
    cached_art_b64: str | None = None
    cached_art_hash: str = ""


class ReferenceTabletServer:
    """Thread-hosted asyncio TCP NDJSON reference server."""

    def __init__(
        self,
        inactivity_timeout: float = 30.0,
    ) -> None:
        self.inactivity_timeout = inactivity_timeout
        self.host = "127.0.0.1"
        self.port = 0

        self._loop: asyncio.AbstractEventLoop | None = None
        self._thread: threading.Thread | None = None
        self._server: asyncio.AbstractServer | None = None
        self._ready_ev = threading.Event()
        self._lock = threading.RLock()

        self.active_pin: str | None = None
        self.pin_issued_at: float = 0.0
        self.paired_tokens: dict[str, tuple[str, str]] = {}  # device_id -> (device_name, token)
        self._session_keys: dict[asyncio.StreamWriter, list[Any]] = {}  # writer -> [session_key, seq]
        self.peers: dict[asyncio.StreamWriter, ConnectedPeerState] = {}
        self.received_messages: list[dict[str, Any]] = []
        self.rejected_events: list[str] = []
        self.active_state: dict[str, Any] | None = None
        self.active_device_id: str | None = None
        self._state_cond = threading.Condition(self._lock)

    def start(self) -> ReferenceTabletServer:
        self.generate_pin()
        self._thread = threading.Thread(target=self._run_loop, daemon=True)
        self._thread.start()
        assert self._ready_ev.wait(timeout=5.0), "ReferenceTabletServer failed to start"
        return self

    def stop(self) -> None:
        loop = self._loop
        if loop and loop.is_running():
            fut = asyncio.run_coroutine_threadsafe(self._shutdown(), loop)
            try:
                fut.result(timeout=3.0)
            except Exception:
                pass
            loop.call_soon_threadsafe(loop.stop)
        if self._thread:
            self._thread.join(timeout=3.0)

    def __enter__(self) -> ReferenceTabletServer:
        return self.start()

    def __exit__(self, *args: Any) -> None:
        self.stop()

    def generate_pin(self) -> str:
        with self._lock:
            self.active_pin = f"{secrets.randbelow(1_000_000):06d}"
            self.pin_issued_at = time.monotonic()
            return self.active_pin

    def _recompute_active_locked(self) -> None:
        playing: list[ConnectedPeerState] = []
        paused: list[ConnectedPeerState] = []
        for p in self.peers.values():
            st = p.last_state
            if not st:
                continue
            status = st.get("status")
            if status == "playing":
                playing.append(p)
            elif status == "paused":
                paused.append(p)

        winner: ConnectedPeerState | None = None
        if playing:
            winner = max(playing, key=lambda x: x.updated_at_ms)
        elif paused:
            winner = max(paused, key=lambda x: x.updated_at_ms)

        if winner is None:
            self.active_state = None
            self.active_device_id = None
        else:
            st_copy = dict(winner.last_state or {})
            st_copy["device_id"] = winner.device_id
            st_copy["device_name"] = winner.device_name
            if not st_copy.get("art_b64") and st_copy.get("art_hash") and st_copy["art_hash"] == winner.cached_art_hash:
                if winner.cached_art_b64:
                    st_copy["art_b64"] = winner.cached_art_b64
            self.active_state = st_copy
            self.active_device_id = winner.device_id

        with self._lock:
            self._state_cond.notify_all()

    def wait_for_state(
        self,
        predicate: Callable[[dict[str, Any] | None, int], bool],
        timeout: float = 5.0,
    ) -> dict[str, Any] | None:
        deadline = time.monotonic() + timeout
        with self._state_cond:
            while True:
                snap = dict(self.active_state) if self.active_state is not None else None
                cnt = len(self.peers)
                if predicate(snap, cnt):
                    return snap
                rem = deadline - time.monotonic()
                if rem <= 0:
                    raise TimeoutError(
                        f"Timed out waiting for tablet state (active={snap}, count={cnt})"
                    )
                self._state_cond.wait(timeout=rem)

    def send_cmd_to_active(self, action: str) -> bool:
        with self._lock:
            target: ConnectedPeerState | None = None
            for p in self.peers.values():
                if p.device_id == self.active_device_id:
                    target = p
                    break
            if target is None and self.peers:
                target = next(iter(self.peers.values()))
            if target is None or not self._loop:
                return False
            writer = target.writer
        client = import_agent_module("client")
        with self._lock:
            entry = self._session_keys[writer]
            entry[1] += 1
            frame: dict[str, Any] = {"type": "cmd", "action": action, "seq": entry[1]}
            frame["mac"] = client.compute_command_mac(entry[0], "cmd", entry[1], frame)
        payload = json.dumps(frame, separators=(",", ":")) + "\n"
        fut = asyncio.run_coroutine_threadsafe(self._write_line(writer, payload), self._loop)
        fut.result(timeout=2.0)
        return True

    async def _write_line(self, writer: asyncio.StreamWriter, line: str) -> None:
        if not writer.is_closing():
            writer.write(line.encode("utf-8"))
            await writer.drain()

    def _run_loop(self) -> None:
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        self._loop = loop
        loop.run_until_complete(self._start_server())
        self._ready_ev.set()
        try:
            loop.run_forever()
        finally:
            loop.close()

    async def _start_server(self) -> None:
        self._server = await asyncio.start_server(
            self._handle_client,
            self.host,
            0,
            limit=MAX_LINE_BYTES * 2,
        )
        sock = self._server.sockets[0]
        self.port = int(sock.getsockname()[1])

    async def _shutdown(self) -> None:
        if self._server:
            self._server.close()
            await self._server.wait_closed()
        with self._lock:
            writers = list(self.peers.keys())
        for w in writers:
            try:
                w.close()
            except Exception:
                pass

    async def _handle_client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        peer: ConnectedPeerState | None = None
        challenge: tuple[str, str, str] | None = None
        try:
            while True:
                try:
                    raw_line = await asyncio.wait_for(
                        reader.readline(),
                        timeout=self.inactivity_timeout,
                    )
                except asyncio.TimeoutError:
                    with self._lock:
                        self.rejected_events.append("inactivity_timeout")
                    break
                except (asyncio.LimitOverrunError, ValueError):
                    with self._lock:
                        self.rejected_events.append("line_too_large:limit_overrun")
                    break

                if not raw_line:
                    break
                line_no_nl = raw_line.rstrip(b"\r\n")
                if len(line_no_nl) > MAX_LINE_BYTES:
                    with self._lock:
                        self.rejected_events.append(f"line_too_large:{len(line_no_nl)}")
                    break

                try:
                    msg = json.loads(line_no_nl.decode("utf-8"))
                except Exception:
                    with self._lock:
                        self.rejected_events.append("malformed_json")
                    continue

                if not isinstance(msg, dict) or "type" not in msg:
                    with self._lock:
                        self.rejected_events.append("bad_request")
                    continue

                with self._lock:
                    self.received_messages.append(msg)
                mtype = msg.get("type")

                if mtype == "ping":
                    await self._write_line(writer, '{"type":"pong"}\n')
                    continue
                if mtype == "pong":
                    continue

                if mtype == "pair":
                    pin = str(msg.get("pin", ""))
                    dev_id = str(msg.get("device_id", "")).strip()
                    dev_name = str(msg.get("device_name", "")).strip()
                    if not dev_id or not re.fullmatch(r"[0-9]{6}", pin):
                        with self._lock:
                            self.rejected_events.append("invalid_pin")
                        await self._write_line(writer, '{"type":"error","reason":"invalid_pin"}\n')
                        break
                    reply_line: str | None = None
                    should_break = False
                    with self._lock:
                        if self.active_pin is None:
                            self.rejected_events.append("invalid_pin")
                            reply_line = '{"type":"error","reason":"invalid_pin"}\n'
                            should_break = True
                        elif time.monotonic() - self.pin_issued_at > PIN_TTL_SECONDS:
                            self.active_pin = None
                            self.rejected_events.append("expired_pin")
                            reply_line = '{"type":"error","reason":"expired_pin"}\n'
                            should_break = True
                        elif not hmac.compare_digest(pin, self.active_pin):
                            self.rejected_events.append("invalid_pin")
                            reply_line = '{"type":"error","reason":"invalid_pin"}\n'
                            should_break = True
                        else:
                            self.active_pin = None  # single-use
                            token = secrets.token_hex(32)
                            self.paired_tokens[dev_id] = (dev_name, token)
                            reply_line = json.dumps({"type": "paired", "token": token}, separators=(",", ":")) + "\n"
                    if reply_line is not None:
                        await self._write_line(writer, reply_line)
                    if should_break:
                        break
                    continue

                if mtype == "auth_challenge":
                    server_nonce = secrets.token_hex(16)
                    challenge = (str(msg.get("device_id", "")).strip(), str(msg.get("client_nonce", "")), server_nonce)
                    await self._write_line(writer, json.dumps({
                        "type": "auth_challenge_resp",
                        "client_nonce": challenge[1],
                        "server_nonce": server_nonce,
                        "proto": 3,
                    }) + "\n")
                    continue

                if mtype == "auth":
                    client = import_agent_module("client")
                    dev_id = str(msg.get("device_id", "")).strip()
                    dev_name = str(msg.get("device_name", "")).strip()
                    proof = str(msg.get("proof", ""))
                    reply_line = None
                    should_break = False
                    with self._lock:
                        entry = self.paired_tokens.get(dev_id)
                        if not entry or not challenge or challenge[0] != dev_id or not hmac.compare_digest(
                            proof, client.compute_client_auth_proof(entry[1], *challenge)
                        ):
                            self.rejected_events.append("unauthorized")
                            reply_line = '{"type":"error","reason":"unauthorized"}\n'
                            should_break = True
                        else:
                            peer = ConnectedPeerState(
                                device_id=dev_id,
                                device_name=dev_name or entry[0],
                                writer=writer,
                                updated_at_ms=int(time.monotonic() * 1000),
                            )
                            self.peers[writer] = peer
                            self._session_keys[writer] = [client.derive_session_key(entry[1], *challenge), 0]
                            self._recompute_active_locked()
                            reply_line = json.dumps({
                                "type": "auth_ok",
                                "client_nonce": challenge[1],
                                "server_nonce": challenge[2],
                                "proof": client.compute_server_auth_proof(entry[1], *challenge),
                                "proto": 3,
                            }) + "\n"
                    challenge = None
                    if reply_line is not None:
                        await self._write_line(writer, reply_line)
                    if should_break:
                        break
                    continue

                if mtype == "state":
                    if peer is None:
                        with self._lock:
                            self.rejected_events.append("unauth_state")
                        await self._write_line(writer, '{"type":"error","reason":"unauthorized"}\n')
                        break
                    art_b64 = msg.get("art_b64")
                    if isinstance(art_b64, str) and len(art_b64.encode("utf-8")) > MAX_ART_B64_BYTES:
                        with self._lock:
                            self.rejected_events.append("art_b64_too_large")
                        break
                    with self._lock:
                        art_hash = str(msg.get("art_hash", ""))
                        if not art_hash:
                            peer.cached_art_hash = ""
                            peer.cached_art_b64 = None
                        elif isinstance(art_b64, str) and art_b64:
                            peer.cached_art_hash = art_hash
                            peer.cached_art_b64 = art_b64
                        peer.last_state = dict(msg)
                        peer.updated_at_ms = int(time.monotonic() * 1000)
                        self._recompute_active_locked()
                    continue

                with self._lock:
                    self.rejected_events.append(f"unknown_type:{mtype}")
        finally:
            with self._lock:
                if writer in self.peers:
                    del self.peers[writer]
                    self._recompute_active_locked()
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass


# ---------------------------------------------------------------------------
# Contract-driven Python media-agent adapters (strictly opaque-box)
# ---------------------------------------------------------------------------

def ensure_media_agent_on_sys_path() -> None:
    ma = str(MEDIA_AGENT_ROOT)
    if ma not in sys.path:
        sys.path.insert(0, ma)


def import_agent_module(module_suffix: str) -> Any:
    ensure_media_agent_on_sys_path()
    return importlib.import_module(f"vision_media_agent.{module_suffix}")


def call_first_matching_attr(obj: Any, names: list[str], *args: Any, **kwargs: Any) -> Any:
    for name in names:
        fn = getattr(obj, name, None)
        if callable(fn):
            return fn(*args, **kwargs)
    raise AssertionError(
        f"None of contracted callables {names} found on {getattr(obj, '__name__', obj)}"
    )


def adapter_get_backend(platform_name: str, monkeypatch: Any = None) -> Any:
    factory_mod = import_agent_module("backends.factory")
    orig_platform = sys.platform
    try:
        if monkeypatch is not None:
            monkeypatch.setattr(sys, "platform", platform_name)
        else:
            sys.platform = platform_name
        return call_first_matching_attr(
            factory_mod,
            ["create_backend", "get_backend", "select_backend", "build_backend", "make_backend"],
        )
    finally:
        if monkeypatch is None:
            sys.platform = orig_platform


def adapter_default_config_path(platform_name: str, env_overrides: dict[str, str] | None = None) -> Path:
    cfg_mod = import_agent_module("config")
    old_env = os.environ.copy()
    old_plat = sys.platform
    old_os_name = os.name

    def _invoke() -> Path:
        for fn_name in ("default_config_path", "get_config_path", "config_path"):
            fn = getattr(cfg_mod, fn_name, None)
            if callable(fn):
                sig = inspect.signature(fn)
                if len(sig.parameters) >= 1:
                    return Path(fn(platform_name))
                return Path(fn())
        # Classmethod fallback
        for cls_name in ("AgentConfig", "Config", "MediaAgentConfig"):
            cls = getattr(cfg_mod, cls_name, None)
            if cls is not None:
                for mname in ("default_path", "default_config_path"):
                    m = getattr(cls, mname, None)
                    if callable(m):
                        sig = inspect.signature(m)
                        if len(sig.parameters) >= 1:
                            return Path(m(platform_name))
                        return Path(m())
        raise AssertionError("No config path resolver found in vision_media_agent.config")

    try:
        if env_overrides:
            for k, v in env_overrides.items():
                if v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = v
        sys.platform = platform_name
        os.name = "nt" if platform_name.lower().startswith("win") else "posix"
        try:
            return _invoke()
        except NotImplementedError:
            os.name = old_os_name
            return _invoke()
    finally:
        os.environ.clear()
        os.environ.update(old_env)
        sys.platform = old_plat
        os.name = old_os_name


def adapter_load_config(path: Path) -> Any:
    cfg_mod = import_agent_module("config")
    for fn_name in ("load_config", "read_config"):
        fn = getattr(cfg_mod, fn_name, None)
        if callable(fn):
            return fn(path)
    for cls_name in ("AgentConfig", "Config", "MediaAgentConfig"):
        cls = getattr(cfg_mod, cls_name, None)
        if cls is not None and callable(getattr(cls, "load", None)):
            return cls.load(path)
    raise AssertionError("No load_config/AgentConfig.load found in vision_media_agent.config")


def adapter_save_config(cfg: Any, path: Path) -> None:
    cfg_mod = import_agent_module("config")
    if callable(getattr(cfg, "save", None)):
        sig = inspect.signature(cfg.save)
        if len(sig.parameters) >= 1:
            cfg.save(path)
        else:
            cfg.save()
        return
    for fn_name in ("save_config", "write_config"):
        fn = getattr(cfg_mod, fn_name, None)
        if callable(fn):
            fn(cfg, path)
            return
    raise AssertionError("No save_config/cfg.save found in vision_media_agent.config")


def adapter_process_artwork(raw_bytes: bytes, aspect: str = "1:1") -> tuple[str, str] | None:
    """Invoke artwork.py image pipeline returning (art_hash, art_b64) or None."""
    art_mod = import_agent_module("artwork")
    # Inspect public functions/classes in artwork.py
    candidates = [
        "process_artwork_bytes",
        "process_artwork",
        "encode_artwork",
        "prepare_artwork",
        "compress_artwork",
        "build_artwork",
    ]
    for name in candidates:
        fn = getattr(art_mod, name, None)
        if callable(fn):
            res = fn(raw_bytes, aspect=aspect) if "aspect" in inspect.signature(fn).parameters else fn(raw_bytes, aspect)
            return _normalize_artwork_result(res)
    # Try Processor class
    for _, cls in inspect.getmembers(art_mod, inspect.isclass):
        if cls.__module__ == art_mod.__name__:
            inst = cls()
            for name in candidates + ["process_bytes", "encode", "from_bytes"]:
                m = getattr(inst, name, None)
                if callable(m):
                    res = m(raw_bytes, aspect)
                    return _normalize_artwork_result(res)
    raise AssertionError("No artwork byte processor callable found in vision_media_agent.artwork")


_ARTWORK_PROCESSOR_CACHE: dict[type, Any] = {}
_CLI_SUPPORTS_PORT_CACHE: bool | None = None


def _build_snapshot_arg(uri: str, aspect: str) -> Any:
    media_kind = "music" if aspect == "1:1" else "video"
    try:
        base_mod = import_agent_module("backends.base")
        snap_cls = getattr(base_mod, "MediaSnapshot", None)
        if snap_cls is not None:
            return snap_cls(
                status="playing",
                media_kind=media_kind,
                aspect=aspect,
                app="E2EApp",
                title="E2ETitle",
                artist="E2EArtist",
                art_bytes=None,
                art_url=uri,
                art_cache_key="",
            )
    except Exception:
        pass
    return types.SimpleNamespace(
        status="playing",
        media_kind=media_kind,
        aspect=aspect,
        app="E2EApp",
        title="E2ETitle",
        artist="E2EArtist",
        art_bytes=None,
        art_url=uri,
        art_cache_key="",
    )


def _expects_snapshot_param(fn: Any) -> bool:
    sig = inspect.signature(fn)
    params = list(sig.parameters.values())
    if not params:
        return False
    p0 = params[0]
    if p0.name in ("snapshot", "state", "media"):
        return True
    ann = str(p0.annotation)
    return "MediaSnapshot" in ann


def adapter_fetch_artwork(uri: str, aspect: str = "1:1") -> tuple[str, str] | None:
    """Invoke artwork.py URI fetcher (file:// or http(s)://) returning (art_hash, art_b64) or None."""
    art_mod = import_agent_module("artwork")
    candidates = [
        "fetch_and_process_artwork",
        "fetch_artwork",
        "load_artwork",
        "artwork_from_url",
        "process_artwork_url",
        "resolve_artwork",
    ]
    for name in candidates:
        fn = getattr(art_mod, name, None)
        if callable(fn):
            sig = inspect.signature(fn)
            if _expects_snapshot_param(fn):
                arg = _build_snapshot_arg(uri, aspect)
                res = asyncio.run(fn(arg)) if inspect.iscoroutinefunction(fn) else fn(arg)
            else:
                res = (
                    asyncio.run(fn(uri, aspect=aspect) if "aspect" in sig.parameters else fn(uri))
                    if inspect.iscoroutinefunction(fn)
                    else (fn(uri, aspect=aspect) if "aspect" in sig.parameters else fn(uri))
                )
            return _normalize_artwork_result(res)
    for _, cls in inspect.getmembers(art_mod, inspect.isclass):
        if cls.__module__ == art_mod.__name__:
            inst = _ARTWORK_PROCESSOR_CACHE.get(cls)
            if inst is None:
                inst = cls()
                _ARTWORK_PROCESSOR_CACHE[cls] = inst
            for name in candidates + ["fetch", "get", "resolve"]:
                m = getattr(inst, name, None)
                if callable(m):
                    sig = inspect.signature(m)
                    if _expects_snapshot_param(m):
                        arg = _build_snapshot_arg(uri, aspect)
                        res = asyncio.run(m(arg)) if inspect.iscoroutinefunction(m) else m(arg)
                    else:
                        res = (
                            asyncio.run(m(uri, aspect=aspect) if "aspect" in sig.parameters else m(uri))
                            if inspect.iscoroutinefunction(m)
                            else (m(uri, aspect=aspect) if "aspect" in sig.parameters else m(uri))
                        )
                    return _normalize_artwork_result(res)
    raise AssertionError("No artwork URL fetcher callable found in vision_media_agent.artwork")


def _normalize_artwork_result(res: Any) -> tuple[str, str] | None:
    if res is None:
        return None
    if isinstance(res, tuple) and len(res) >= 2:
        h, b = res[0], res[1]
        return (str(h), str(b)) if (h and b) else None
    if isinstance(res, dict):
        h = res.get("art_hash") or res.get("hash") or ""
        b = res.get("art_b64") or res.get("b64") or ""
        return (str(h), str(b)) if (h and b) else None
    h = getattr(res, "art_hash", None) or getattr(res, "hash", None)
    b = getattr(res, "art_b64", None) or getattr(res, "b64", None)
    if h and b:
        return str(h), str(b)
    return None


def adapter_discover_tablet(
    host: str | None = None,
    port: int = 8765,
    config: Any = None,
    mdns_timeout: float = 0.2,
    mdns_fn: Any = None,
) -> tuple[str, int]:
    """Invoke contracted discovery resolver in vision_media_agent.discovery."""
    disc_mod = import_agent_module("discovery")
    cfg = config
    if cfg is None:
        cfg_mod = import_agent_module("config")
        agent_cfg_cls = getattr(cfg_mod, "AgentConfig", None)
        if agent_cfg_cls is not None and callable(getattr(agent_cfg_cls, "create_default", None)):
            cfg = agent_cfg_cls.create_default()
            cfg.port = port

    candidates = [
        "resolve_tablet_endpoint",
        "discover_tablet",
        "resolve_tablet",
        "resolve_host",
        "discover_host",
        "discover",
    ]
    fn = None
    for name in candidates:
        cand = getattr(disc_mod, name, None)
        if callable(cand):
            fn = cand
            break
    if fn is None:
        for attr in dir(disc_mod):
            if attr.startswith("_"):
                continue
            cand = getattr(disc_mod, attr, None)
            if callable(cand) and not inspect.isclass(cand):
                try:
                    pnames = set(inspect.signature(cand).parameters)
                except (TypeError, ValueError):
                    continue
                if pnames & {"config", "cfg", "host", "host_override"}:
                    fn = cand
                    break
    if fn is None:
        raise AssertionError("No discovery function found in vision_media_agent.discovery")

    sig = inspect.signature(fn)
    kwargs: dict[str, Any] = {}
    for pname in sig.parameters:
        if pname in ("host", "explicit_host", "host_override"):
            kwargs[pname] = host
        elif pname == "port":
            kwargs[pname] = port
        elif pname in ("config", "cfg"):
            kwargs[pname] = cfg
        elif pname == "last_host":
            kwargs[pname] = getattr(cfg, "last_host", None) if cfg is not None else None
        elif pname in ("timeout", "mdns_timeout"):
            kwargs[pname] = mdns_timeout
        elif pname == "mdns_fn" and mdns_fn is not None:
            kwargs[pname] = mdns_fn

    if inspect.iscoroutinefunction(fn):
        res = asyncio.run(fn(**kwargs))
    else:
        res = fn(**kwargs)
    return str(res[0]), int(res[1])


def adapter_disable_mdns(monkeypatch: Any) -> None:
    """Disable mDNS/Zeroconf lookups cleanly without touching the network."""
    disc_mod = import_agent_module("discovery")
    for attr in dir(disc_mod):
        if ("mdns" in attr.lower() or "zeroconf" in attr.lower()) and callable(getattr(disc_mod, attr)):
            fn = getattr(disc_mod, attr)
            if inspect.iscoroutinefunction(fn):
                async def _none(*a: Any, **kw: Any) -> None:
                    return None
                monkeypatch.setattr(disc_mod, attr, _none)
            else:
                monkeypatch.setattr(disc_mod, attr, lambda *a, **kw: None)

    class _NoopZeroconf:
        def __init__(self, *a: Any, **kw: Any) -> None:
            self.zeroconf = self

        async def async_close(self) -> None:
            return None

        def close(self) -> None:
            return None

    class _NoopBrowser:
        def __init__(self, *a: Any, **kw: Any) -> None:
            pass

        async def async_cancel(self) -> None:
            return None

        def cancel(self) -> None:
            return None

    try:
        import zeroconf
        if hasattr(zeroconf, "Zeroconf"):
            monkeypatch.setattr(zeroconf, "Zeroconf", _NoopZeroconf)
        if hasattr(zeroconf, "ServiceBrowser"):
            monkeypatch.setattr(zeroconf, "ServiceBrowser", _NoopBrowser)
        import zeroconf.asyncio as zc_async
        if hasattr(zc_async, "AsyncZeroconf"):
            monkeypatch.setattr(zc_async, "AsyncZeroconf", _NoopZeroconf)
        if hasattr(zc_async, "AsyncServiceBrowser"):
            monkeypatch.setattr(zc_async, "AsyncServiceBrowser", _NoopBrowser)
    except Exception:
        pass


def cli_host_args(host: str, port: int) -> list[str]:
    """Return CLI host/port flags matching vision_media_agent.cli's contracted parser."""
    global _CLI_SUPPORTS_PORT_CACHE
    if _CLI_SUPPORTS_PORT_CACHE is None:
        try:
            cli_mod = import_agent_module("cli")
            parser = cli_mod.build_parser()
            help_text = parser.format_help()
            _CLI_SUPPORTS_PORT_CACHE = "--port" in help_text
        except Exception:
            _CLI_SUPPORTS_PORT_CACHE = False
    if _CLI_SUPPORTS_PORT_CACHE:
        return ["--host", host, "--port", str(port)]
    return ["--host", f"{host}:{port}"]


def isolated_env(config_path: Path) -> dict[str, str]:
    """Build HOME + XDG_CONFIG_HOME env vars isolating ~/.config/vision-media-agent/config.json."""
    # config_path is <tmp_home>/.config/vision-media-agent/config.json
    if config_path.parent.parent.name == ".config":
        tmp_home = config_path.parent.parent.parent
        xdg = config_path.parent.parent
    else:
        tmp_home = config_path.parent.parent
        xdg = tmp_home / ".config"
    return {
        "HOME": str(tmp_home),
        "XDG_CONFIG_HOME": str(xdg),
    }


def recv_ndjson_line(sock: socket.socket, timeout: float = 3.0) -> str:
    """Read up to one NDJSON line (or EOF) from a TCP socket."""
    sock.settimeout(timeout)
    buf = b""
    while b"\n" not in buf:
        chunk = sock.recv(4096)
        if not chunk:
            break
        buf += chunk
    return buf.decode("utf-8", errors="replace").strip()


def pair_on_jvm(
    jvm_server: Any,
    device_id: str,
    device_name: str,
    pin: str | None = None,
    timeout: float = 5.0,
) -> dict[str, Any]:
    """Send a pair request to a live JvmBridgeServer and return the parsed JSON response."""
    use_pin = pin if pin is not None else jvm_server.initial_pin
    payload = (
        json.dumps(
            {
                "type": "pair",
                "pin": use_pin,
                "device_id": device_id,
                "device_name": device_name,
            }
        )
        + "\n"
    ).encode("utf-8")
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=timeout) as sock:
        sock.settimeout(timeout)
        sock.sendall(payload)
        line = recv_ndjson_line(sock, timeout=timeout)
        assert line, "Empty response from JVM server during pair"
        return json.loads(line.splitlines()[0])


def pair_on_jvm_token(
    jvm_server: Any,
    device_id: str,
    device_name: str,
    pin: str | None = None,
    timeout: float = 5.0,
) -> str:
    """Pair against a live JvmBridgeServer, assert success, and return the issued token."""
    msg = pair_on_jvm(jvm_server, device_id, device_name, pin=pin, timeout=timeout)
    assert msg.get("type") == "paired", f"Expected paired response, got {msg}"
    return msg["token"]


@contextlib.contextmanager
def hanging_http_server(hang_seconds: float = 5.5) -> Iterator[str]:
    """Start a local HTTP server that stalls GET requests until released or timed out."""
    stop_ev = threading.Event()

    class _HangingHandler(http.server.BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            stop_ev.wait(timeout=hang_seconds)

        def log_message(self, *args: Any) -> None:
            pass

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _HangingHandler)
    thread = threading.Thread(target=srv.serve_forever, daemon=True)
    thread.start()
    try:
        yield f"http://127.0.0.1:{srv.server_address[1]}"
    finally:
        stop_ev.set()
        srv.shutdown()
        srv.server_close()


def run_agent_cli(args: list[str], env_extra: dict[str, str] | None = None, timeout: float = 15.0) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    existing_pp = env.get("PYTHONPATH", "")
    env["PYTHONPATH"] = f"{MEDIA_AGENT_ROOT}:{existing_pp}" if existing_pp else str(MEDIA_AGENT_ROOT)
    if env_extra:
        env.update(env_extra)
    return subprocess.run(
        [sys.executable, "-m", "vision_media_agent.cli", *args],
        cwd=str(MEDIA_AGENT_ROOT),
        env=env,
        capture_output=True,
        text=True,
        timeout=timeout,
    )


# ---------------------------------------------------------------------------
# JVM Bridge Helpers (zero writes to android-kiosk/)
# ---------------------------------------------------------------------------

def _find_gradle_cached_jar(pattern: str) -> Path | None:
    cache_root = Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1"
    matches = sorted(cache_root.glob(f"**/{pattern}"))
    return matches[-1] if matches else None


def find_jvm_bridge_classpath(require_android_classes: bool = True) -> list[Path]:
    cp: list[Path] = []
    android_jar = ANDROID_HOME / "platforms" / "android-34" / "android.jar"
    assert android_jar.is_file(), f"Missing android.jar at {android_jar}"

    kotlin_classes = ANDROID_ROOT / "app" / "build" / "tmp" / "kotlin-classes" / "debug"
    if require_android_classes:
        if not kotlin_classes.is_dir():
            if os.environ.get("E2E_SKIP_GRADLE", "0") != "1":
                subprocess.run(
                    ["./gradlew", ":app:compileDebugKotlin", "--no-daemon"],
                    cwd=str(ANDROID_ROOT),
                    env=android_env(),
                    check=True,
                    capture_output=True,
                    text=True,
                    timeout=600,
                )
        assert kotlin_classes.is_dir(), f"Missing compiled Kotlin classes at {kotlin_classes}"
        cp.append(kotlin_classes)
    elif kotlin_classes.is_dir():
        cp.append(kotlin_classes)

    if require_android_classes or kotlin_classes.is_dir():
        for jar_pat in (
            "kotlin-stdlib-1.9*.jar",
            "kotlinx-coroutines-core-jvm-1.8*.jar",
        ):
            jar = _find_gradle_cached_jar(jar_pat)
            if jar:
                cp.append(jar)

    # Always prefer real org.json over android.jar's throwing Stub! JSONObject
    json_jar = _find_gradle_cached_jar("json-20240303.jar")
    if json_jar:
        cp.append(json_jar)

    cp.append(android_jar)
    return cp


def compile_jvm_bridge(build_dir: Path) -> Path:
    build_dir.mkdir(parents=True, exist_ok=True)
    javac = JAVA_HOME / "bin" / "javac"
    assert javac.is_file(), f"javac not found at {javac}"
    android_jar = ANDROID_HOME / "platforms" / "android-34" / "android.jar"
    assert android_jar.is_file(), f"android.jar not found at {android_jar}"
    proc = subprocess.run(
        [
            str(javac),
            "-d",
            str(build_dir),
            "-cp",
            str(android_jar),
            str(BRIDGE_STUB_CONTEXT),
            str(BRIDGE_STUB_LOG),
            str(BRIDGE_RUNNER_JAVA),
        ],
        capture_output=True,
        text=True,
        timeout=60,
    )
    assert proc.returncode == 0, f"javac failed:\n{proc.stdout}\n{proc.stderr}"
    return build_dir


class JvmBridgeServer:
    """Manages a live MediaReceiverServer running inside JVM MediaBridgeRunner."""

    def __init__(
        self,
        bridge_classes_dir: Path,
        port: int = 0,
        inactivity_ms: int | None = None,
        ping_interval_ms: int | None = None,
    ) -> None:
        self.bridge_classes_dir = bridge_classes_dir
        self.requested_port = port
        self.inactivity_ms = inactivity_ms
        self.ping_interval_ms = ping_interval_ms
        self.port = 0
        self.initial_pin = ""
        self.proc: subprocess.Popen[str] | None = None
        self.snapshots: list[dict[str, Any]] = []
        self._lines_q: list[str] = []
        self._cond = threading.Condition()
        self._reader_thread: threading.Thread | None = None

    def start(self) -> JvmBridgeServer:
        java_bin = JAVA_HOME / "bin" / "java"
        cp_entries = [str(self.bridge_classes_dir)] + [
            str(p) for p in find_jvm_bridge_classpath(require_android_classes=True)
        ]
        cmd = [
            str(java_bin),
            "-cp",
            os.pathsep.join(cp_entries),
            "com.vision.kiosk.e2ebridge.MediaBridgeRunner",
            "--mode",
            "tcp-server",
            "--port",
            str(self.requested_port),
        ]
        if self.inactivity_ms is not None:
            cmd.extend(["--inactivity-ms", str(self.inactivity_ms)])
        if self.ping_interval_ms is not None:
            cmd.extend(["--ping-interval-ms", str(self.ping_interval_ms)])

        self.proc = subprocess.Popen(
            cmd,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            bufsize=1,
        )
        self._reader_thread = threading.Thread(target=self._read_stdout, daemon=True)
        self._reader_thread.start()

        line = self._wait_for_prefix("READY ", timeout=15.0)
        payload = json.loads(line[len("READY "):])
        self.port = int(payload["port"])
        self.initial_pin = str(payload["pin"])
        return self

    def _read_stdout(self) -> None:
        assert self.proc and self.proc.stdout
        for raw in self.proc.stdout:
            line = raw.strip()
            if not line:
                continue
            with self._cond:
                if line.startswith("SNAPSHOT "):
                    try:
                        self.snapshots.append(json.loads(line[len("SNAPSHOT "):]))
                    except Exception:
                        pass
                self._lines_q.append(line)
                self._cond.notify_all()

    def _wait_for_prefix(self, prefix: str, timeout: float = 5.0) -> str:
        deadline = time.monotonic() + timeout
        with self._cond:
            while True:
                for i, ln in enumerate(self._lines_q):
                    if ln.startswith(prefix):
                        self._lines_q.pop(i)
                        return ln
                if self.proc and self.proc.poll() is not None:
                    stderr = self.proc.stderr.read() if self.proc.stderr else ""
                    raise RuntimeError(
                        f"JVM MediaBridgeRunner exited prematurely ({self.proc.returncode}): {stderr}"
                    )
                rem = deadline - time.monotonic()
                if rem <= 0:
                    raise TimeoutError(f"Timed out waiting for JVM bridge line '{prefix}'")
                self._cond.wait(timeout=rem)

    def _send_stdin(self, cmd: str) -> None:
        assert self.proc and self.proc.stdin
        self.proc.stdin.write(cmd + "\n")
        self.proc.stdin.flush()

    def new_pin(self) -> str:
        self._send_stdin("NEW_PIN")
        ln = self._wait_for_prefix("PIN ", timeout=5.0)
        return ln[len("PIN "):].strip()

    def clear_paired(self) -> None:
        self._send_stdin("CLEAR_PAIRED")
        self._wait_for_prefix("CLEARED ", timeout=5.0)

    def paired_count(self) -> int:
        self._send_stdin("PAIRED_COUNT")
        ln = self._wait_for_prefix("PAIRED_COUNT ", timeout=5.0)
        return int(ln[len("PAIRED_COUNT "):].strip())

    def send_cmd(self, action: str) -> bool:
        self._send_stdin(f"CMD {action}")
        ln = self._wait_for_prefix("CMD_RESULT ", timeout=5.0)
        return ln[len("CMD_RESULT "):].strip().lower() == "true"

    def wait_snapshot(
        self,
        predicate: Callable[[dict[str, Any]], bool],
        timeout: float = 5.0,
        min_index: int = 0,
    ) -> dict[str, Any]:
        deadline = time.monotonic() + timeout
        with self._cond:
            while True:
                for snap in reversed(self.snapshots[min_index:]):
                    if predicate(snap):
                        return snap
                rem = deadline - time.monotonic()
                if rem <= 0:
                    raise TimeoutError(f"Timed out waiting for JVM snapshot; got={self.snapshots}")
                self._cond.wait(timeout=rem)

    def stop(self) -> None:
        if self.proc and self.proc.poll() is None:
            try:
                self._send_stdin("QUIT")
                self.proc.wait(timeout=5.0)
            except Exception:
                self.proc.kill()

    def __enter__(self) -> JvmBridgeServer:
        return self.start()

    def __exit__(self, *args: Any) -> None:
        self.stop()


# ---------------------------------------------------------------------------
# ADB Live Verification Helpers (SM-T530)
# ---------------------------------------------------------------------------

def adb_bin() -> Path:
    p = ANDROID_HOME / "platform-tools" / "adb"
    if p.is_file():
        return p
    found = shutil.which("adb")
    assert found, "adb binary not found"
    return Path(found)


def get_connected_adb_serial() -> str | None:
    try:
        proc = subprocess.run(
            [str(adb_bin()), "devices", "-l"],
            capture_output=True,
            text=True,
            timeout=10,
        )
    except Exception:
        return None
    if proc.returncode != 0:
        return None

    devices: list[tuple[str, str]] = []
    for line in proc.stdout.splitlines()[1:]:
        line = line.strip()
        if not line:
            continue
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            devices.append((parts[0], line))
    if not devices:
        return None

    forced = os.environ.get("ANDROID_SERIAL")
    if forced:
        for serial, _ in devices:
            if serial == forced:
                return serial
    for serial, desc in devices:
        if "SM_T530" in desc or serial == "482790f904a5bc9c":
            return serial
    return devices[0][0]


def adb_run(serial: str, *args: str, timeout: float = 20.0) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [str(adb_bin()), "-s", serial, *args],
        capture_output=True,
        text=True,
        timeout=timeout,
    )


def adb_meminfo_total_pss_kb(serial: str, package: str = "com.vision.kiosk") -> int:
    proc = adb_run(serial, "shell", "dumpsys", "meminfo", package)
    assert proc.returncode == 0, f"dumpsys meminfo failed: {proc.stderr}"
    m = re.search(r"TOTAL\s+PSS:\s+([0-9]+)", proc.stdout)
    if not m:
        m = re.search(r"TOTAL:\s+([0-9]+)", proc.stdout)
    assert m, f"Could not parse TOTAL PSS from dumpsys meminfo output:\n{proc.stdout[:1000]}"
    return int(m.group(1))


def adb_dumpsys_activity_top(serial: str) -> str:
    proc = adb_run(serial, "shell", "dumpsys", "activity", "top")
    assert proc.returncode == 0, f"dumpsys activity top failed: {proc.stderr}"
    return proc.stdout


def parse_dumpsys_view_bounds(dump_text: str) -> dict[str, dict[str, Any]]:
    """Parse View hierarchy lines from `dumpsys activity top` into {id_name: {vis, left, top, right, bottom}}."""
    views: dict[str, dict[str, Any]] = {}
    # Example line: ... {abcd VFE... .. 16,6-152,54 #7f080054 app:id/btnModeMedia}
    pat = re.compile(
        r"([VGI])(?:[A-Z.]{4,})\s+[A-Z.]{2,}\s+(-?\d+),(-?\d+)-(-?\d+),(-?\d+)\s+#[0-9a-fA-F]+\s+app:id/([^\s}]+)"
    )
    for m in pat.finditer(dump_text):
        vis, l, t, r, b, vid = m.groups()
        views[vid] = {
            "visibility": vis,
            "left": int(l),
            "top": int(t),
            "right": int(r),
            "bottom": int(b),
            "width": int(r) - int(l),
            "height": int(b) - int(t),
        }
    return views


def adb_package_permissions(serial: str, package: str = "com.vision.kiosk") -> set[str]:
    proc = adb_run(serial, "shell", "dumpsys", "package", package)
    assert proc.returncode == 0, f"dumpsys package failed: {proc.stderr}"
    granted = set()
    for m in re.finditer(r"(android\.permission\.[A-Z0-9_]+):\s+granted=true", proc.stdout):
        granted.add(m.group(1))
    return granted
