"""Tests for OS backend factory selection, session priority, and normalization."""

from __future__ import annotations

import asyncio
import sys

import pytest

from vision_media_agent.backends import (
    MediaSessionCandidate,
    UnsupportedPlatformError,
    create_backend,
    infer_media_kind_and_aspect,
    is_ghost_session,
    normalize_app_name,
    select_active_session,
)
from vision_media_agent.backends.linux_mpris import LinuxMprisBackend
from vision_media_agent.backends.windows_smtc import WindowsSmtcBackend


def test_create_backend_selects_windows_and_linux_and_rejects_others(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(sys, "platform", "win32")
    assert isinstance(create_backend(), WindowsSmtcBackend)

    monkeypatch.setattr(sys, "platform", "linux")
    assert isinstance(create_backend(), LinuxMprisBackend)

    monkeypatch.setattr(sys, "platform", "darwin")
    with pytest.raises(UnsupportedPlatformError):
        create_backend()

    with pytest.raises(UnsupportedPlatformError):
        create_backend("freebsd13")


def test_select_active_session_prioritizes_playing_over_newer_paused_and_ghosts() -> None:
    ghost_empty = MediaSessionCandidate(
        session_id="chrome#ghost",
        raw_app="Chrome",
        status="playing",
        title="",
        artist="   ",
        media_kind="video",
        aspect="16:9",
        last_active_ts=999.0,
    )
    stopped = MediaSessionCandidate(
        session_id="vlc#stopped",
        raw_app="VLC",
        status="stopped",
        title="Old Movie",
        artist="",
        media_kind="video",
        aspect="16:9",
        last_active_ts=950.0,
    )
    newer_paused = MediaSessionCandidate(
        session_id="edge#paused",
        raw_app="YouTube",
        status="paused",
        title="Paused Video",
        artist="Channel",
        media_kind="video",
        aspect="16:9",
        last_active_ts=500.0,
    )
    older_playing = MediaSessionCandidate(
        session_id="spotify#playing",
        raw_app="Spotify",
        status="playing",
        title="Playing Track",
        artist="Band",
        media_kind="music",
        aspect="1:1",
        last_active_ts=100.0,
    )

    assert is_ghost_session(ghost_empty)
    assert is_ghost_session(stopped)

    winner = select_active_session([ghost_empty, stopped, newer_paused, older_playing])
    assert winner is not None
    assert winner.session_id == "spotify#playing"


def test_select_active_session_picks_most_recent_paused_when_none_playing() -> None:
    older_paused = MediaSessionCandidate(
        session_id="spotify#1",
        raw_app="Spotify",
        status="paused",
        title="Song A",
        artist="Artist A",
        media_kind="music",
        aspect="1:1",
        last_active_ts=100.0,
    )
    newer_paused = MediaSessionCandidate(
        session_id="vlc#2",
        raw_app="VLC",
        status="paused",
        title="Video B",
        artist="Creator B",
        media_kind="video",
        aspect="16:9",
        last_active_ts=250.0,
    )

    winner = select_active_session([older_paused, newer_paused])
    assert winner is not None
    assert winner.session_id == "vlc#2"

    assert select_active_session([]) is None


def test_normalize_app_name_and_media_kind_inference() -> None:
    assert normalize_app_name("Spotify.exe") == "Spotify"
    assert normalize_app_name("org.mpris.MediaPlayer2.vlc.instance1234") == "VLC"
    assert normalize_app_name("308046B0AF4A39CB", title="Lo-Fi Mix - YouTube") == "YouTube"
    assert (
        normalize_app_name("msedge.exe", title="Track", url="https://music.youtube.com/watch?v=123")
        == "YouTube Music"
    )

    assert infer_media_kind_and_aspect("Spotify") == ("music", "1:1")
    assert infer_media_kind_and_aspect("YouTube") == ("video", "16:9")
    assert infer_media_kind_and_aspect("YouTube Music") == ("music", "1:1")
    assert infer_media_kind_and_aspect("Chrome", playback_type="video") == ("video", "16:9")
    assert infer_media_kind_and_aspect("VLC", playback_type="music") == ("music", "1:1")


def test_linux_mpris_concurrent_playing_no_flap_prunes_and_fast_cmd() -> None:
    class _FakePropsIface:
        def __init__(self, bus_name: str, state: dict) -> None:
            self._bus_name = bus_name
            self._state = state

        async def call_get_all(self, iface: str) -> dict:
            player_cfg = self._state["players"][self._bus_name]
            if player_cfg.get("hang"):
                await asyncio.sleep(5.0)
            delay = player_cfg.get("delay", 0.0)
            if delay > 0:
                await asyncio.sleep(delay)
            if iface == "org.mpris.MediaPlayer2":
                return {"Identity": player_cfg["identity"]}
            return {
                "PlaybackStatus": player_cfg["status"],
                "CanControl": True,
                "Metadata": {
                    "xesam:title": player_cfg["title"],
                    "xesam:artist": [player_cfg["artist"]],
                    "xesam:url": "",
                    "mpris:artUrl": "",
                },
            }

    class _FakePlayerIface:
        def __init__(self, bus_name: str, state: dict) -> None:
            self._bus_name = bus_name
            self._state = state

        async def call_play_pause(self) -> None:
            self._state["commands"].append(self._bus_name)

        async def call_next(self) -> None:
            self._state["commands"].append(f"{self._bus_name}:next")

        async def call_previous(self) -> None:
            self._state["commands"].append(f"{self._bus_name}:prev")

    class _FakeDbusIface:
        def __init__(self, state: dict) -> None:
            self._state = state

        async def call_list_names(self) -> list[str]:
            return list(self._state["players"].keys())

    class _FakeProxy:
        def __init__(self, bus_name: str, state: dict) -> None:
            self._bus_name = bus_name
            self._state = state

        def get_interface(self, iface: str):
            if iface == "org.freedesktop.DBus":
                return _FakeDbusIface(self._state)
            if iface == "org.freedesktop.DBus.Properties":
                return _FakePropsIface(self._bus_name, self._state)
            if iface == "org.mpris.MediaPlayer2.Player":
                return _FakePlayerIface(self._bus_name, self._state)
            raise KeyError(iface)

    class _FakeBus:
        connected = True

        def __init__(self, state: dict) -> None:
            self._state = state

        async def introspect(self, bus_name: str, _path: str) -> str:
            if bus_name != "org.freedesktop.DBus":
                self._state["introspected"].append(bus_name)
                if self._state["players"].get(bus_name, {}).get("hang"):
                    await asyncio.sleep(5.0)
            return bus_name

        def get_proxy_object(self, bus_name: str, _path: str, _introspection: str):
            return _FakeProxy(bus_name, self._state)

        def disconnect(self) -> None:
            self.connected = False

    async def _run() -> None:
        state = {
            "players": {
                "org.mpris.MediaPlayer2.chromium.instance1": {
                    "identity": "Chrome",
                    "status": "Playing",
                    "title": "Movie",
                    "artist": "Director",
                    "delay": 0.0,
                },
            },
            "commands": [],
            "introspected": [],
        }
        backend = LinuxMprisBackend()
        backend._bus = _FakeBus(state)
        backend._youtube_urls.find = lambda _title: "https://www.youtube.com/watch?v=abc"

        # Poll 1: Chrome starts playing first
        snap1 = await backend.snapshot()
        assert snap1.app == "YouTube"

        # Poll 2: Spotify starts playing AFTER Chrome -> Last Playing Wins -> Spotify
        state["players"]["org.mpris.MediaPlayer2.spotify"] = {
            "identity": "Spotify",
            "status": "Playing",
            "title": "Song",
            "artist": "Artist",
            "delay": 0.02,
        }
        snap2 = await backend.snapshot()
        assert snap2.app == "Spotify"

        # Poll 3 & 4: Flip D-Bus reply latency jitter between Chrome and Spotify; winner must NOT flap!
        state["players"]["org.mpris.MediaPlayer2.chromium.instance1"]["delay"] = 0.03
        state["players"]["org.mpris.MediaPlayer2.spotify"]["delay"] = 0.0
        snap3 = await backend.snapshot()
        assert snap3.app == "Spotify"

        state["players"]["org.mpris.MediaPlayer2.chromium.instance1"]["delay"] = 0.0
        state["players"]["org.mpris.MediaPlayer2.spotify"]["delay"] = 0.03
        snap4 = await backend.snapshot()
        assert snap4.app == "Spotify"

        # Fast-path command dispatch must target _last_winner_bus directly without touching a hanging player
        state["players"]["org.mpris.MediaPlayer2.chromium.instance2"] = {
            "identity": "Hang",
            "status": "Paused",
            "title": "Stuck",
            "artist": "None",
            "hang": True,
        }
        state["introspected"].clear()
        ok = await asyncio.wait_for(backend.play_pause(), timeout=0.5)
        assert ok is True
        assert state["commands"] == ["org.mpris.MediaPlayer2.spotify"]
        assert state["introspected"] == []

        # Prune stale keys when Chrome & hanging disappear from bus
        del state["players"]["org.mpris.MediaPlayer2.chromium.instance1"]
        del state["players"]["org.mpris.MediaPlayer2.chromium.instance2"]
        await backend.snapshot()
        assert "org.mpris.MediaPlayer2.chromium.instance1" not in backend._last_active_ts
        assert "org.mpris.MediaPlayer2.chromium.instance1" not in backend._last_signatures
        assert "org.mpris.MediaPlayer2.chromium.instance1" not in backend._identity_cache

    asyncio.run(_run())


def test_windows_smtc_slices_returned_buffer_and_prunes_stale_sessions() -> None:
    class _FakePlaybackType:
        VIDEO = 2
        MUSIC = 1

    class _FakeStatus:
        PLAYING = 4
        PAUSED = 5
        STOPPED = 2

    class _FakeInputStreamOptions:
        NONE = 0

    class _FakeBuffer:
        def __init__(self, capacity: int, length: int | None = None, data: bytes | None = None) -> None:
            self._buf = bytearray(data if data is not None else b"\x00" * capacity)
            self.length = capacity if length is None else length

        def __buffer__(self, flags: int) -> memoryview:
            return memoryview(self._buf)

    class _FakeStream:
        def __init__(self, total_cap: int, actual: bytes) -> None:
            self.size = total_cap
            self._actual = actual
            self.closed = False

        async def read_async(self, buf: _FakeBuffer, size: int, _opts: int) -> _FakeBuffer:
            padded = self._actual + b"\x99" * (size - len(self._actual))
            return _FakeBuffer(size, length=len(self._actual), data=padded)

        def close(self) -> None:
            self.closed = True

    class _FakeThumbRef:
        def __init__(self, stream: _FakeStream) -> None:
            self._stream = stream

        async def open_read_async(self) -> _FakeStream:
            return self._stream

    class _FakeMediaProps:
        def __init__(self, title: str, artist: str, thumb: _FakeThumbRef | None = None) -> None:
            self.title = title
            self.artist = artist
            self.album_artist = ""
            self.playback_type = _FakePlaybackType.MUSIC
            self.thumbnail = thumb

    class _FakePlaybackInfo:
        def __init__(self, status: int) -> None:
            self.playback_status = status
            self.playback_type = _FakePlaybackType.MUSIC
            self.controls = None

    class _FakeSession:
        def __init__(self, aumid: str, status: int, title: str, artist: str, thumb: _FakeThumbRef | None = None) -> None:
            self.source_app_user_model_id = aumid
            self._status = status
            self._props = _FakeMediaProps(title, artist, thumb=thumb)

        def get_playback_info(self) -> _FakePlaybackInfo:
            return _FakePlaybackInfo(self._status)

        async def try_get_media_properties_async(self) -> _FakeMediaProps:
            return self._props

        def get_timeline_properties(self):
            return None

    class _FakeManager:
        def __init__(self) -> None:
            self.sessions: list[_FakeSession] = []

        def get_sessions(self) -> list[_FakeSession]:
            return list(self.sessions)

    async def _run() -> None:
        backend = WindowsSmtcBackend()
        manager = _FakeManager()
        backend._manager = manager
        backend._import_winrt = lambda: (  # type: ignore[method-assign]
            _FakePlaybackType,
            None,
            _FakeStatus,
            _FakeBuffer,
            _FakeInputStreamOptions,
        )

        stream = _FakeStream(total_cap=16, actual=b"JPEGDATA")
        manager.sessions = [
            _FakeSession("Spotify.exe", _FakeStatus.PLAYING, "Track 1", "Artist 1", thumb=_FakeThumbRef(stream)),
        ]
        snap = await backend.snapshot()
        assert snap.art_bytes == b"JPEGDATA"
        assert stream.closed is True
        assert "Spotify.exe#0" in backend._last_active_ts

        # When session closes, stale keys must be pruned
        manager.sessions = []
        snap_empty = await backend.snapshot()
        assert snap_empty.status == "stopped"
        assert backend._last_active_ts == {}
        assert backend._last_signatures == {}

    asyncio.run(_run())


def test_state_payload_lists_sources_only_when_there_is_a_choice():
    from dataclasses import replace

    from vision_media_agent.backends.base import MediaSnapshot
    from vision_media_agent.client import build_state_payload

    one = replace(MediaSnapshot.stopped(), sources=("Spotify",))
    two = replace(one, sources=("Chrome", "Spotify"))
    assert "sources" not in build_state_payload(one, "", None, None)[0]
    assert build_state_payload(two, "", None, None)[0]["sources"] == ["Chrome", "Spotify"]
