"""A PC sends only the data its role on the tablet allows."""

import asyncio
import json

from vision_media_agent import client
from vision_media_agent.backends.base import MediaSnapshot
from vision_media_agent.config import AgentConfig

from tests.auth_helpers import accept_mutual_auth


class _Backend:
    async def snapshot(self):
        return MediaSnapshot(
            status="playing", media_kind="music", aspect="1:1", app="App", title="T", artist="A"
        )


class _Reader:
    def __init__(self, kind):
        self.kind = kind

    def reset(self):
        pass

    def poll(self):
        return {"type": self.kind}

    def poll_if_changed(self, force=False):
        return {"type": self.kind}


def _types_sent(tmp_path, monkeypatch, roles):
    monkeypatch.setattr(client, "HostStatsReader", lambda: _Reader("host_stats"))
    monkeypatch.setattr(client, "AgentStatusReader", lambda: _Reader("agents"))

    monkeypatch.setattr(client, "ROLES_WAIT_SEC", 5.0)

    async def scenario():
        seen = []

        async def tablet(reader, writer):
            auth, _ = await accept_mutual_auth(reader, writer, "t")
            assert auth["roles"] is True
            writer.write((json.dumps({"type": "roles", **roles}) + "\n").encode())
            await writer.drain()
            try:
                while True:
                    line = await asyncio.wait_for(reader.readline(), 0.5)
                    if not line:
                        break
                    seen.append(json.loads(line)["type"])
                    if len(seen) > 40:
                        break
            except asyncio.TimeoutError:
                pass
            writer.close()

        server = await asyncio.start_server(tablet, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        config = AgentConfig(device_id="d", device_name="pc", token="t")
        try:
            await asyncio.wait_for(
                client.run_session(
                    "127.0.0.1", port, config, _Backend(), config_path=tmp_path / "c.json",
                    poll_interval=0.05,
                    notification_reader=_Reader("work_notifications"),
                    notification_poll_interval=0.1,
                    presence_reader=_Reader("presence"),
                    presence_poll_interval=0.2,
                ),
                10,
            )
        except (ConnectionError, OSError):
            pass
        server.close()
        return set(seen)

    return asyncio.run(scenario())


def test_homelab_pc_sends_no_work_data(tmp_path, monkeypatch):
    sent = _types_sent(tmp_path, monkeypatch, {"work": False, "homelab": True})
    assert {"host_stats", "agents", "state"} <= sent
    assert not {"work_notifications", "presence"} & sent


def test_work_pc_sends_no_homelab_data(tmp_path, monkeypatch):
    sent = _types_sent(tmp_path, monkeypatch, {"work": True, "homelab": False})
    assert {"work_notifications", "presence", "state"} <= sent
    assert not {"host_stats", "agents"} & sent
