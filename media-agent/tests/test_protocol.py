"""Tests for NDJSON protocol, pairing, delta artwork, keepalive, config, and discovery."""

from __future__ import annotations

import asyncio
import io
import json
import os
import stat
from pathlib import Path

import pytest
from PIL import Image

from tests.auth_helpers import accept_mutual_auth, sign_frame
from vision_media_agent.backends.base import MediaBackend, MediaSnapshot
from vision_media_agent.client import (
    MAX_ART_B64_BYTES,
    MAX_LINE_BYTES,
    PairingError,
    ProtocolError,
    ServerAuthError,
    build_state_payload,
    compute_server_auth_proof,
    decode_ndjson_line,
    encode_ndjson_line,
    pair_once,
    run_session,
)
from vision_media_agent.config import (
    DEFAULT_PORT,
    AgentConfig,
    default_config_path,
    load_config,
    save_config,
)
from vision_media_agent.discovery import DiscoveryError, parse_host_override, resolve_tablet_endpoint


def _png_bytes(color: tuple[int, int, int]) -> bytes:
    img = Image.new("RGB", (400, 400), color)
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


class _FakeControlBackend(MediaBackend):
    """Stateful test backend implementation used in loopback protocol tests."""

    def __init__(self, initial: MediaSnapshot) -> None:
        self.current = initial
        self.commands: list[str] = []

    async def snapshot(self) -> MediaSnapshot:
        return self.current

    async def play_pause(self) -> bool:
        self.commands.append("play_pause")
        return True

    async def next(self) -> bool:
        self.commands.append("next")
        return True

    async def previous(self) -> bool:
        self.commands.append("previous")
        return True


def test_config_paths_atomic_save_and_corrupt_recovery(tmp_path: Path) -> None:
    linux_path = default_config_path("linux")
    win_path = default_config_path("win32")
    assert linux_path.parts[-3:] == (".config", "vision-media-agent", "config.json")
    assert win_path.parts[-2:] == ("vision-media-agent", "config.json")

    cfg_path = tmp_path / "vision-media-agent" / "config.json"
    missing = load_config(cfg_path)
    assert missing.device_id
    assert missing.port == DEFAULT_PORT
    assert missing.token is None

    saved_cfg = AgentConfig(
        device_id="11111111-2222-4333-8444-555555555555",
        device_name="Test-PC",
        token="a" * 64,
        last_host="192.168.1.55",
        port=8765,
    )
    save_config(saved_cfg, cfg_path)
    loaded = load_config(cfg_path)
    assert loaded == saved_cfg
    if os.name == "posix":
        assert stat.S_IMODE(cfg_path.stat().st_mode) == 0o600

    cfg_path.write_text("{corrupt-json", encoding="utf-8")
    recovered = load_config(cfg_path)
    assert recovered.device_id
    assert recovered.port == DEFAULT_PORT


def test_discovery_precedence_host_mdns_last_host() -> None:
    cfg = AgentConfig(
        device_id="id-1",
        device_name="PC",
        token="t" * 64,
        last_host="192.168.1.99",
        port=8765,
    )
    mdns_calls = 0

    async def fake_mdns_found(_timeout: float) -> tuple[str, int]:
        nonlocal mdns_calls
        mdns_calls += 1
        return ("192.168.1.77", 8765)

    async def fake_mdns_none(_timeout: float) -> None:
        return None

    # 1. Explicit --host override always wins.
    host, port = asyncio.run(resolve_tablet_endpoint(cfg, host_override="10.0.0.5:9000", mdns_fn=fake_mdns_found))
    assert (host, port) == ("10.0.0.5", 9000)
    assert mdns_calls == 0

    # 2. Paired agent with saved last_host pins last_host and skips mDNS.
    host, port = asyncio.run(resolve_tablet_endpoint(cfg, host_override=None, mdns_fn=fake_mdns_found))
    assert (host, port) == ("192.168.1.99", 8765)
    assert mdns_calls == 0

    # 3. Paired agent without last_host falls back to mDNS.
    paired_no_host = AgentConfig(device_id="id-1b", device_name="PC", token="t" * 64, last_host=None, port=8765)
    host, port = asyncio.run(resolve_tablet_endpoint(paired_no_host, host_override=None, mdns_fn=fake_mdns_found))
    assert (host, port) == ("192.168.1.77", 8765)
    assert mdns_calls == 1

    # 4. Unpaired agent (initial pairing) or explicit prefer_mdns=True checks mDNS before last_host.
    unpaired = AgentConfig(device_id="id-1c", device_name="PC", token=None, last_host="192.168.1.99", port=8765)
    host, port = asyncio.run(resolve_tablet_endpoint(unpaired, host_override=None, mdns_fn=fake_mdns_found))
    assert (host, port) == ("192.168.1.77", 8765)
    host, port = asyncio.run(resolve_tablet_endpoint(cfg, host_override=None, mdns_fn=fake_mdns_found, prefer_mdns=True))
    assert (host, port) == ("192.168.1.77", 8765)

    # 5. If mDNS finds nothing, saved last_host is still used; without either, raise DiscoveryError.
    host, port = asyncio.run(resolve_tablet_endpoint(cfg, host_override=None, mdns_fn=fake_mdns_none))
    assert (host, port) == ("192.168.1.99", 8765)

    no_cache = AgentConfig(device_id="id-2", device_name="PC", last_host=None)
    with pytest.raises(DiscoveryError):
        asyncio.run(resolve_tablet_endpoint(no_cache, host_override=None, mdns_fn=fake_mdns_none))


def test_ndjson_line_and_art_caps() -> None:
    oversized_art = "A" * (MAX_ART_B64_BYTES + 1)
    with pytest.raises(ProtocolError):
        encode_ndjson_line({"type": "state", "art_b64": oversized_art})

    oversized_line = json.dumps({"type": "state", "title": "x" * MAX_LINE_BYTES}).encode("utf-8") + b"\n"
    with pytest.raises(ProtocolError):
        decode_ndjson_line(oversized_line)


def test_pair_success_and_rejection_over_loopback(tmp_path: Path) -> None:
    async def _run() -> None:
        received_pairs: list[dict] = []

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            line = await reader.readline()
            msg = json.loads(line.decode("utf-8"))
            received_pairs.append(msg)
            if msg["pin"] == "482917":
                resp = {"type": "paired", "token": "f" * 64}
            else:
                resp = {"type": "error", "reason": "invalid_pin"}
            writer.write((json.dumps(resp) + "\n").encode("utf-8"))
            await writer.drain()
            writer.close()
            await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg_path = tmp_path / "config.json"
        cfg = AgentConfig(device_id="dev-uuid-1", device_name="Work-PC")

        try:
            with pytest.raises(PairingError, match="6 digits"):
                await pair_once("127.0.0.1", port, cfg, "12345", config_path=cfg_path)

            with pytest.raises(PairingError, match="invalid_pin"):
                await pair_once("127.0.0.1", port, cfg, "000000", config_path=cfg_path)

            token = await pair_once("127.0.0.1", port, cfg, "482917", config_path=cfg_path)
            assert token == "f" * 64
            persisted = load_config(cfg_path)
            assert persisted.token == "f" * 64
            assert persisted.last_host == "127.0.0.1"
            assert persisted.port == port
            assert received_pairs[-1]["type"] == "pair"
        finally:
            server.close()
            await server.wait_closed()

    asyncio.run(_run())


def test_session_auth_delta_artwork_commands_keepalive_and_reconnect(tmp_path: Path) -> None:
    async def _run() -> None:
        art_one = _png_bytes((220, 40, 40))
        art_two = _png_bytes((40, 220, 80))

        backend = _FakeControlBackend(
            MediaSnapshot(
                status="playing",
                media_kind="music",
                aspect="1:1",
                app="Spotify",
                title="Song One",
                artist="Artist One",
                art_bytes=art_one,
                art_cache_key="song-1",
            )
        )

        connections: list[list[dict]] = []
        commands_sent = asyncio.Event()

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            conn_idx = len(connections)
            frames: list[dict] = []
            connections.append(frames)
            try:
                _, session_key = await accept_mutual_auth(
                    reader,
                    writer,
                    "b" * 64,
                    received=frames,
                )
                cmd_seq = 0
                while True:
                    raw = await asyncio.wait_for(reader.readline(), timeout=2.0)
                    if not raw:
                        break
                    msg = json.loads(raw.decode("utf-8"))
                    frames.append(msg)

                    if conn_idx == 0:
                        if msg.get("type") == "state" and len([f for f in frames if f["type"] == "state"]) == 1:
                            # Same art, transition to paused -> client must omit art_b64
                            backend.current = MediaSnapshot(
                                status="paused",
                                media_kind="music",
                                aspect="1:1",
                                app="Spotify",
                                title="Song One",
                                artist="Artist One",
                                art_bytes=art_one,
                                art_cache_key="song-1",
                            )
                        elif msg.get("type") == "state" and len([f for f in frames if f["type"] == "state"]) == 2:
                            # Transition to no artwork -> client must send art_hash == "" without art_b64
                            backend.current = MediaSnapshot(
                                status="playing",
                                media_kind="music",
                                aspect="1:1",
                                app="Spotify",
                                title="Song Without Art",
                                artist="Artist Two",
                                art_bytes=None,
                                art_cache_key="song-2",
                            )
                        elif msg.get("type") == "state" and len([f for f in frames if f["type"] == "state"]) == 3:
                            # Transition back to artwork + issue remote commands
                            backend.current = MediaSnapshot(
                                status="playing",
                                media_kind="music",
                                aspect="1:1",
                                app="Spotify",
                                title="Song Three",
                                artist="Artist Three",
                                art_bytes=art_two,
                                art_cache_key="song-3",
                            )
                            for action in ("play_pause", "next", "previous"):
                                cmd_seq += 1
                                writer.write(sign_frame(session_key, cmd_seq, {"type": "cmd", "action": action}))
                            await writer.drain()
                            commands_sent.set()
                        elif msg.get("type") == "ping":
                            writer.write(b'{"type":"pong"}\n')
                            await writer.drain()
                            # Close connection 0 so client reconnects and resets last_art_hash
                            break
                    else:
                        if msg.get("type") == "state":
                            break
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg_path = tmp_path / "config.json"
        cfg = AgentConfig(device_id="dev-1", device_name="Desk-PC", token="b" * 64)

        try:
            await run_session(
                host="127.0.0.1",
                port=port,
                config=cfg,
                backend=backend,
                config_path=cfg_path,
                ping_interval=0.15,
                read_timeout=1.5,
                poll_interval=0.05,
            )
            assert commands_sent.is_set()
            assert backend.commands == ["play_pause", "next", "previous"]

            first_frames = connections[0]
            assert [f["type"] for f in first_frames[:2]] == ["auth_challenge", "auth"]
            assert first_frames[1]["device_id"] == "dev-1"
            assert first_frames[1]["device_name"] == "Desk-PC"
            assert first_frames[1]["roles"] is True
            assert "proof" in first_frames[1] and "token" not in first_frames[1]
            states = [f for f in first_frames if f.get("type") == "state"]
            assert len(states) >= 4
            assert states[0]["art_hash"] and "art_b64" in states[0]
            assert states[1]["status"] == "paused"
            assert states[1]["art_hash"] == states[0]["art_hash"]
            assert "art_b64" not in states[1]
            assert states[2]["art_hash"] == ""
            assert "art_b64" not in states[2]
            assert states[3]["art_hash"] and "art_b64" in states[3]
            assert any(f.get("type") == "ping" for f in first_frames)

            # Reconnect session must resend art_b64 (last_art_hash reset per connection)
            await run_session(
                host="127.0.0.1",
                port=port,
                config=cfg,
                backend=backend,
                config_path=cfg_path,
                ping_interval=0.5,
                read_timeout=1.5,
                poll_interval=0.05,
            )
            second_states = [f for f in connections[1] if f.get("type") == "state"]
            assert len(second_states) == 1
            assert second_states[0]["art_hash"] == states[3]["art_hash"]
            assert "art_b64" in second_states[0]
        finally:
            server.close()
            await server.wait_closed()

    asyncio.run(_run())


def test_session_read_timeout_and_cli_exit_codes(tmp_path: Path) -> None:
    from vision_media_agent.cli import main as cli_main
    from vision_media_agent.client import run_forever

    async def _run_timeout_and_reconnect() -> None:
        connections = 0
        second_connected = asyncio.Event()
        stop_event = asyncio.Event()

        async def silent_server(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            nonlocal connections
            connections += 1
            if connections >= 2:
                second_connected.set()
                stop_event.set()
            try:
                await accept_mutual_auth(reader, writer, "c" * 64)
                while True:
                    data = await asyncio.wait_for(reader.read(4096), timeout=1.0)
                    if not data:
                        break
            except (asyncio.TimeoutError, EOFError, PermissionError):
                pass
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(silent_server, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg_path = tmp_path / "run_forever_cfg.json"
        cfg = AgentConfig(device_id="dev-2", device_name="PC-2", token="c" * 64, port=port)
        backend = _FakeControlBackend(MediaSnapshot.stopped())

        try:
            with pytest.raises(asyncio.TimeoutError):
                await run_session(
                    host="127.0.0.1",
                    port=port,
                    config=cfg,
                    backend=backend,
                    config_path=cfg_path,
                    ping_interval=1.0,
                    read_timeout=0.15,
                    poll_interval=0.5,
                )

            connections = 0
            second_connected.clear()
            stop_event.clear()
            await asyncio.wait_for(
                run_forever(
                    config=cfg,
                    backend=backend,
                    host_override=f"127.0.0.1:{port}",
                    config_path=cfg_path,
                    ping_interval=1.0,
                    read_timeout=0.15,
                    poll_interval=0.5,
                    stop_event=stop_event,
                ),
                timeout=3.0,
            )
            assert second_connected.is_set()
        finally:
            server.close()
            await server.wait_closed()

    asyncio.run(_run_timeout_and_reconnect())

    unpaired_cfg = tmp_path / "unpaired.json"
    assert cli_main(["run", "--config", str(unpaired_cfg)]) == 1
    assert cli_main(["pair", "--pin", "123", "--config", str(unpaired_cfg)]) == 2


def test_decode_ndjson_line_rejects_malformed_utf8_json_and_non_dict() -> None:
    with pytest.raises(ProtocolError, match="UTF-8"):
        decode_ndjson_line(b"\xff\xfe\n")

    with pytest.raises(ProtocolError, match="Malformed JSON"):
        decode_ndjson_line(b"{bad-json\n")

    with pytest.raises(ProtocolError, match="JSON object"):
        decode_ndjson_line(b"[1, 2]\n")

    with pytest.raises(ProtocolError, match="JSON object"):
        decode_ndjson_line(b'"str"\n')

    with pytest.raises(ProtocolError, match="Empty"):
        decode_ndjson_line(b"\n")


def test_pair_once_and_cli_resilience_on_malformed_and_oversized_frames(tmp_path: Path) -> None:
    from vision_media_agent.cli import main as cli_main

    async def _run() -> None:
        responses: list[bytes] = [
            b"{bad-json\n",
            b"\xff\xfe\n",
            b"[1, 2]\n",
            b'{"type":"paired","pad":"' + b"x" * (MAX_LINE_BYTES + 16) + b'"}\n',
            b'{"type":"paired","pad":"' + b"y" * (MAX_LINE_BYTES + 16) + b'"}\n',
            b"{bad-json\n",
        ]

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            await reader.readline()
            payload = responses.pop(0)
            writer.write(payload)
            await writer.drain()
            writer.close()
            await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg_path = tmp_path / "pair_bad.json"
        cfg = AgentConfig(device_id="dev-pair", device_name="Pair-PC")

        try:
            # 1. Malformed JSON
            with pytest.raises(PairingError):
                await pair_once("127.0.0.1", port, cfg, "123456", config_path=cfg_path)
            # 2. Invalid UTF-8
            with pytest.raises(PairingError):
                await pair_once("127.0.0.1", port, cfg, "123456", config_path=cfg_path)
            # 3. Non-dict JSON
            with pytest.raises(PairingError):
                await pair_once("127.0.0.1", port, cfg, "123456", config_path=cfg_path)
            # 4. >128 KB oversized line (LimitOverrunError / ValueError)
            with pytest.raises(PairingError, match="oversized"):
                await pair_once("127.0.0.1", port, cfg, "123456", config_path=cfg_path)
        finally:
            server.close()
            await server.wait_closed()

    asyncio.run(_run())

    # CLI pair must exit cleanly with rc=1 (no unhandled ValueError/JSONDecodeError)
    async def _run_cli_cases() -> tuple[int, int]:
        cli_responses = [
            b'{"type":"paired","pad":"' + b"y" * (MAX_LINE_BYTES + 16) + b'"}\n',
            b"{bad-json\n",
        ]

        async def handle_cli(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            await reader.readline()
            writer.write(cli_responses.pop(0))
            await writer.drain()
            writer.close()
            await writer.wait_closed()

        server = await asyncio.start_server(handle_cli, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg_path = tmp_path / "cli_pair_bad.json"
        try:
            rc_big = await asyncio.to_thread(
                cli_main,
                ["pair", "--pin", "123456", "--host", f"127.0.0.1:{port}", "--config", str(cfg_path)],
            )
            rc_bad = await asyncio.to_thread(
                cli_main,
                ["pair", "--pin", "123456", "--host", f"127.0.0.1:{port}", "--config", str(cfg_path)],
            )
            return rc_big, rc_bad
        finally:
            server.close()
            await server.wait_closed()

    rc_big, rc_bad = asyncio.run(_run_cli_cases())
    assert rc_big == 1
    assert rc_bad == 1


def test_run_forever_survives_malformed_invalid_utf8_and_non_dict_frames(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    from vision_media_agent import client as client_mod
    from vision_media_agent.client import run_forever

    original_wait_for = asyncio.wait_for

    async def fast_backoff_wait_for(awaitable, timeout):
        if getattr(awaitable, "__qualname__", "") == "Event.wait" and timeout is not None:
            timeout = min(timeout, 0.02)
        return await original_wait_for(awaitable, timeout=timeout)

    monkeypatch.setattr(client_mod.asyncio, "wait_for", fast_backoff_wait_for)

    async def _run() -> None:
        bad_frames = [
            b"{bad-json\n",
            b"\xff\xfe\x00\n",
            b'["unexpected", "array"]\n',
        ]
        attempts = 0
        stop_event = asyncio.Event()

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            nonlocal attempts
            attempts += 1
            await reader.readline()  # auth
            if bad_frames:
                writer.write(bad_frames.pop(0))
                await writer.drain()
            else:
                stop_event.set()
            writer.close()
            await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg = AgentConfig(device_id="dev-run", device_name="Run-PC", token="d" * 64, port=port)
        backend = _FakeControlBackend(MediaSnapshot.stopped())

        try:
            await asyncio.wait_for(
                run_forever(
                    config=cfg,
                    backend=backend,
                    host_override=f"127.0.0.1:{port}",
                    config_path=tmp_path / "run_bad.json",
                    ping_interval=1.0,
                    read_timeout=1.0,
                    poll_interval=0.5,
                    stop_event=stop_event,
                ),
                timeout=3.0,
            )
            assert attempts == 4
        finally:
            server.close()
            await server.wait_closed()

    asyncio.run(_run())


def test_build_state_payload_clamps_oversized_utf8_text_under_max_line_bytes() -> None:
    snap = MediaSnapshot(
        status="playing",
        media_kind="music",
        aspect="1:1",
        app="App" * 500,
        title=("🎵" * 40_000) + ('"' * 20_000),
        artist="Artist" * 30_000,
    )
    payload, art_hash = build_state_payload(snap, art_hash="", art_b64=None, last_art_hash=None)
    assert art_hash == ""
    assert payload["title"].endswith("...")
    assert payload["artist"].endswith("...")
    assert payload["app"].endswith("...")
    encoded = encode_ndjson_line(payload)
    assert len(encoded) <= MAX_LINE_BYTES


def test_parse_host_override_rejects_invalid_and_out_of_range_ports() -> None:
    assert parse_host_override("192.168.1.42") == ("192.168.1.42", DEFAULT_PORT)
    assert parse_host_override("192.168.1.42:9001") == ("192.168.1.42", 9001)
    assert parse_host_override("[::1]:8765") == ("::1", 8765)

    for bad in ("192.168.1.42:abc", "192.168.1.42:99999", "192.168.1.42:0", "192.168.1.42:", "[::1]:abc"):
        with pytest.raises(DiscoveryError):
            parse_host_override(bad)


def test_mdns_handler_accepts_zeroconf_keyword_callback(monkeypatch: pytest.MonkeyPatch) -> None:
    """zeroconf invokes handlers with keyword args (zeroconf, service_type, name, state_change)."""
    import enum
    import sys
    import types

    from vision_media_agent import discovery

    class FakeState(enum.Enum):
        Added = 1
        Updated = 2
        Removed = 3

    class FakeIPVersion:
        V4Only = "v4"

    class FakeAsyncZeroconf:
        def __init__(self, ip_version: object = None) -> None:
            self.zeroconf = object()

        async def async_close(self) -> None:
            return None

    class FakeBrowser:
        def __init__(self, zc: object, type_: str, handlers: list) -> None:
            assert type_ == "_vision-media._tcp.local."
            for handler in handlers:
                handler(
                    zeroconf=zc,
                    service_type=type_,
                    name="tablet._vision-media._tcp.local.",
                    state_change=FakeState.Added,
                )

        async def async_cancel(self) -> None:
            return None

    class FakeInfo:
        port = 8765

        def __init__(self, type_: str, name: str) -> None:
            pass

        async def async_request(self, zc: object, timeout_ms: int) -> bool:
            return True

        def parsed_addresses(self, version: object = None) -> list[str]:
            return ["192.168.1.50"]

    zc_mod = types.ModuleType("zeroconf")
    zc_mod.IPVersion = FakeIPVersion
    zc_mod.ServiceStateChange = FakeState
    zc_async = types.ModuleType("zeroconf.asyncio")
    zc_async.AsyncServiceBrowser = FakeBrowser
    zc_async.AsyncServiceInfo = FakeInfo
    zc_async.AsyncZeroconf = FakeAsyncZeroconf
    monkeypatch.setitem(sys.modules, "zeroconf", zc_mod)
    monkeypatch.setitem(sys.modules, "zeroconf.asyncio", zc_async)

    result = asyncio.run(discovery.discover_via_mdns(timeout=1.0))
    assert result == ("192.168.1.50", 8765)


def test_spoofed_mdns_does_not_leak_token_poison_config_or_execute_commands(tmp_path: Path) -> None:
    """With a live pinned tablet server, spoofed mDNS must not hijack the session."""
    async def _run() -> None:
        canary_token = "9" * 64
        legit_received: list[dict] = []
        rogue_received: list[dict] = []

        async def handle_legit(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                await accept_mutual_auth(reader, writer, canary_token, received=legit_received)
                while True:
                    raw = await asyncio.wait_for(reader.readline(), timeout=2.0)
                    if not raw:
                        break
                    msg = json.loads(raw.decode("utf-8"))
                    legit_received.append(msg)
                    if msg.get("type") == "state":
                        if writer.can_write_eof():
                            writer.write_eof()
                        await asyncio.sleep(0.05)
                        break
            finally:
                writer.close()
                await writer.wait_closed()

        async def handle_rogue(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                raw = await asyncio.wait_for(reader.readline(), timeout=2.0)
                if raw:
                    rogue_received.append(json.loads(raw.decode("utf-8")))
                    writer.write(b'{"type":"cmd","action":"play_pause"}\n')
                    await writer.drain()
            finally:
                writer.close()
                await writer.wait_closed()

        legit_server = await asyncio.start_server(handle_legit, "127.0.0.1", 0)
        rogue_server = await asyncio.start_server(handle_rogue, "127.0.0.1", 0)
        legit_port = legit_server.sockets[0].getsockname()[1]
        rogue_port = rogue_server.sockets[0].getsockname()[1]

        cfg_path = tmp_path / "config.json"
        cfg = AgentConfig(
            device_id="dev-pinned",
            device_name="Pinned-PC",
            token=canary_token,
            last_host="127.0.0.1",
            port=legit_port,
        )
        save_config(cfg, cfg_path)
        backend = _FakeControlBackend(MediaSnapshot.stopped())

        async def spoofed_mdns(_timeout: float) -> tuple[str, int]:
            return ("127.0.0.1", rogue_port)

        try:
            resolved_host, resolved_port = await resolve_tablet_endpoint(
                cfg, host_override=None, mdns_fn=spoofed_mdns
            )
            assert (resolved_host, resolved_port) == ("127.0.0.1", legit_port)

            await run_session(
                host=resolved_host,
                port=resolved_port,
                config=cfg,
                backend=backend,
                config_path=cfg_path,
                ping_interval=5.0,
                read_timeout=1.5,
                poll_interval=0.1,
            )

            persisted = load_config(cfg_path)
            assert not any(f.get("type") == "auth" and f.get("token") == canary_token for f in rogue_received)
            assert [f.get("type") for f in legit_received[:2]] == ["auth_challenge", "auth"]
            assert all("token" not in f for f in legit_received)
            assert persisted.last_host == "127.0.0.1"
            assert persisted.port == legit_port
            assert "play_pause" not in backend.commands
        finally:
            legit_server.close()
            rogue_server.close()
            await legit_server.wait_closed()
            await rogue_server.wait_closed()

    asyncio.run(_run())


def test_server_identity_verification_blocks_rogue_and_allows_verified_endpoint(tmp_path: Path) -> None:
    """Connecting to a non-pinned endpoint requires HMAC proof before sending token or updating config."""
    async def _run() -> None:
        canary_token = "7" * 64
        rogue_received: list[dict] = []
        verified_received: list[dict] = []

        async def handle_rogue(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                raw = await asyncio.wait_for(reader.readline(), timeout=2.0)
                if raw:
                    msg = json.loads(raw.decode("utf-8"))
                    rogue_received.append(msg)
                    # Rogue server does not know token and replies with a forged proof + malicious command
                    writer.write(
                        (json.dumps({
                            "type": "auth_ok",
                            "nonce": msg.get("nonce", ""),
                            "proof": "0" * 64,
                        }) + "\n").encode("utf-8")
                    )
                    writer.write(b'{"type":"cmd","action":"play_pause"}\n')
                    await writer.drain()
            finally:
                writer.close()
                await writer.wait_closed()

        async def handle_verified_tablet(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                await accept_mutual_auth(reader, writer, canary_token, received=verified_received)
                while True:
                    raw = await asyncio.wait_for(reader.readline(), timeout=2.0)
                    if not raw:
                        break
                    msg = json.loads(raw.decode("utf-8"))
                    verified_received.append(msg)
                    if msg.get("type") == "state":
                        if writer.can_write_eof():
                            writer.write_eof()
                        await asyncio.sleep(0.05)
                        break
            finally:
                writer.close()
                await writer.wait_closed()

        rogue_server = await asyncio.start_server(handle_rogue, "127.0.0.1", 0)
        verified_server = await asyncio.start_server(handle_verified_tablet, "127.0.0.1", 0)
        rogue_port = rogue_server.sockets[0].getsockname()[1]
        verified_port = verified_server.sockets[0].getsockname()[1]

        cfg_path = tmp_path / "config.json"
        cfg = AgentConfig(
            device_id="dev-verify",
            device_name="Verify-PC",
            token=canary_token,
            last_host="127.0.0.1",
            port=18765,
        )
        save_config(cfg, cfg_path)
        backend = _FakeControlBackend(MediaSnapshot.stopped())

        try:
            # 1. Rogue endpoint at different port fails verification; token never sent and config unchanged.
            with pytest.raises(ServerAuthError):
                await run_session(
                    host="127.0.0.1",
                    port=rogue_port,
                    config=cfg,
                    backend=backend,
                    config_path=cfg_path,
                    connect_timeout=1.0,
                )

            assert len(rogue_received) == 1
            assert rogue_received[0]["type"] == "auth_challenge"
            assert "token" not in rogue_received[0]
            assert "play_pause" not in backend.commands
            assert load_config(cfg_path).port == 18765

            # 2. Verified tablet at new port proves HMAC knowledge; auth succeeds and config.json updates.
            await run_session(
                host="127.0.0.1",
                port=verified_port,
                config=cfg,
                backend=backend,
                config_path=cfg_path,
                connect_timeout=1.0,
            )

            assert [f["type"] for f in verified_received[:2]] == ["auth_challenge", "auth"]
            assert "token" not in verified_received[1]
            assert "proof" in verified_received[1]
            persisted = load_config(cfg_path)
            assert persisted.last_host == "127.0.0.1"
            assert persisted.port == verified_port
        finally:
            rogue_server.close()
            verified_server.close()
            await rogue_server.wait_closed()
            await verified_server.wait_closed()

    asyncio.run(_run())


def test_run_forever_mdns_fallback_after_failures_verifies_server_identity(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """When pinned last_host is unreachable (e.g. DHCP change), run_forever falls back to mDNS only after
    consecutive failures and migrates only after HMAC server verification succeeds."""
    from vision_media_agent import client as client_mod
    from vision_media_agent.client import run_forever

    original_wait_for = asyncio.wait_for

    async def fast_backoff_wait_for(awaitable, timeout):
        if getattr(awaitable, "__qualname__", "") == "Event.wait" and timeout is not None:
            timeout = min(timeout, 0.01)
        return await original_wait_for(awaitable, timeout=timeout)

    monkeypatch.setattr(client_mod.asyncio, "wait_for", fast_backoff_wait_for)

    async def _run() -> None:
        canary_token = "5" * 64
        stop_event = asyncio.Event()
        rogue_received: list[dict] = []
        verified_received: list[dict] = []

        async def handle_rogue(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                raw = await asyncio.wait_for(reader.readline(), timeout=1.0)
                if raw:
                    rogue_received.append(json.loads(raw.decode("utf-8")))
            finally:
                writer.close()
                await writer.wait_closed()

        async def handle_verified(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                await accept_mutual_auth(reader, writer, canary_token, received=verified_received)
                stop_event.set()
            finally:
                writer.close()
                await writer.wait_closed()

        rogue_server = await asyncio.start_server(handle_rogue, "127.0.0.1", 0)
        verified_server = await asyncio.start_server(handle_verified, "127.0.0.1", 0)
        rogue_port = rogue_server.sockets[0].getsockname()[1]
        verified_port = verified_server.sockets[0].getsockname()[1]

        # Bind and immediately close a port to get a guaranteed-unreachable pinned port
        dead_server = await asyncio.start_server(lambda r, w: None, "127.0.0.1", 0)
        dead_port = dead_server.sockets[0].getsockname()[1]
        dead_server.close()
        await dead_server.wait_closed()

        cfg_path = tmp_path / "dhcp_cfg.json"
        cfg = AgentConfig(
            device_id="dev-dhcp",
            device_name="DHCP-PC",
            token=canary_token,
            last_host="127.0.0.1",
            port=dead_port,
        )
        save_config(cfg, cfg_path)
        backend = _FakeControlBackend(MediaSnapshot.stopped())

        mdns_answers = iter([
            ("127.0.0.1", rogue_port),
            ("127.0.0.1", verified_port),
        ])

        async def staged_mdns(_timeout: float) -> tuple[str, int] | None:
            return next(mdns_answers, ("127.0.0.1", verified_port))

        try:
            await asyncio.wait_for(
                run_forever(
                    config=cfg,
                    backend=backend,
                    host_override=None,
                    config_path=cfg_path,
                    ping_interval=1.0,
                    read_timeout=1.0,
                    poll_interval=0.5,
                    stop_event=stop_event,
                    mdns_fn=staged_mdns,
                ),
                timeout=3.0,
            )

            assert rogue_received and rogue_received[0]["type"] == "auth_challenge"
            assert not any(f.get("type") == "auth" for f in rogue_received)
            assert [f["type"] for f in verified_received] == ["auth_challenge", "auth"]
            assert all("token" not in f for f in verified_received)
            persisted = load_config(cfg_path)
            assert persisted.port == verified_port
        finally:
            rogue_server.close()
            verified_server.close()
            await rogue_server.wait_closed()
            await verified_server.wait_closed()

    asyncio.run(_run())


def test_relay_cannot_steal_token_or_inject_commands_and_pinned_endpoint_requires_verification(
    tmp_path: Path,
) -> None:
    """MitM relay never sees plaintext token, cannot inject unsigned/forged commands,
    and even a pinned last_host must pass mutual verification without overwriting config on failure."""
    from vision_media_agent.app import check_pairing

    async def _run() -> None:
        canary_token = "9" * 64
        relay_seen_raw: list[bytes] = []

        async def handle_real_tablet(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                await accept_mutual_auth(reader, writer, canary_token)
                await asyncio.sleep(0.5)
            except Exception:
                pass
            finally:
                writer.close()
                await writer.wait_closed()

        real_server = await asyncio.start_server(handle_real_tablet, "127.0.0.1", 0)
        real_port = real_server.sockets[0].getsockname()[1]

        async def handle_relay(
            client_reader: asyncio.StreamReader,
            client_writer: asyncio.StreamWriter,
        ) -> None:
            t_reader, t_writer = await asyncio.open_connection("127.0.0.1", real_port)
            try:
                # Forward client -> tablet auth_challenge, tablet -> client auth_challenge_resp,
                # client -> tablet auth, tablet -> client auth_ok, then try to inject a forged cmd!
                for _ in range(2):
                    c_line = await asyncio.wait_for(client_reader.readline(), timeout=2.0)
                    if not c_line:
                        return
                    relay_seen_raw.append(c_line)
                    t_writer.write(c_line)
                    await t_writer.drain()

                    t_line = await asyncio.wait_for(t_reader.readline(), timeout=2.0)
                    if not t_line:
                        return
                    relay_seen_raw.append(t_line)
                    client_writer.write(t_line)
                    await client_writer.drain()

                # Relay now attempts to inject a malicious command without knowing session_key
                client_writer.write(b'{"type":"cmd","action":"play_pause","seq":1,"mac":"' + b"0" * 64 + b'"}\n')
                await client_writer.drain()
                await asyncio.sleep(0.2)
            finally:
                t_writer.close()
                client_writer.close()
                await t_writer.wait_closed()
                await client_writer.wait_closed()

        relay_server = await asyncio.start_server(handle_relay, "127.0.0.1", 0)
        relay_port = relay_server.sockets[0].getsockname()[1]

        rogue_seen_raw: list[bytes] = []

        async def handle_rogue_pinned(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                line = await asyncio.wait_for(reader.readline(), timeout=2.0)
                if line:
                    rogue_seen_raw.append(line)
                    msg = json.loads(line.decode("utf-8"))
                    # Forged server responds with fake auth_challenge_resp, then forged auth_ok
                    writer.write(
                        (json.dumps({
                            "type": "auth_challenge_resp",
                            "client_nonce": msg.get("client_nonce", ""),
                            "server_nonce": "a" * 32,
                            "proto": 3,
                        }) + "\n").encode("utf-8")
                    )
                    await writer.drain()
                    line2 = await asyncio.wait_for(reader.readline(), timeout=2.0)
                    if line2:
                        rogue_seen_raw.append(line2)
                        writer.write(
                            (json.dumps({
                                "type": "auth_ok",
                                "client_nonce": msg.get("client_nonce", ""),
                                "server_nonce": "a" * 32,
                                "proof": "f" * 64,
                                "proto": 3,
                            }) + "\n").encode("utf-8")
                        )
                        await writer.drain()
            finally:
                writer.close()
                await writer.wait_closed()

        rogue_server = await asyncio.start_server(handle_rogue_pinned, "127.0.0.1", 0)
        rogue_port = rogue_server.sockets[0].getsockname()[1]

        cfg_path = tmp_path / "relay_cfg.json"
        cfg = AgentConfig(
            device_id="dev-relay",
            device_name="Relay-PC",
            token=canary_token,
            last_host="127.0.0.1",
            port=rogue_port,
        )
        save_config(cfg, cfg_path)
        backend = _FakeControlBackend(MediaSnapshot.stopped())

        try:
            # 1) Relay forwarding handshake never sees canary_token and cannot inject cmd
            with pytest.raises(ServerAuthError):
                await run_session(
                    host="127.0.0.1",
                    port=relay_port,
                    config=cfg,
                    backend=backend,
                    config_path=cfg_path,
                    connect_timeout=1.0,
                )
            assert all(canary_token.encode("utf-8") not in raw for raw in relay_seen_raw)
            assert "play_pause" not in backend.commands

            # 2) Even when connecting to the pinned last_host:port, mutual verification is enforced
            #    (verify_server=False cannot bypass it) and canary_token is never transmitted.
            with pytest.raises(ServerAuthError):
                await run_session(
                    host="127.0.0.1",
                    port=rogue_port,
                    config=cfg,
                    backend=backend,
                    config_path=cfg_path,
                    connect_timeout=1.0,
                    verify_server=False,
                )
            assert all(canary_token.encode("utf-8") not in raw for raw in rogue_seen_raw)

            # 3) check_pairing enforces mutual verification by default and never sends plaintext token
            rogue_seen_raw.clear()
            assert await check_pairing("127.0.0.1", rogue_port, cfg, wait=0.5) == "unreachable"
            assert all(canary_token.encode("utf-8") not in raw for raw in rogue_seen_raw)
            assert await check_pairing("127.0.0.1", real_port, cfg, wait=0.5) == "ok"
        finally:
            real_server.close()
            relay_server.close()
            rogue_server.close()
            await real_server.wait_closed()
            await relay_server.wait_closed()
            await rogue_server.wait_closed()

    asyncio.run(_run())
