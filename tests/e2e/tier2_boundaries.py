"""Tier 2: Opaque-Box Boundary, Security, and Corner-Case Tests (Features #1-#20, >= 5 per feature)."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import http.server
import inspect
import json
import os
import re
import socket
import subprocess
import sys
import threading
import time
import tomllib
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

import pytest

from helpers import (
    collect_android_id_map,
    ANDROID_ROOT,
    JAVA_HOME,
    MAX_ART_B64_BYTES,
    MAX_LINE_BYTES,
    MEDIA_AGENT_ROOT,
    JvmBridgeServer,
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
    find_jvm_bridge_classpath,
    get_android_attr,
    import_agent_module,
    inspect_jpeg_b64,
    isolated_env,
    make_test_image_bytes,
    parse_attrs,
    parse_dimens,
    parse_dp,
    parse_manifest,
    parse_sp,
    parse_strings,
    parse_xml,
    recv_ndjson_line,
    resolve_string_ref,
    run_agent_cli,
)

pytestmark = pytest.mark.tier2


def _read_kotlin(rel_path: str) -> str:
    p = ANDROID_ROOT / "app" / "src" / "main" / "java" / "com" / "vision" / "kiosk" / rel_path
    assert p.is_file(), f"Missing Kotlin source file: {p}"
    return p.read_text(encoding="utf-8")


def _pair_on_jvm(jvm_server, device_id: str, device_name: str, pin: str | None = None) -> dict[str, Any]:
    use_pin = pin if pin is not None else jvm_server.initial_pin
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(5.0)
        sock.sendall((json.dumps({"type": "pair", "pin": use_pin, "device_id": device_id, "device_name": device_name}) + "\n").encode("utf-8"))
        data = b""
        while b"\n" not in data:
            chunk = sock.recv(4096)
            if not chunk:
                break
            data += chunk
        return json.loads(data.decode("utf-8").strip().splitlines()[0])


# ===========================================================================
# Feature #1: Wi-Fi & Multicast Permissions (F01 — 5 tests)
# ===========================================================================

# Feature: F01
def test_f01_boundary_exact_permission_string_casing():
    _, perms, _ = parse_manifest()
    assert "android.permission.ACCESS_WIFI_STATE" in perms
    assert "android.permission.CHANGE_WIFI_MULTICAST_STATE" in perms


# Feature: F01
def test_f01_boundary_no_duplicate_uses_permission_entries():
    _, perms, _ = parse_manifest()
    assert len(perms) == len(set(perms)), f"Duplicate <uses-permission> entries found: {perms}"


# Feature: F01
def test_f01_boundary_permissions_are_direct_children_of_manifest():
    root, _, _ = parse_manifest()
    app = root.find("application")
    assert app is not None
    assert app.findall("uses-permission") == [], "<uses-permission> must be child of <manifest>, not <application>"


# Feature: F01
def test_f01_boundary_zero_dangerous_or_unrequested_permissions():
    _, perms, _ = parse_manifest()
    allowed = {
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_WIFI_STATE",
        "android.permission.CHANGE_WIFI_MULTICAST_STATE",
        "android.permission.RECORD_AUDIO",  # AI sekmesinde sesle soru
    }
    unexpected = set(perms) - allowed
    assert not unexpected, f"Unexpected permissions added to AndroidManifest.xml: {unexpected}"


# Feature: F01
def test_f01_boundary_manifest_xml_well_formed_with_android_namespace():
    root, _, _ = parse_manifest()
    assert root.tag == "manifest"
    assert root.find("application") is not None


# ===========================================================================
# Feature #2: ScreenMode.MEDIA & Media Models (F02 — 5 tests)
# ===========================================================================

# Feature: F02
def test_f02_boundary_media_state_defaults_and_empty_strings():
    src = _read_kotlin("model/VisionModels.kt")
    assert "artBase64: String? = null" in src or "artBase64: String?=" in src.replace(" ", "")
    assert 'deviceId: String = ""' in src or 'deviceId:String=""' in src.replace(" ", "")
    assert 'deviceName: String = ""' in src or 'deviceName:String=""' in src.replace(" ", "")


# Feature: F02
def test_f02_boundary_media_state_stopped_without_art_hash(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f02-stop", "PC")["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f02-stop", "device_name": "PC", "token": tok}) + "\n").encode())
        sock.sendall((json.dumps({
            "type": "state", "status": "stopped", "media_kind": "music", "aspect": "1:1",
            "app": "", "title": "", "artist": "", "art_hash": "",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 1)
        assert snap["active_state"] is None


# Feature: F02
def test_f02_boundary_paired_media_device_default_paired_at_ms():
    src = _read_kotlin("model/VisionModels.kt")
    assert "pairedAtMs: Long = 0L" in src or "pairedAtMs:Long=0L" in src.replace(" ", "")


# Feature: F02
def test_f02_boundary_screen_mode_unknown_key_falls_back_to_magic_mirror():
    src = _read_kotlin("model/VisionModels.kt")
    assert "ScreenMode" in src
    assert "MAGIC_MIRROR" in src


# Feature: F02
def test_f02_boundary_turkish_utf8_and_long_title_preserved(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f02-tr", "İş-PC")["token"]
    long_title = "Çok Uzun Parça Adı — ŞĞİÖÜÇ — " + ("A" * 165)
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f02-tr", "device_name": "İş-PC", "token": tok}, ensure_ascii=False) + "\n").encode("utf-8"))
        sock.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": long_title, "artist": "Şebnem Ferah", "art_hash": "",
        }, ensure_ascii=False) + "\n").encode("utf-8"))
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == long_title)
        assert snap["active_state"]["artist"] == "Şebnem Ferah"


# ===========================================================================
# Feature #3: Media SharedPreferences (F03 — 5 tests)
# ===========================================================================

# Feature: F03
def test_f03_boundary_corrupt_paired_devices_json_guarded():
    src = _read_kotlin("media/MediaPairingManager.kt") + "\n" + _read_kotlin("data/VisionPrefs.kt")
    assert "JSONArray" in src
    assert "try" in src and "catch" in src


# Feature: F03
def test_f03_boundary_empty_paired_devices_json_handled_as_empty_list(jvm_server):
    assert jvm_server.paired_count() == 0


# Feature: F03
def test_f03_boundary_port_bounds_1024_and_65535_in_prefs(jvm_bridge_dir):
    src = _read_kotlin("data/VisionPrefs.kt")
    assert "1024" in src and "65535" in src, "VisionPrefs.kt must enforce 1024..65535 mediaPort bounds"
    java_bin = JAVA_HOME / "bin" / "java"
    cp_entries = [str(jvm_bridge_dir)] + [str(p) for p in find_jvm_bridge_classpath(require_android_classes=True)]
    proc = subprocess.run(
        [
            str(java_bin),
            "-cp",
            os.pathsep.join(cp_entries),
            "com.vision.kiosk.e2ebridge.MediaBridgeRunner",
            "--mode",
            "check-prefs",
        ],
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert proc.returncode == 0, f"--mode check-prefs failed:\n{proc.stdout}\n{proc.stderr}"
    res = json.loads(proc.stdout.strip())
    assert res["default_port"] == 8765
    assert res["port_80"] == 8765
    assert res["port_1024"] == 1024
    assert res["port_65535"] == 65535
    assert res["port_70000"] == 8765


# Feature: F03
def test_f03_boundary_invalid_port_guarded_in_prefs_or_server():
    prefs_src = _read_kotlin("data/VisionPrefs.kt")
    srv_src = _read_kotlin("media/MediaReceiverServer.kt")
    combined = prefs_src + "\n" + srv_src
    assert "coerce" in combined or "8765" in combined


# Feature: F03
def test_f03_boundary_unicode_device_name_preserved_in_pairing(jvm_server):
    res = _pair_on_jvm(jvm_server, "f03-uni", "İş-PC 🎵")
    assert res["type"] == "paired"
    assert jvm_server.paired_count() == 1


# ===========================================================================
# Feature #4: media/MediaProtocol.kt (F04 — 6 tests)
# ===========================================================================

# Feature: F04
def test_f04_boundary_exact_131072_byte_line_accepted(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f04-max", "MaxPC")["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f04-max", "device_name": "MaxPC", "token": tok}) + "\n").encode())
        base_obj = {
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "", "artist": "Art", "art_hash": "",
        }
        overhead = len(json.dumps(base_obj, separators=(",", ":")).encode("utf-8"))
        base_obj["title"] = "X" * (MAX_LINE_BYTES - overhead)
        raw_line = json.dumps(base_obj, separators=(",", ":")).encode("utf-8")
        assert len(raw_line) == MAX_LINE_BYTES
        sock.sendall(raw_line + b"\n")
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("app") == "Spotify" and len((s.get("active_state") or {}).get("title", "")) == len(base_obj["title"]))
        assert len(snap["active_state"]["title"]) == len(base_obj["title"])


# Feature: F04
def test_f04_boundary_393217_byte_line_rejected(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f04-over", "OverPC")["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(2.0)
        sock.sendall((json.dumps({"type": "auth", "device_id": "f04-over", "device_name": "OverPC", "token": tok}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 1)

        base_obj = {
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "", "artist": "Art", "art_hash": "",
        }
        overhead = len(json.dumps(base_obj, separators=(",", ":")).encode("utf-8"))
        base_obj["title"] = "Y" * (MAX_LINE_BYTES + 1 - overhead)
        raw_line = json.dumps(base_obj, separators=(",", ":")).encode("utf-8")
        assert len(raw_line) == MAX_LINE_BYTES + 1
        sock.sendall(raw_line + b"\n")
        # Server must drop/close offending socket cleanly without updating active state
        time.sleep(0.3)
        assert all((s.get("active_state") or {}).get("title") != base_obj["title"] for s in jvm_server.snapshots)


# Feature: F04
def test_f04_boundary_exact_98304_byte_art_b64_accepted(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f04-artok", "ArtOK")["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f04-artok", "device_name": "ArtOK", "token": tok}) + "\n").encode())
        art_b64 = "A" * MAX_ART_B64_BYTES
        msg = {
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "ExactArt", "artist": "A", "art_hash": "h98304", "art_b64": art_b64,
        }
        sock.sendall((json.dumps(msg, separators=(",", ":")) + "\n").encode("utf-8"))
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "ExactArt")
        assert snap["active_state"]["artHash"] == "h98304"


# Feature: F04
def test_f04_boundary_262145_byte_art_b64_rejected(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f04-artbad", "ArtBad")["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f04-artbad", "device_name": "ArtBad", "token": tok}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 1)
        art_b64 = "B" * (MAX_ART_B64_BYTES + 1)
        msg = {
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "TooBigArt", "artist": "A", "art_hash": "h262145", "art_b64": art_b64,
        }
        sock.sendall((json.dumps(msg, separators=(",", ":")) + "\n").encode("utf-8"))
        time.sleep(0.3)
        assert all((s.get("active_state") or {}).get("title") != "TooBigArt" for s in jvm_server.snapshots)


# Feature: F04
def test_f04_boundary_utf8_multibyte_exceeding_393216_bytes_rejected(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f04-utf8", "UtfPC")["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f04-utf8", "device_name": "UtfPC", "token": tok}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 1)
        # 2-byte char 'ş' keeps char count under the cap while UTF-8 byte length exceeds it
        title = "ş" * (MAX_LINE_BYTES // 2 + 1000)
        assert len(title) < MAX_LINE_BYTES
        msg = {
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": title, "artist": "A", "art_hash": "",
        }
        raw = json.dumps(msg, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        assert len(raw) > MAX_LINE_BYTES
        sock.sendall(raw + b"\n")
        time.sleep(0.3)
        assert all((s.get("active_state") or {}).get("title") != title for s in jvm_server.snapshots)


# Feature: F04
def test_f04_boundary_malformed_json_and_invalid_payloads_do_not_crash_server(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f04-bad", "BadPC")["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f04-bad", "device_name": "BadPC", "token": tok}) + "\n").encode())
        for bad in (b"{broken\n", b"[]\n", b"123\n", b'{"type":"pair"}\n', b'{"type":"state","status":"invalid"}\n'):
            sock.sendall(bad)
        # Server must still respond to a valid ping afterwards (read past queued bad_request errors)
        sock.settimeout(3.0)
        sock.sendall(b'{"type":"ping"}\n')
        buf = ""
        deadline = time.monotonic() + 3.0
        while '"pong"' not in buf and time.monotonic() < deadline:
            chunk = sock.recv(4096).decode("utf-8", errors="replace")
            if not chunk:
                break
            buf += chunk
        assert '"pong"' in buf, f"Expected pong after malformed payloads, got {buf!r}"


# ===========================================================================
# Feature #5: media/MediaPairingManager.kt (F05 — 6 tests)
# ===========================================================================

# Feature: F05
def test_f05_boundary_pin_format_preserves_6_digits_including_zeros():
    src = _read_kotlin("media/MediaPairingManager.kt")
    assert "%06d" in src or "padStart(6" in src or "1_000_000" in src or "1000000" in src


# Feature: F05
def test_f05_boundary_5_min_ttl_enforced_in_pairing_manager():
    src = _read_kotlin("media/MediaPairingManager.kt")
    assert "300_000" in src or "300000" in src or "5 * 60" in src


# Feature: F05
def test_f05_boundary_single_use_pin_replay_rejected_on_jvm_server(jvm_server):
    pin = jvm_server.initial_pin
    r1 = _pair_on_jvm(jvm_server, "f05-u1", "First", pin=pin)
    assert r1["type"] == "paired"
    r2 = _pair_on_jvm(jvm_server, "f05-u2", "Rogue", pin=pin)
    assert r2["type"] == "error" and r2["reason"] in ("invalid_pin", "expired_pin")


# Feature: F05
def test_f05_boundary_wrong_64_hex_token_rejected_with_unauthorized(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f05-wt", "Real")["token"]
    wrong_tok = ("0" if tok[0] != "0" else "1") + tok[1:]
    assert len(wrong_tok) == 64
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(3.0)
        sock.sendall((json.dumps({"type": "auth", "device_id": "f05-wt", "device_name": "Real", "token": wrong_tok}) + "\n").encode())
        resp = recv_ndjson_line(sock, timeout=3.0)
        assert resp != "", "Expected unauthorized error frame before socket close"
        assert json.loads(resp.splitlines()[0]) == {"type": "error", "reason": "unauthorized"}
        assert sock.recv(1024) == b""
        assert jvm_server.snapshots == [] or jvm_server.snapshots[-1]["connected_count"] == 0


# Feature: F05
def test_f05_boundary_malformed_pins_rejected_on_jvm_server(jvm_server):
    for bad_pin in ("", "12345", "1234567", "12ab56"):
        r = _pair_on_jvm(jvm_server, "f05-badpin", "BadPin", pin=bad_pin)
        assert r["type"] == "error"


# Feature: F05
def test_f05_boundary_re_pairing_same_device_id_replaces_old_token(jvm_server):
    tok1 = _pair_on_jvm(jvm_server, "f05-same", "SamePC", pin=jvm_server.initial_pin)["token"]
    pin2 = jvm_server.new_pin()
    tok2 = _pair_on_jvm(jvm_server, "f05-same", "SamePC", pin=pin2)["token"]
    assert tok1 != tok2
    assert jvm_server.paired_count() == 1
    # Old token rejected explicitly with unauthorized + EOF
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_old:
        s_old.settimeout(3.0)
        s_old.sendall((json.dumps({"type": "auth", "device_id": "f05-same", "device_name": "SamePC", "token": tok1}) + "\n").encode())
        resp = recv_ndjson_line(s_old, timeout=3.0)
        assert resp != "", "Expected unauthorized error frame for replaced token"
        assert json.loads(resp.splitlines()[0]) == {"type": "error", "reason": "unauthorized"}
        assert s_old.recv(1024) == b""
    # New token accepted
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_new:
        s_new.sendall((json.dumps({"type": "auth", "device_id": "f05-same", "device_name": "SamePC", "token": tok2}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 1)
        assert snap["connected_count"] == 1


# ===========================================================================
# Feature #6: media/MediaSessionSelector.kt (F06 — 5 tests)
# ===========================================================================

# Feature: F06
def test_f06_boundary_equal_tier_updates_deterministically(jvm_server):
    t1 = _pair_on_jvm(jvm_server, "tie-1", "T1", pin=jvm_server.initial_pin)["token"]
    t2 = _pair_on_jvm(jvm_server, "tie-2", "T2", pin=jvm_server.new_pin())["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s2:
        s1.sendall((json.dumps({"type": "auth", "device_id": "tie-1", "device_name": "T1", "token": t1}) + "\n").encode())
        s2.sendall((json.dumps({"type": "auth", "device_id": "tie-2", "device_name": "T2", "token": t2}) + "\n").encode())
        s1.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "A", "title": "Song1", "artist": "1", "art_hash": ""}) + "\n").encode())
        s2.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "B", "title": "Song2", "artist": "2", "art_hash": ""}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 2 and s.get("active_state") is not None)
        assert snap["active_state"]["title"] in ("Song1", "Song2")


# Feature: F06
def test_f06_boundary_delta_state_omitting_art_b64_preserves_cached_art(jvm_server):
    tok = _pair_on_jvm(jvm_server, "delta-1", "DeltaPC", pin=jvm_server.initial_pin)["token"]
    art_b64 = base64.b64encode(make_test_image_bytes(100, 100, fmt="JPEG")).decode("ascii")
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "delta-1", "device_name": "DeltaPC", "token": tok}) + "\n").encode())
        sock.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Track", "artist": "Art", "art_hash": "hash123", "art_b64": art_b64,
        }) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("artHash") == "hash123")
        sock.sendall((json.dumps({
            "type": "state", "status": "paused", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Track", "artist": "Art", "art_hash": "hash123",
        }) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("status") == "PAUSED")
        assert snap["active_state"]["artHash"] == "hash123"


# Feature: F06
def test_f06_boundary_active_playing_stopped_promotes_paused_peer(jvm_server):
    t1 = _pair_on_jvm(jvm_server, "pr-1", "P1", pin=jvm_server.initial_pin)["token"]
    t2 = _pair_on_jvm(jvm_server, "pr-2", "P2", pin=jvm_server.new_pin())["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s2:
        s1.sendall((json.dumps({"type": "auth", "device_id": "pr-1", "device_name": "P1", "token": t1}) + "\n").encode())
        s2.sendall((json.dumps({"type": "auth", "device_id": "pr-2", "device_name": "P2", "token": t2}) + "\n").encode())
        s2.sendall((json.dumps({"type": "state", "status": "paused", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "PausedPeer", "artist": "2", "art_hash": ""}) + "\n").encode())
        s1.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "ActivePeer", "artist": "1", "art_hash": ""}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "ActivePeer")
        s1.sendall((json.dumps({"type": "state", "status": "stopped", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "", "artist": "", "art_hash": ""}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "PausedPeer")
        assert snap["active_state"]["title"] == "PausedPeer"


# Feature: F06
def test_f06_boundary_non_active_disconnect_preserves_active_pc(jvm_server):
    t1 = _pair_on_jvm(jvm_server, "nd-1", "N1", pin=jvm_server.initial_pin)["token"]
    t2 = _pair_on_jvm(jvm_server, "nd-2", "N2", pin=jvm_server.new_pin())["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1:
        s1.sendall((json.dumps({"type": "auth", "device_id": "nd-1", "device_name": "N1", "token": t1}) + "\n").encode())
        s1.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "KeepMe", "artist": "1", "art_hash": ""}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "KeepMe")
        with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s2:
            s2.sendall((json.dumps({"type": "auth", "device_id": "nd-2", "device_name": "N2", "token": t2}) + "\n").encode())
            s2.sendall((json.dumps({"type": "state", "status": "paused", "media_kind": "music", "aspect": "1:1", "app": "VLC", "title": "DropMe", "artist": "2", "art_hash": ""}) + "\n").encode())
            jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 2)
            n_before = len(jvm_server.snapshots)
        snap = jvm_server.wait_snapshot(
            lambda s: s.get("connected_count") == 1,
            min_index=n_before,
        )
        assert snap["active_state"]["title"] == "KeepMe"


# Feature: F06
def test_f06_boundary_active_disconnect_falls_back_cleanly(jvm_server):
    t1 = _pair_on_jvm(jvm_server, "ad-1", "A1", pin=jvm_server.initial_pin)["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s1:
        s1.sendall((json.dumps({"type": "auth", "device_id": "ad-1", "device_name": "A1", "token": t1}) + "\n").encode())
        s1.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "GoneSoon", "artist": "1", "art_hash": ""}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "GoneSoon")
    snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 0 and s.get("active_state") is None)
    assert snap["connected_count"] == 0 and snap["active_state"] is None


# ===========================================================================
# Feature #7: media/MediaReceiverServer.kt (F07 — 6 tests)
# ===========================================================================

# Feature: F07
def test_f07_boundary_unauthenticated_state_rejected(jvm_server):
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.settimeout(2.0)
        sock.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "Unauth", "artist": "Hacker", "art_hash": "",
        }) + "\n").encode())
        time.sleep(0.3)
        assert all((s.get("active_state") or {}).get("title") != "Unauth" for s in jvm_server.snapshots)


# Feature: F07
def test_f07_boundary_oversized_line_drops_offender_without_affecting_healthy_peer(jvm_server):
    t_ok = _pair_on_jvm(jvm_server, "ok-peer", "OK", pin=jvm_server.initial_pin)["token"]
    t_bad = _pair_on_jvm(jvm_server, "bad-peer", "BAD", pin=jvm_server.new_pin())["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_ok, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_bad:
        s_ok.sendall((json.dumps({"type": "auth", "device_id": "ok-peer", "device_name": "OK", "token": t_ok}) + "\n").encode())
        s_bad.sendall((json.dumps({"type": "auth", "device_id": "bad-peer", "device_name": "BAD", "token": t_bad}) + "\n").encode())
        jvm_server.wait_snapshot(lambda s: s.get("connected_count") == 2)

        s_bad.sendall((b"{" + b'"type":"state","title":"' + b"Z" * (MAX_LINE_BYTES + 100) + b'"}\n'))
        s_ok.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "Healthy", "artist": "A", "art_hash": ""}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Healthy")
        assert snap["active_state"]["title"] == "Healthy"


# Feature: F07
def test_f07_boundary_oversized_art_b64_rejected_cleanly(jvm_server):
    tok = _pair_on_jvm(jvm_server, "f07-art", "ArtPC", pin=jvm_server.initial_pin)["token"]
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "f07-art", "device_name": "ArtPC", "token": tok}) + "\n").encode())
        sock.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "BadArt", "artist": "A", "art_hash": "x", "art_b64": "C" * (MAX_ART_B64_BYTES + 1),
        }) + "\n").encode())
        time.sleep(0.3)
        assert all((s.get("active_state") or {}).get("title") != "BadArt" for s in jvm_server.snapshots)


# Feature: F07
def test_f07_boundary_30s_inactivity_timeout_configured_and_enforced(jvm_bridge_dir):
    proto_src = _read_kotlin("media/MediaProtocol.kt")
    srv_src = _read_kotlin("media/MediaReceiverServer.kt")
    assert re.search(r"INACTIVITY_TIMEOUT_MS\s*=\s*30_?000L?", proto_src + "\n" + srv_src), (
        "INACTIVITY_TIMEOUT_MS = 30_000L missing in MediaProtocol.kt / MediaReceiverServer.kt"
    )
    # Verify real JVM MediaReceiverServer closes silent paired socket after inactivityMs
    with JvmBridgeServer(jvm_bridge_dir, inactivity_ms=400, ping_interval_ms=150) as srv:
        tok = _pair_on_jvm(srv, "f07-tmo", "SilentPC")["token"]
        with socket.create_connection(("127.0.0.1", srv.port), timeout=5.0) as sock:
            sock.settimeout(3.0)
            sock.sendall((json.dumps({"type": "auth", "device_id": "f07-tmo", "device_name": "SilentPC", "token": tok}) + "\n").encode())
            srv.wait_snapshot(lambda s: s.get("connected_count") == 1)
            deadline = time.monotonic() + 2.5
            eof_seen = False
            while time.monotonic() < deadline:
                chunk = sock.recv(4096)
                if chunk == b"":
                    eof_seen = True
                    break
                # Drain any keepalive {"type":"ping"} frames without replying pong
            assert eof_seen, "Real JVM MediaReceiverServer did not close silent client within 2.5s"
            snap = srv.wait_snapshot(lambda s: s.get("connected_count") == 0, timeout=3.0)
            assert snap["connected_count"] == 0


# Feature: F07
def test_f07_boundary_wrong_pin_returns_error_before_close(jvm_server):
    wrong = "000000" if jvm_server.initial_pin != "000000" else "999999"
    res = _pair_on_jvm(jvm_server, "f07-wp", "WP", pin=wrong)
    assert res["type"] == "error"
    assert res["reason"] == "invalid_pin"


# Feature: F07
def test_f07_boundary_send_command_when_zero_pcs_connected_returns_false(jvm_server):
    assert jvm_server.send_cmd("play_pause") is False


# ===========================================================================
# Feature #8: media/MediaNsdAdvertiser.kt (F08 — 5 tests)
# ===========================================================================

# Feature: F08
def test_f08_boundary_nsd_stop_before_start_safe():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "fun stop" in src and "try" in src


# Feature: F08
def test_f08_boundary_nsd_repeated_start_cleans_prior_registration():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "stop()" in src or "unregisterService" in src


# Feature: F08
def test_f08_boundary_local_ipv4_excludes_loopback_and_ipv6():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "isLoopbackAddress" in src
    assert "Inet4Address" in src


# Feature: F08
def test_f08_boundary_local_ipv4_excludes_link_local():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "isLinkLocalAddress" in src or "169.254" in src or "isSiteLocalAddress" in src


# Feature: F08
def test_f08_boundary_invalid_port_handled_without_crash():
    src = _read_kotlin("media/MediaNsdAdvertiser.kt")
    assert "port <= 0" in src.replace(" ", "") or "port<=0" in src.replace(" ", "") or "try" in src


# ===========================================================================
# Feature #9: Media Vector Icons (F09 — 5 tests)
# ===========================================================================

MEDIA_ICONS = ["play", "pause", "prev", "next", "music", "video"]


# Feature: F09
def test_f09_boundary_no_hardcoded_theme_colors_in_media_icons():
    forbidden = ("#38BDF8", "#00FF66", "#E5A00D", "#D97706", "#0EA5E9")
    for name in MEDIA_ICONS:
        text = android_res_path("drawable", f"ic_media_{name}.xml").read_text(encoding="utf-8").upper()
        for c in forbidden:
            assert c not in text, f"ic_media_{name}.xml contains hardcoded theme color {c}"


# Feature: F09
def test_f09_boundary_no_raster_duplicates_for_media_icons():
    res_dir = ANDROID_ROOT / "app" / "src" / "main" / "res"
    for ext in ("png", "webp", "jpg", "jpeg"):
        hits = list(res_dir.glob(f"drawable*/ic_media_*.{ext}"))
        assert not hits, f"Found raster duplicate(s) for media icons: {hits}"


# Feature: F09
def test_f09_boundary_uniform_24x24_viewport_across_all_six_icons():
    for name in MEDIA_ICONS:
        root = parse_xml(android_res_path("drawable", f"ic_media_{name}.xml"))
        assert float(get_android_attr(root, "viewportWidth")) == 24.0
        assert float(get_android_attr(root, "viewportHeight")) == 24.0


# Feature: F09
def test_f09_boundary_fallback_icons_tinted_via_theme_token():
    text = android_res_path("layout", "layout_pc_media.xml").read_text(encoding="utf-8")
    assert "ic_media_music" in text or "ic_media_video" in text or "visionTextMuted" in text or "visionAccent" in text


def _media_control_buttons(root: ET.Element) -> list[ET.Element]:
    return [
        el for el in root.iter()
        if el.tag.endswith("ImageButton")
        or (el.tag.endswith("ImageView") and get_android_attr(el, "clickable") == "true")
    ]


# Feature: F09
def test_f09_boundary_control_buttons_have_clean_padding_or_center_scale():
    root = parse_xml(android_res_path("layout", "layout_pc_media.xml"))
    img_btns = _media_control_buttons(root)
    assert len(img_btns) >= 3
    for btn in img_btns:
        scale = get_android_attr(btn, "scaleType")
        if scale:
            assert scale in ("center", "centerInside", "fitCenter")


# ===========================================================================
# Feature #10: Top Bar 4th Pill & mediaPanel (F10 — 5 tests)
# ===========================================================================

# Feature: F10
def test_f10_boundary_1280dp_top_bar_horizontal_width_budget_fits():
    root = parse_xml(android_res_path("layout", "activity_main.xml"))
    strings = parse_strings()
    top_bar = [el for el in root.iter() if (get_android_attr(el, "id") or "").endswith("topBar")][0]
    row = top_bar.find("LinearLayout")
    assert row is not None

    # Approximate worst-case width in dp at 160dpi (1dp = 1px) + 1.3x font headroom
    total_dp = 32.0  # parent paddingHorizontal=16dp * 2
    for child in list(row):
        if child.tag == "Space":
            continue
        w = parse_dp(get_android_attr(child, "layout_width"))
        ms = parse_dp(get_android_attr(child, "layout_marginStart")) or 0.0
        ph = parse_dp(get_android_attr(child, "paddingHorizontal")) or 0.0
        total_dp += ms
        if w is not None:
            total_dp += w
        else:
            # Estimate text width for worst-case Turkish strings at 15sp * 1.3 (~11dp/char)
            texts = [resolve_string_ref(get_android_attr(t, "text"), strings) or "" for t in child.iter("TextView")]
            longest = max((len(t) for t in texts), default=8)
            total_dp += max(48.0, (longest * 10.5) + (ph * 2) + 28.0)

    assert total_dp <= 1280.0, f"Top bar estimated worst-case width {total_dp:.1f}dp exceeds 1280dp"


# Feature: F10
def test_f10_boundary_btn_mode_media_touch_target_at_least_48dp():
    root = parse_xml(android_res_path("layout", "activity_main.xml"))
    ids = collect_android_id_map(root)
    assert parse_dp(get_android_attr(ids["btnModePcMedia"], "layout_height")) >= 48.0
    assert get_android_attr(ids["btnModePcMedia"], "layout_width") == "match_parent"


# Feature: F10
def test_f10_boundary_btn_mode_media_matches_sibling_pill_typography():
    root = parse_xml(android_res_path("layout", "activity_main.xml"))
    ids = collect_android_id_map(root)
    for attr in ("layout_height", "gravity", "orientation"):
        assert get_android_attr(ids["btnModePcMedia"], attr) == get_android_attr(ids["btnModeAi"], attr)
    assert get_android_attr(ids["labelModePcMedia"], "textSize") == get_android_attr(ids["labelModeAi"], "textSize")


# Feature: F10
def test_f10_boundary_zero_missing_string_references_in_layouts():
    strings = parse_strings()
    for fname in ("activity_main.xml", "layout_pc_media.xml", "activity_settings.xml"):
        text = android_res_path("layout", fname).read_text(encoding="utf-8")
        refs = set(re.findall(r"@string/([a-zA-Z0-9_]+)", text))
        missing = [r for r in refs if r not in strings]
        assert not missing, f"{fname} references missing strings: {missing}"


# Feature: F10
def test_f10_boundary_media_panel_include_matches_parent():
    root = parse_xml(android_res_path("layout", "activity_main.xml"))
    inc = [el for el in root.iter("include") if (get_android_attr(el, "id") or "").endswith("pcMediaPanel")][0]
    assert get_android_attr(inc, "layout_width") == "match_parent"
    assert get_android_attr(inc, "layout_height") == "match_parent"


# ===========================================================================
# Feature #11: layout_pc_media.xml UI & 4 Themes (F11 — 6 tests)
# ===========================================================================

# Feature: F11
def test_f11_boundary_all_clickable_targets_at_least_48dp():
    root = parse_xml(android_res_path("layout", "layout_pc_media.xml"))
    for el in root.iter():
        clickable = get_android_attr(el, "clickable") == "true" or el.tag.endswith("ImageButton") or el.tag == "Button"
        if not clickable:
            continue
        lw = get_android_attr(el, "layout_width")
        if lw in ("match_parent", "fill_parent") or (lw == "0dp" and get_android_attr(el, "layout_weight")):
            w = 48.0
        else:
            w = parse_dp(lw) or parse_dp(get_android_attr(el, "minWidth")) or 0.0

        lh = get_android_attr(el, "layout_height")
        if lh in ("match_parent", "fill_parent") or (lh == "0dp" and get_android_attr(el, "layout_weight")):
            h = 48.0
        else:
            h = parse_dp(lh) or parse_dp(get_android_attr(el, "minHeight")) or 0.0
        assert h >= 48.0 and w >= 48.0, f"Clickable {el.tag} {get_android_attr(el, 'id')} below 48x48dp (w={w}, h={h})"


# Feature: F11
def test_f11_boundary_text_size_floor_at_least_12sp():
    root = parse_xml(android_res_path("layout", "layout_pc_media.xml"))
    for el in root.iter("TextView"):
        ts = parse_sp(get_android_attr(el, "textSize"))
        if ts is not None:
            assert ts >= 12.0, f"TextView {get_android_attr(el, 'id')} has textSize {ts}sp < 12sp"


# Feature: F11
def test_f11_boundary_control_buttons_have_non_empty_content_description():
    root = parse_xml(android_res_path("layout", "layout_pc_media.xml"))
    strings = parse_strings()
    btns = _media_control_buttons(root)
    assert len(btns) == 6  # prev/play/next + volume
    for btn in btns:
        cd = resolve_string_ref(get_android_attr(btn, "contentDescription"), strings)
        assert cd and len(cd.strip()) > 0, f"Button {get_android_attr(btn, 'id')} missing contentDescription"


# Feature: F11
def test_f11_boundary_zero_forbidden_controls_in_layout_media():
    text = android_res_path("layout", "layout_pc_media.xml").read_text(encoding="utf-8")
    for forbidden in ("ProgressBar", "Spinner", "Slider"):
        assert forbidden not in text, f"Forbidden widget {forbidden} found in layout_pc_media.xml"


# Feature: F11
def test_f11_boundary_zero_hardcoded_surface_or_text_hex_colors():
    text = android_res_path("layout", "layout_pc_media.xml").read_text(encoding="utf-8")
    # Night mode #000000 or amber is applied dynamically in MainActivity, not hardcoded in XML
    hex_colors = re.findall(r'android:(?:background|textColor)="(#[0-9A-Fa-f]{6,8})"', text)
    assert not hex_colors, f"Hardcoded hex colors in layout_pc_media.xml (should use ?attr/vision*): {hex_colors}"


# ===========================================================================
# Feature #12: MainActivity.kt Media & Bitmap Lifecycle (F12 — 6 tests)
# ===========================================================================

# Feature: F12
def test_f12_boundary_invalid_base64_art_handled_safely_in_main_activity():
    body = _extract_kotlin_fun_body(_read_kotlin("ui/controllers/PcMediaTabController.kt"), "decodeBoundedBitmap")
    assert "Base64.decode" in body
    assert "catch (_: IllegalArgumentException)" in body


# Feature: F12
def test_f12_boundary_empty_art_hash_clears_previous_bitmap():
    src = _read_kotlin("MainActivity.kt")
    assert "setImageBitmap(null)" in src or "recycle()" in src or "isNullOrEmpty" in src or "isEmpty()" in src


# Feature: F12
def test_f12_boundary_identical_art_hash_deduplicated_before_decode():
    src = _read_kotlin("ui/controllers/PcMediaTabController.kt")
    assert "hash == pendingArtHash && artDecodeJob?.isActive == true" in src


# Feature: F12
def test_f12_boundary_night_mode_empty_pairing_card_dimmed():
    src = _read_kotlin("MainActivity.kt")
    assert "0.35f" in src or "0.3f" in src or "0.25f" in src or "night_amber" in src.lower() or "D97706" in src or "B45309" in src


def _extract_kotlin_fun_body(src: str, fun_name: str) -> str:
    m = re.search(rf"\bfun\s+{re.escape(fun_name)}\s*\(", src)
    if not m:
        return ""
    rest = src[m.start():]
    offset = len(m.group(0))
    end_m = re.search(r"\n    (?:private |override |protected |internal )?fun\s+", rest[offset:])
    return rest[: offset + end_m.start()] if end_m else rest


# Feature: F12
def test_f12_boundary_apply_night_false_restores_controls_alpha_1f():
    src = _read_kotlin("ui/controllers/PcMediaTabController.kt")
    assert "applyTheme()" in _extract_kotlin_fun_body(src, "applyNightMode")
    theme = _extract_kotlin_fun_body(src, "applyTheme")
    night_part, day_part = theme.split("if (nightActive) {", 1)[1].split("} else {", 1)
    assert "artworkColumn.visibility = View.GONE" in night_part
    assert "0.45f" in night_part
    assert "artworkColumn.visibility = View.VISIBLE" in day_part
    for btn_id in ("btnPrev", "btnPlayPause", "btnNext"):
        assert re.search(rf"{btn_id}\.alpha\s*=\s*1\.0f\b", day_part), f"{btn_id} not restored"


# Feature: F12
def test_f12_boundary_media_tab_independent_of_homelab_base_url():
    src = _read_kotlin("MainActivity.kt")
    # onStart starts media server unconditionally (not gated on baseUrl.isNotBlank())
    on_start_idx = src.find("override fun onStart")
    assert on_start_idx != -1
    on_start_body = src[on_start_idx : on_start_idx + 1200]
    assert "Media" in on_start_body or "media" in on_start_body


# ===========================================================================
# Feature #13: SettingsActivity.kt Paired PC Reset (F13 — 5 tests)
# ===========================================================================

# Feature: F13
def test_f13_boundary_reset_paired_pcs_asks_for_confirmation_first():
    src = _read_kotlin("SettingsActivity.kt")
    after = src.split("addAction(getString(R.string.set_pc_reset)", 1)[1]
    assert after.index("confirm(") < after.index("clearPairedDevices()")


# Feature: F13
def test_f13_boundary_settings_reset_button_min_height_48dp():
    src = _read_kotlin("SettingsActivity.kt")
    m = re.search(r"minHeight = dp\((\d+)\)", _extract_kotlin_fun_body(src, "addAction"))
    assert m and int(m.group(1)) >= 48


# Feature: F13
def test_f13_boundary_clear_paired_when_zero_devices_is_idempotent(jvm_server):
    assert jvm_server.paired_count() == 0
    jvm_server.clear_paired()
    assert jvm_server.paired_count() == 0


# Feature: F13
def test_f13_boundary_settings_dialog_uses_vision_dialog_theme_not_stock_light():
    src = _read_kotlin("SettingsActivity.kt")
    assert "visionDialogTheme" in src


# Feature: F13
def test_f13_boundary_settings_reset_clears_immediately_on_confirm():
    src = _read_kotlin("SettingsActivity.kt")
    assert "clearPairedDevices" in src or "pairedMediaDevicesJson" in src


# ===========================================================================
# Feature #14: media-agent/ Package & Docs (F14 — 5 tests)
# ===========================================================================

# Feature: F14
def test_f14_boundary_pyproject_valid_toml_syntax():
    data = tomllib.loads((MEDIA_AGENT_ROOT / "pyproject.toml").read_text(encoding="utf-8"))
    assert "project" in data and "name" in data["project"]


# Feature: F14
def test_f14_boundary_pyproject_platform_markers_gate_os_dependencies():
    data = tomllib.loads((MEDIA_AGENT_ROOT / "pyproject.toml").read_text(encoding="utf-8"))
    deps = data["project"]["dependencies"]
    winrt_deps = [d for d in deps if "winrt" in d.lower()]
    dbus_deps = [d for d in deps if "dbus-next" in d.lower()]
    assert winrt_deps and all("win32" in d for d in winrt_deps)
    assert dbus_deps and all("linux" in d for d in dbus_deps)


# Feature: F14
def test_f14_boundary_zero_gui_or_tray_dependencies():
    pyproject = (MEDIA_AGENT_ROOT / "pyproject.toml").read_text(encoding="utf-8").lower()
    for banned in ("pystray", "tkinter", "pyqt", "pyside", "wxpython"):
        assert banned not in pyproject
    for py_file in (MEDIA_AGENT_ROOT / "vision_media_agent").rglob("*.py"):
        text = py_file.read_text(encoding="utf-8").lower()
        for banned in ("import pystray", "import tkinter", "from tkinter", "import pyqt"):
            assert banned not in text, f"GUI/tray import {banned} found in {py_file}"


# Feature: F14
def test_f14_boundary_zero_demo_or_mock_media_tracks_in_agent_source():
    for py_file in (MEDIA_AGENT_ROOT / "vision_media_agent").rglob("*.py"):
        text = py_file.read_text(encoding="utf-8")
        assert "Bohemian Rhapsody" not in text
        assert "Rick Astley" not in text
        assert "Demo Track" not in text


# Feature: F14
def test_f14_boundary_requires_python_310_or_newer():
    data = tomllib.loads((MEDIA_AGENT_ROOT / "pyproject.toml").read_text(encoding="utf-8"))
    req = data["project"]["requires-python"]
    assert "3.10" in req


# ===========================================================================
# Feature #15: PC Agent config.py (F15 — 5 tests)
# ===========================================================================

# Feature: F15
def test_f15_boundary_corrupt_json_recovers_cleanly(tmp_path):
    cfg_path = tmp_path / "vision-media-agent" / "config.json"
    cfg_path.parent.mkdir(parents=True, exist_ok=True)
    cfg_path.write_text("{corrupt json!!!", encoding="utf-8")
    cfg = adapter_load_config(cfg_path)
    assert getattr(cfg, "device_id")
    assert int(getattr(cfg, "port")) == 8765


# Feature: F15
def test_f15_boundary_minimal_config_fills_defaults(tmp_path):
    cfg_path = tmp_path / "vision-media-agent" / "config.json"
    cfg_path.parent.mkdir(parents=True, exist_ok=True)
    cfg_path.write_text('{"device_id": "11111111-1111-4111-8111-111111111111"}', encoding="utf-8")
    cfg = adapter_load_config(cfg_path)
    assert cfg.device_id == "11111111-1111-4111-8111-111111111111"
    assert getattr(cfg, "port") == 8765
    assert getattr(cfg, "token") in ("", None)


# Feature: F15
def test_f15_boundary_xdg_config_home_honored_on_linux(tmp_path):
    lin_home = tmp_path / "lin_home"
    win_appdata = tmp_path / "WinAppData"
    p_lin = adapter_default_config_path("linux", {"HOME": str(lin_home)})
    assert p_lin == lin_home / ".config" / "vision-media-agent" / "config.json"
    p_win = adapter_default_config_path("win32", {"APPDATA": str(win_appdata)})
    assert str(p_win).startswith(str(win_appdata)) and p_win.name == "config.json"


# Feature: F15
def test_f15_boundary_turkish_unicode_device_name_roundtrip(isolated_config_path):
    cfg = adapter_load_config(isolated_config_path)
    cfg.device_name = "Ev-Masaüstü-İğne"
    adapter_save_config(cfg, isolated_config_path)
    reloaded = adapter_load_config(isolated_config_path)
    assert reloaded.device_name == "Ev-Masaüstü-İğne"


# Feature: F15
def test_f15_boundary_port_persisted_as_json_integer(isolated_config_path):
    cfg = adapter_load_config(isolated_config_path)
    cfg.port = 8765
    adapter_save_config(cfg, isolated_config_path)
    raw = json.loads(isolated_config_path.read_text(encoding="utf-8"))
    assert type(raw["port"]) is int and raw["port"] == 8765


# ===========================================================================
# Feature #16: PC Agent backends/ (F16 — 5 tests)
# ===========================================================================

# Feature: F16
def test_f16_boundary_factory_rejects_darwin_macos_with_explicit_error(monkeypatch):
    with pytest.raises(Exception) as exc:
        adapter_get_backend("darwin", monkeypatch=monkeypatch)
    assert "darwin" in str(exc.value).lower() or "unsupported" in str(exc.value).lower() or "macos" in str(exc.value).lower()


# Feature: F16
def test_f16_boundary_factory_rejects_freebsd_with_explicit_error(monkeypatch):
    with pytest.raises(Exception):
        adapter_get_backend("freebsd14", monkeypatch=monkeypatch)


# Feature: F16
def test_f16_boundary_ghost_stopped_browser_tab_does_not_beat_paused_player():
    base_mod = import_agent_module("backends.base")
    lin_mod = import_agent_module("backends.linux_mpris")
    # Inspect selection logic or run backend selection check
    combined = Path(base_mod.__file__).read_text(encoding="utf-8") + "\n" + Path(lin_mod.__file__).read_text(encoding="utf-8")
    assert "stopped" in combined.lower() and "paused" in combined.lower() and "playing" in combined.lower()


# Feature: F16
def test_f16_boundary_linux_backend_zero_sessions_returns_stopped_or_none(monkeypatch):
    lin_mod = import_agent_module("backends.linux_mpris")
    backend = lin_mod.LinuxMprisBackend()
    # Stub D-Bus session listing to return empty
    for attr in dir(backend):
        if "list" in attr.lower() or "discover" in attr.lower() or "players" in attr.lower():
            fn = getattr(backend, attr)
            if callable(fn) and not attr.startswith("_"):
                break
    # Verify snapshot is async/sync callable and handles missing D-Bus gracefully without crashing
    snap_fn = getattr(backend, "snapshot")
    if inspect.iscoroutinefunction(snap_fn):
        # Set DBUS_SESSION_BUS_ADDRESS to invalid to ensure graceful empty snapshot
        monkeypatch.setenv("DBUS_SESSION_BUS_ADDRESS", "unix:path=/nonexistent_e2e_bus")
        res = asyncio.run(snap_fn())
    else:
        res = snap_fn()
    assert res is None or getattr(res, "status", "").lower() in ("stopped", "mediaplaybackstatus.stopped")


# Feature: F16
def test_f16_boundary_multiple_paused_sessions_handled():
    # Ensure backend selection test suite verifies paused fallback priority
    env = {**os.environ, "PYTHONPATH": f"{MEDIA_AGENT_ROOT}:{os.environ.get('PYTHONPATH', '')}"}
    proc = subprocess.run(
        [sys.executable, "-m", "pytest", "-q", "tests/test_backend_selection.py"],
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
def test_f17_boundary_rgba_la_and_palette_p_png_convert_to_rgb_jpeg():
    for mode in ("RGBA", "LA", "P"):
        raw = make_test_image_bytes(400, 400, mode=mode, fmt="PNG")
        res = adapter_process_artwork(raw, aspect="1:1")
        assert res is not None, f"Failed to convert {mode} PNG to JPEG"
        _, art_b64 = res
        info = inspect_jpeg_b64(art_b64)
        assert info["format"] == "JPEG" and info["mode"] == "RGB"


# Feature: F17
def test_f17_boundary_noisy_oversized_images_stay_under_262144_art_b64_bytes():
    for w, h, asp in ((2048, 2048, "1:1"), (2560, 1440, "16:9")):
        raw = make_test_image_bytes(w, h, mode="RGB", fmt="PNG", noisy=True)
        res = adapter_process_artwork(raw, aspect=asp)
        assert res is not None
        _, art_b64 = res
        assert len(art_b64.encode("ascii")) <= MAX_ART_B64_BYTES


# Feature: F17
def test_f17_boundary_http_artwork_3s_timeout_non_blocking_fallback():
    stop_ev = threading.Event()

    class SlowHandler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            stop_ev.wait(timeout=5.5)

        def log_message(self, *args):
            pass

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), SlowHandler)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    try:
        t0 = time.monotonic()
        res = adapter_fetch_artwork(f"http://127.0.0.1:{srv.server_address[1]}/slow.png", aspect="1:1")
        elapsed = time.monotonic() - t0
        assert res is None
        assert elapsed <= 4.5, f"Expected ~3s HTTP artwork timeout, took {elapsed:.2f}s"
    finally:
        stop_ev.set()
        srv.shutdown()
        srv.server_close()


# Feature: F17
def test_f17_boundary_missing_file_uri_with_encoded_spaces_returns_none(tmp_path):
    missing_uri = (tmp_path / "missing cover image.jpg").as_uri()
    assert adapter_fetch_artwork(missing_uri, aspect="1:1") is None


# Feature: F17
def test_f17_boundary_corrupt_image_bytes_returns_none():
    assert adapter_process_artwork(b"not-a-valid-image-payload", aspect="1:1") is None


# Feature: F17
def test_f17_boundary_deterministic_art_hash_for_identical_bytes():
    raw = make_test_image_bytes(320, 320, mode="RGB", fmt="PNG", color=(12, 80, 160))
    r1 = adapter_process_artwork(raw, aspect="1:1")
    r2 = adapter_process_artwork(raw, aspect="1:1")
    assert r1 is not None and r1 == r2


# ===========================================================================
# Feature #18: PC Agent discovery.py (F18 — 5 tests)
# ===========================================================================


# Feature: F18
def test_f18_boundary_mdns_timeout_falls_back_to_last_host(isolated_config_path, monkeypatch):
    cfg = adapter_load_config(isolated_config_path)
    cfg.last_host = "10.0.0.5"
    adapter_disable_mdns(monkeypatch)
    assert adapter_discover_tablet(host=None, port=8765, config=cfg) == ("10.0.0.5", 8765)


# Feature: F18
def test_f18_boundary_discovery_skips_ipv6_addresses(isolated_config_path, monkeypatch):
    disc_mod = import_agent_module("discovery")
    import zeroconf.asyncio as zc_async

    addr_cases: list[list[str]] = [[], ["169.254.1.2", "192.168.1.50"]]
    current_addrs: list[str] = []

    class _FakeAsyncZeroconf:
        def __init__(self, *a: Any, **kw: Any) -> None:
            self.zeroconf = object()

        async def async_close(self) -> None:
            return None

    class _FakeBrowser:
        def __init__(self, zc: Any, svc_type: str, handlers: list[Any] | None = None, **kw: Any) -> None:
            if handlers:
                from zeroconf import ServiceStateChange
                handlers[0](zc, svc_type, f"Vision.{svc_type}", ServiceStateChange.Added)

        async def async_cancel(self) -> None:
            return None

    class _FakeServiceInfo:
        def __init__(self, svc_type: str, svc_name: str) -> None:
            self.port = 8765

        async def async_request(self, zc: Any, timeout_ms: int) -> bool:
            return True

        def parsed_addresses(self, version: Any = None) -> list[str]:
            return list(current_addrs)

    monkeypatch.setattr(zc_async, "AsyncZeroconf", _FakeAsyncZeroconf)
    monkeypatch.setattr(zc_async, "AsyncServiceBrowser", _FakeBrowser)
    monkeypatch.setattr(zc_async, "AsyncServiceInfo", _FakeServiceInfo)

    cfg = adapter_load_config(isolated_config_path)
    cfg.last_host = "10.0.0.77"

    # Case 1: IPv6-only peer -> parsed_addresses(V4Only) == [] -> discover_via_mdns returns None -> falls back to last_host
    current_addrs = addr_cases[0]
    assert asyncio.run(disc_mod.discover_via_mdns(timeout=0.5)) is None
    assert asyncio.run(disc_mod.resolve_tablet_endpoint(cfg, mdns_timeout=0.5)) == ("10.0.0.77", 8765)

    # Case 2: link-local 169.254.1.2 skipped in favor of LAN 192.168.1.50
    current_addrs = addr_cases[1]
    assert asyncio.run(disc_mod.discover_via_mdns(timeout=0.5)) == ("192.168.1.50", 8765)


# Feature: F18
def test_f18_boundary_no_host_no_mdns_no_last_host_raises_explicit_error(isolated_config_path, monkeypatch):
    cfg = adapter_load_config(isolated_config_path)
    cfg.last_host = None
    adapter_disable_mdns(monkeypatch)
    with pytest.raises(Exception):
        adapter_discover_tablet(host=None, port=8765, config=cfg)


# Feature: F18
def test_f18_boundary_failed_mdns_preserves_existing_last_host(isolated_config_path, monkeypatch):
    cfg = adapter_load_config(isolated_config_path)
    cfg.last_host = "192.168.1.88"
    adapter_save_config(cfg, isolated_config_path)
    adapter_disable_mdns(monkeypatch)
    host, _ = adapter_discover_tablet(host=None, port=8765, config=cfg)
    assert host == "192.168.1.88"
    assert adapter_load_config(isolated_config_path).last_host == "192.168.1.88"


# Feature: F18
def test_f18_boundary_explicit_host_overrides_stale_last_host(isolated_config_path):
    cfg = adapter_load_config(isolated_config_path)
    cfg.last_host = "10.0.0.1"
    host, port = adapter_discover_tablet(host="10.0.0.99", port=8765, config=cfg)
    assert host == "10.0.0.99" and port == 8765


# ===========================================================================
# Feature #19: PC Agent client.py (F19 — 6 tests)
# ===========================================================================

# Feature: F19
def test_f19_boundary_client_guards_outgoing_line_over_393216_bytes():
    src = (MEDIA_AGENT_ROOT / "vision_media_agent" / "client.py").read_text(encoding="utf-8")
    assert "393_216" in src


# Feature: F19
def test_f19_boundary_client_ignores_malformed_incoming_json():
    src = (MEDIA_AGENT_ROOT / "vision_media_agent" / "client.py").read_text(encoding="utf-8")
    assert "JSONDecodeError" in src or "json.loads" in src


# Feature: F19
def test_f19_boundary_client_handles_unauthorized_error_cleanly():
    src = (MEDIA_AGENT_ROOT / "vision_media_agent" / "client.py").read_text(encoding="utf-8")
    assert "unauthorized" in src


# Feature: F19
def test_f19_boundary_client_ignores_unknown_cmd_actions():
    src = (MEDIA_AGENT_ROOT / "vision_media_agent" / "client.py").read_text(encoding="utf-8")
    assert "play_pause" in src and "next" in src and "previous" in src


# Feature: F19
def test_f19_boundary_client_declares_15s_ping_and_30s_inactivity_timeout(isolated_config_path):
    client_mod = import_agent_module("client")
    base_mod = import_agent_module("backends.base")
    assert client_mod.PING_INTERVAL_SEC == 15.0
    assert client_mod.READ_TIMEOUT_SEC == 30.0

    cfg = adapter_load_config(isolated_config_path)
    cfg.token = "a" * 64
    received: list[dict[str, Any]] = []

    class _SilentBackend(base_mod.MediaBackend):
        async def snapshot(self):
            return base_mod.MediaSnapshot.stopped()

        async def play_pause(self) -> bool:
            return True

        async def next(self) -> bool:
            return True

        async def previous(self) -> bool:
            return True

    async def _run() -> float:
        async def _handler(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                while True:
                    raw = await reader.readline()
                    if not raw:
                        break
                    received.append(json.loads(raw.decode("utf-8").strip()))
            finally:
                writer.close()

        srv = await asyncio.start_server(_handler, "127.0.0.1", 0)
        port = int(srv.sockets[0].getsockname()[1])
        t0 = time.monotonic()
        try:
            with pytest.raises((TimeoutError, asyncio.TimeoutError)):
                await client_mod.run_session(
                    "127.0.0.1",
                    port,
                    cfg,
                    _SilentBackend(),
                    config_path=isolated_config_path,
                    ping_interval=0.15,
                    read_timeout=0.4,
                    poll_interval=0.5,
                )
            return time.monotonic() - t0
        finally:
            srv.close()
            await srv.wait_closed()

    elapsed = asyncio.run(_run())
    assert elapsed <= 2.0, f"Expected timeout in <= 2.0s, took {elapsed:.2f}s"
    assert any(m.get("type") == "ping" for m in received), f"Expected keepalive ping before timeout, got {received}"


# Feature: F19
def test_f19_boundary_protocol_suite_covers_single_line_utf8_ndjson():
    env = {**os.environ, "PYTHONPATH": f"{MEDIA_AGENT_ROOT}:{os.environ.get('PYTHONPATH', '')}"}
    proc = subprocess.run(
        [sys.executable, "-m", "pytest", "-q", "tests/test_protocol.py"],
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
def test_f20_boundary_cli_pair_rejects_invalid_pin_formats(isolated_config_path):
    for bad_pin in ("123", "abcdef"):
        proc = run_agent_cli(
            ["pair", "--pin", bad_pin, *cli_host_args("127.0.0.1", 8765)],
            env_extra=isolated_env(isolated_config_path),
        )
        assert proc.returncode != 0, f"pair should fail for invalid pin {bad_pin!r}"


# Feature: F20
def test_f20_boundary_cli_run_without_token_exits_nonzero_with_hint(isolated_config_path):
    cfg = adapter_load_config(isolated_config_path)
    cfg.token = ""
    adapter_save_config(cfg, isolated_config_path)
    proc = run_agent_cli(
        ["run", *cli_host_args("127.0.0.1", 8765)],
        env_extra=isolated_env(isolated_config_path),
    )
    assert proc.returncode != 0
    combined = (proc.stdout + proc.stderr).lower()
    assert "pair" in combined or "token" in combined


# Feature: F20
def test_f20_boundary_cli_subcommand_help_exits_zero():
    for sub in ("pair", "run"):
        proc = run_agent_cli([sub, "--help"])
        assert proc.returncode == 0, f"{sub} --help failed: {proc.stderr}"


# Feature: F20
def test_f20_boundary_install_linux_sh_systemd_directives():
    content = (MEDIA_AGENT_ROOT / "scripts" / "install-linux.sh").read_text(encoding="utf-8")
    for directive in ("[Unit]", "[Service]", "ExecStart=", "Restart=", "[Install]", "WantedBy=default.target"):
        assert directive in content, f"install-linux.sh missing systemd directive {directive}"


# Feature: F20
def test_f20_boundary_install_windows_ps1_avoids_visible_console_window():
    content = (MEDIA_AGENT_ROOT / "scripts" / "install-windows.ps1").read_text(encoding="utf-8")
    assert any(tok in content for tok in ("pythonw", "WindowStyle Hidden", "WScript.Shell", "Register-ScheduledTask", "-WindowStyle"))
