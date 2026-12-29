"""Tablete yalnız Spotify ve Chrome'daki YouTube gider."""

import asyncio

from vision_media_agent.backends.linux_mpris import LinuxMprisBackend, _is_allowed_player

_PREFIX = "org.mpris.MediaPlayer2."


class _Props:
    def __init__(self, title: str) -> None:
        self._title = title

    async def call_get_all(self, iface: str) -> dict:
        if iface.endswith("Player"):
            return {"PlaybackStatus": "Playing", "Metadata": {"xesam:title": self._title}}
        return {"Identity": "Chrome"}


class _Bus:
    connected = True

    def __init__(self, title: str) -> None:
        self._title = title

    async def introspect(self, *_args):
        return None

    def get_proxy_object(self, *_args):
        props = _Props(self._title)
        return type("Proxy", (), {"get_interface": lambda _self, _name: props})()


class _Finder:
    def find(self, title: str) -> str | None:
        return "https://www.youtube.com/watch?v=abc" if title == "Video" else None


def _read(bus_name: str, title: str):
    backend = LinuxMprisBackend()
    backend._bus = _Bus(title)
    backend._youtube_urls = _Finder()
    return asyncio.run(backend._read_player_candidate(_PREFIX + bus_name))


def test_only_spotify_and_chrome_players_are_listened_to():
    assert _is_allowed_player(_PREFIX + "spotify")
    assert _is_allowed_player(_PREFIX + "chromium.instance42")
    assert not _is_allowed_player(_PREFIX + "vlc")
    assert not _is_allowed_player(_PREFIX + "firefox.instance_1")


def test_chrome_is_shown_only_for_youtube():
    assert _read("chromium.instance1", "Video") is not None
    assert _read("chromium.instance1", "Netflix bölümü") is None
    assert _read("spotify", "Şarkı") is not None


def test_previous_video_stays_until_the_new_one_is_confirmed():
    backend = LinuxMprisBackend()
    backend._youtube_urls = _Finder()
    name = _PREFIX + "chromium.instance1"

    def read(title: str, at: float):
        backend._bus = _Bus(title)
        return asyncio.run(backend._read_player_candidate(name, poll_ts=at))

    assert read("Video", 0.0).title == "Video"
    assert read("Henüz geçmişte yok", 1.0).title == "Video"
    assert read("Henüz geçmişte yok", 30.0) is None
