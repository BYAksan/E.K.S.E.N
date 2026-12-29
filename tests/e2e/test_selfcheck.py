"""Harness self-check suite (@pytest.mark.selfcheck).

Validates the E2E test harness itself without mocking or fabricating M1-M3 results.
"""

from __future__ import annotations

import ast
import base64
import hashlib
import json
import os
import py_compile
import re
import shutil
import socket
import subprocess
import sys
from collections import Counter
from pathlib import Path

import pytest

from helpers import (
    ALL_FEATURE_IDS,
    ANDROID_HOME,
    ANDROID_ROOT,
    E2E_DIR,
    JAVA_HOME,
    MAX_ART_B64_BYTES,
    MAX_LINE_BYTES,
    ReferenceTabletServer,
    compile_jvm_bridge,
    find_jvm_bridge_classpath,
    inspect_jpeg_b64,
    make_test_image_bytes,
)

pytestmark = pytest.mark.selfcheck


def test_selfcheck_all_e2e_python_files_compile_cleanly():
    py_files = sorted(E2E_DIR.glob("*.py"))
    assert len(py_files) >= 6
    for pf in py_files:
        py_compile.compile(str(pf), doraise=True)


def test_selfcheck_no_facade_assert_true_placeholders():
    for fname in ("tier1_features.py", "tier2_boundaries.py", "tier3_pairwise.py", "tier4_scenarios.py"):
        src = (E2E_DIR / fname).read_text(encoding="utf-8")
        tree = ast.parse(src, filename=fname)
        for node in ast.walk(tree):
            if isinstance(node, ast.Assert):
                has_runtime_ref = any(
                    isinstance(ch, (ast.Name, ast.Call, ast.Attribute, ast.Subscript))
                    for ch in ast.walk(node.test)
                )
                if not has_runtime_ref:
                    pytest.fail(
                        f"Forbidden pure-literal/constant assert found in {fname}:{node.lineno}"
                    )

            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)) and node.name.startswith("test_"):
                arg_names = [
                    a.arg
                    for a in (
                        list(node.args.posonlyargs)
                        + list(node.args.args)
                        + list(node.args.kwonlyargs)
                    )
                ]
                loaded_names = {
                    ch.id
                    for stmt in node.body
                    for ch in ast.walk(stmt)
                    if isinstance(ch, ast.Name) and isinstance(ch.ctx, ast.Load)
                }
                unused = [a for a in arg_names if a not in loaded_names]
                if unused:
                    pytest.fail(
                        f"Unused test parameter(s) {unused} in {fname}:{node.lineno} ({node.name})"
                    )

                for stmt in ast.walk(node):
                    if (
                        isinstance(stmt, ast.If)
                        and isinstance(stmt.test, ast.Name)
                        and stmt.test.id == "resp"
                        and not stmt.orelse
                        and any(isinstance(b, ast.Assert) for s in stmt.body for b in ast.walk(s))
                    ):
                        pytest.fail(
                            f"Forbidden silent 'if resp:' error-check bypass in {fname}:{stmt.lineno} ({node.name})"
                        )


def test_selfcheck_tier_test_counts_meet_minimum_thresholds():
    counts: dict[str, int] = {}
    for tier in ("tier1", "tier2", "tier3", "tier4"):
        proc = subprocess.run(
            [sys.executable, "-m", "pytest", "-c", str(E2E_DIR / "pyproject.toml"), "--collect-only", "-q", "-m", tier],
            cwd=str(E2E_DIR),
            capture_output=True,
            text=True,
            timeout=30,
        )
        assert proc.returncode == 0, f"Collection failed for {tier}:\n{proc.stdout}\n{proc.stderr}"
        m = re.search(r"(\d+)(?:/\d+)?\s+tests?\s+collected", proc.stdout)
        assert m, f"Could not parse collected count for {tier}:\n{proc.stdout}"
        counts[tier] = int(m.group(1))

    assert counts["tier1"] >= 100, f"tier1 count {counts['tier1']} < 100"
    assert counts["tier2"] >= 100, f"tier2 count {counts['tier2']} < 100"
    assert counts["tier3"] >= 20, f"tier3 count {counts['tier3']} < 20"
    assert counts["tier4"] >= 10, f"tier4 count {counts['tier4']} < 10"
    total = sum(counts.values())
    assert total >= 225, f"Total Tiers 1-4 test count {total} < 225 (counts={counts})"


def test_selfcheck_all_20_features_have_at_least_5_tests_in_tier1_and_tier2():
    pat = re.compile(r"#\s*Feature:\s*(F\d{2})\s*\ndef\s+(test_[a-zA-Z0-9_]+)\s*\(")
    for fname in ("tier1_features.py", "tier2_boundaries.py"):
        text = (E2E_DIR / fname).read_text(encoding="utf-8")
        found = Counter(m.group(1) for m in pat.finditer(text))
        for fid in ALL_FEATURE_IDS:
            assert found[fid] >= 5, f"{fname} has only {found[fid]} tests for {fid} (need >= 5)"


def test_selfcheck_reference_tablet_server_ndjson_roundtrip(ref_server):
    pin = ref_server.active_pin
    assert re.fullmatch(r"[0-9]{6}", pin)

    with socket.create_connection(("127.0.0.1", ref_server.port), timeout=5.0) as s:
        s.settimeout(5.0)
        s.sendall((json.dumps({"type": "pair", "pin": pin, "device_id": "sc-1", "device_name": "SelfCheck"}) + "\n").encode())
        paired = json.loads(s.recv(4096).decode("utf-8").strip())
        assert paired["type"] == "paired" and len(paired["token"]) == 64

    # Replay PIN must be rejected (single-use)
    with socket.create_connection(("127.0.0.1", ref_server.port), timeout=5.0) as s_rep:
        s_rep.settimeout(5.0)
        s_rep.sendall((json.dumps({"type": "pair", "pin": pin, "device_id": "sc-2", "device_name": "Replay"}) + "\n").encode())
        err = json.loads(s_rep.recv(4096).decode("utf-8").strip())
        assert err == {"type": "error", "reason": "invalid_pin"}

    # Auth + State + Cmd + Ping/Pong
    with socket.create_connection(("127.0.0.1", ref_server.port), timeout=5.0) as s2:
        s2.settimeout(5.0)
        s2.sendall((json.dumps({"type": "auth", "device_id": "sc-1", "device_name": "SelfCheck", "token": paired["token"]}) + "\n").encode())
        s2.sendall(b'{"type":"ping"}\n')
        pong = json.loads(s2.recv(4096).decode("utf-8").strip())
        assert pong == {"type": "pong"}

        s2.sendall((json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "SelfCheck Song", "artist": "Tester", "art_hash": "",
        }) + "\n").encode())
        st = ref_server.wait_for_state(lambda active, count: count == 1 and (active or {}).get("title") == "SelfCheck Song")
        assert st["app"] == "Spotify"

        assert ref_server.send_cmd_to_active("play_pause") is True
        cmd = json.loads(s2.recv(4096).decode("utf-8").strip())
        assert cmd == {"type": "cmd", "action": "play_pause"}


def test_selfcheck_reference_tablet_server_enforces_line_and_art_caps(ref_server):
    with socket.create_connection(("127.0.0.1", ref_server.port), timeout=5.0) as s:
        s.sendall((json.dumps({"type": "pair", "pin": ref_server.active_pin, "device_id": "sc-cap", "device_name": "Cap"}) + "\n").encode())
        tok = json.loads(s.recv(4096).decode("utf-8").strip())["token"]

    with socket.create_connection(("127.0.0.1", ref_server.port), timeout=5.0) as s:
        s.sendall((json.dumps({"type": "auth", "device_id": "sc-cap", "device_name": "Cap", "token": tok}) + "\n").encode())
        over_art = json.dumps({
            "type": "state", "status": "playing", "media_kind": "music", "aspect": "1:1",
            "app": "Spotify", "title": "X", "artist": "Y", "art_hash": "h",
            "art_b64": "A" * (MAX_ART_B64_BYTES + 1),
        }).encode() + b"\n"
        assert len(over_art) <= MAX_LINE_BYTES
        s.sendall(over_art)
        assert s.recv(1024) == b""
        assert "art_b64_too_large" in ref_server.rejected_events

    with socket.create_connection(("127.0.0.1", ref_server.port), timeout=5.0) as s:
        s.sendall((json.dumps({"type": "auth", "device_id": "sc-cap", "device_name": "Cap", "token": tok}) + "\n").encode())
        over_line = b'{"type":"state","title":"' + (b"Z" * MAX_LINE_BYTES) + b'"}\n'
        assert len(over_line.rstrip(b"\n")) > MAX_LINE_BYTES
        s.sendall(over_line)
        assert s.recv(1024) == b""
        assert any(ev.startswith("line_too_large:") for ev in ref_server.rejected_events)


def test_selfcheck_pillow_image_helpers():
    for mode in ("RGB", "RGBA", "LA", "P"):
        raw = make_test_image_bytes(120, 120, mode=mode, fmt="JPEG" if mode == "RGB" else "PNG")
        assert len(raw) > 50
    jpg = make_test_image_bytes(360, 360, mode="RGB", fmt="JPEG")
    b64 = base64.b64encode(jpg).decode("ascii")
    info = inspect_jpeg_b64(b64)
    assert info["width"] == 360 and info["height"] == 360 and info["format"] == "JPEG"
    assert info["sha256"] == hashlib.sha256(jpg).hexdigest()


def test_selfcheck_jvm_bridge_compiles_with_javac(tmp_path):
    javac = JAVA_HOME / "bin" / "javac"
    android_jar = ANDROID_HOME / "platforms" / "android-34" / "android.jar"
    if not javac.is_file() or not android_jar.is_file():
        pytest.skip("JDK 17 or Android SDK android-34 not installed in environment")
    out_dir = compile_jvm_bridge(tmp_path / "bridge_out")
    assert (out_dir / "android" / "content" / "Context.class").is_file()
    assert (out_dir / "android" / "util" / "Log.class").is_file()
    assert (out_dir / "com" / "vision" / "kiosk" / "e2ebridge" / "MediaBridgeRunner.class").is_file()


def test_selfcheck_jvm_bridge_probe_runs(tmp_path):
    java_bin = JAVA_HOME / "bin" / "java"
    javac = JAVA_HOME / "bin" / "javac"
    android_jar = ANDROID_HOME / "platforms" / "android-34" / "android.jar"
    if not java_bin.is_file() or not javac.is_file() or not android_jar.is_file():
        pytest.skip("JDK 17 or Android SDK android-34 not installed in environment")
    out_dir = compile_jvm_bridge(tmp_path / "bridge_out")
    cp_entries = [str(out_dir)] + [str(p) for p in find_jvm_bridge_classpath(require_android_classes=False)]
    proc = subprocess.run(
        [
            str(java_bin),
            "-cp",
            os.pathsep.join(cp_entries),
            "com.vision.kiosk.e2ebridge.MediaBridgeRunner",
            "--mode",
            "probe",
        ],
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert proc.returncode == 0, f"--mode probe failed (rc={proc.returncode}):\n{proc.stdout}\n{proc.stderr}"
    payload = json.loads(proc.stdout.strip())
    assert payload.get("context_ok") is True
    assert payload.get("prefs_stub_ok") is True
    kotlin_classes = ANDROID_ROOT / "app" / "build" / "tmp" / "kotlin-classes" / "debug"
    if kotlin_classes.is_dir():
        assert payload.get("bridge_instantiation_ok") is True, f"M1 runtime bridge instantiation failed: {payload}"


def test_selfcheck_reference_tablet_server_inactivity_timeout():
    with ReferenceTabletServer(inactivity_timeout=0.4) as srv:
        with socket.create_connection(("127.0.0.1", srv.port), timeout=3.0) as sock:
            sock.settimeout(2.0)
            data = sock.recv(1024)
            assert data == b""
            assert "inactivity_timeout" in srv.rejected_events


def test_selfcheck_run_e2e_sh_executable_and_valid_bash():
    runner = E2E_DIR / "run_e2e.sh"
    assert runner.is_file()
    assert runner.stat().st_mode & 0o111, "run_e2e.sh must be executable"
    proc = subprocess.run(["bash", "-n", str(runner)], capture_output=True, text=True, timeout=10)
    assert proc.returncode == 0, f"run_e2e.sh syntax error: {proc.stderr}"


def test_selfcheck_run_e2e_sh_cli_validation():
    runner = E2E_DIR / "run_e2e.sh"
    proc_ok = subprocess.run(
        [str(runner), "--tier=1", "--", "--collect-only", "-q"],
        cwd=str(E2E_DIR.parent.parent),
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert proc_ok.returncode == 0, f"--tier=1 failed:\n{proc_ok.stdout}\n{proc_ok.stderr}"
    assert "105" in proc_ok.stdout, f"Expected 105 collected tier1 tests, got:\n{proc_ok.stdout}"

    for bad_arg in ("--unknown-flag", "tier5"):
        proc_bad = subprocess.run(
            [str(runner), bad_arg],
            cwd=str(E2E_DIR.parent.parent),
            capture_output=True,
            text=True,
            timeout=15,
        )
        assert proc_bad.returncode == 2, f"Expected exit 2 for {bad_arg}, got {proc_bad.returncode}"
