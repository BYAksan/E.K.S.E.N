"""Linux MPRIS2 D-Bus media backend via dbus-next."""

from __future__ import annotations

import asyncio
import logging
import time
from dataclasses import replace
from typing import Any
from urllib.parse import urlsplit

from ..browser_history import YoutubeUrlFinder
from .base import (
    MediaBackend,
    MediaSessionCandidate,
    MediaSnapshot,
    PlaybackStatus,
    infer_media_kind_and_aspect,
    is_ghost_session,
    normalize_app_name,
    select_active_session,
)

logger = logging.getLogger(__name__)

_MPRIS_PREFIX = "org.mpris.MediaPlayer2."
_MPRIS_PATH = "/org/mpris/MediaPlayer2"
_MPRIS_ROOT_IFACE = "org.mpris.MediaPlayer2"
_MPRIS_PLAYER_IFACE = "org.mpris.MediaPlayer2.Player"
_DBUS_PROPS_IFACE = "org.freedesktop.DBus.Properties"
_DBUS_CALL_TIMEOUT = 1.5
# Tablette yalnız Spotify ve Chrome'da açık YouTube görünür ve kontrol edilir.
_SPOTIFY = f"{_MPRIS_PREFIX}spotify"
_CHROME_PREFIX = f"{_MPRIS_PREFIX}chromium."
# Chrome yeni videoyu geçmiş dosyasına yaklaşık 10 sn gecikmeyle yazar; o sürede önceki video ekranda kalır.
_YOUTUBE_HOLD_SECONDS = 20.0
_YOUTUBE_HOSTS = {"youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be"}


def _is_allowed_player(bus_name: str) -> bool:
    return bus_name == _SPOTIFY or bus_name.startswith((f"{_SPOTIFY}.", _CHROME_PREFIX))


def _is_youtube(url: str) -> bool:
    return (urlsplit(url).hostname or "") in _YOUTUBE_HOSTS


def _unwrap_variant(value: Any) -> Any:
    """Recursively unwrap dbus_next Variant instances."""
    while hasattr(value, "value") and hasattr(value, "signature"):
        value = value.value
    if isinstance(value, dict):
        return {k: _unwrap_variant(v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [_unwrap_variant(v) for v in value]
    return value


def _map_playback_status(raw: Any) -> PlaybackStatus:
    text = str(raw or "").strip().lower()
    if text == "playing":
        return "playing"
    if text == "paused":
        return "paused"
    return "stopped"


def _extract_artist(metadata: dict[str, Any]) -> str:
    raw_artist = metadata.get("xesam:artist")
    if isinstance(raw_artist, (list, tuple)):
        joined = ", ".join(str(item).strip() for item in raw_artist if str(item).strip())
        if joined:
            return joined
    elif isinstance(raw_artist, str) and raw_artist.strip():
        return raw_artist.strip()

    album_artist = metadata.get("xesam:albumArtist")
    if isinstance(album_artist, (list, tuple)):
        return ", ".join(str(item).strip() for item in album_artist if str(item).strip())
    if isinstance(album_artist, str):
        return album_artist.strip()
    return ""


_MPRIS_INTROSPECTION = """<node>
<interface name="org.freedesktop.DBus.Properties">
<method name="Get"><arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="v" direction="out"/></method>
<method name="GetAll"><arg type="s" direction="in"/><arg type="a{sv}" direction="out"/></method>
<method name="Set"><arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="v" direction="in"/></method>
</interface>
<interface name="org.mpris.MediaPlayer2.Player">
<method name="Next"/><method name="Previous"/><method name="Pause"/><method name="PlayPause"/>
<method name="Stop"/><method name="Play"/>
<method name="Seek"><arg type="x" direction="in"/></method>
<method name="SetPosition"><arg type="o" direction="in"/><arg type="x" direction="in"/></method>
</interface>
</node>"""

class LinuxMprisBackend(MediaBackend):
    """Async D-Bus MPRIS2 backend."""

    def __init__(self) -> None:
        self._youtube_urls = YoutubeUrlFinder()
        self._youtube_shown: dict[str, MediaSessionCandidate] = {}
        self._youtube_unknown_since: dict[str, float] = {}
        self._bus: Any = None
        self._cached_bus: Any = None
        self._dbus_iface: Any = None
        self._player_proxies: dict[str, Any] = {}
        self._last_active_ts: dict[str, float] = {}
        self._last_signatures: dict[str, tuple[str, str, str]] = {}
        self._identity_cache: dict[str, str] = {}
        self._track_ids: dict[str, str] = {}
        self._last_winner_bus: str | None = None
        self._preferred_app: str | None = None

    def _reset_bus_caches(self) -> None:
        self._cached_bus = None
        self._dbus_iface = None
        self._player_proxies.clear()
        self._identity_cache.clear()

    def _sync_bus_caches(self, bus: Any) -> None:
        if self._cached_bus is not bus:
            self._dbus_iface = None
            self._player_proxies.clear()
            self._identity_cache.clear()
            self._cached_bus = bus

    @staticmethod
    def _import_dbus() -> tuple[Any, Any]:
        from dbus_next import BusType
        from dbus_next.aio import MessageBus

        return MessageBus, BusType

    async def _ensure_bus(self) -> Any:
        if self._bus is not None and getattr(self._bus, "connected", True):
            self._sync_bus_caches(self._bus)
            return self._bus
        self._reset_bus_caches()
        message_bus_cls, bus_type = self._import_dbus()
        self._bus = await message_bus_cls(bus_type=bus_type.SESSION).connect()
        self._cached_bus = self._bus
        return self._bus

    async def _get_dbus_interface(self, bus: Any) -> Any:
        self._sync_bus_caches(bus)
        if self._dbus_iface is None:
            introspection = await asyncio.wait_for(
                bus.introspect("org.freedesktop.DBus", "/org/freedesktop/DBus"),
                timeout=_DBUS_CALL_TIMEOUT,
            )
            obj = bus.get_proxy_object("org.freedesktop.DBus", "/org/freedesktop/DBus", introspection)
            self._dbus_iface = obj.get_interface("org.freedesktop.DBus")
        return self._dbus_iface

    def _get_player_proxy(self, bus: Any, bus_name: str) -> Any:
        self._sync_bus_caches(bus)
        proxy = self._player_proxies.get(bus_name)
        if proxy is None:
            proxy = bus.get_proxy_object(bus_name, _MPRIS_PATH, _MPRIS_INTROSPECTION)
            self._player_proxies[bus_name] = proxy
        return proxy

    async def _list_mpris_names(self) -> list[str]:
        bus = await self._ensure_bus()
        dbus_iface = await self._get_dbus_interface(bus)
        try:
            names = await asyncio.wait_for(dbus_iface.call_list_names(), timeout=_DBUS_CALL_TIMEOUT)
        except Exception:
            self._dbus_iface = None
            raise
        return [str(name) for name in names if _is_allowed_player(str(name))]

    async def _read_player_candidate(
        self,
        bus_name: str,
        poll_ts: float | None = None,
    ) -> MediaSessionCandidate | None:
        bus = await self._ensure_bus()
        proxy = self._get_player_proxy(bus, bus_name)
        try:
            props_iface = proxy.get_interface(_DBUS_PROPS_IFACE)
            player_props_raw = await asyncio.wait_for(
                props_iface.call_get_all(_MPRIS_PLAYER_IFACE),
                timeout=_DBUS_CALL_TIMEOUT,
            )
        except Exception:
            self._player_proxies.pop(bus_name, None)
            raise
        player_props = _unwrap_variant(player_props_raw)
        if not isinstance(player_props, dict):
            return None

        if bus_name not in self._identity_cache:
            identity = ""
            try:
                root_props_raw = await asyncio.wait_for(
                    props_iface.call_get_all(_MPRIS_ROOT_IFACE),
                    timeout=_DBUS_CALL_TIMEOUT,
                )
                root_props = _unwrap_variant(root_props_raw)
                if isinstance(root_props, dict):
                    identity = str(root_props.get("Identity", "") or "").strip()
            except Exception:
                identity = ""
            self._identity_cache[bus_name] = identity
        identity = self._identity_cache[bus_name]

        status = _map_playback_status(player_props.get("PlaybackStatus"))
        metadata = player_props.get("Metadata")
        if not isinstance(metadata, dict):
            metadata = {}

        title = str(metadata.get("xesam:title", "") or "").strip()
        artist = _extract_artist(metadata)
        url = str(metadata.get("xesam:url", "") or "").strip()
        art_url = str(metadata.get("mpris:artUrl", "") or "").strip()
        if bus_name.startswith(_CHROME_PREFIX):
            if not url:
                url = await asyncio.to_thread(self._youtube_urls.find, title) or ""
            if not _is_youtube(url):
                return self._held_youtube(bus_name, status, poll_ts)
            self._youtube_unknown_since.pop(bus_name, None)

        raw_track_id = metadata.get("mpris:trackid")
        if isinstance(raw_track_id, str) and raw_track_id.strip():
            self._track_ids[bus_name] = raw_track_id.strip()

        def _us_to_ms(raw: Any) -> int:
            try:
                val = int(raw)
                return max(0, val // 1000)
            except (TypeError, ValueError):
                return 0

        position_ms = _us_to_ms(player_props.get("Position", 0))
        duration_ms = _us_to_ms(metadata.get("mpris:length", 0))

        app = normalize_app_name(identity or bus_name, title=title, url=url)
        media_kind, aspect = infer_media_kind_and_aspect(app, url=url, art_url=art_url)

        now = poll_ts if poll_ts is not None else time.monotonic()
        sig = (status, title, artist)
        prev_sig = self._last_signatures.get(bus_name)
        if prev_sig != sig or bus_name not in self._last_active_ts:
            self._last_active_ts[bus_name] = now
        self._last_signatures[bus_name] = sig

        can_control = bool(player_props.get("CanControl", True))
        candidate = MediaSessionCandidate(
            session_id=bus_name,
            raw_app=app,
            status=status,
            title=title,
            artist=artist,
            media_kind=media_kind,
            aspect=aspect,
            last_active_ts=self._last_active_ts[bus_name],
            art_url=art_url or None,
            page_url=url or None,
            position_ms=position_ms,
            duration_ms=duration_ms,
        )
        if bus_name.startswith(_CHROME_PREFIX):
            self._youtube_shown[bus_name] = candidate
        return candidate

    def _held_youtube(
        self,
        bus_name: str,
        status: PlaybackStatus,
        poll_ts: float | None,
    ) -> MediaSessionCandidate | None:
        """Video değişiminde, yeni başlık YouTube olarak doğrulanana kadar öncekini korur.

        Doğrulanmamış başlık tablete gönderilmez; başka bir siteye geçildiyse süre dolunca ekran boşalır.
        """
        shown = self._youtube_shown.get(bus_name)
        now = poll_ts if poll_ts is not None else time.monotonic()
        since = self._youtube_unknown_since.setdefault(bus_name, now)
        if shown is None or status == "stopped" or now - since >= _YOUTUBE_HOLD_SECONDS:
            self._youtube_shown.pop(bus_name, None)
            return None
        return replace(shown, status=status)

    async def _list_mpris_names_with_retry(self) -> list[str]:
        try:
            return await self._list_mpris_names()
        except Exception as exc:
            logger.debug("D-Bus MPRIS list failed (%s); resetting bus", exc)
            await self.close()
            try:
                return await self._list_mpris_names()
            except Exception as inner_exc:
                logger.warning("Unable to query D-Bus session bus: %s", inner_exc)
                return []

    async def _collect_candidates(self) -> list[MediaSessionCandidate]:
        names = await self._list_mpris_names_with_retry()

        active_set = set(names)
        for stale in list(self._last_active_ts):
            if stale not in active_set:
                self._last_active_ts.pop(stale, None)
        for stale in list(self._last_signatures):
            if stale not in active_set:
                self._last_signatures.pop(stale, None)
        for stale in list(self._identity_cache):
            if stale not in active_set:
                self._identity_cache.pop(stale, None)
        for stale in list(self._player_proxies):
            if stale not in active_set:
                self._player_proxies.pop(stale, None)
        for stale in list(self._track_ids):
            if stale not in active_set:
                self._track_ids.pop(stale, None)
        for stale in list(self._youtube_unknown_since):
            if stale not in active_set:
                self._youtube_unknown_since.pop(stale, None)
                self._youtube_shown.pop(stale, None)
        if self._last_winner_bus is not None and self._last_winner_bus not in active_set:
            self._last_winner_bus = None

        if not names:
            return []

        poll_ts = time.monotonic()
        results = await asyncio.gather(
            *(self._read_player_candidate(name, poll_ts=poll_ts) for name in names),
            return_exceptions=True,
        )
        candidates: list[MediaSessionCandidate] = []
        for name, item in zip(names, results):
            if isinstance(item, Exception):
                logger.debug("Skipping MPRIS player %s: %s", name, item)
            elif item is not None:
                candidates.append(item)
        return candidates

    async def snapshot(self) -> MediaSnapshot:
        candidates = await self._collect_candidates()
        valid = [c for c in candidates if not is_ghost_session(c)]
        sources = tuple(sorted({c.raw_app for c in valid}))
        # Seçilen kaynak kapandıysa otomatik seçime dönülür.
        preferred = [c for c in valid if c.raw_app == self._preferred_app]
        winner = select_active_session(preferred or valid)
        if winner is None:
            self._last_winner_bus = None
            return MediaSnapshot.stopped()
        self._last_winner_bus = winner.session_id

        art_cache_key = f"{winner.session_id}|{winner.title}|{winner.artist}|{winner.art_url or ''}|{winner.page_url or ''}"
        return MediaSnapshot(
            status=winner.status,
            media_kind=winner.media_kind,
            aspect=winner.aspect,
            app=winner.raw_app,
            title=winner.title,
            artist=winner.artist,
            art_bytes=None,
            art_url=winner.art_url,
            art_cache_key=art_cache_key,
            page_url=winner.page_url,
            position_ms=winner.position_ms,
            duration_ms=winner.duration_ms,
            sources=sources,
        )

    def select_source(self, app: str) -> None:
        self._preferred_app = app.strip() or None

    async def _call_player_method_on_bus(self, bus_name: str, method_name: str) -> bool:
        try:
            bus = await self._ensure_bus()
            proxy = self._get_player_proxy(bus, bus_name)
            player_iface = proxy.get_interface(_MPRIS_PLAYER_IFACE)
            method = getattr(player_iface, method_name)
            await asyncio.wait_for(method(), timeout=_DBUS_CALL_TIMEOUT)
            return True
        except Exception as exc:
            self._player_proxies.pop(bus_name, None)
            logger.warning("MPRIS %s failed on %s: %s", method_name, bus_name, exc)
            return False

    async def _invoke_player_method(self, method_name: str) -> bool:
        names = await self._list_mpris_names_with_retry()
        if not names:
            self._last_winner_bus = None
            return False

        tried_bus: str | None = None
        if self._last_winner_bus and self._last_winner_bus in names:
            tried_bus = self._last_winner_bus
            if await self._call_player_method_on_bus(tried_bus, method_name):
                return True

        candidates = await self._collect_candidates()
        winner = select_active_session(candidates)
        if winner is None:
            self._last_winner_bus = None
            return False
        self._last_winner_bus = winner.session_id
        if winner.session_id == tried_bus:
            return False
        return await self._call_player_method_on_bus(winner.session_id, method_name)

    async def play_pause(self) -> bool:
        return await self._invoke_player_method("call_play_pause")

    async def next(self) -> bool:
        return await self._invoke_player_method("call_next")

    async def previous(self) -> bool:
        return await self._invoke_player_method("call_previous")

    async def seek(self, position_ms: int) -> bool:
        target_ms = max(0, int(position_ms))
        target_us = target_ms * 1000
        names = await self._list_mpris_names_with_retry()
        if not names:
            self._last_winner_bus = None
            return False

        bus_name = self._last_winner_bus if (self._last_winner_bus in names) else None
        if bus_name is None:
            candidates = await self._collect_candidates()
            winner = select_active_session(candidates)
            if winner is None:
                return False
            bus_name = winner.session_id
            self._last_winner_bus = bus_name

        track_id = self._track_ids.get(bus_name)
        if not track_id:
            await self._read_player_candidate(bus_name)
            track_id = self._track_ids.get(bus_name)
        if not track_id:
            return False

        try:
            bus = await self._ensure_bus()
            proxy = self._get_player_proxy(bus, bus_name)
            player_iface = proxy.get_interface(_MPRIS_PLAYER_IFACE)
            await asyncio.wait_for(
                player_iface.call_set_position(track_id, target_us),
                timeout=_DBUS_CALL_TIMEOUT,
            )
            return True
        except Exception as exc:
            self._player_proxies.pop(bus_name, None)
            logger.warning("MPRIS seek failed on %s: %s", bus_name, exc)
            return False

    async def close(self) -> None:
        if self._bus is not None:
            try:
                self._bus.disconnect()
            except Exception:
                pass
            self._bus = None
        self._reset_bus_caches()
