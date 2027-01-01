import asyncio
import json

from vision_media_agent import app
from vision_media_agent.config import AgentConfig

from tests.auth_helpers import accept_mutual_auth


def _config(token="old"):
    config = AgentConfig.create_default()
    config.token = token
    config.last_host = "127.0.0.1"
    return config


async def _no_mdns():
    return None


def test_saved_pairing_is_kept_and_rejected_one_asks_for_pin(monkeypatch, tmp_path):
    valid_tokens = {"old", "new"}
    received_frames = []

    async def handle(reader, writer):
        try:
            line = await reader.readline()
            if not line:
                return
            msg = json.loads(line.decode("utf-8"))
            received_frames.append(msg)
            if msg.get("type") == "pair":
                ok = msg.get("pin") == "123456"
                writer.write(b'{"type":"paired","token":"new"}\n' if ok else b'{"type":"error","reason":"invalid_pin"}\n')
                await writer.drain()
                return
            if msg.get("type") == "auth_challenge":
                client_nonce = msg["client_nonce"]
                device_id = msg["device_id"]
                server_nonce = "1" * 32
                writer.write(
                    (json.dumps({
                        "type": "auth_challenge_resp",
                        "client_nonce": client_nonce,
                        "server_nonce": server_nonce,
                        "proto": 3,
                    }) + "\n").encode("utf-8")
                )
                await writer.drain()
                auth_line = await reader.readline()
                if not auth_line:
                    return
                auth_msg = json.loads(auth_line.decode("utf-8"))
                received_frames.append(auth_msg)
                assert "token" not in auth_msg
                from vision_media_agent.client import compute_client_auth_proof, compute_server_auth_proof
                matched_tok = next(
                    (
                        tok for tok in valid_tokens
                        if auth_msg.get("proof") == compute_client_auth_proof(tok, device_id, client_nonce, server_nonce)
                    ),
                    None,
                )
                if matched_tok is not None:
                    proof = compute_server_auth_proof(matched_tok, device_id, client_nonce, server_nonce)
                    writer.write(
                        (json.dumps({
                            "type": "auth_ok",
                            "client_nonce": client_nonce,
                            "server_nonce": server_nonce,
                            "proof": proof,
                            "proto": 3,
                        }) + "\n").encode("utf-8")
                    )
                else:
                    writer.write(b'{"type":"error","reason":"unauthorized"}\n')
                await writer.drain()
        finally:
            writer.close()

    asked = []
    pins = iter(["000000", "123456"])

    def fake_ask(text, default=""):
        asked.append(text)
        return next(pins)

    monkeypatch.setattr(app, "discover_via_mdns", _no_mdns)
    monkeypatch.setattr(app, "ask", fake_ask)

    async def run():
        server = await asyncio.start_server(handle, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        async with server:
            saved = _config()
            saved.port = port
            monkeypatch.setattr(app.check_pairing, "__defaults__", (0.2,))
            assert await app.connect(saved, tmp_path / "a.json")
            assert not asked

            revoked = _config(token="revoked")
            revoked.port = port
            assert await app.connect(revoked, tmp_path / "b.json")
            assert revoked.token == "new"
            assert len(asked) == 2

    asyncio.run(run())


def test_install_writes_service_and_launchers(tmp_path):
    (tmp_path / "Masaüstü").mkdir()
    app.install(tmp_path / "a b" / "agent.zip", tmp_path)
    unit = (tmp_path / ".config/systemd/user" / app.SERVICE).read_text(encoding="utf-8")
    assert f'"PYTHONPATH={tmp_path}/a b/agent.zip"' in unit
    launcher = tmp_path / "Masaüstü" / "vision-tablet.desktop"
    assert launcher.stat().st_mode & 0o111
    assert "vision_media_agent.app" in launcher.read_text(encoding="utf-8")


def test_connect_pins_last_host_and_verifies_mdns_fallback(monkeypatch, tmp_path):
    from vision_media_agent.config import load_config

    async def run():
        canary_token = "8" * 64
        rogue_received = []
        legit_received = []

        async def handle_legit(reader, writer):
            try:
                await accept_mutual_auth(reader, writer, canary_token, received=legit_received)
            except (EOFError, PermissionError):
                pass
            finally:
                writer.close()

        async def handle_rogue(reader, writer):
            line = await reader.readline()
            if line:
                rogue_received.append(json.loads(line.decode("utf-8")))
            writer.close()

        legit_server = await asyncio.start_server(handle_legit, "127.0.0.1", 0)
        rogue_server = await asyncio.start_server(handle_rogue, "127.0.0.1", 0)
        legit_port = legit_server.sockets[0].getsockname()[1]
        rogue_port = rogue_server.sockets[0].getsockname()[1]

        async def spoofed_mdns():
            return ("127.0.0.1", rogue_port)

        monkeypatch.setattr(app, "discover_via_mdns", spoofed_mdns)
        monkeypatch.setattr(app.check_pairing, "__defaults__", (0.15,))
        monkeypatch.setattr(app, "ask", lambda *_args, **_kwargs: None)

        async with legit_server, rogue_server:
            # 1. When pinned last_host is reachable, spoofed mDNS is ignored and mutual auth runs without plaintext token.
            cfg_path = tmp_path / "pinned.json"
            cfg = _config(token=canary_token)
            cfg.port = legit_port
            assert await app.connect(cfg, cfg_path)
            assert not rogue_received
            assert [m["type"] for m in legit_received[:2]] == ["auth_challenge", "auth"]
            assert all("token" not in m for m in legit_received)
            assert load_config(cfg_path).port == legit_port

            # 2. When pinned last_host is unreachable, rogue mDNS fails verification and never gets token.
            dead_server = await asyncio.start_server(lambda r, w: None, "127.0.0.1", 0)
            dead_port = dead_server.sockets[0].getsockname()[1]
            dead_server.close()
            await dead_server.wait_closed()

            cfg2 = _config(token=canary_token)
            cfg2.port = dead_port
            assert not await app.connect(cfg2, tmp_path / "unverified.json")
            assert rogue_received and rogue_received[0]["type"] == "auth_challenge"
            assert not any(m.get("type") == "auth" for m in rogue_received)
            assert cfg2.port == dead_port

            # 3. When mDNS returns the verified tablet at its new port, connect verifies proof and migrates.
            async def verified_mdns():
                return ("127.0.0.1", legit_port)

            monkeypatch.setattr(app, "discover_via_mdns", verified_mdns)
            cfg3_path = tmp_path / "migrated.json"
            cfg3 = _config(token=canary_token)
            cfg3.port = dead_port
            assert await app.connect(cfg3, cfg3_path)
            assert load_config(cfg3_path).port == legit_port

    asyncio.run(run())
