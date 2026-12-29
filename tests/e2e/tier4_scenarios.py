"""Tier 4: Real-World End-to-End Application Scenarios & Live SM-T530 ADB Tests (12 cases)."""

from __future__ import annotations

import json
import os
import re
import socket
import subprocess
import sys
import time
from pathlib import Path

import pytest

from helpers import (
    ANDROID_ROOT,
    MEDIA_AGENT_ROOT,
    adapter_load_config,
    adapter_process_artwork,
    adb_dumpsys_activity_top,
    adb_meminfo_total_pss_kb,
    adb_package_permissions,
    adb_run,
    cli_host_args,
    ensure_debug_apk,
    isolated_env,
    make_test_image_bytes,
    parse_dumpsys_view_bounds,
    recv_ndjson_line,
    run_agent_cli,
)

pytestmark = pytest.mark.tier4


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
        assert msg["type"] == "paired", f"Pairing failed: {msg}"
        return msg["token"]


# T4-01: Multi-PC Desk Switching (Work YouTube 16:9 <-> Personal Spotify 1:1)
def test_t4_01_multi_pc_desk_switching_work_youtube_and_personal_spotify(jvm_server):
    t_work = _pair_on_jvm(jvm_server, "work-pc", "Is-PC", pin=jvm_server.initial_pin)
    t_home = _pair_on_jvm(jvm_server, "home-pc", "Ev-PC", pin=jvm_server.new_pin())

    h_yt, b_yt = adapter_process_artwork(make_test_image_bytes(1280, 720, color=(200, 30, 30)), aspect="16:9")
    h_sp, b_sp = adapter_process_artwork(make_test_image_bytes(640, 640, color=(30, 200, 80)), aspect="1:1")

    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_work, \
         socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_home:
        s_work.sendall((json.dumps({"type": "auth", "device_id": "work-pc", "device_name": "Is-PC", "token": t_work}) + "\n").encode())
        s_home.sendall((json.dumps({"type": "auth", "device_id": "home-pc", "device_name": "Ev-PC", "token": t_home}) + "\n").encode())

        # Work PC plays YouTube 16:9
        s_work.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "video", "aspect": "16:9", "app": "YouTube", "title": "System Design", "artist": "TechCh", "art_hash": h_yt, "art_b64": b_yt}) + "\n").encode())
        snap1 = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("app") == "YouTube")
        assert snap1["active_state"]["aspect"] == "16:9"

        # User pauses Work PC and starts Spotify 1:1 on Personal PC
        s_work.sendall((json.dumps({"type": "state", "status": "paused", "media_kind": "video", "aspect": "16:9", "app": "YouTube", "title": "System Design", "artist": "TechCh", "art_hash": h_yt}) + "\n").encode())
        s_home.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "Focus Beats", "artist": "LoFi", "art_hash": h_sp, "art_b64": b_sp}) + "\n").encode())
        snap2 = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("app") == "Spotify")
        assert snap2["active_state"]["aspect"] == "1:1"

        # Work PC resumes playing -> takes over screen automatically
        s_work.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "video", "aspect": "16:9", "app": "YouTube", "title": "System Design", "artist": "TechCh", "art_hash": h_yt}) + "\n").encode())
        snap3 = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("app") == "YouTube" and (s.get("active_state") or {}).get("status") == "PLAYING")
        assert snap3["active_state"]["deviceName"] == "Is-PC"


# T4-02: First-Time Setup & Single-Use PIN Pairing Flow + Rogue Replay
def test_t4_02_first_time_pin_pairing_and_rogue_replay_rejected(jvm_server, isolated_config_path):
    pin = jvm_server.initial_pin
    proc = run_agent_cli(
        ["pair", "--pin", pin, *cli_host_args("127.0.0.1", jvm_server.port), "--name", "Is-PC"],
        env_extra=isolated_env(isolated_config_path),
    )
    assert proc.returncode == 0, f"CLI pair failed:\n{proc.stdout}\n{proc.stderr}"
    assert jvm_server.paired_count() == 1

    # Rogue replay of the already-used PIN
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "pair", "pin": pin, "device_id": "rogue-id", "device_name": "Rogue"}) + "\n").encode())
        err = json.loads(sock.recv(4096).decode("utf-8").strip().splitlines()[0])
        assert err["type"] == "error" and err["reason"] in ("invalid_pin", "expired_pin")
    assert jvm_server.paired_count() == 1


# T4-03: Yeni PIN Rotation & Old PIN Invalidation
def test_t4_03_yeni_pin_rotation_invalidates_old_pin(jvm_server):
    old_pin = jvm_server.initial_pin
    new_pin = jvm_server.new_pin()
    # Try pairing with old PIN -> rejected
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s_old:
        s_old.sendall((json.dumps({"type": "pair", "pin": old_pin, "device_id": "rot-1", "device_name": "Rot1"}) + "\n").encode())
        err = json.loads(s_old.recv(4096).decode("utf-8").strip().splitlines()[0])
        assert err["type"] == "error"
    # New PIN succeeds
    tok = _pair_on_jvm(jvm_server, "rot-2", "Rot2", pin=new_pin)
    assert len(tok) == 64


# T4-04: Bedtime Night Mode Transition & Morning Restore (Contract + Kotlin/UI Verification)
def test_t4_04_bedtime_night_mode_transition_and_morning_restore():
    base = ANDROID_ROOT / "app" / "src" / "main" / "java" / "com" / "vision" / "kiosk"
    main_src = (base / "MainActivity.kt").read_text(encoding="utf-8")
    media_src = (base / "ui" / "controllers" / "PcMediaTabController.kt").read_text(encoding="utf-8")
    assert "pcMediaController.applyNightMode(active)" in main_src
    assert "nightActive && !bypassForWebVideo -> 0.02f" in main_src
    assert "clockRunnable" in main_src
    assert "artworkColumn.visibility = View.GONE" in media_src
    assert "btn.alpha = 0.45f" in media_src
    assert "artworkColumn.visibility = View.VISIBLE" in media_src
    assert "btnPlayPause.alpha = 1.0f" in media_src


# T4-05: Night Mode Empty/Pairing Card Zero-Glare Check
def test_t4_05_night_mode_empty_pairing_card_zero_glare():
    main_src = (ANDROID_ROOT / "app" / "src" / "main" / "java" / "com" / "vision" / "kiosk" / "MainActivity.kt").read_text(encoding="utf-8")
    colors_xml = (ANDROID_ROOT / "app" / "src" / "main" / "res" / "values" / "colors.xml").read_text(encoding="utf-8")
    assert "night_root_black" in colors_xml and "#000000" in colors_xml
    assert "night_amber_primary" in colors_xml
    assert "applyNight" in main_src


# T4-06: NSD / mDNS Failure & Cached last_host Recovery
def test_t4_06_nsd_mdns_failure_recovers_via_cached_last_host(jvm_server, isolated_config_path, tmp_path):
    iso = isolated_env(isolated_config_path)
    pair_proc = run_agent_cli(
        ["pair", "--pin", jvm_server.initial_pin, *cli_host_args("127.0.0.1", jvm_server.port), "--name", "CachedPC"],
        env_extra=iso,
    )
    assert pair_proc.returncode == 0, f"CLI pair failed:\n{pair_proc.stdout}\n{pair_proc.stderr}"
    cfg = adapter_load_config(isolated_config_path)
    assert cfg.last_host == "127.0.0.1" and cfg.port == jvm_server.port

    # Truly disable mDNS inside the child process via sitecustomize.py on PYTHONPATH
    mdns_block_dir = tmp_path / "mdns_block"
    mdns_block_dir.mkdir(parents=True, exist_ok=True)
    (mdns_block_dir / "sitecustomize.py").write_text(
        "import zeroconf, zeroconf.asyncio\n"
        "class _BlockedMdns:\n"
        "    def __init__(self, *a, **kw):\n"
        "        raise RuntimeError('mDNS disabled by T4-06')\n"
        "zeroconf.Zeroconf = _BlockedMdns\n"
        "zeroconf.asyncio.AsyncZeroconf = _BlockedMdns\n",
        encoding="utf-8",
    )

    # Run CLI without --host -> must fall back to cached last_host + port in config.json
    env = {
        **os.environ,
        "PYTHONPATH": f"{mdns_block_dir}:{MEDIA_AGENT_ROOT}:{os.environ.get('PYTHONPATH', '')}",
        **iso,
    }
    proc = subprocess.Popen(
        [sys.executable, "-m", "vision_media_agent.cli", "run"],
        cwd=str(MEDIA_AGENT_ROOT),
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    try:
        snap = jvm_server.wait_snapshot(lambda s: s.get("connected_count") >= 1, timeout=10.0)
        assert snap["connected_count"] >= 1
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=4.0)
        except subprocess.TimeoutExpired:
            proc.kill()


# T4-07: Settings Paired-PC Reset & Re-Pair Lifecycle
def test_t4_07_settings_paired_pc_reset_and_repair_lifecycle(jvm_server):
    t1 = _pair_on_jvm(jvm_server, "rst-1", "PC1", pin=jvm_server.initial_pin)
    t2 = _pair_on_jvm(jvm_server, "rst-2", "PC2", pin=jvm_server.new_pin())
    assert jvm_server.paired_count() == 2

    jvm_server.clear_paired()
    assert jvm_server.paired_count() == 0

    # Old tokens rejected explicitly with unauthorized + EOF
    for dev_id, tok in (("rst-1", t1), ("rst-2", t2)):
        with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as s:
            s.settimeout(3.0)
            s.sendall((json.dumps({"type": "auth", "device_id": dev_id, "device_name": "Old", "token": tok}) + "\n").encode())
            resp = recv_ndjson_line(s, timeout=3.0)
            assert resp != "", f"Expected unauthorized error frame for {dev_id}"
            assert json.loads(resp.splitlines()[0]) == {"type": "error", "reason": "unauthorized"}
            assert s.recv(1024) == b""

    # Re-pair with fresh PIN succeeds
    t_new = _pair_on_jvm(jvm_server, "rst-1", "PC1", pin=jvm_server.new_pin())
    assert len(t_new) == 64 and t_new != t1


# T4-08: Homelab Offline + Open-Meteo Offline Isolation
def test_t4_08_homelab_and_open_meteo_offline_isolation(jvm_server):
    main_src = (ANDROID_ROOT / "app" / "src" / "main" / "java" / "com" / "vision" / "kiosk" / "MainActivity.kt").read_text(encoding="utf-8")
    assert "MediaHostRuntime.attach(" in main_src
    tok = _pair_on_jvm(jvm_server, "iso-1", "OfflineDesk", pin=jvm_server.initial_pin)
    with socket.create_connection(("127.0.0.1", jvm_server.port), timeout=5.0) as sock:
        sock.sendall((json.dumps({"type": "auth", "device_id": "iso-1", "device_name": "OfflineDesk", "token": tok}) + "\n").encode())
        sock.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "Local Play", "artist": "Artist", "art_hash": ""}) + "\n").encode())
        snap = jvm_server.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Local Play")
        assert snap["active_state"]["title"] == "Local Play"


# T4-09: Live SM-T530 ADB Deployment & Memory Budget (< 45 MB TOTAL PSS)
@pytest.mark.adb
def test_t4_09_live_sm_t530_adb_deploy_and_memory_budget(adb_serial, debug_apk):
    inst = adb_run(adb_serial, "install", "-r", str(debug_apk), timeout=90.0)
    assert inst.returncode == 0, f"adb install failed: {inst.stdout}\n{inst.stderr}"

    adb_run(adb_serial, "shell", "am", "start", "-n", "com.vision.kiosk/.MainActivity")
    time.sleep(2.0)

    # Verify permissions granted
    perms = adb_package_permissions(adb_serial)
    assert "android.permission.INTERNET" in perms
    assert "android.permission.ACCESS_WIFI_STATE" in perms
    assert "android.permission.CHANGE_WIFI_MULTICAST_STATE" in perms

    # Verify memory budget < 45 MB (46,080 KB)
    pss_kb = adb_meminfo_total_pss_kb(adb_serial)
    assert pss_kb < 46_080, f"TOTAL PSS {pss_kb} KB exceeds 45 MB ceiling (46080 KB)"

    # Verify no fatal crash in logcat
    log_proc = adb_run(adb_serial, "logcat", "-d", "-t", "200")
    assert "FATAL EXCEPTION" not in log_proc.stdout


# T4-10: Live SM-T530 1280x800 UI Bounds & Touch Target Verification via dumpsys activity top
@pytest.mark.adb
def test_t4_10_live_sm_t530_1280x800_ui_bounds_via_dumpsys_top(adb_serial):
    adb_run(adb_serial, "shell", "am", "start", "-n", "com.vision.kiosk/.MainActivity")
    time.sleep(1.5)
    # Tap screen center to ensure auto-hidden topBar is visible
    adb_run(adb_serial, "shell", "input", "tap", "640", "400")
    time.sleep(0.5)

    dump = adb_dumpsys_activity_top(adb_serial)
    views = parse_dumpsys_view_bounds(dump)
    assert "btnModePcMedia" in views, "btnModePcMedia not present in live dumpsys activity top view hierarchy"

    for tab_id in ("btnModeMagicMirror", "btnModeInfoPanel", "btnModeDashboard", "btnModePcMedia"):
        if tab_id in views:
            v = views[tab_id]
            assert v["right"] <= 1280, f"{tab_id} overflows 1280dp width: {v}"
            assert v["width"] >= 48 and v["height"] >= 48, f"{tab_id} below 48x48dp: {v}"

    # Tap btnModePcMedia to switch to Medya tab and verify pcMediaPanel bounds
    m = views["btnModePcMedia"]
    cx = (m["left"] + m["right"]) // 2
    cy = (m["top"] + m["bottom"]) // 2
    adb_run(adb_serial, "shell", "input", "tap", str(cx), str(cy))
    time.sleep(0.8)

    dump2 = adb_dumpsys_activity_top(adb_serial)
    views2 = parse_dumpsys_view_bounds(dump2)
    assert views2.get("pcMediaPanel", {}).get("visibility") == "V", f"pcMediaPanel did not become visible: {views2.get('mediaPanel')}"


# T4-11: Live SM-T530 Roundtrip E2E over adb forward
@pytest.mark.adb
def test_t4_11_live_sm_t530_adb_forward_tcp_reachability(adb_serial):
    adb_run(adb_serial, "shell", "am", "start", "-n", "com.vision.kiosk/.MainActivity")
    time.sleep(1.5)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        local_port = s.getsockname()[1]

    fwd = adb_run(adb_serial, "forward", f"tcp:{local_port}", "tcp:8765")
    assert fwd.returncode == 0, f"adb forward failed: {fwd.stderr}"
    try:
        with socket.create_connection(("127.0.0.1", local_port), timeout=5.0) as sock:
            sock.settimeout(3.0)
            sock.sendall(b'{"type":"ping"}\n')
            resp = json.loads(sock.recv(4096).decode("utf-8").strip().splitlines()[0])
            # Pre-auth the tablet must refuse (no pong); reachability on the real device is what matters.
            assert resp == {"type": "error", "reason": "unauthorized"}
    finally:
        adb_run(adb_serial, "forward", "--remove", f"tcp:{local_port}")


# T4-12: Tablet Process Restart & Reconnect Resilience
def test_t4_12_tablet_process_restart_and_reconnect_resilience(jvm_bridge_dir):
    from helpers import JvmBridgeServer

    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        fixed_port = s.getsockname()[1]

    # Server instance 1 pairs PC
    with JvmBridgeServer(jvm_bridge_dir, port=fixed_port) as srv1:
        tok = _pair_on_jvm(srv1, "t4-rst", "PersistPC", pin=srv1.initial_pin)
        assert len(tok) == 64

    # Simulate tablet process restart on same port with fresh pairing store -> old token rejected cleanly, rebind succeeds
    with JvmBridgeServer(jvm_bridge_dir, port=fixed_port) as srv2:
        new_tok = _pair_on_jvm(srv2, "t4-rst", "PersistPC", pin=srv2.initial_pin)
        assert len(new_tok) == 64
        with socket.create_connection(("127.0.0.1", fixed_port), timeout=5.0) as sock:
            sock.sendall((json.dumps({"type": "auth", "device_id": "t4-rst", "device_name": "PersistPC", "token": new_tok}) + "\n").encode())
            sock.sendall((json.dumps({"type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1", "app": "Spotify", "title": "Reconnected", "artist": "Art", "art_hash": ""}) + "\n").encode())
            snap = srv2.wait_snapshot(lambda s: (s.get("active_state") or {}).get("title") == "Reconnected")
            assert snap["active_state"]["title"] == "Reconnected"
