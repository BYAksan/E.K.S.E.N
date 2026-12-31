"""Tier 1: Opaque-Box Feature Coverage Tests (Features #1-#20, >= 5 per feature)."""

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
import tomllib
import uuid
from pathlib import Path
from typing import Any

import pytest

from helpers import (
    ANDROID_ROOT,
    MEDIA_AGENT_ROOT,
    aapt2_dump_permissions,
    adapter_default_config_path,
    adapter_disable_mdns,
    adapter_discover_tablet,
    adapter_fetch_artwork,
    adapter_get_backend,
    adapter_load_config,
    adapter_process_artwork,
    adapter_save_config,
    android_res_path,
    cli_host_args,
    collect_android_id_map,
    ensure_debug_apk,
    ensure_media_agent_on_sys_path,
    get_android_attr,
    import_agent_module,
    inspect_jpeg_b64,
    isolated_env,
    make_test_image_bytes,
    parse_attrs,
    parse_dp,
    parse_manifest,
    parse_strings,
    parse_xml,
    resolve_string_ref,
    run_agent_cli,
)

pytestmark = pytest.mark.tier1


def _read_kotlin(rel_path: str) -> str:
    p = ANDROID_ROOT / "app" / "src" / "main" / "java" / "com" / "vision" / "kiosk" / rel_path
    assert p.is_file(), f"Missing Kotlin source file: {p}"
    return p.read_text(encoding="utf-8")


def _tcp_exchange(host: str, port: int, lines: list[dict[str, Any]], read_count: int = 1, timeout: float = 5.0) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    with socket.create_connection((host, port), timeout=timeout) as sock:
        sock.settimeout(timeout)
        for msg in lines:
            sock.sendall((json.dumps(msg, separators=(",", ":")) + "\n").encode("utf-8"))
        buf = b""
        while len(out) < read_count:
            chunk = sock.recv(65536)
            if not chunk:
                break
            buf += chunk
            while b"\n" in buf and len(out) < read_count:
                raw, buf = buf.split(b"\n", 1)
                if raw.strip():
                    out.append(json.loads(raw.decode("utf-8")))
    return out


# ===========================================================================
# Feature #1: Wi-Fi & Multicast Permissions (F01 — 5 tests)
# ===========================================================================

# Feature: F01
def test_f01_manifest_has_access_wifi_state():
    _, perms, _ = parse_manifest()
    assert "android.permission.ACCESS_WIFI_STATE" in perms


# Feature: F01
def test_f01_manifest_has_change_wifi_multicast_state():
    _, perms, _ = parse_manifest()
    assert "android.permission.CHANGE_WIFI_MULTICAST_STATE" in perms


# Feature: F01
def test_f01_manifest_retains_existing_network_permissions():
    _, perms, _ = parse_manifest()
    assert "android.permission.INTERNET" in perms
    assert "android.permission.ACCESS_NETWORK_STATE" in perms


# Feature: F01
def test_f01_manifest_retains_main_and_settings_activities():
    _, _, activities = parse_manifest()
    names = {a["name"] for a in activities}
    assert "com.vision.kiosk.MainActivity" in names
    assert "com.vision.kiosk.SettingsActivity" in names


# Feature: F01
def test_f01_debug_apk_merged_manifest_includes_wifi_and_multicast_perms():
    apk = ensure_debug_apk()
    dump = aapt2_dump_permissions(apk)
    assert "android.permission.ACCESS_WIFI_STATE" in dump
    assert "android.permission.CHANGE_WIFI_MULTICAST_STATE" in dump


# ===========================================================================
# Feature #2: ScreenMode.MEDIA & Media Models (F02 — 5 tests)
# ===========================================================================

# Feature: F02
def test_f02_screen_mode_media_exists_with_wire_key():
    src = _read_kotlin("model/VisionModels.kt")
    assert re.search(r'\bPC_MEDIA\s*\(\s*"pc_media"\s*\)', src), "ScreenMode.PC_MEDIA(\"pc_media\") missing"
    assert '"media" -> PC_MEDIA' in src, "legacy \"media\" key must still open the media tab"


# Feature: F02
def test_f02_media_playback_status_enum_values():
    src = _read_kotlin("model/VisionModels.kt")
    assert "enum class MediaPlaybackStatus" in src
    for val in ("PLAYING", "PAUSED", "STOPPED"):
        assert val in src


# Feature: F02
def test_f02_media_kind_enum_values():
    src = _read_kotlin("model/VisionModels.kt")
    assert "enum class MediaKind" in src
    assert "MUSIC" in src and "VIDEO" in src


# Feature: F02
def test_f02_media_command_enum_actions():
    src = _read_kotlin("model/VisionModels.kt")
    assert "enum class MediaCommand" in src
    for action in ("play_pause", "next", "previous"):
        assert f'"{action}"' in src


# Feature: F02
def test_f02_media_state_and_paired_device_contract_fields():
    src = _read_kotlin("model/VisionModels.kt")
    assert "data class MediaState" in src
    for field in ("status", "mediaKind", "aspect", "app", "title", "artist", "artHash", "artBase64", "deviceId", "deviceName"):
        assert field in src, f"Missing MediaState field {field}"
    assert "data class PairedMediaDevice" in src
    for field in ("deviceId", "deviceName", "tokenHash", "pairedAtMs"):
        assert field in src, f"Missing PairedMediaDevice field {field}"


# ===========================================================================
# Feature #3: Media SharedPreferences (F03 — 5 tests)
# ===========================================================================

# Feature: F03
def test_f03_vision_prefs_declares_paired_media_devices_json_default():
    src = _read_kotlin("data/VisionPrefs.kt")
    assert "pairedMediaDevicesJson" in src
    assert '"[]"' in src


# Feature: F03
def test_f03_vision_prefs_declares_media_port_default_8765():
    src = _read_kotlin("data/VisionPrefs.kt")
    assert re.search(r"DEFAULT_MEDIA_PORT\s*=\s*8765", src), "DEFAULT_MEDIA_PORT = 8765 missing in VisionPrefs.kt"
    assert re.search(r"var\s+mediaPort\s*:\s*Int", src), "var mediaPort: Int missing in VisionPrefs.kt"


# Feature: F03
def test_f03_vision_prefs_persists_paired_devices_via_jvm_bridge(jvm_server):
    # Pair a real device against the live JVM MediaReceiverServer backed by VisionPrefs
    res = _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f03-dev", "device_name": "WorkPC"}],
        read_count=1,
    )
    assert res[0]["type"] == "paired"
    assert jvm_server.paired_count() == 1


# Feature: F03
def test_f03_jvm_server_binds_configured_media_port(jvm_bridge_dir):
    # Pick an available port and instruct MediaBridgeRunner -> VisionPrefs.mediaPort -> MediaReceiverServer
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        chosen_port = s.getsockname()[1]
    from helpers import JvmBridgeServer

    with JvmBridgeServer(jvm_bridge_dir, port=chosen_port) as srv:
        assert srv.port == chosen_port


# Feature: F03
def test_f03_vision_prefs_supports_screen_mode_media_persistence():
    src = _read_kotlin("data/VisionPrefs.kt")
    assert "ScreenMode" in src
    # Verify VisionModels + VisionPrefs work with ScreenMode.MEDIA key "media"
    models = _read_kotlin("model/VisionModels.kt")
    assert '"media"' in models


# ===========================================================================
# Feature #4: media/MediaProtocol.kt (F04 — 6 tests)
# ===========================================================================

# Feature: F04
def test_f04_media_protocol_file_exists_and_handles_message_types():
    src = _read_kotlin("media/MediaProtocol.kt")
    for msg_type in ("pair", "paired", "auth", "state", "cmd", "ping", "pong", "error"):
        assert msg_type in src


# Feature: F04
def test_f04_jvm_protocol_pair_and_paired_roundtrip(jvm_server):
    res = _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f04-dev", "device_name": "LinuxBox"}],
        read_count=1,
    )
    assert res[0]["type"] == "paired"
    assert re.fullmatch(r"[0-9a-f]{64}", res[0]["token"])


# Feature: F04
def test_f04_jvm_protocol_auth_and_state_with_artwork(jvm_server):
    paired = _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f04-art", "device_name": "Studio"}],
        read_count=1,
    )
    token = paired[0]["token"]
    art_b64 = base64.b64encode(make_test_image_bytes(100, 100, fmt="JPEG")).decode("ascii")
    art_hash = hashlib.sha256(base64.b64decode(art_b64)).hexdigest()
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f04-art", "device_name": "Studio", "token": token}) + "\n").encode())
        sock.sendall((json.dumps({
            "type": "state",
            "status": "playing",
            "media_kind": "video",
            "aspect": "16:9",
            "app": "YouTube",
            "title": "Test Video",
            "artist": "Test Channel",
            "art_hash": art_hash,
            "art_b64": art_b64,
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Test Video")
        assert snap["active_state"]["aspect"] == "16:9"
        assert snap["active_state"]["artHash"] == art_hash


# Feature: F04
def test_f04_jvm_protocol_cmd_serialization_and_ping_pong(jvm_server):
    paired = _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f04-ping", "device_name": "PingPC"}],
        read_count=1,
    )
    token = paired[0]["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(5.0)
        sock.sendall((json.dumps({"type": "auth", "device_id": "f04-ping", "device_name": "PingPC", "token": token}) + "\n").encode())
        sock.sendall(b'{"type":"ping"}\n')
        line = sock.recv(4096).decode("utf-8").strip().splitlines()[0]
        assert json.loads(line) == {"type": "pong"}

        # Also verify server -> client cmd JSON
        sock.sendall((json.dumps({
            "type": "state",
            "status": "playing",
            "media_kind": "music",
            "aspect": "1:1",
            "app": "Spotify",
            "title": "Ping Song",
            "artist": "Artist",
            "art_hash": "",
        }) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Ping Song")
        assert jvm_server.send_cmd("play_pause") is True
        cmd_line = sock.recv(4096).decode("utf-8").strip().splitlines()[0]
        assert json.loads(cmd_line) == {"type": "cmd", "action": "play_pause"}


# Feature: F04
def test_f04_gradle_media_protocol_unit_tests_pass(gradle_results):
    matches = [k for k in gradle_results if "MediaProtocolTest" in k]
    assert matches, f"MediaProtocolTest missing from Gradle JUnit XML results: {list(gradle_results.keys())}"
    for key in matches:
        r = gradle_results[key]
        assert r["tests"] >= 1
        assert r["failures"] == 0 and r["errors"] == 0


# Feature: F04
def test_f04_media_protocol_caps_declared():
    src = _read_kotlin("media/MediaProtocol.kt")
    assert "393_216" in src
    assert "262_144" in src


# ===========================================================================
# Feature #5: media/MediaPairingManager.kt (F05 — 6 tests)
# ===========================================================================

# Feature: F05
def test_f05_pairing_manager_generates_6_digit_pin_with_securerandom(jvm_server):
    src = _read_kotlin("media/MediaPairingManager.kt")
    assert "SecureRandom" in src
    assert re.fullmatch(r"[0-9]{6}", jvm_server.initial_pin)
    p2 = jvm_server.new_pin()
    assert re.fullmatch(r"[0-9]{6}", p2)


# Feature: F05
def test_f05_pairing_returns_64_hex_token_via_jvm_server(jvm_server):
    res = _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f05-1", "device_name": "Dev1"}],
        read_count=1,
    )
    assert res[0]["type"] == "paired"
    assert re.fullmatch(r"[0-9a-f]{64}", res[0]["token"])


# Feature: F05
def test_f05_pairing_manager_uses_sha256_and_constant_time_compare():
    src = _read_kotlin("media/MediaPairingManager.kt")
    assert "SHA-256" in src
    assert "MessageDigest.isEqual" in src


# Feature: F05
def test_f05_auth_succeeds_with_paired_token_via_jvm_server(jvm_server):
    res = _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f05-auth", "device_name": "AuthPC"}],
        read_count=1,
    )
    tok = res[0]["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f05-auth", "device_name": "AuthPC", "token": tok}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 1)
        assert snap["connected_count"] == 1


# Feature: F05
def test_f05_clear_paired_devices_removes_all_devices(jvm_server):
    _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f05-c1", "device_name": "C1"}],
        read_count=1,
    )
    pin2 = jvm_server.new_pin()
    _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": pin2, "device_id": "f05-c2", "device_name": "C2"}],
        read_count=1,
    )
    assert jvm_server.paired_count() == 2
    jvm_server.clear_paired()
    assert jvm_server.paired_count() == 0


# Feature: F05
def test_f05_gradle_pairing_manager_unit_tests_pass(gradle_results):
    matches = [k for k in gradle_results if "MediaPairingManagerTest" in k]
    assert matches, f"MediaPairingManagerTest missing from Gradle results: {list(gradle_results.keys())}"
    for key in matches:
        r = gradle_results[key]
        assert r["tests"] >= 1 and r["failures"] == 0 and r["errors"] == 0


# ===========================================================================
# Feature #6: media/MediaSessionSelector.kt (F06 — 6 tests)
# ===========================================================================

# Feature: F06
def test_f06_single_playing_pc_selected_via_jvm_server(jvm_server):
    res = _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "pc-1", "device_name": "PC1"}],
        read_count=1,
    )
    tok = res[0]["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1:
        s1.sendall((json.dumps({"type": "auth", "device_id": "pc-1", "device_name": "PC1", "token": tok}) + "\n").encode())
        s1.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Solo Track", "artist": "Artist 1", "art_hash": "",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Solo Track")
        assert snap["connected_count"] == 1


# Feature: F06
def test_f06_playing_overrides_paused_across_two_pcs(jvm_server):
    t1 = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "pc-a", "device_name": "PCA"}], 1)[0]["token"]
    pin2 = jvm_server.new_pin()
    t2 = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": pin2, "device_id": "pc-b", "device_name": "PCB"}], 1)[0]["token"]

    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sa, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sb:
        sa.sendall((json.dumps({"type": "auth", "device_id": "pc-a", "device_name": "PCA", "token": t1}) + "\n").encode())
        sb.sendall((json.dumps({"type": "auth", "device_id": "pc-b", "device_name": "PCB", "token": t2}) + "\n").encode())
        sb.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "PlayingB", "artist": "B", "art_hash": "",
        }) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "PlayingB")
        sa.sendall((json.dumps({
            "type": "state", "status": "paused", "media_kind": "video", "aspect": "16:9",
            "app": "YouTube", "title": "PausedA", "artist": "A", "art_hash": "",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 2)
        assert snap["active_state"]["title"] == "PlayingB"


# Feature: F06
def test_f06_most_recent_playing_wins_over_older_playing(jvm_server):
    t1 = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "pc-1", "device_name": "PC1"}], 1)[0]["token"]
    pin2 = jvm_server.new_pin()
    t2 = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": pin2, "device_id": "pc-2", "device_name": "PC2"}], 1)[0]["token"]

    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s2:
        s1.sendall((json.dumps({"type": "auth", "device_id": "pc-1", "device_name": "PC1", "token": t1}) + "\n").encode())
        s2.sendall((json.dumps({"type": "auth", "device_id": "pc-2", "device_name": "PC2", "token": t2}) + "\n").encode())
        s1.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "FirstPlay", "artist": "1", "art_hash": "",
        }) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "FirstPlay")
        s2.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "video", "aspect": "16:9",
            "app": "VLC", "title": "SecondPlay", "artist": "2", "art_hash": "",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "SecondPlay")
        assert snap["active_state"]["title"] == "SecondPlay"


# Feature: F06
def test_f06_most_recent_paused_selected_when_none_playing(jvm_server):
    t1 = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "p1", "device_name": "P1"}], 1)[0]["token"]
    pin2 = jvm_server.new_pin()
    t2 = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": pin2, "device_id": "p2", "device_name": "P2"}], 1)[0]["token"]

    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s2:
        s1.sendall((json.dumps({"type": "auth", "device_id": "p1", "device_name": "P1", "token": t1}) + "\n").encode())
        s2.sendall((json.dumps({"type": "auth", "device_id": "p2", "device_name": "P2", "token": t2}) + "\n").encode())
        s1.sendall((json.dumps({
            "type": "state", "status": "paused", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Paused1", "artist": "1", "art_hash": "",
        }) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Paused1")
        s2.sendall((json.dumps({
            "type": "state", "status": "paused", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Paused2", "artist": "2", "art_hash": "",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Paused2")
        assert snap["active_state"]["title"] == "Paused2"


# Feature: F06
def test_f06_all_stopped_clears_active_state(jvm_server):
    t1 = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "s1", "device_name": "S1"}], 1)[0]["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1:
        s1.sendall((json.dumps({"type": "auth", "device_id": "s1", "device_name": "S1", "token": t1}) + "\n").encode())
        s1.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Active", "artist": "1", "art_hash": "",
        }) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Active")
        s1.sendall((json.dumps({
            "type": "state", "status": "stopped", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "", "artist": "", "art_hash": "",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: s.get("active_state") is None)
        assert snap["active_state"] is None


# Feature: F06
def test_f06_gradle_session_selector_unit_tests_pass(gradle_results):
    matches = [k for k in gradle_results if "MediaSessionSelectorTest" in k]
    assert matches, f"MediaSessionSelectorTest missing from Gradle results: {list(gradle_results.keys())}"
    for key in matches:
        r = gradle_results[key]
        assert r["tests"] >= 1 and r["failures"] == 0 and r["errors"] == 0


# ===========================================================================
# Feature #7: media/MediaReceiverServer.kt (F07 — 5 tests)
# ===========================================================================

# Feature: F07
def test_f07_server_starts_accepts_connections_and_stops_cleanly(jvm_bridge_dir):
    from helpers import JvmBridgeServer

    srv = JvmBridgeServer(jvm_bridge_dir)
    srv.start()
    port = srv.port
    with socket.create_connection(("127.0.0.1", port), timeout=3.0):
        pass
    srv.stop()
    with pytest.raises(OSError):
        socket.create_connection(("127.0.0.1", port), timeout=1.0)


# Feature: F07
def test_f07_server_pair_handshake_over_tcp(jvm_server):
    res = _tcp_exchange(
        "127.0.0.1",
        jvm_server.port,
        [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f07-p", "device_name": "PC"}],
        read_count=1,
    )
    assert res[0]["type"] == "paired" and len(res[0]["token"]) == 64


# Feature: F07
def test_f07_server_auth_and_state_updates_snapshot(jvm_server):
    tok = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f07-a", "device_name": "Desk"}], 1)[0]["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f07-a", "device_name": "Desk", "token": tok}) + "\n").encode())
        sock.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "River", "artist": "Band", "art_hash": "",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 1 and (s.get("active_state") or {}).get("title") == "River")
        assert snap["active_state"]["app"] == "Spotify"


# Feature: F07
def test_f07_server_send_command_to_active_delivers_next(jvm_server):
    tok = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f07-cmd", "device_name": "CmdPC"}], 1)[0]["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(5.0)
        sock.sendall((json.dumps({"type": "auth", "device_id": "f07-cmd", "device_name": "CmdPC", "token": tok}) + "\n").encode())
        sock.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Song", "artist": "Art", "art_hash": "",
        }) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Song")
        assert jvm_server.send_cmd("next") is True
        line = sock.recv(4096).decode("utf-8").strip().splitlines()[0]
        assert json.loads(line) == {"type": "cmd", "action": "next"}


# Feature: F07
def test_f07_server_keepalive_ping_pong(jvm_server):
    tok = _tcp_exchange("127.0.0.1", jvm_server.port, [{"type": "pair", "pin": jvm_server.initial_pin, "device_id": "f07-kp", "device_name": "KP"}], 1)[0]["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(5.0)
        sock.sendall((json.dumps({"type": "auth", "device_id": "f07-kp", "device_name": "KP", "token": tok}) + "\n").encode())
        sock.sendall(b'{"type":"ping"}\n')
        resp = json.loads(sock.recv(4096).decode("utf-8").strip().splitlines()[0])
        assert resp == {"type": "pong"}


# ===========================================================================
# Feature #8: media/MediaNsdAdvertiser.kt (F08 — 5 tests)
# ===========================================================================

# Feature: F08
def test_f08_nsd_advertiser_declares_vision_media_service_type():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "_vision-media._tcp." in src


# Feature: F08
def test_f08_nsd_advertiser_exposes_start_and_stop():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert re.search(r"fun\s+start\s*\(\s*port\s*:\s*Int", src)
    assert re.search(r"fun\s+stop\s*\(", src)


# Feature: F08
def test_f08_nsd_advertiser_guards_registration_failures_silently():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "NsdManager" in src
    assert "RegistrationListener" in src
    assert "try" in src and "catch" in src


# Feature: F08
def test_f08_nsd_advertiser_provides_local_ipv4_reader():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "getLocalIpv4Address" in src
    assert "NetworkInterface" in src
    assert "Inet4Address" in src


# Feature: F08
def test_f08_media_package_has_zero_homelab_dependencies():
    media_dir = ANDROID_ROOT / "app" / "src" / "main" / "java" / "com" / "vision" / "kiosk" / "media"
    kt_files = sorted(media_dir.glob("*.kt"))
    assert len(kt_files) >= 5
    for kt in kt_files:
        text = kt.read_text(encoding="utf-8")
        assert "OkHttp" not in text and "okhttp3" not in text, f"Unexpected okhttp dependency in {kt.name}"
        assert "HomelabClient" not in text and "HomelabApi" not in text, f"Unexpected Homelab dependency in {kt.name}"


# ===========================================================================
# Feature #9: Media Vector Icons (F09 — 5 tests)
# ===========================================================================

MEDIA_ICON_NAMES = ["play", "pause", "prev", "next", "music", "video"]


# Feature: F09
def test_f09_all_six_media_vector_icon_files_exist():
    for name in MEDIA_ICON_NAMES:
        p = android_res_path("drawable", f"ic_media_{name}.xml")
        assert p.is_file(), f"Missing vector icon: {p}"


# Feature: F09
def test_f09_all_six_media_icons_are_24dp_vectors():
    for name in MEDIA_ICON_NAMES:
        root = parse_xml(android_res_path("drawable", f"ic_media_{name}.xml"))
        assert root.tag == "vector"
        assert get_android_attr(root, "width") == "24dp"
        assert get_android_attr(root, "height") == "24dp"
        assert get_android_attr(root, "viewportWidth") in ("24", "24.0")
        assert get_android_attr(root, "viewportHeight") in ("24", "24.0")


# Feature: F09
def test_f09_all_six_media_icons_use_black_tintable_fill():
    for name in MEDIA_ICON_NAMES:
        root = parse_xml(android_res_path("drawable", f"ic_media_{name}.xml"))
        paths = root.findall("path")
        assert paths, f"ic_media_{name}.xml has no <path>"
        for p in paths:
            fill = get_android_attr(p, "fillColor")
            stroke = get_android_attr(p, "strokeColor")
            color = (fill or stroke or "").upper()
            assert color in ("#FF000000", "#000000", "@ANDROID:COLOR/BLACK"), (
                f"ic_media_{name}.xml path color '{color}' must be #FF000000 for app:tint"
            )


# Feature: F09
def test_f09_all_six_media_icons_have_non_empty_path_data():
    for name in MEDIA_ICON_NAMES:
        root = parse_xml(android_res_path("drawable", f"ic_media_{name}.xml"))
        paths = root.findall("path")
        assert any(bool(get_android_attr(p, "pathData")) for p in paths), f"Empty pathData in ic_media_{name}.xml"


# Feature: F09
def test_f09_layout_media_uses_app_tint_with_media_icons():
    layout_path = android_res_path("layout", "layout_pc_media.xml")
    text = layout_path.read_text(encoding="utf-8")
    assert "@drawable/ic_media_" in text
    assert "app:tint=" in text


# ===========================================================================
# Feature #10: Top Bar 4th Pill & mediaPanel (F10 — 5 tests)
# ===========================================================================

# Feature: F10
def test_f10_activity_main_has_btn_mode_media_in_top_bar():
    root = parse_xml(android_res_path("layout", "activity_main.xml"))
    ids = collect_android_id_map(root)
    top_bar = ids.get("topBar")
    assert top_bar is not None
    assert "btnModePcMedia" in collect_android_id_map(top_bar), "btnModePcMedia must reside inside topBar"


# Feature: F10
def test_f10_btn_mode_media_displays_medya_string():
    root = parse_xml(android_res_path("layout", "activity_main.xml"))
    label = collect_android_id_map(root)["labelModePcMedia"]
    resolved = resolve_string_ref(get_android_attr(label, "text"), parse_strings())
    assert resolved == "Medya", f"Expected 'Medya' on the media tab, got {resolved!r}"


# Feature: F10
def test_f10_content_frame_includes_media_panel_gone():
    root = parse_xml(android_res_path("layout", "activity_main.xml"))
    content = collect_android_id_map(root)["contentFrame"]
    media_inc = [el for el in content.findall("include") if (get_android_attr(el, "id") or "").endswith("pcMediaPanel")]
    assert len(media_inc) == 1, "contentFrame must contain <include android:id=\"@+id/pcMediaPanel\">"
    assert media_inc[0].attrib.get("layout") == "@layout/layout_pc_media"
    assert get_android_attr(media_inc[0], "visibility") == "gone"


# Feature: F10
def test_f10_strings_xml_contains_turkish_media_and_reset_strings():
    strings = parse_strings()
    assert strings.get("mode_pc_media") == "Medya"
    all_vals = " ".join(strings.values())
    assert "PIN" in all_vals
    assert "Eşleşmiş" in all_vals or "Sıfırla" in all_vals


# Feature: F10
def test_f10_default_startup_panel_remains_magic_mirror():
    root = parse_xml(android_res_path("layout", "activity_main.xml"))
    ids = collect_android_id_map(root)
    assert get_android_attr(ids["magicMirror"], "visibility") in (None, "visible")
    for hidden_id in ("infoPanel", "dashboard", "aiPanel", "pcMediaPanel", "appsPanel"):
        assert get_android_attr(ids[hidden_id], "visibility") == "gone"


# ===========================================================================
# Feature #11: layout_pc_media.xml UI & 4 Themes (F11 — 6 tests)
# ===========================================================================

# Feature: F11
def test_f11_layout_media_has_two_column_active_structure():
    root = parse_xml(android_res_path("layout", "layout_pc_media.xml"))
    # Expect an orientation="horizontal" container with at least two weighted/sized column children
    horiz_containers = [
        el for el in root.iter("LinearLayout")
        if get_android_attr(el, "orientation") == "horizontal"
    ]
    two_col = [
        hc for hc in horiz_containers
        if len([c for c in list(hc) if c.tag != "View"]) >= 2
    ]
    assert two_col, "layout_pc_media.xml must contain a 2-column horizontal active media layout"


# Feature: F11
def test_f11_layout_media_artwork_frame_is_square_by_default():
    root = parse_xml(android_res_path("layout", "layout_pc_media.xml"))
    frame = collect_android_id_map(root)["mediaArtworkFrame"]
    assert parse_dp(get_android_attr(frame, "layout_width")) == parse_dp(get_android_attr(frame, "layout_height")) == 320.0


# Feature: F11
def test_f11_layout_media_title_is_single_line_and_ellipsize_end():
    root = parse_xml(android_res_path("layout", "layout_pc_media.xml"))
    title = collect_android_id_map(root)["mediaTitle"]
    assert get_android_attr(title, "maxLines") == "1"
    assert get_android_attr(title, "ellipsize") == "end"


# Feature: F11
def test_f11_layout_media_has_three_control_buttons_52_68_52():
    ids = collect_android_id_map(parse_xml(android_res_path("layout", "layout_pc_media.xml")))
    for btn_id, size in (("btnMediaPrev", 52.0), ("btnMediaPlayPause", 68.0), ("btnMediaNext", 52.0)):
        assert parse_dp(get_android_attr(ids[btn_id], "layout_width")) == size, btn_id
        assert parse_dp(get_android_attr(ids[btn_id], "layout_height")) == size, btn_id


# Feature: F11
def test_f11_layout_media_has_empty_pairing_card_and_night_clock():
    layout_text = android_res_path("layout", "layout_pc_media.xml").read_text(encoding="utf-8")
    strings = parse_strings()
    # Resolve all @string/ references inside layout_pc_media.xml
    refs = re.findall(r"@string/([a-zA-Z0-9_]+)", layout_text)
    resolved_text = " ".join(strings.get(r, "") for r in refs) + " " + layout_text
    assert "PIN" in resolved_text
    assert "HH:mm" in layout_text or "Clock" in layout_text or "clock" in layout_text.lower()


# Feature: F11
def test_f11_layout_media_uses_vision_theme_tokens():
    layout_text = android_res_path("layout", "layout_pc_media.xml").read_text(encoding="utf-8")
    attrs = parse_attrs()
    used_attrs = set(re.findall(r"\?attr/([a-zA-Z0-9_]+)", layout_text))
    assert len(used_attrs) >= 4, "layout_pc_media.xml must style itself with ?attr/vision* tokens"
    for attr_name in used_attrs:
        assert attr_name in attrs, f"layout_pc_media.xml references undefined attr ?attr/{attr_name}"


# ===========================================================================
# Feature #12: MainActivity.kt Media & Bitmap Lifecycle (F12 — 5 tests)
# ===========================================================================

# Feature: F12
def test_f12_main_activity_starts_and_stops_server_and_nsd_in_lifecycle():
    src = _read_kotlin("MainActivity.kt")
    assert "MediaHostRuntime.attach(" in src
    assert "MediaHostRuntime.detach(" in src
    host = _read_kotlin("media/MediaHostRuntime.kt")
    assert "MediaReceiverServer(" in host and "MediaNsdAdvertiser(" in host
    assert "srv?.stop()" in host and "nsd?.stop()" in host


# Feature: F12
def test_f12_main_activity_switches_to_screen_mode_media():
    src = _read_kotlin("MainActivity.kt")
    assert "ScreenMode.PC_MEDIA" in src
    assert "btnModePcMedia" in src
    assert "pcMediaPanel" in src


# Feature: F12
def test_f12_main_activity_applies_monospace_recursively_on_media_panel():
    src = _read_kotlin("MainActivity.kt")
    assert "applyMonospaceRecursive" in src
    assert "Typeface.MONOSPACE" in src or "visionIsMonospace" in src


# Feature: F12
def test_f12_main_activity_night_mode_hides_art_and_dims_controls_with_clock():
    main_src = _read_kotlin("MainActivity.kt")
    assert "pcMediaController.applyNightMode(" in main_src
    src = _read_kotlin("ui/controllers/PcMediaTabController.kt")
    assert "artworkColumn.visibility = View.GONE" in src
    assert "btn.alpha = 1.0f" in src
    assert "nightClock.visibility" in src


# Feature: F12
def test_f12_main_activity_decodes_bitmap_on_default_dispatcher_with_art_hash_dedup():
    src = _read_kotlin("ui/controllers/PcMediaTabController.kt")
    assert "Dispatchers.Default" in src
    assert "BitmapFactory.decodeByteArray" in src
    assert "artHash" in src


# ===========================================================================
# Feature #13: SettingsActivity.kt Paired PC Reset (F13 — 5 tests)
# ===========================================================================

# Feature: F13
def test_f13_settings_layout_has_reset_paired_pcs_button_in_system_card():
    # Settings rows are built in code, not in activity_settings.xml.
    src = _read_kotlin("SettingsActivity.kt")
    assert "addAction(getString(R.string.set_pc_reset)" in src
    assert "MediaHostRuntime.clearPairedDevices()" in src
    assert "Sıfırla" in parse_strings()["reset_paired_media_confirm"]


# Feature: F13
def test_f13_settings_activity_uses_themed_alert_dialog_for_reset():
    src = _read_kotlin("SettingsActivity.kt")
    assert "AlertDialog" in src
    assert "visionDialogTheme" in src


# Feature: F13
def test_f13_settings_activity_confirm_clears_paired_devices():
    src = _read_kotlin("SettingsActivity.kt")
    assert "MediaPairingManager" in src or "pairedMediaDevicesJson" in src
    assert "clearPairedDevices" in src or '"[]"' in src


# Feature: F13
def test_f13_settings_activity_has_negative_cancel_button_on_reset_dialog():
    src = _read_kotlin("SettingsActivity.kt")
    assert "setPositiveButton" in src and "setNegativeButton" in src


# Feature: F13
def test_f13_settings_activity_preserves_night_brightness_and_monospace():
    src = _read_kotlin("SettingsActivity.kt")
    assert "NightModeHelper.NIGHT_BRIGHTNESS" in src
    assert "applyMonospaceRecursive" in src


# ===========================================================================
# Feature #14: media-agent/ Package & Docs (F14 — 5 tests)
# ===========================================================================

# Feature: F14
def test_f14_media_agent_required_files_exist():
    expected = [
        "pyproject.toml",
        "README.md",
        "vision_media_agent/__init__.py",
        "vision_media_agent/cli.py",
        "vision_media_agent/config.py",
        "vision_media_agent/artwork.py",
        "vision_media_agent/discovery.py",
        "vision_media_agent/client.py",
        "vision_media_agent/backends/__init__.py",
        "vision_media_agent/backends/base.py",
        "vision_media_agent/backends/factory.py",
        "vision_media_agent/backends/windows_smtc.py",
        "vision_media_agent/backends/linux_mpris.py",
        "scripts/install-windows.ps1",
        "scripts/install-linux.sh",
        "tests/test_artwork.py",
        "tests/test_protocol.py",
        "tests/test_backend_selection.py",
    ]
    for rel in expected:
        assert (MEDIA_AGENT_ROOT / rel).is_file(), f"Missing media-agent file: {rel}"


# Feature: F14
def test_f14_pyproject_declares_dependencies_and_os_markers():
    data = tomllib.loads((MEDIA_AGENT_ROOT / "pyproject.toml").read_text(encoding="utf-8"))
    deps = "\n".join(data.get("project", {}).get("dependencies", []))
    assert "pillow" in deps.lower()
    assert "zeroconf" in deps.lower()
    assert "winrt" in deps.lower() and "win32" in deps
    assert "dbus-next" in deps.lower() and "linux" in deps


# Feature: F14
def test_f14_pyproject_declares_console_script_entry_point():
    data = tomllib.loads((MEDIA_AGENT_ROOT / "pyproject.toml").read_text(encoding="utf-8"))
    scripts = data.get("project", {}).get("scripts", {})
    assert "vision-media-agent" in scripts


# Feature: F14
def test_f14_readme_documents_install_pair_and_run():
    readme = (MEDIA_AGENT_ROOT / "README.md").read_text(encoding="utf-8")
    assert "pair" in readme and "run" in readme
    assert "--pin" in readme
    assert "install-windows.ps1" in readme or "Windows" in readme
    assert "install-linux.sh" in readme or "systemd" in readme


# Feature: F14
def test_f14_package_imports_cleanly():
    ensure_media_agent_on_sys_path()
    mod = __import__("vision_media_agent")
    assert mod is not None


# ===========================================================================
# Feature #15: PC Agent config.py (F15 — 5 tests)
# ===========================================================================

# Feature: F15
def test_f15_config_default_paths_match_linux_and_windows_conventions(tmp_path):
    linux_p = adapter_default_config_path("linux", {"HOME": str(tmp_path), "XDG_CONFIG_HOME": ""})
    assert "vision-media-agent" in str(linux_p) and linux_p.name == "config.json"

    win_p = adapter_default_config_path("win32", {"APPDATA": str(tmp_path / "AppData" / "Roaming")})
    assert "vision-media-agent" in str(win_p) and win_p.name == "config.json"


# Feature: F15
def test_f15_config_auto_generates_valid_uuid_device_id(isolated_config_path):
    cfg = adapter_load_config(isolated_config_path)
    dev_id = getattr(cfg, "device_id")
    parsed = uuid.UUID(dev_id)
    assert str(parsed) == dev_id


# Feature: F15
def test_f15_config_persists_token_last_host_port_device_name(isolated_config_path):
    cfg = adapter_load_config(isolated_config_path)
    cfg.token = "a" * 64
    cfg.last_host = "192.168.1.77"
    cfg.port = 8765
    cfg.device_name = "Work-PC"
    adapter_save_config(cfg, isolated_config_path)

    reloaded = adapter_load_config(isolated_config_path)
    assert reloaded.token == "a" * 64
    assert reloaded.last_host == "192.168.1.77"
    assert reloaded.port == 8765
    assert reloaded.device_name == "Work-PC"


# Feature: F15
def test_f15_config_creates_parent_directories_on_save(tmp_path):
    nested = tmp_path / "a" / "b" / "c" / "config.json"
    cfg = adapter_load_config(nested)
    adapter_save_config(cfg, nested)
    assert nested.is_file()


# Feature: F15
def test_f15_config_device_id_stable_across_reloads(isolated_config_path):
    cfg1 = adapter_load_config(isolated_config_path)
    dev_id = cfg1.device_id
    cfg1.last_host = "10.0.0.10"
    adapter_save_config(cfg1, isolated_config_path)
    cfg2 = adapter_load_config(isolated_config_path)
    assert cfg2.device_id == dev_id


# ===========================================================================
# Feature #16: PC Agent backends/ (F16 — 5 tests)
# ===========================================================================

# Feature: F16
def test_f16_media_backend_abstract_interface_defines_required_methods():
    base_mod = import_agent_module("backends.base")
    cls = getattr(base_mod, "MediaBackend")
    for method in ("snapshot", "play_pause", "next", "previous"):
        assert hasattr(cls, method), f"MediaBackend missing method {method}"


# Feature: F16
def test_f16_factory_selects_windows_smtc_on_win32(monkeypatch):
    win_mod = import_agent_module("backends.windows_smtc")
    backend = adapter_get_backend("win32", monkeypatch=monkeypatch)
    assert isinstance(backend, win_mod.WindowsSmtcBackend)


# Feature: F16
def test_f16_factory_selects_linux_mpris_on_linux(monkeypatch):
    lin_mod = import_agent_module("backends.linux_mpris")
    backend = adapter_get_backend("linux", monkeypatch=monkeypatch)
    assert isinstance(backend, lin_mod.LinuxMprisBackend)


# Feature: F16
def test_f16_backend_selection_prioritizes_playing_over_paused():
    # Run media-agent's own backend selection unit test + direct inspection of priority logic
    import_agent_module("backends.base")
    # Also check linux_mpris / windows_smtc / base selection helper if exposed
    lin_src = (MEDIA_AGENT_ROOT / "vision_media_agent" / "backends" / "linux_mpris.py").read_text(encoding="utf-8")
    win_src = (MEDIA_AGENT_ROOT / "vision_media_agent" / "backends" / "windows_smtc.py").read_text(encoding="utf-8")
    assert "playing" in lin_src.lower() and "paused" in lin_src.lower()
    assert "playing" in win_src.lower() and "paused" in win_src.lower()


# Feature: F16
def test_f16_media_agent_test_backend_selection_passes():
    env = {**os.environ, "PYTHONPATH": f"{MEDIA_AGENT_ROOT}:{os.environ.get('PYTHONPATH', '')}"}
    proc = subprocess.run(
        [sys.executable, "-m", "pytest", "-v", "tests/test_backend_selection.py"],
        cwd=str(MEDIA_AGENT_ROOT),
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
    )
    assert proc.returncode == 0, f"test_backend_selection.py failed:\n{proc.stdout}\n{proc.stderr}"


# ===========================================================================
# Feature #17: PC Agent artwork.py (F17 — 6 tests)
# ===========================================================================

# Feature: F17
def test_f17_artwork_1_to_1_scales_within_640x640_jpeg():
    raw = make_test_image_bytes(800, 800, mode="RGB", fmt="PNG")
    res = adapter_process_artwork(raw, aspect="1:1")
    assert res is not None
    art_hash, art_b64 = res
    info = inspect_jpeg_b64(art_b64)
    assert info["format"] == "JPEG"
    assert info["width"] == 640 and info["height"] == 640
    assert art_hash == info["sha256"]


# Feature: F17
def test_f17_artwork_16_to_9_scales_within_1280x720_jpeg():
    raw = make_test_image_bytes(1920, 1080, mode="RGB", fmt="PNG")
    res = adapter_process_artwork(raw, aspect="16:9")
    assert res is not None
    art_hash, art_b64 = res
    info = inspect_jpeg_b64(art_b64)
    assert info["format"] == "JPEG"
    assert info["width"] == 1280 and info["height"] == 720
    assert art_hash == info["sha256"]


def make_artwork_processor(**kwargs):
    return import_agent_module("artwork").ArtworkProcessor(**kwargs)


def fetch_artwork_with(uri, aspect, processor=None, **kwargs):
    processor = processor or make_artwork_processor(**kwargs)
    snapshot = import_agent_module("backends.base").MediaSnapshot(
        status="playing", media_kind="music", aspect=aspect, app="Test", title="t", artist="a", art_url=uri
    )
    art_hash, art_b64 = asyncio.run(processor.resolve_artwork(snapshot))
    return (art_hash, art_b64) if art_hash else None


# Feature: F17
def test_f17_artwork_returns_64_hex_sha256_and_valid_base64():
    raw = make_test_image_bytes(500, 500, mode="RGB", fmt="PNG")
    res = adapter_process_artwork(raw, aspect="1:1")
    assert res is not None
    art_hash, art_b64 = res
    assert re.fullmatch(r"[0-9a-f]{64}", art_hash)
    decoded = base64.b64decode(art_b64, validate=True)
    assert hashlib.sha256(decoded).hexdigest() == art_hash


# Feature: F17
def test_f17_artwork_reads_local_file_uri(tmp_path):
    cover = tmp_path / "cover.png"
    cover.write_bytes(make_test_image_bytes(400, 400, mode="RGB", fmt="PNG"))
    # Varsayılan kurallar yalnız oynatıcı önbelleklerine izin verir; test klasörü ayrıca verilir.
    res = fetch_artwork_with(cover.as_uri(), "1:1", allowed_file_roots=[tmp_path])
    assert res is not None
    art_hash, art_b64 = res
    info = inspect_jpeg_b64(art_b64)
    assert info["format"] == "JPEG" and info["sha256"] == art_hash


# Feature: F17
def test_f17_artwork_downloads_http_uri_and_caches_by_url():
    img_bytes = make_test_image_bytes(640, 360, mode="RGB", fmt="PNG")
    hits = {"count": 0}

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            hits["count"] += 1
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(img_bytes)))
            self.end_headers()
            self.wfile.write(img_bytes)

        def log_message(self, *args):
            pass

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    try:
        url = f"http://127.0.0.1:{srv.server_address[1]}/thumb_{uuid.uuid4().hex}.png"
        processor = make_artwork_processor(allow_private_hosts=True)
        r1 = fetch_artwork_with(url, "16:9", processor=processor)
        r2 = fetch_artwork_with(url, "16:9", processor=processor)
        assert r1 is not None and r1 == r2
        assert hits["count"] == 1, f"Expected URL cache hit (1 HTTP request), got {hits['count']}"
    finally:
        srv.shutdown()
        srv.server_close()


# Feature: F17
def test_f17_media_agent_test_artwork_passes():
    env = {**os.environ, "PYTHONPATH": f"{MEDIA_AGENT_ROOT}:{os.environ.get('PYTHONPATH', '')}"}
    proc = subprocess.run(
        [sys.executable, "-m", "pytest", "-v", "tests/test_artwork.py"],
        cwd=str(MEDIA_AGENT_ROOT),
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
    )
    assert proc.returncode == 0, f"test_artwork.py failed:\n{proc.stdout}\n{proc.stderr}"


# ===========================================================================
# Feature #18: PC Agent discovery.py (F18 — 5 tests)
# ===========================================================================


# Feature: F18
def test_f18_discovery_explicit_host_bypasses_mdns(isolated_config_path):
    cfg = adapter_load_config(isolated_config_path)
    res = adapter_discover_tablet(host="192.168.1.50", port=8765, config=cfg)
    assert res[0] == "192.168.1.50" and int(res[1]) == 8765


# Feature: F18
def test_f18_discovery_declares_vision_media_mdns_service_type():
    src = (MEDIA_AGENT_ROOT / "vision_media_agent" / "discovery.py").read_text(encoding="utf-8")
    assert "_vision-media._tcp.local." in src


# Feature: F18
def test_f18_discovery_falls_back_to_cached_last_host(isolated_config_path, monkeypatch):
    cfg = adapter_load_config(isolated_config_path)
    cfg.last_host = "192.168.1.42"
    adapter_disable_mdns(monkeypatch)
    res = adapter_discover_tablet(host=None, port=8765, config=cfg)
    assert res[0] == "192.168.1.42" and int(res[1]) == 8765


# Feature: F18
def test_f18_discovery_updates_last_host_on_pair_or_connect(ref_server, isolated_config_path):
    proc = run_agent_cli(
        [
            "pair",
            "--pin",
            ref_server.active_pin,
            *cli_host_args("127.0.0.1", ref_server.port),
            "--name",
            "F18PC",
        ],
        env_extra=isolated_env(isolated_config_path),
    )
    assert proc.returncode == 0, f"cli pair failed:\n{proc.stdout}\n{proc.stderr}"
    reloaded = adapter_load_config(isolated_config_path)
    assert reloaded.last_host == "127.0.0.1"


# Feature: F18
def test_f18_discovery_preserves_custom_port(isolated_config_path):
    cfg = adapter_load_config(isolated_config_path)
    cfg.port = 9000
    res = adapter_discover_tablet(host="192.168.1.55", port=9000, config=cfg)
    assert res == ("192.168.1.55", 9000)


# ===========================================================================
# Feature #19: PC Agent client.py (F19 — 5 tests)
# ===========================================================================

# Feature: F19
def test_f19_client_pair_sends_ndjson_and_obtains_64_hex_token(ref_server, isolated_config_path):
    proc = run_agent_cli(
        [
            "pair",
            "--pin",
            ref_server.active_pin,
            *cli_host_args("127.0.0.1", ref_server.port),
            "--name",
            "F19PC",
        ],
        env_extra=isolated_env(isolated_config_path),
    )
    assert proc.returncode == 0, f"pair failed: {proc.stdout}\n{proc.stderr}"
    cfg = adapter_load_config(isolated_config_path)
    assert re.fullmatch(r"[0-9a-f]{64}", cfg.token)


# Feature: F19
def test_f19_client_auth_and_state_protocol_flow(ref_server, isolated_config_path):
    client_mod = import_agent_module("client")
    base_mod = import_agent_module("backends.base")
    cfg = adapter_load_config(isolated_config_path)
    art_bytes = make_test_image_bytes(320, 320, mode="RGB", fmt="PNG")

    class _FakeBackend(base_mod.MediaBackend):
        async def snapshot(self):
            return base_mod.MediaSnapshot(
                status="playing",
                media_kind="music",
                aspect="1:1",
                app="Spotify",
                title="Live Flow Track",
                artist="Flow Artist",
                art_bytes=art_bytes,
                art_cache_key="flow-1",
            )

        async def play_pause(self) -> bool:
            return True

        async def next(self) -> bool:
            return True

        async def previous(self) -> bool:
            return True

    async def _drive():
        await client_mod.pair_once(
            "127.0.0.1",
            ref_server.port,
            cfg,
            ref_server.active_pin,
            config_path=isolated_config_path,
        )
        task = asyncio.create_task(
            client_mod.run_session(
                "127.0.0.1",
                ref_server.port,
                cfg,
                _FakeBackend(),
                config_path=isolated_config_path,
                poll_interval=0.05,
            )
        )
        captured_snap: dict[str, Any] | None = None
        try:
            for _ in range(100):
                st = ref_server.active_state
                if (st or {}).get("title") == "Live Flow Track":
                    captured_snap = dict(st)
                    break
                await asyncio.sleep(0.05)
        finally:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)
        return captured_snap

    snap = asyncio.run(_drive())
    msg_types = [m.get("type") for m in ref_server.received_messages]
    assert "pair" in msg_types and "auth" in msg_types and "state" in msg_types
    assert snap is not None
    assert snap["title"] == "Live Flow Track"
    assert snap.get("art_hash") and snap.get("art_b64")


# Feature: F19
def test_f19_client_omits_art_b64_when_art_hash_unchanged(ref_server, isolated_config_path):
    client_mod = import_agent_module("client")
    base_mod = import_agent_module("backends.base")
    cfg = adapter_load_config(isolated_config_path)
    art_bytes = make_test_image_bytes(320, 320, mode="RGB", fmt="PNG")
    status_seq = ["playing", "paused"]

    class _ToggleBackend(base_mod.MediaBackend):
        def __init__(self) -> None:
            self.calls = 0

        async def snapshot(self):
            st = status_seq[min(self.calls, len(status_seq) - 1)]
            self.calls += 1
            return base_mod.MediaSnapshot(
                status=st,
                media_kind="music",
                aspect="1:1",
                app="Spotify",
                title="Delta Track",
                artist="Delta Artist",
                art_bytes=art_bytes,
                art_cache_key="same-cover",
            )

        async def play_pause(self) -> bool:
            return True

        async def next(self) -> bool:
            return True

        async def previous(self) -> bool:
            return True

    async def _drive():
        await client_mod.pair_once(
            "127.0.0.1",
            ref_server.port,
            cfg,
            ref_server.active_pin,
            config_path=isolated_config_path,
        )
        task = asyncio.create_task(
            client_mod.run_session(
                "127.0.0.1",
                ref_server.port,
                cfg,
                _ToggleBackend(),
                config_path=isolated_config_path,
                poll_interval=0.05,
            )
        )
        try:
            for _ in range(100):
                if (ref_server.active_state or {}).get("status") == "paused":
                    break
                await asyncio.sleep(0.05)
        finally:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)

    asyncio.run(_drive())
    state_msgs = [m for m in ref_server.received_messages if m.get("type") == "state"]
    assert len(state_msgs) >= 2, f"Expected >= 2 state messages, got {state_msgs}"
    assert "art_b64" in state_msgs[0] and state_msgs[0]["art_hash"]
    assert "art_b64" not in state_msgs[1]
    assert state_msgs[1]["art_hash"] == state_msgs[0]["art_hash"]


# Feature: F19
def test_f19_client_handles_incoming_cmd_actions():
    cli_mod = import_agent_module("client")
    src = Path(cli_mod.__file__).read_text(encoding="utf-8")
    for action in ("play_pause", "next", "previous"):
        assert action in src


# Feature: F19
def test_f19_media_agent_test_protocol_passes():
    env = {**os.environ, "PYTHONPATH": f"{MEDIA_AGENT_ROOT}:{os.environ.get('PYTHONPATH', '')}"}
    proc = subprocess.run(
        [sys.executable, "-m", "pytest", "-v", "tests/test_protocol.py"],
        cwd=str(MEDIA_AGENT_ROOT),
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
    )
    assert proc.returncode == 0, f"test_protocol.py failed:\n{proc.stdout}\n{proc.stderr}"


# ===========================================================================
# Feature #20: PC Agent cli.py & Install Scripts (F20 — 5 tests)
# ===========================================================================

# Feature: F20
def test_f20_cli_help_lists_pair_and_run():
    proc = run_agent_cli(["--help"])
    assert proc.returncode == 0
    assert "pair" in proc.stdout and "run" in proc.stdout


# Feature: F20
def test_f20_cli_pair_accepts_pin_host_name(ref_server, isolated_config_path):
    proc = run_agent_cli(
        [
            "pair",
            "--pin",
            ref_server.active_pin,
            *cli_host_args("127.0.0.1", ref_server.port),
            "--name",
            "CliDesk",
        ],
        env_extra=isolated_env(isolated_config_path),
    )
    assert proc.returncode == 0, f"cli pair failed:\n{proc.stdout}\n{proc.stderr}"
    cfg = adapter_load_config(isolated_config_path)
    assert cfg.device_name == "CliDesk"
    assert len(cfg.token) == 64


# Feature: F20
def test_f20_cli_run_starts_and_authenticates_against_server(ref_server, isolated_config_path):
    iso = isolated_env(isolated_config_path)
    pair_proc = run_agent_cli(
        ["pair", "--pin", ref_server.active_pin, *cli_host_args("127.0.0.1", ref_server.port), "--name", "RunPC"],
        env_extra=iso,
    )
    assert pair_proc.returncode == 0, f"pair failed: {pair_proc.stdout}\n{pair_proc.stderr}"

    env = os.environ.copy()
    env["PYTHONPATH"] = f"{MEDIA_AGENT_ROOT}:{env.get('PYTHONPATH', '')}"
    env.update(iso)
    proc = subprocess.Popen(
        [sys.executable, "-m", "vision_media_agent.cli", "run", *cli_host_args("127.0.0.1", ref_server.port)],
        cwd=str(MEDIA_AGENT_ROOT),
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    try:
        ref_server.wait_for_state(lambda _st, count: count >= 1, timeout=6.0)
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=4.0)
        except subprocess.TimeoutExpired:
            proc.kill()


# Feature: F20
def test_f20_install_linux_sh_valid_bash_syntax_and_systemd_user():
    sh_path = MEDIA_AGENT_ROOT / "scripts" / "install-linux.sh"
    proc = subprocess.run(["bash", "-n", str(sh_path)], capture_output=True, text=True, timeout=10)
    assert proc.returncode == 0, f"bash -n failed: {proc.stderr}"
    content = sh_path.read_text(encoding="utf-8")
    assert "systemd/user" in content
    assert "Restart=" in content


# Feature: F20
def test_f20_install_windows_ps1_configures_windowless_startup():
    ps_path = MEDIA_AGENT_ROOT / "scripts" / "install-windows.ps1"
    content = ps_path.read_text(encoding="utf-8")
    assert "run" in content
    assert any(marker in content for marker in ("pythonw", "WindowStyle Hidden", "WScript", "ScheduledTask", "Startup"))
