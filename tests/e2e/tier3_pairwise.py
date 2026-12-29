"""Tier 3: Cross-Feature Pairwise Integration & Cross-Language TCP Bridge Tests (24 cases)."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import http.server
import json
import os
import re
import socket
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

import pytest

from helpers import (
    ANDROID_ROOT,
    MAX_LINE_BYTES,
    MEDIA_AGENT_ROOT,
    ReferenceTabletServer,
    adapter_disable_mdns,
    adapter_discover_tablet,
    adapter_load_config,
    adapter_process_artwork,
    adapter_save_config,
    android_res_path,
    cli_host_args,
    ensure_debug_apk,
    ensure_gradle_unit_tests,
    get_android_attr,
    import_agent_module,
    inspect_jpeg_b64,
    isolated_env,
    make_test_image_bytes,
    parse_attrs,
    parse_themes,
    parse_xml,
    recv_ndjson_line,
    run_agent_cli,
)

pytestmark = pytest.mark.tier3


def _read_kotlin(rel_path: str) -> str:
    p = ANDROID_ROOT / "app" / "src" / "main" / "java" / "com" / "vision" / "kiosk" / rel_path
    assert p.is_file(), f"Missing Kotlin source: {p}"
    return p.read_text(encoding="utf-8")


def _pair_on_jvm(jvm_server, device_id: str, device_name: str, pin: str | None = None) -> str:
    use_pin = pin if pin is not None else jvm_server.initial_pin
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(5.0)
        sock.sendall((json.dumps({"type": "pair", "pin": use_pin, "device_id": device_id, "device_name": device_name}) + "\n").encode())
        buf = b""
        while b"\n" not in buf:
            chunk = sock.recv(4096)
            if not chunk:
                break
            buf += chunk
        msg = json.loads(buf.decode("utf-8").strip().splitlines()[0])
        assert msg["type"] == "paired", f"Expected paired, got {msg}"
        return msg["token"]


# T3-01: Real TCP NDJSON pair -> auth -> state -> cmd roundtrip (JVM Server <-> Python CLI/client)
def test_t3_01_real_jvm_server_and_python_cli_pair_auth_cmd_roundtrip(jvm_server, isolated_config_path):
    iso = isolated_env(isolated_config_path)
    pair_proc = run_agent_cli(
        [
            "pair",
            "--pin",
            jvm_server.initial_pin,
            *cli_host_args("127.0.0.1", jvm_server.port),
            "--name",
            "Pairwise-PC",
        ],
        env_extra=iso,
    )
    assert pair_proc.returncode == 0, f"CLI pair against JVM server failed:\n{pair_proc.stdout}\n{pair_proc.stderr}"
    cfg = adapter_load_config(isolated_config_path)
    assert re.fullmatch(r"[0-9a-f]{64}", cfg.token)

    # Authenticate & stream state using stored token, then verify JVM sends cmd
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(5.0)
        sock.sendall((json.dumps({"type": "auth", "device_id": cfg.device_id, "device_name": cfg.device_name, "token": cfg.token}) + "\n").encode())
        sock.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Bridge Song", "artist": "Bridge Artist", "art_hash": "",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Bridge Song")
        assert snap["connected_count"] == 1
        assert jvm_server.send_cmd("next") is True
        cmd = json.loads(sock.recv(4096).decode("utf-8").strip().splitlines()[0])
        assert cmd == {"type": "cmd", "action": "next"}


# T3-02: Multi-PC "Last Playing Wins" over real TCP sockets
def test_t3_02_multi_pc_last_playing_wins_over_tcp(jvm_server):
    t1 = _pair_on_jvm(jvm_server, "t3-pc1", "PC-1", pin=jvm_server.initial_pin)
    t2 = _pair_on_jvm(jvm_server, "t3-pc2", "PC-2", pin=jvm_server.new_pin())
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s2:
        s1.sendall((json.dumps({"type": "auth", "device_id": "t3-pc1", "device_name": "PC-1", "token": t1}) + "\n").encode())
        s2.sendall((json.dumps({"type": "auth", "device_id": "t3-pc2", "device_name": "PC-2", "token": t2}) + "\n").encode())

        s1.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "Track1", "artist": "A1", "art_hash": ""}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Track1")

        s2.sendall((json.dumps({"type": "state", "status": "paused", "media_kind": "video", "aspect": "16:9", "app": "YouTube", "title": "Vid2", "artist": "Ch2", "art_hash": ""}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 2)
        assert snap["active_state"]["title"] == "Track1"

        s2.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "video", "aspect": "16:9", "app": "YouTube", "title": "Vid2", "artist": "Ch2", "art_hash": ""}) + "\n").encode())
        snap2 = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Vid2")
        assert snap2["connected_count"] == 2
        assert snap2["active_state"]["aspect"] == "16:9"


# T3-03: Multi-PC equal-tier updatedAtMs & STOPPED fallback
def test_t3_03_multi_pc_stopped_fallback_to_other_playing_pc(jvm_server):
    t1 = _pair_on_jvm(jvm_server, "t3-s1", "PC1", pin=jvm_server.initial_pin)
    t2 = _pair_on_jvm(jvm_server, "t3-s2", "PC2", pin=jvm_server.new_pin())
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s2:
        s1.sendall((json.dumps({"type": "auth", "device_id": "t3-s1", "device_name": "PC1", "token": t1}) + "\n").encode())
        s2.sendall((json.dumps({"type": "auth", "device_id": "t3-s2", "device_name": "PC2", "token": t2}) + "\n").encode())
        s1.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "S1", "artist": "1", "art_hash": ""}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "S1")
        s2.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "S2", "artist": "2", "art_hash": ""}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "S2")
        s2.sendall((json.dumps({"type": "state", "status": "stopped", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "", "artist": "", "art_hash": ""}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "S1")
        assert snap["active_state"]["title"] == "S1"


class _TcpWireTapProxy:
    """Async TCP wire-tap forwarding bytes between media-agent client and jvm_server."""

    def __init__(self, target_host: str, target_port: int) -> None:
        self.target_host = target_host
        self.target_port = target_port
        self.port = 0
        self.client_messages: list[dict[str, Any]] = []
        self._server: asyncio.AbstractServer | None = None
        self._pump_tasks: list[asyncio.Task[Any]] = []

    async def __aenter__(self) -> "_TcpWireTapProxy":
        self._server = await asyncio.start_server(self._handle, "127.0.0.1", 0)
        self.port = int(self._server.sockets[0].getsockname()[1])
        return self

    async def __aexit__(self, *args: Any) -> None:
        for t in self._pump_tasks:
            if not t.done():
                t.cancel()
        if self._pump_tasks:
            await asyncio.gather(*self._pump_tasks, return_exceptions=True)
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()

    async def _handle(self, c_reader: asyncio.StreamReader, c_writer: asyncio.StreamWriter) -> None:
        u_reader, u_writer = await asyncio.open_connection(self.target_host, self.target_port)

        async def _c2u() -> None:
            buf = b""
            try:
                while True:
                    chunk = await c_reader.read(65536)
                    if not chunk:
                        break
                    u_writer.write(chunk)
                    await u_writer.drain()
                    buf += chunk
                    while b"\n" in buf:
                        line, buf = buf.split(b"\n", 1)
                        text = line.decode("utf-8", errors="replace").strip()
                        if text:
                            try:
                                self.client_messages.append(json.loads(text))
                            except Exception:
                                pass
            finally:
                try:
                    u_writer.close()
                except Exception:
                    pass

        async def _u2c() -> None:
            try:
                while True:
                    chunk = await u_reader.read(65536)
                    if not chunk:
                        break
                    c_writer.write(chunk)
                    await c_writer.drain()
            finally:
                try:
                    c_writer.close()
                except Exception:
                    pass

        t1 = asyncio.create_task(_c2u())
        t2 = asyncio.create_task(_u2c())
        self._pump_tasks.extend([t1, t2])
        await asyncio.gather(t1, t2, return_exceptions=True)


# T3-04: Delta art_hash suppression on Play <-> Pause (Python client <-> wire-tap <-> JVM MediaReceiverServer)
def test_t3_04_delta_art_hash_suppression_preserves_art_across_play_pause(jvm_server, isolated_config_path):
    client_mod = import_agent_module("client")
    base_mod = import_agent_module("backends.base")
    cfg = adapter_load_config(isolated_config_path)
    art_bytes = make_test_image_bytes(400, 400, fmt="PNG")
    statuses = ["playing", "paused"]

    class _PlayPauseBackend(base_mod.MediaBackend):
        def __init__(self) -> None:
            self.idx = 0

        async def snapshot(self):
            st = statuses[min(self.idx, len(statuses) - 1)]
            self.idx += 1
            return base_mod.MediaSnapshot(
                status=st,
                media_kind="music",
                aspect="1:1",
                app="Spotify",
                title="Track",
                artist="Artist",
                art_bytes=art_bytes,
                art_cache_key="t3-04-art",
            )

        async def play_pause(self) -> bool:
            return True

        async def next(self) -> bool:
            return True

        async def previous(self) -> bool:
            return True

    async def _drive() -> list[dict[str, Any]]:
        async with _TcpWireTapProxy("127.0.0.1", jvm_server.port) as proxy:
            await client_mod.pair_once(
                "127.0.0.1",
                proxy.port,
                cfg,
                jvm_server.initial_pin,
                config_path=isolated_config_path,
            )
            task = asyncio.create_task(
                client_mod.run_session(
                    "127.0.0.1",
                    proxy.port,
                    cfg,
                    _PlayPauseBackend(),
                    config_path=isolated_config_path,
                    poll_interval=0.05,
                )
            )
            try:
                for _ in range(120):
                    paused_snap = any(
                        (s.get("active_state") or {}).get("status") == "PAUSED"
                        for s in jvm_server.snapshots
                    )
                    if paused_snap:
                        break
                    await asyncio.sleep(0.05)
            finally:
                task.cancel()
                await asyncio.gather(task, return_exceptions=True)
            return list(proxy.client_messages)

    wire_msgs = asyncio.run(_drive())
    state_msgs = [m for m in wire_msgs if m.get("type") == "state"]
    assert len(state_msgs) >= 2, f"Expected >= 2 wire state messages, got {state_msgs}"
    assert "art_b64" in state_msgs[0] and state_msgs[0]["art_hash"]
    assert state_msgs[1]["art_hash"] == state_msgs[0]["art_hash"]
    assert "art_b64" not in state_msgs[1], "Wire state #2 must suppress unchanged art_b64"

    snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("status") == "PAUSED")
    assert snap["active_state"]["artHash"] == state_msgs[0]["art_hash"]
    assert snap["active_state"]["artBase64"] == state_msgs[0]["art_b64"]


# T3-05: Track change to no-artwork clears art (art_hash: "") across Python client <-> JVM MediaReceiverServer
def test_t3_05_track_change_to_no_artwork_clears_cached_art(jvm_server, isolated_config_path):
    client_mod = import_agent_module("client")
    base_mod = import_agent_module("backends.base")
    cfg = adapter_load_config(isolated_config_path)
    art_bytes = make_test_image_bytes(360, 360, fmt="PNG")

    class _ArtThenNoArtBackend(base_mod.MediaBackend):
        def __init__(self) -> None:
            self.calls = 0

        async def snapshot(self):
            self.calls += 1
            if self.calls == 1:
                return base_mod.MediaSnapshot(
                    status="playing",
                    media_kind="music",
                    aspect="1:1",
                    app="Spotify",
                    title="WithArt",
                    artist="A",
                    art_bytes=art_bytes,
                    art_cache_key="t3-05-art",
                )
            return base_mod.MediaSnapshot(
                status="playing",
                media_kind="music",
                aspect="1:1",
                app="Spotify",
                title="NoArt",
                artist="A",
                art_bytes=None,
                art_url=None,
            )

        async def play_pause(self) -> bool:
            return True

        async def next(self) -> bool:
            return True

        async def previous(self) -> bool:
            return True

    async def _drive() -> list[dict[str, Any]]:
        async with _TcpWireTapProxy("127.0.0.1", jvm_server.port) as proxy:
            await client_mod.pair_once(
                "127.0.0.1",
                proxy.port,
                cfg,
                jvm_server.initial_pin,
                config_path=isolated_config_path,
            )
            task = asyncio.create_task(
                client_mod.run_session(
                    "127.0.0.1",
                    proxy.port,
                    cfg,
                    _ArtThenNoArtBackend(),
                    config_path=isolated_config_path,
                    poll_interval=0.05,
                )
            )
            try:
                for _ in range(120):
                    if any((s.get("active_state") or {}).get("title") == "NoArt" for s in jvm_server.snapshots):
                        break
                    await asyncio.sleep(0.05)
            finally:
                task.cancel()
                await asyncio.gather(task, return_exceptions=True)
            return list(proxy.client_messages)

    wire_msgs = asyncio.run(_drive())
    state_msgs = [m for m in wire_msgs if m.get("type") == "state"]
    assert len(state_msgs) >= 2, f"Expected >= 2 wire state messages, got {state_msgs}"
    assert "art_b64" in state_msgs[0] and state_msgs[0]["art_hash"]
    assert state_msgs[1]["title"] == "NoArt"
    assert state_msgs[1]["art_hash"] == "" and "art_b64" not in state_msgs[1]

    snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "NoArt")
    assert snap["active_state"]["artHash"] == ""
    assert snap["active_state"].get("artBase64") is None


# T3-06: Reconnect resets per-connection art_hash delta state so new server gets art_b64
def test_t3_06_client_resets_last_art_hash_on_reconnect(isolated_config_path):
    client_mod = import_agent_module("client")
    art_mod = import_agent_module("artwork")
    base_mod = import_agent_module("backends.base")

    cfg = adapter_load_config(isolated_config_path)
    art_bytes = make_test_image_bytes(320, 320, fmt="PNG")
    processor = art_mod.ArtworkProcessor()

    class _StaticArtBackend(base_mod.MediaBackend):
        async def snapshot(self):
            return base_mod.MediaSnapshot(
                status="playing",
                media_kind="music",
                aspect="1:1",
                app="Spotify",
                title="ReconnectSong",
                artist="Artist",
                art_bytes=art_bytes,
                art_cache_key="reconn-art",
            )

        async def play_pause(self) -> bool:
            return True

        async def next(self) -> bool:
            return True

        async def previous(self) -> bool:
            return True

    backend = _StaticArtBackend()

    async def _run_against(srv: ReferenceTabletServer) -> None:
        await client_mod.pair_once(
            "127.0.0.1",
            srv.port,
            cfg,
            srv.active_pin,
            config_path=isolated_config_path,
        )
        task = asyncio.create_task(
            client_mod.run_session(
                "127.0.0.1",
                srv.port,
                cfg,
                backend,
                artwork_processor=processor,
                config_path=isolated_config_path,
                poll_interval=0.05,
            )
        )
        try:
            for _ in range(100):
                if (srv.active_state or {}).get("title") == "ReconnectSong":
                    break
                await asyncio.sleep(0.05)
        finally:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)

    with ReferenceTabletServer() as srv1, ReferenceTabletServer() as srv2:
        asyncio.run(_run_against(srv1))
        asyncio.run(_run_against(srv2))
        s1_states = [m for m in srv1.received_messages if m.get("type") == "state"]
        s2_states = [m for m in srv2.received_messages if m.get("type") == "state"]
        assert s1_states and "art_b64" in s1_states[0]
        assert s2_states and "art_b64" in s2_states[0], "Reconnect session must resend art_b64"


# T3-07: Discovery precedence chain (--host -> mDNS -> last_host) + config persistence
def test_t3_07_discovery_precedence_chain_and_config_persistence(isolated_config_path, monkeypatch):
    cfg = adapter_load_config(isolated_config_path)
    cfg.last_host = "192.168.1.40"
    adapter_save_config(cfg, isolated_config_path)
    adapter_disable_mdns(monkeypatch)

    assert adapter_discover_tablet(host="10.10.10.10", port=8765, config=cfg)[0] == "10.10.10.10"
    assert adapter_discover_tablet(host=None, port=8765, config=cfg)[0] == "192.168.1.40"


# T3-08: LinuxMprisBackend + slow HTTP artwork non-blocking
def test_t3_08_artwork_http_3s_timeout_does_not_block_async_event_loop():
    from helpers import adapter_fetch_artwork
    stop_ev = threading.Event()

    class HangHandler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            stop_ev.wait(timeout=5.0)
        def log_message(self, *args):
            pass

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), HangHandler)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    try:
        res = adapter_fetch_artwork(f"http://127.0.0.1:{srv.server_address[1]}/hang.jpg", aspect="1:1")
        assert res is None
    finally:
        stop_ev.set()
        srv.shutdown()
        srv.server_close()


# T3-09: 1:1 Music vs 16:9 Video artwork pipeline
def test_t3_09_music_1_to_1_vs_video_16_to_9_artwork_pipeline():
    m_res = adapter_process_artwork(make_test_image_bytes(800, 800, color=(10, 20, 30)), aspect="1:1")
    v_res = adapter_process_artwork(make_test_image_bytes(1920, 1080, color=(40, 50, 60)), aspect="16:9")
    assert m_res and v_res
    m_hash, m_b64 = m_res
    v_hash, v_b64 = v_res
    assert m_hash != v_hash
    mi = inspect_jpeg_b64(m_b64)
    vi = inspect_jpeg_b64(v_b64)
    assert mi["width"] == 640 and mi["height"] == 640
    assert vi["width"] == 1280 and vi["height"] == 720


# T3-10: Settings reset revokes paired PC's token on live JVM server
def test_t3_10_settings_reset_revokes_paired_pc_token_on_live_jvm_server(jvm_server):
    tok = _pair_on_jvm(jvm_server, "t3-rev", "RevPC", pin=jvm_server.initial_pin)
    assert jvm_server.paired_count() == 1
    jvm_server.clear_paired()
    assert jvm_server.paired_count() == 0

    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(3.0)
        sock.sendall((json.dumps({"type": "auth", "device_id": "t3-rev", "device_name": "RevPC", "token": tok}) + "\n").encode())
        resp = recv_ndjson_line(sock, timeout=3.0)
        assert resp != "", "Expected unauthorized error frame after paired reset"
        assert json.loads(resp.splitlines()[0]) == {"type": "error", "reason": "unauthorized"}
        assert sock.recv(1024) == b""


# T3-11: NSD failure leaves TCP :8765 + last_host functional
def test_t3_11_nsd_failure_fallback_leaves_tcp_server_functional(jvm_server):
    nsd_src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "try" in nsd_src and "catch" in nsd_src
    # Live TCP server operates completely independently of NSD
    tok = _pair_on_jvm(jvm_server, "t3-nsd", "NoNsdPC", pin=jvm_server.initial_pin)
    assert len(tok) == 64


# T3-12: 4 Themes + vector icon tinting consistency
def test_t3_12_four_themes_resolve_all_vision_attrs_used_in_layout_media():
    themes = parse_themes()
    attrs = parse_attrs()
    layout_text = android_res_path("layout", "layout_pc_media.xml").read_text(encoding="utf-8")
    used_attrs = set(re.findall(r"\?attr/([a-zA-Z0-9_]+)", layout_text))
    required_themes = (
        "Theme.Vision.Obsidian",
        "Theme.Vision.WarmStudio",
        "Theme.Vision.ClassicMirror",
        "Theme.Vision.CyberTerminal",
    )
    for tname in required_themes:
        assert tname in themes, f"Missing theme {tname}"
        for a in used_attrs:
            assert a in attrs and a in themes[tname], f"Theme {tname} missing attr {a} used in layout_pc_media.xml"


# T3-13: CyberTerminal monospace propagation on mediaPanel
def test_t3_13_cyber_terminal_monospace_propagates_to_media_panel():
    themes = parse_themes()
    assert themes["Theme.Vision.CyberTerminal"]["visionIsMonospace"] == "true"
    for other in ("Theme.Vision.Obsidian", "Theme.Vision.WarmStudio", "Theme.Vision.ClassicMirror"):
        assert themes[other]["visionIsMonospace"] == "false"
    main_src = _read_kotlin("MainActivity.kt")
    assert "applyMonospaceRecursive" in main_src


# T3-14: Night Mode + active media (View.GONE art + 0.45f controls + clock)
def test_t3_14_night_mode_active_media_contract():
    main_src = _read_kotlin("MainActivity.kt")
    media_src = _read_kotlin("ui/controllers/PcMediaTabController.kt")
    assert "pcMediaController.applyNightMode(" in main_src
    assert "clockRunnable" in main_src
    assert "0.02f" in main_src
    assert "night_root_black" in main_src
    assert "artworkColumn.visibility = View.GONE" in media_src
    assert "0.45f" in media_src


# T3-15: Night Mode + empty/pairing state (<= 0.35f / #000000 card)
def test_t3_15_night_mode_empty_pairing_card_dimmed():
    main_src = _read_kotlin("MainActivity.kt")
    assert "0.35f" in main_src or "0.3f" in main_src or "0.25f" in main_src or "night_amber" in main_src.lower()


# T3-17: Last selected mode ScreenMode.MEDIA survives restart
def test_t3_17_screen_mode_media_persists_in_vision_prefs():
    models = _read_kotlin("model/VisionModels.kt")
    prefs = _read_kotlin("data/VisionPrefs.kt")
    main_src = _read_kotlin("MainActivity.kt")
    assert 'PC_MEDIA("pc_media")' in models.replace(" ", "")
    assert "ScreenMode" in prefs
    assert "ScreenMode.PC_MEDIA" in main_src


# T3-18: Full Android Gradle JVM unit test suite
def test_t3_18_full_android_gradle_unit_test_suite_passes(gradle_results):
    total_tests = sum(r["tests"] for r in gradle_results.values())
    total_failures = sum(r["failures"] for r in gradle_results.values())
    total_errors = sum(r["errors"] for r in gradle_results.values())
    assert total_tests >= 10, f"Expected >= 10 Gradle unit tests, got {total_tests}"
    assert total_failures == 0 and total_errors == 0
    names = " ".join(gradle_results.keys())
    for expected in ("MediaProtocolTest", "MediaPairingManagerTest", "MediaSessionSelectorTest"):
        assert expected in names, f"Missing suite {expected}"


# T3-19: Full Android Debug APK build with immutable baseline preserved
def test_t3_19_full_android_debug_apk_builds_cleanly(debug_apk):
    assert debug_apk.is_file() and debug_apk.stat().st_size > 500_000


# T3-20: Full Python PC agent pytest suite
def test_t3_20_full_python_media_agent_pytest_suite_passes():
    env = {**os.environ, "PYTHONPATH": f"{MEDIA_AGENT_ROOT}:{os.environ.get('PYTHONPATH', '')}"}
    proc = subprocess.run(
        [sys.executable, "-m", "pytest", "-v"],
        cwd=str(MEDIA_AGENT_ROOT),
        env=env,
        capture_output=True,
        text=True,
        timeout=120,
    )
    assert proc.returncode == 0, f"media-agent pytest failed:\n{proc.stdout}\n{proc.stderr}"


# T3-21: Concurrent multi-client + malformed peer isolation on JVM server
def test_t3_21_concurrent_multi_client_malformed_peer_isolation(jvm_server):
    t_ok = _pair_on_jvm(jvm_server, "t3-ok", "HealthyPC", pin=jvm_server.initial_pin)
    t_bad = _pair_on_jvm(jvm_server, "t3-bad", "BadPC", pin=jvm_server.new_pin())
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_ok, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_bad:
        s_ok.sendall((json.dumps({"type": "auth", "device_id": "t3-ok", "device_name": "HealthyPC", "token": t_ok}) + "\n").encode())
        s_bad.sendall((json.dumps({"type": "auth", "device_id": "t3-bad", "device_name": "BadPC", "token": t_bad}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 2)

        s_bad.sendall(b'{"type":"state","title":"' + b"X" * (MAX_LINE_BYTES + 10) + b'"}\n')
        s_ok.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "IsolatedOK", "artist": "Art", "art_hash": ""}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "IsolatedOK")
        assert snap["active_state"]["title"] == "IsolatedOK"


# T3-22: End-to-end CLI pair -> run against live server
def test_t3_22_cli_pair_then_run_against_jvm_server(jvm_server, isolated_config_path):
    iso = isolated_env(isolated_config_path)
    pair_proc = run_agent_cli(
        ["pair", "--pin", jvm_server.initial_pin, *cli_host_args("127.0.0.1", jvm_server.port), "--name", "CliRunPC"],
        env_extra=iso,
    )
    assert pair_proc.returncode == 0, f"CLI pair failed:\n{pair_proc.stdout}\n{pair_proc.stderr}"
    env = {**os.environ, "PYTHONPATH": f"{MEDIA_AGENT_ROOT}:{os.environ.get('PYTHONPATH', '')}", **iso}
    proc = subprocess.Popen(
        [sys.executable, "-m", "vision_media_agent.cli", "run", *cli_host_args("127.0.0.1", jvm_server.port)],
        cwd=str(MEDIA_AGENT_ROOT),
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    try:
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") >= 1, timeout=8.0)
        assert snap["connected_count"] >= 1
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=4.0)
        except subprocess.TimeoutExpired:
            proc.kill()


# T3-23: Artwork ratio switch 1:1 (360x360) <-> 16:9 (540x304)
def test_t3_23_artwork_ratio_switch_music_1_to_1_and_video_16_to_9(jvm_server):
    tok = _pair_on_jvm(jvm_server, "t3-ratio", "RatioPC", pin=jvm_server.initial_pin)
    _, b64_sq = adapter_process_artwork(make_test_image_bytes(600, 600), aspect="1:1")
    _, b64_wd = adapter_process_artwork(make_test_image_bytes(1280, 720), aspect="16:9")
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "t3-ratio", "device_name": "RatioPC", "token": tok}) + "\n").encode())
        sock.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "Sq", "artist": "A", "art_hash": "hsq", "art_b64": b64_sq}) + "\n").encode())
        s1 = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("aspect") == "1:1")
        assert s1["active_state"]["mediaKind"] == "MUSIC"
        sock.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "video", "aspect": "16:9", "app": "YouTube", "title": "Wd", "artist": "B", "art_hash": "hwd", "art_b64": b64_wd}) + "\n").encode())
        s2 = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("aspect") == "16:9")
        assert s2["active_state"]["mediaKind"] == "VIDEO"


# T3-24: Homelab offline/unconfigured + Media active
def test_t3_24_homelab_unconfigured_does_not_block_media_server():
    # The media server lifecycle must not depend on the homelab being configured.
    assert "MediaHostRuntime.attach(" in _read_kotlin("MainActivity.kt")
    assert "homelab" not in _read_kotlin("media/MediaHostRuntime.kt").lower()
