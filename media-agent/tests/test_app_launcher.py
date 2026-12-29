import asyncio

from vision_media_agent import app
from vision_media_agent.config import AgentConfig


def _config(token="old"):
    config = AgentConfig.create_default()
    config.token = token
    config.last_host = "127.0.0.1"
    return config


async def _no_mdns():
    return None


def test_saved_pairing_is_kept_and_rejected_one_asks_for_pin(monkeypatch, tmp_path):
    async def handle(reader, writer):
        line = await reader.readline()
        if b'"pair"' in line:
            ok = b'"123456"' in line
            writer.write(b'{"type":"paired","token":"new"}\n' if ok else b'{"type":"error","reason":"invalid_pin"}\n')
        elif b'"old"' in line or b'"new"' in line:
            await asyncio.sleep(0.5)
        else:
            writer.write(b'{"type":"error","reason":"unauthorized"}\n')
        await writer.drain()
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
