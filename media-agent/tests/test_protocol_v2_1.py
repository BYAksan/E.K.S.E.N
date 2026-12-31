"""Tests for NDJSON v2.1 frames: presence, position_ms/duration_ms, and seek."""

from __future__ import annotations

import asyncio
import datetime as dt
import json
from pathlib import Path

from vision_media_agent.backends.base import MediaBackend, MediaSnapshot
from vision_media_agent.backends.linux_mpris import LinuxMprisBackend
from vision_media_agent.backends.windows_smtc import WindowsSmtcBackend
from vision_media_agent.client import run_session
from vision_media_agent.config import AgentConfig

from tests.auth_helpers import accept_mutual_auth, sign_frame
from vision_media_agent.presence import PresenceReader, PresenceState


class _SeekableBackend(MediaBackend):
    def __init__(self) -> None:
        self.seeks: list[int] = []
        self.snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="Track",
            artist="Artist",
            position_ms=42_000,
            duration_ms=210_000,
        )

    async def snapshot(self) -> MediaSnapshot:
        return self.snap

    async def play_pause(self) -> bool:
        return True

    async def next(self) -> bool:
        return True

    async def previous(self) -> bool:
        return True

    async def seek(self, position_ms: int) -> bool:
        self.seeks.append(position_ms)
        self.snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="Track",
            artist="Artist",
            position_ms=position_ms,
            duration_ms=210_000,
        )
        return True


def test_session_v2_1_emits_presence_progress_and_handles_seek(tmp_path: Path) -> None:
    async def _run() -> None:
        backend = _SeekableBackend()
        presence_holder = [PresenceState(in_meeting=False, mic_active=False, app="")]

        presence_reader = PresenceReader(platform="linux", detect_fn=lambda: presence_holder[0])
        received: list[dict] = []

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            sent_seek = False
            try:
                _, session_key = await accept_mutual_auth(reader, writer, "a" * 64, received=received)
                while True:
                    raw = await asyncio.wait_for(reader.readline(), timeout=2.0)
                    if not raw:
                        break
                    msg = json.loads(raw.decode("utf-8"))
                    received.append(msg)
                    # Join a meeting only once the idle presence has been reported.
                    if msg.get("type") == "presence":
                        presence_holder[0] = PresenceState(in_meeting=True, mic_active=True, app="Teams")

                    if not sent_seek and msg.get("type") == "state":
                        sent_seek = True
                        writer.write(sign_frame(session_key, 1, {"type": "cmd", "action": "seek", "position_ms": 90000}))
                        writer.write(sign_frame(session_key, 2, {"type": "cmd", "action": "seek", "position_ms": -500}))
                        await writer.drain()
                    else:
                        presences = [f for f in received if f.get("type") == "presence"]
                        if len(presences) >= 2:
                            break
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg = AgentConfig(device_id="lin-1", device_name="Laptop", token="a" * 64)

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
                presence_reader=presence_reader,
                presence_poll_interval=0.2,
            )
        finally:
            server.close()
            await server.wait_closed()

        states = [f for f in received if f.get("type") == "state"]
        assert states[0]["position_ms"] == 42_000
        assert states[0]["duration_ms"] == 210_000
        assert backend.seeks == [90_000, 0]

        presences = [f for f in received if f.get("type") == "presence"]
        assert presences[0]["in_meeting"] is False
        assert presences[-1] == {"type": "presence", "in_meeting": True, "mic_active": True, "app": "Teams"}

    asyncio.run(_run())


def test_mpris_and_smtc_progress_and_seek() -> None:
    # Linux MPRIS2 progress + seek
    seek_calls: list[tuple[str, int]] = []

    class _FakePropsIface:
        async def call_get_all(self, iface: str) -> dict:
            if iface == "org.mpris.MediaPlayer2":
                return {"Identity": "Spotify"}
            return {
                "PlaybackStatus": "Playing",
                "CanControl": True,
                "Position": 15_500_000,
                "Metadata": {
                    "mpris:trackid": "/org/mpris/MediaPlayer2/Track/123",
                    "mpris:length": 180_000_000,
                    "xesam:title": "Song",
                    "xesam:artist": ["Band"],
                },
            }

    class _FakePlayerIface:
        async def call_set_position(self, track_id: str, pos_us: int) -> None:
            seek_calls.append((track_id, pos_us))

    class _FakeDbusIface:
        async def call_list_names(self) -> list[str]:
            return ["org.mpris.MediaPlayer2.spotify"]

    class _FakeProxy:
        def get_interface(self, iface: str):
            if iface == "org.freedesktop.DBus":
                return _FakeDbusIface()
            if iface == "org.mpris.MediaPlayer2.Player":
                return _FakePlayerIface()
            return _FakePropsIface()

    class _FakeBus:
        connected = True

        async def introspect(self, _bus_name: str, _path: str) -> str:
            return "ok"

        def get_proxy_object(self, _bus_name: str, _path: str, _i: str):
            return _FakeProxy()

    async def _run_mpris() -> None:
        backend = LinuxMprisBackend()
        backend._bus = _FakeBus()
        snap = await backend.snapshot()
        assert snap.position_ms == 15_500
        assert snap.duration_ms == 180_000
        assert await backend.seek(60_000) is True
        assert seek_calls == [("/org/mpris/MediaPlayer2/Track/123", 60_000_000)]

    asyncio.run(_run_mpris())

    # Windows SMTC progress + seek
    smtc_seeks: list[int] = []

    class _FakePlaybackType:
        VIDEO = 2
        MUSIC = 1

    class _FakeStatus:
        PLAYING = 4
        PAUSED = 5
        STOPPED = 2

    class _FakeTimeline:
        last_updated_time = None
        position = dt.timedelta(seconds=25)
        start_time = dt.timedelta(seconds=0)
        end_time = dt.timedelta(seconds=120)

    class _FakeSession:
        source_app_user_model_id = "Spotify.exe"

        def get_playback_info(self):
            return type("I", (), {"playback_status": _FakeStatus.PLAYING, "playback_type": 1, "controls": None})()

        async def try_get_media_properties_async(self):
            return type("P", (), {"title": "Track", "artist": "Art", "album_artist": "", "playback_type": 1, "thumbnail": None})()

        def get_timeline_properties(self):
            return _FakeTimeline()

        async def try_change_playback_position_async(self, ticks: int) -> bool:
            smtc_seeks.append(ticks)
            return True

    async def _run_smtc() -> None:
        backend = WindowsSmtcBackend(retry_delay_sec=0.0)
        backend._manager = type("M", (), {"get_sessions": lambda self: [_FakeSession()]})()
        backend._import_winrt = lambda: (_FakePlaybackType, None, _FakeStatus, None, None)  # type: ignore[method-assign]
        snap = await backend.snapshot()
        assert snap.position_ms == 25_000
        assert snap.duration_ms == 120_000
        assert await backend.seek(45_000) is True
        assert smtc_seeks == [45_000 * 10_000]

    asyncio.run(_run_smtc())
