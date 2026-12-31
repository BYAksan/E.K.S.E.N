"""D-Bus proxy, static MPRIS schema, and Identity cache tests for LinuxMprisBackend."""

from __future__ import annotations

import asyncio
from typing import Any

from vision_media_agent.backends.linux_mpris import (
    LinuxMprisBackend,
    _MPRIS_INTROSPECTION,
    _MPRIS_PLAYER_IFACE,
    _MPRIS_ROOT_IFACE,
)

_SPOTIFY = "org.mpris.MediaPlayer2.spotify"
_CHROME = "org.mpris.MediaPlayer2.chromium.instance1"


class _CountingPropsIface:
    def __init__(self, bus_name: str, bus: _CountingBus) -> None:
        self._bus_name = bus_name
        self._bus = bus

    async def call_get_all(self, iface: str) -> dict[str, Any]:
        cfg = self._bus.players[self._bus_name]
        if iface == _MPRIS_ROOT_IFACE:
            self._bus.root_get_all_calls[self._bus_name] = (
                self._bus.root_get_all_calls.get(self._bus_name, 0) + 1
            )
            if cfg.get("root_error"):
                raise RuntimeError("root GetAll failed")
            return {"Identity": cfg.get("identity", "")}

        if iface == _MPRIS_PLAYER_IFACE:
            self._bus.player_get_all_calls[self._bus_name] = (
                self._bus.player_get_all_calls.get(self._bus_name, 0) + 1
            )
            if cfg.get("player_error"):
                raise RuntimeError("player GetAll failed")
            return {
                "PlaybackStatus": cfg.get("status", "Playing"),
                "CanControl": True,
                "Position": cfg.get("position_us", 10_000_000),
                "Metadata": {
                    "xesam:title": cfg.get("title", "Track"),
                    "xesam:artist": [cfg.get("artist", "Artist")],
                    "xesam:url": cfg.get("url", ""),
                    "mpris:artUrl": cfg.get("art_url", ""),
                    "mpris:trackid": cfg.get("track_id", "/org/mpris/MediaPlayer2/Track/1"),
                    "mpris:length": cfg.get("length_us", 180_000_000),
                },
            }
        raise KeyError(iface)


class _CountingPlayerIface:
    def __init__(self, bus_name: str, bus: _CountingBus) -> None:
        self._bus_name = bus_name
        self._bus = bus

    async def call_play_pause(self) -> None:
        cfg = self._bus.players[self._bus_name]
        if cfg.get("cmd_error"):
            raise RuntimeError("PlayPause failed")
        self._bus.commands.append((self._bus_name, "play_pause"))

    async def call_set_position(self, track_id: str, position_us: int) -> None:
        cfg = self._bus.players[self._bus_name]
        if cfg.get("seek_error"):
            raise RuntimeError("SetPosition failed")
        self._bus.commands.append((self._bus_name, f"seek:{track_id}:{position_us}"))


class _CountingDbusIface:
    def __init__(self, bus: _CountingBus) -> None:
        self._bus = bus

    async def call_list_names(self) -> list[str]:
        self._bus.list_names_calls += 1
        return list(self._bus.players.keys())


class _CountingProxy:
    def __init__(self, bus_name: str, bus: _CountingBus) -> None:
        self._bus_name = bus_name
        self._bus = bus

    def get_interface(self, iface: str) -> Any:
        if iface == "org.freedesktop.DBus":
            return _CountingDbusIface(self._bus)
        if iface == "org.freedesktop.DBus.Properties":
            return _CountingPropsIface(self._bus_name, self._bus)
        if iface == _MPRIS_PLAYER_IFACE:
            return _CountingPlayerIface(self._bus_name, self._bus)
        raise KeyError(iface)


class _CountingBus:
    def __init__(self, players: dict[str, dict[str, Any]]) -> None:
        self.connected = True
        self.players = players
        self.introspect_calls: list[tuple[str, str]] = []
        self.proxy_calls: list[tuple[str, str, Any]] = []
        self.list_names_calls = 0
        self.root_get_all_calls: dict[str, int] = {}
        self.player_get_all_calls: dict[str, int] = {}
        self.commands: list[tuple[str, str]] = []
        self.disconnected = False

    async def introspect(self, bus_name: str, path: str) -> str:
        self.introspect_calls.append((bus_name, path))
        return "<node/>"

    def get_proxy_object(self, bus_name: str, path: str, introspection: Any) -> _CountingProxy:
        self.proxy_calls.append((bus_name, path, introspection))
        return _CountingProxy(bus_name, self)

    def disconnect(self) -> None:
        self.connected = False
        self.disconnected = True


def _two_players() -> dict[str, dict[str, Any]]:
    return {
        _SPOTIFY: {
            "identity": "Spotify",
            "status": "Playing",
            "title": "Song",
            "artist": "Singer",
            "track_id": "/com/spotify/track/1",
        },
        _CHROME: {
            "identity": "Chrome",
            "status": "Paused",
            "title": "Video",
            "artist": "Channel",
            "url": "https://www.youtube.com/watch?v=abc123",
            "track_id": "/org/chromium/track/1",
        },
    }


def test_consecutive_snapshots_and_commands_reuse_dbus_proxy_static_schema_and_identity() -> None:
    async def _run() -> None:
        bus = _CountingBus(_two_players())
        backend = LinuxMprisBackend()
        backend._bus = bus

        for _ in range(10):
            snap = await backend.snapshot()
            assert snap.app == "Spotify"
            assert snap.title == "Song"
            assert snap.sources == ("Spotify", "YouTube")

        assert await backend.play_pause() is True
        assert await backend.seek(45_000) is True
        assert await backend.play_pause() is True

        # Introspect is called at most once total (only for org.freedesktop.DBus), never for players.
        assert bus.introspect_calls == [("org.freedesktop.DBus", "/org/freedesktop/DBus")]

        # Root GetAll is called at most once per player across 10 snapshots + commands.
        assert bus.root_get_all_calls == {_SPOTIFY: 1, _CHROME: 1}

        # Player proxies are created once per player using static _MPRIS_INTROSPECTION.
        player_proxy_calls = [c for c in bus.proxy_calls if c[0] != "org.freedesktop.DBus"]
        assert len(player_proxy_calls) == 2
        assert {c[0] for c in player_proxy_calls} == {_SPOTIFY, _CHROME}
        assert all(c[2] == _MPRIS_INTROSPECTION for c in player_proxy_calls)

        # org.freedesktop.DBus proxy is also created once.
        dbus_proxy_calls = [c for c in bus.proxy_calls if c[0] == "org.freedesktop.DBus"]
        assert len(dbus_proxy_calls) == 1

        assert bus.commands == [
            (_SPOTIFY, "play_pause"),
            (_SPOTIFY, "seek:/com/spotify/track/1:45000000"),
            (_SPOTIFY, "play_pause"),
        ]

    asyncio.run(_run())


def test_negative_identity_results_are_cached() -> None:
    async def _run() -> None:
        players = {
            _SPOTIFY: {
                "identity": "",
                "status": "Playing",
                "title": "Song",
                "artist": "Singer",
            },
            _CHROME: {
                "root_error": True,
                "status": "Paused",
                "title": "Video",
                "artist": "Channel",
                "url": "https://www.youtube.com/watch?v=abc123",
            },
        }
        bus = _CountingBus(players)
        backend = LinuxMprisBackend()
        backend._bus = bus

        for _ in range(5):
            snap = await backend.snapshot()
            assert snap.app == "Spotify"

        assert bus.root_get_all_calls == {_SPOTIFY: 1, _CHROME: 1}
        assert backend._identity_cache == {_SPOTIFY: "", _CHROME: ""}

    asyncio.run(_run())


def test_player_disappearance_and_rpc_errors_evict_player_caches() -> None:
    async def _run() -> None:
        players = _two_players()
        bus = _CountingBus(players)
        backend = LinuxMprisBackend()
        backend._bus = bus

        await backend.snapshot()
        assert _CHROME in backend._player_proxies
        assert _CHROME in backend._identity_cache

        # Remove Chrome from bus -> its proxy and identity cache entries are pruned.
        del players[_CHROME]
        await backend.snapshot()
        assert _CHROME not in backend._player_proxies
        assert _CHROME not in backend._identity_cache

        # Re-add Chrome -> proxy and identity are fetched fresh.
        players[_CHROME] = _two_players()[_CHROME]
        await backend.snapshot()
        assert _CHROME in backend._player_proxies
        assert bus.root_get_all_calls[_CHROME] == 2

        # Direct RPC failure in _call_player_method_on_bus evicts Spotify proxy.
        spotify_proxy_before = backend._player_proxies[_SPOTIFY]
        players[_SPOTIFY]["cmd_error"] = True
        assert await backend._call_player_method_on_bus(_SPOTIFY, "call_play_pause") is False
        assert _SPOTIFY not in backend._player_proxies

        # Full play_pause() failure also evicts and recreates proxy during fallback collection.
        players[_SPOTIFY]["cmd_error"] = False
        assert await backend.play_pause() is True
        spotify_proxy_recreated = backend._player_proxies[_SPOTIFY]
        assert spotify_proxy_recreated is not spotify_proxy_before

        players[_SPOTIFY]["cmd_error"] = True
        assert await backend.play_pause() is False
        assert backend._player_proxies[_SPOTIFY] is not spotify_proxy_recreated

        players[_SPOTIFY]["cmd_error"] = False
        assert await backend.play_pause() is True

        # RPC failure in seek evicts Spotify proxy so next call recreates it.
        spotify_proxy_before_seek = backend._player_proxies[_SPOTIFY]
        players[_SPOTIFY]["seek_error"] = True
        assert await backend.seek(12_000) is False
        assert _SPOTIFY not in backend._player_proxies

        players[_SPOTIFY]["seek_error"] = False
        assert await backend.seek(12_000) is True
        assert backend._player_proxies[_SPOTIFY] is not spotify_proxy_before_seek

        # RPC failure in _read_player_candidate evicts player proxy.
        chrome_proxy_before = backend._player_proxies[_CHROME]
        players[_CHROME]["player_error"] = True
        await backend.snapshot()
        assert _CHROME not in backend._player_proxies

        players[_CHROME]["player_error"] = False
        await backend.snapshot()
        assert backend._player_proxies[_CHROME] is not chrome_proxy_before

    asyncio.run(_run())


def test_close_and_bus_replacement_reset_all_caches() -> None:
    async def _run() -> None:
        bus1 = _CountingBus(_two_players())
        backend = LinuxMprisBackend()
        backend._bus = bus1

        await backend.snapshot()
        assert backend._dbus_iface is not None
        assert len(backend._player_proxies) == 2
        assert len(backend._identity_cache) == 2

        # Directly swapping backend._bus automatically invalidates caches.
        bus2 = _CountingBus(_two_players())
        backend._bus = bus2
        await backend.snapshot()
        assert bus2.introspect_calls == [("org.freedesktop.DBus", "/org/freedesktop/DBus")]
        assert bus2.root_get_all_calls == {_SPOTIFY: 1, _CHROME: 1}
        assert len(backend._player_proxies) == 2

        # Calling close() disconnects the bus and clears all caches.
        await backend.close()
        assert bus2.disconnected is True
        assert backend._bus is None
        assert backend._dbus_iface is None
        assert backend._player_proxies == {}
        assert backend._identity_cache == {}

    asyncio.run(_run())
