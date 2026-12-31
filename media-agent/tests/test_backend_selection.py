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


def test_windows_smtc_skips_stopped_sessions_and_reads_active_sessions_in_parallel() -> None:
    class _FakePlaybackType:
        VIDEO = 2
        MUSIC = 1

    class _FakeStatus:
        PLAYING = 4
        PAUSED = 5
        STOPPED = 2

    class _FakeMediaProps:
        def __init__(self, title: str, artist: str) -> None:
            self.title = title
            self.artist = artist
            self.album_artist = ""
            self.playback_type = _FakePlaybackType.MUSIC
            self.thumbnail = None

    class _FakePlaybackInfo:
        def __init__(self, status: int) -> None:
            self.playback_status = status
            self.playback_type = _FakePlaybackType.MUSIC
            self.controls = None

    in_flight = 0
    max_in_flight = 0

    class _FakeSession:
        def __init__(
            self,
            aumid: str,
            status: int,
            title: str,
            artist: str,
            *,
            delay: float = 0.0,
            timeline_error: Exception | None = None,
        ) -> None:
            self.source_app_user_model_id = aumid
            self._status = status
            self._props = _FakeMediaProps(title, artist)
            self._delay = delay
            self._timeline_error = timeline_error
            self.media_props_calls = 0
            self.timeline_calls = 0

        def get_playback_info(self) -> _FakePlaybackInfo:
            return _FakePlaybackInfo(self._status)

        async def try_get_media_properties_async(self) -> _FakeMediaProps:
            nonlocal in_flight, max_in_flight
            self.media_props_calls += 1
            in_flight += 1
            max_in_flight = max(max_in_flight, in_flight)
            try:
                if self._delay > 0:
                    await asyncio.sleep(self._delay)
                return self._props
            finally:
                in_flight -= 1

        def get_timeline_properties(self):
            self.timeline_calls += 1
            if self._timeline_error is not None:
                raise self._timeline_error
            return None

    class _FakeManager:
        def __init__(self, sessions: list[_FakeSession]) -> None:
            self.sessions = sessions

        def get_sessions(self) -> list[_FakeSession]:
            return list(self.sessions)

    async def _run() -> None:
        stopped_sessions = [
            _FakeSession(f"StoppedApp{i}.exe", _FakeStatus.STOPPED, f"Old {i}", "Nobody", delay=0.05)
            for i in range(4)
        ]
        active_playing = _FakeSession("Spotify.exe", _FakeStatus.PLAYING, "Track A", "Artist A", delay=0.03)
        active_paused = _FakeSession("msedge.exe", _FakeStatus.PAUSED, "Video B", "Creator B", delay=0.03)

        backend = WindowsSmtcBackend(retry_delay_sec=0.0)
        manager = _FakeManager([*stopped_sessions, active_playing, active_paused])
        backend._manager = manager
        backend._import_winrt = lambda: (_FakePlaybackType, None, _FakeStatus, None, None)  # type: ignore[method-assign]

        collected = await backend._collect_sessions()
        assert len(collected) == 2
        assert max_in_flight == 2
        assert active_playing.media_props_calls == 1
        assert active_playing.timeline_calls == 1
        assert active_paused.media_props_calls == 1
        assert active_paused.timeline_calls == 1
        for stopped in stopped_sessions:
            assert stopped.media_props_calls == 0
            assert stopped.timeline_calls == 0

        snap = await backend.snapshot()
        assert snap.status == "playing"
        assert snap.app == "Spotify"
        assert snap.title == "Track A"
        for stopped in stopped_sessions:
            assert stopped.media_props_calls == 0
            assert stopped.timeline_calls == 0

        # Error in one active session inside gather must not block other active sessions
        broken_session = _FakeSession(
            "Broken.exe",
            _FakeStatus.PLAYING,
            "Crash",
            "Err",
            delay=0.01,
            timeline_error=RuntimeError("unexpected winrt failure"),
        )
        manager.sessions = [broken_session, active_paused]
        snap2 = await backend.snapshot()
        assert snap2.status == "paused"
        assert snap2.title == "Video B"
        # Stopped/removed Spotify session keys must be pruned
        assert "Spotify.exe#4" not in backend._last_active_ts
        assert "Spotify.exe#4" not in backend._last_signatures

    asyncio.run(_run())


def test_windows_smtc_commands_use_cached_winner_without_rescan() -> None:
    class _FakePlaybackType:
        VIDEO = 2
        MUSIC = 1

    class _FakeStatus:
        PLAYING = 4
        PAUSED = 5
        STOPPED = 2

    class _FakeControls:
        def __init__(self, toggle: bool = False) -> None:
            self.is_play_pause_toggle_enabled = toggle

    class _FakePlaybackInfo:
        def __init__(self, status: int, toggle: bool = False) -> None:
            self.playback_status = status
            self.playback_type = _FakePlaybackType.MUSIC
            self.controls = _FakeControls(toggle=toggle)

    class _FakeMediaProps:
        def __init__(self, title: str, artist: str) -> None:
            self.title = title
            self.artist = artist
            self.album_artist = ""
            self.playback_type = _FakePlaybackType.MUSIC
            self.thumbnail = None

    class _FakeSession:
        def __init__(self, aumid: str, status: int, title: str, artist: str) -> None:
            self.source_app_user_model_id = aumid
            self.status = status
            self.toggle_enabled = False
            self._props = _FakeMediaProps(title, artist)
            self.actions: list[str] = []
            self.media_props_calls = 0

        def get_playback_info(self) -> _FakePlaybackInfo:
            return _FakePlaybackInfo(self.status, toggle=self.toggle_enabled)

        async def try_get_media_properties_async(self) -> _FakeMediaProps:
            self.media_props_calls += 1
            return self._props

        def get_timeline_properties(self):
            return None

        async def try_toggle_play_pause_async(self) -> bool:
            self.actions.append("toggle")
            return True

        async def try_pause_async(self) -> bool:
            self.actions.append("pause")
            return True

        async def try_play_async(self) -> bool:
            self.actions.append("play")
            return True

        async def try_skip_next_async(self) -> bool:
            self.actions.append("next")
            return True

        async def try_skip_previous_async(self) -> bool:
            self.actions.append("previous")
            return True

        async def try_change_playback_position_async(self, ticks: int) -> bool:
            self.actions.append(f"seek:{ticks}")
            return True

    class _FakeManager:
        def __init__(self, sessions: list[_FakeSession]) -> None:
            self.sessions = sessions
            self.get_sessions_calls = 0

        def get_sessions(self) -> list[_FakeSession]:
            self.get_sessions_calls += 1
            return list(self.sessions)

    async def _run() -> None:
        spotify = _FakeSession("Spotify.exe", _FakeStatus.PLAYING, "Track 1", "Artist 1")
        manager = _FakeManager([spotify])
        backend = WindowsSmtcBackend(retry_delay_sec=0.0)
        backend._manager = manager
        backend._import_winrt = lambda: (_FakePlaybackType, None, _FakeStatus, None, None)  # type: ignore[method-assign]

        snap = await backend.snapshot()
        assert snap.app == "Spotify"
        assert backend._last_winner_session is spotify
        assert manager.get_sessions_calls == 1
        media_props_calls_after_snapshot = spotify.media_props_calls

        # All commands should hit cached winner directly without rescanning sessions
        assert await backend.play_pause() is True
        spotify.status = _FakeStatus.PAUSED
        assert await backend.play_pause() is True
        spotify.toggle_enabled = True
        assert await backend.play_pause() is True
        assert await backend.next() is True
        assert await backend.previous() is True
        assert await backend.seek(30_000) is True

        assert manager.get_sessions_calls == 1
        assert spotify.media_props_calls == media_props_calls_after_snapshot
        assert spotify.actions == ["pause", "play", "toggle", "next", "previous", f"seek:{30_000 * 10_000}"]

    asyncio.run(_run())


def test_windows_smtc_commands_fallback_on_stale_error_and_avoid_double_invoke() -> None:
    class _FakePlaybackType:
        VIDEO = 2
        MUSIC = 1

    class _FakeStatus:
        PLAYING = 4
        PAUSED = 5
        STOPPED = 2

    class _FakePlaybackInfo:
        def __init__(self, status: int) -> None:
            self.playback_status = status
            self.playback_type = _FakePlaybackType.MUSIC
            self.controls = None

    class _FakeMediaProps:
        def __init__(self, title: str, artist: str) -> None:
            self.title = title
            self.artist = artist
            self.album_artist = ""
            self.playback_type = _FakePlaybackType.MUSIC
            self.thumbnail = None

    class _FakeSession:
        def __init__(self, aumid: str, status: int, title: str, artist: str) -> None:
            self.source_app_user_model_id = aumid
            self.status = status
            self._props = _FakeMediaProps(title, artist)
            self.info_error: Exception | None = None
            self.cmd_error: Exception | None = None
            self.cmd_result = True
            self.calls: list[str] = []

        def get_playback_info(self) -> _FakePlaybackInfo:
            if self.info_error is not None:
                raise self.info_error
            return _FakePlaybackInfo(self.status)

        async def try_get_media_properties_async(self) -> _FakeMediaProps:
            return self._props

        def get_timeline_properties(self):
            return None

        async def try_pause_async(self) -> bool:
            self.calls.append("pause")
            if self.cmd_error is not None:
                raise self.cmd_error
            return self.cmd_result

        async def try_skip_next_async(self) -> bool:
            self.calls.append("next")
            if self.cmd_error is not None:
                raise self.cmd_error
            return self.cmd_result

        async def try_skip_previous_async(self) -> bool:
            self.calls.append("previous")
            if self.cmd_error is not None:
                raise self.cmd_error
            return self.cmd_result

        async def try_change_playback_position_async(self, ticks: int) -> bool:
            self.calls.append(f"seek:{ticks}")
            if self.cmd_error is not None:
                raise self.cmd_error
            return self.cmd_result

    class _FakeManager:
        def __init__(self, sessions: list[_FakeSession]) -> None:
            self.sessions = sessions

        def get_sessions(self) -> list[_FakeSession]:
            return list(self.sessions)

    async def _run() -> None:
        first = _FakeSession("Spotify.exe", _FakeStatus.PLAYING, "Song 1", "Artist 1")
        second = _FakeSession("VLC.exe", _FakeStatus.PLAYING, "Movie 2", "Director 2")
        manager = _FakeManager([first])
        backend = WindowsSmtcBackend(retry_delay_sec=0.0)
        backend._manager = manager
        backend._import_winrt = lambda: (_FakePlaybackType, None, _FakeStatus, None, None)  # type: ignore[method-assign]

        # Prime cache with first
        await backend.snapshot()
        assert backend._last_winner_session is first

        # 1. Cached session stops -> clears cache and falls back to second
        first.status = _FakeStatus.STOPPED
        manager.sessions = [first, second]
        assert await backend.play_pause() is True
        assert first.calls == []
        assert second.calls == ["pause"]
        assert backend._last_winner_session is second

        # 2. Cached session raises on get_playback_info -> falls back to third
        third = _FakeSession("msedge.exe", _FakeStatus.PLAYING, "Clip 3", "Channel 3")
        second.info_error = RuntimeError("session closed")
        manager.sessions = [third]
        assert await backend.next() is True
        assert third.calls == ["next"]
        assert backend._last_winner_session is third

        # 3. Cached session returns False -> falls back to fourth
        fourth = _FakeSession("MusicBee.exe", _FakeStatus.PLAYING, "Track 4", "Band 4")
        third.cmd_result = False
        manager.sessions = [fourth]
        assert await backend.previous() is True
        assert third.calls == ["next", "previous"]
        assert fourth.calls == ["previous"]
        assert backend._last_winner_session is fourth

        # 4. Cached session fails AND fallback selects the SAME session -> must NOT invoke twice
        fourth.cmd_error = RuntimeError("seek unsupported")
        manager.sessions = [fourth]
        assert await backend.seek(12_000) is False
        assert fourth.calls == ["previous", f"seek:{12_000 * 10_000}"]

    asyncio.run(_run())


def test_state_payload_lists_sources_only_when_there_is_a_choice():
    from dataclasses import replace

    from vision_media_agent.backends.base import MediaSnapshot
    from vision_media_agent.client import build_state_payload

    one = replace(MediaSnapshot.stopped(), sources=("Spotify",))
    two = replace(one, sources=("Chrome", "Spotify"))
    assert "sources" not in build_state_payload(one, "", None, None)[0]
    assert build_state_payload(two, "", None, None)[0]["sources"] == ["Chrome", "Spotify"]
