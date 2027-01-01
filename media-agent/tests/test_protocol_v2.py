"""Tests for NDJSON v2 frames: deck_exec, work_notifications, extended cmd."""

from __future__ import annotations

import asyncio
import json
from pathlib import Path

import pytest

from vision_media_agent import client as client_mod
from vision_media_agent.artwork import MAX_ART_B64_BYTES
from vision_media_agent.backends.base import MediaBackend, MediaSnapshot
from vision_media_agent.client import (
    MAX_LINE_BYTES,
    decode_ndjson_line,
    encode_ndjson_line,
    run_session,
)
from vision_media_agent.config import AgentConfig
from vision_media_agent.work_notifications import WorkNotification, WorkNotificationReader

from tests.auth_helpers import accept_mutual_auth, sign_frame

class _StubBackend(MediaBackend):
    def __init__(self) -> None:
        self.commands: list[str] = []

    async def snapshot(self) -> MediaSnapshot:
        return MediaSnapshot.stopped()

    async def play_pause(self) -> bool:
        self.commands.append("play_pause")
        return True

    async def next(self) -> bool:
        self.commands.append("next")
        return True

    async def previous(self) -> bool:
        self.commands.append("previous")
        return True

class _StubNotificationReader(WorkNotificationReader):
    def __init__(self) -> None:
        super().__init__(platform="win32")
        self.items: list[WorkNotification] = [
            WorkNotification(
                id="wn-1",
                app="Teams",
                title="Ayşe",
                body="Sunum hazır",
                timestamp="10:30",
                focus_button_id="focus_teams",
            )
        ]

    def read_items(self) -> list[WorkNotification]:
        return list(self.items)

def test_v2_wire_limits_allow_200kb_artwork() -> None:
    assert MAX_LINE_BYTES == 393_216
    assert MAX_ART_B64_BYTES == 262_144

    art_200k = "A" * 200_000
    encoded = encode_ndjson_line({"type": "state", "status": "playing", "art_b64": art_200k})
    assert len(encoded) < MAX_LINE_BYTES
    decoded = decode_ndjson_line(encoded)
    assert decoded["art_b64"] == art_200k

def test_session_v2_focus_notifications_and_extended_commands(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    async def _run() -> None:
        system_actions: list[str] = []
        backend = _StubBackend()
        notifier = _StubNotificationReader()
        def fake_volume(action: str) -> tuple[bool, str]:
            system_actions.append(action)
            return True, f"OK: {action}"

        focused: list[str] = []

        async def fake_focus(button_id: str) -> tuple[bool, str]:
            focused.append(button_id)
            return button_id == "focus_teams", button_id

        monkeypatch.setattr(client_mod, "execute_system_action", fake_volume)
        monkeypatch.setattr(client_mod, "async_focus_work_app", fake_focus)

        received: list[dict] = []

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            sent_controls = False
            try:
                _, session_key = await accept_mutual_auth(reader, writer, "e" * 64, received=received)
                seq = 0
                while True:
                    raw = await asyncio.wait_for(reader.readline(), timeout=2.0)
                    if not raw:
                        break
                    msg = json.loads(raw.decode("utf-8"))
                    received.append(msg)

                    if not sent_controls and msg.get("type") == "work_notifications":
                        sent_controls = True
                        # 1) Valid deck_exec
                        seq += 1
                        writer.write(sign_frame(session_key, seq, {"type": "deck_exec", "button_id": "focus_teams"}))
                        # 2) Unknown deck_exec
                        seq += 1
                        writer.write(sign_frame(session_key, seq, {"type": "deck_exec", "button_id": "rm_everything"}))
                        # 3) Extended cmd actions
                        for action in ("play_pause", "next", "previous", "volume_up", "volume_down", "volume_mute"):
                            seq += 1
                            writer.write(sign_frame(session_key, seq, {"type": "cmd", "action": action}))
                        await writer.drain()
                        # Trigger delta notification update
                        notifier.items = [
                            WorkNotification(
                                id="wn-2",
                                app="Outlook",
                                title="Haftalık Rapor",
                                body="Yeni e-posta",
                                timestamp="10:35",
                                focus_button_id="focus_mail",
                            )
                        ]
                    elif len(focused) >= 2 and len(system_actions) >= 3 and len(
                        [f for f in received if f.get("type") == "work_notifications"]
                    ) >= 2:
                        break
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg = AgentConfig(device_id="win-1", device_name="Work-PC", token="e" * 64)

        try:
            await run_session(
                host="127.0.0.1",
                port=port,
                config=cfg,
                backend=backend,
                config_path=tmp_path / "cfg.json",
                ping_interval=5.0,
                read_timeout=2.0,
                poll_interval=0.1,
                notification_reader=notifier,
                notification_poll_interval=0.1,
            )
        finally:
            server.close()
            await server.wait_closed()

        assert [f["type"] for f in received[:2]] == ["auth_challenge", "auth"]
        assert "token" not in received[1]
        assert focused == ["focus_teams", "rm_everything"]

        wn_frames = [f for f in received if f.get("type") == "work_notifications"]
        assert len(wn_frames) >= 2
        assert wn_frames[0]["items"][0]["id"] == "wn-1"
        assert wn_frames[1]["items"][0]["id"] == "wn-2"

        assert backend.commands == ["play_pause", "next", "previous"]
        assert system_actions == ["volume_up", "volume_down", "volume_mute"]

    asyncio.run(_run())
