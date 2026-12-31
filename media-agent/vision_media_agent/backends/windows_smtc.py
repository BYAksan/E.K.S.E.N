"""Windows System Media Transport Controls (SMTC) backend via WinRT."""

from __future__ import annotations

import asyncio
import logging
import time
from collections import OrderedDict
from collections.abc import Awaitable, Callable
from typing import Any

from .base import (
    MediaBackend,
    MediaSessionCandidate,
    MediaSnapshot,
    PlaybackStatus,
    infer_media_kind_and_aspect,
    normalize_app_name,
    select_active_session,
)

logger = logging.getLogger(__name__)

_MAX_THUMB_BYTES = 20 * 1024 * 1024
_THUMB_CACHE_MAX_ENTRIES = 16
_THUMB_RETRY_DELAY_SEC = 0.15


class WindowsSmtcBackend(MediaBackend):
    """WinRT GlobalSystemMediaTransportControlsSessionManager backend."""

    def __init__(self, retry_delay_sec: float = _THUMB_RETRY_DELAY_SEC) -> None:
        self._manager: Any = None
        self._last_active_ts: dict[str, float] = {}
        self._last_signatures: dict[str, tuple[str, str, str]] = {}
        self._thumb_cache: OrderedDict[str, bytes] = OrderedDict()
        self._last_winner_track_key: str | None = None
        self._last_winner_session: Any = None
        self._retry_delay_sec = retry_delay_sec

    @staticmethod
    def _import_winrt() -> tuple[Any, Any, Any, Any, Any]:
        from winrt.windows.media import MediaPlaybackType
        from winrt.windows.media.control import (
            GlobalSystemMediaTransportControlsSessionManager,
            GlobalSystemMediaTransportControlsSessionPlaybackStatus,
        )
        from winrt.windows.storage.streams import Buffer, InputStreamOptions

        return (
            MediaPlaybackType,
            GlobalSystemMediaTransportControlsSessionManager,
            GlobalSystemMediaTransportControlsSessionPlaybackStatus,
            Buffer,
            InputStreamOptions,
        )

    async def _ensure_manager(self) -> Any:
        if self._manager is None:
            _, session_manager_cls, _, _, _ = self._import_winrt()
            self._manager = await session_manager_cls.request_async()
        return self._manager

    @staticmethod
    def _map_status(raw_status: int, status_enum: Any) -> PlaybackStatus:
        if raw_status == int(status_enum.PLAYING):
            return "playing"
        if raw_status == int(status_enum.PAUSED):
            return "paused"
        return "stopped"

    @staticmethod
    def _map_playback_type(raw_type: Any, media_type_enum: Any) -> str | None:
        if raw_type is None:
            return None
        try:
            val = int(raw_type)
        except (TypeError, ValueError):
            return None
        if val == int(media_type_enum.VIDEO):
            return "video"
        if val == int(media_type_enum.MUSIC):
            return "music"
        return None

    async def _read_session_candidate(
        self,
        session_id: str,
        raw_aumid: str,
        session: Any,
        playback_info: Any,
        status: PlaybackStatus,
        media_type_enum: Any,
        now_wall: float,
    ) -> tuple[MediaSessionCandidate, Any, Any, Any]:
        media_props = None
        try:
            media_props = await session.try_get_media_properties_async()
        except Exception as exc:
            logger.debug("SMTC media properties error for %s: %s", session_id, exc)

        title = str(getattr(media_props, "title", "") or "").strip()
        artist = str(getattr(media_props, "artist", "") or "").strip()
        if not artist:
            artist = str(getattr(media_props, "album_artist", "") or "").strip()

        raw_pb_type = getattr(media_props, "playback_type", None)
        if raw_pb_type is None:
            raw_pb_type = getattr(playback_info, "playback_type", None)
        playback_type_str = self._map_playback_type(raw_pb_type, media_type_enum)

        app = normalize_app_name(raw_aumid, title=title)
        media_kind, aspect = infer_media_kind_and_aspect(app, playback_type=playback_type_str)

        sig = (status, title, artist)
        prev_sig = self._last_signatures.get(session_id)
        if status == "playing" or prev_sig != sig or session_id not in self._last_active_ts:
            self._last_active_ts[session_id] = now_wall
        self._last_signatures[session_id] = sig

        ts = self._last_active_ts[session_id]
        position_ms = 0
        duration_ms = 0
        try:
            timeline = session.get_timeline_properties()
            if timeline is not None:
                updated_dt = getattr(timeline, "last_updated_time", None)
                if updated_dt is not None and getattr(updated_dt, "year", 0) >= 1970:
                    tl_ts = float(updated_dt.timestamp())
                    if tl_ts > 0 and status != "playing":
                        ts = max(tl_ts, ts) if prev_sig == sig else ts
                pos_td = getattr(timeline, "position", None)
                start_td = getattr(timeline, "start_time", None)
                end_td = getattr(timeline, "end_time", None)
                if pos_td is not None and hasattr(pos_td, "total_seconds"):
                    position_ms = max(0, int(pos_td.total_seconds() * 1000))
                if end_td is not None and hasattr(end_td, "total_seconds"):
                    start_sec = (
                        start_td.total_seconds()
                        if (start_td is not None and hasattr(start_td, "total_seconds"))
                        else 0.0
                    )
                    duration_ms = max(0, int((end_td.total_seconds() - start_sec) * 1000))
        except (OSError, ValueError, OverflowError, AttributeError, TypeError):
            pass

        candidate = MediaSessionCandidate(
            session_id=session_id,
            raw_app=app,
            status=status,
            title=title,
            artist=artist,
            media_kind=media_kind,
            aspect=aspect,
            last_active_ts=ts,
            position_ms=position_ms,
            duration_ms=duration_ms,
        )
        return candidate, session, playback_info, media_props

    async def _collect_sessions(self) -> list[tuple[MediaSessionCandidate, Any, Any, Any]]:
        media_type_enum, _, status_enum, _, _ = self._import_winrt()
        manager = await self._ensure_manager()
        try:
            raw_sessions = list(manager.get_sessions())
        except Exception as exc:
            logger.debug("SMTC get_sessions failed (%s); resetting manager", exc)
            self._manager = None
            manager = await self._ensure_manager()
            raw_sessions = list(manager.get_sessions())

        active_entries: list[tuple[str, str, Any, Any, PlaybackStatus]] = []
        seen_session_ids: set[str] = set()

        for idx, session in enumerate(raw_sessions):
            try:
                raw_aumid = str(getattr(session, "source_app_user_model_id", "") or "")
                session_id = f"{raw_aumid}#{idx}" if raw_aumid else f"smtc#{idx}"

                playback_info = session.get_playback_info()
                status = self._map_status(int(playback_info.playback_status), status_enum)
                if status == "stopped":
                    continue

                seen_session_ids.add(session_id)
                active_entries.append((session_id, raw_aumid, session, playback_info, status))
            except Exception as exc:
                logger.debug("Skipping SMTC session due to error: %s", exc)

        for stale in list(self._last_active_ts):
            if stale not in seen_session_ids:
                self._last_active_ts.pop(stale, None)
        for stale in list(self._last_signatures):
            if stale not in seen_session_ids:
                self._last_signatures.pop(stale, None)

        if not active_entries:
            return []

        now_wall = time.time()
        results = await asyncio.gather(
            *(
                self._read_session_candidate(
                    session_id=session_id,
                    raw_aumid=raw_aumid,
                    session=session,
                    playback_info=playback_info,
                    status=status,
                    media_type_enum=media_type_enum,
                    now_wall=now_wall,
                )
                for session_id, raw_aumid, session, playback_info, status in active_entries
            ),
            return_exceptions=True,
        )

        collected: list[tuple[MediaSessionCandidate, Any, Any, Any]] = []
        for (session_id, _, _, _, _), item in zip(active_entries, results):
            if isinstance(item, Exception):
                logger.debug("Skipping SMTC session %s due to error: %s", session_id, item)
            elif item is not None:
                collected.append(item)

        return collected

    async def _read_thumbnail_bytes(self, media_props: Any, cache_key: str) -> bytes | None:
        if cache_key in self._thumb_cache:
            self._thumb_cache.move_to_end(cache_key)
            return self._thumb_cache[cache_key]

        thumb_ref = getattr(media_props, "thumbnail", None) if media_props is not None else None
        if thumb_ref is None:
            return None

        _, _, _, buffer_cls, input_stream_options = self._import_winrt()
        stream = None
        try:
            stream = await thumb_ref.open_read_async()
            size = int(getattr(stream, "size", 0) or 0)
            if size <= 0 or size > _MAX_THUMB_BYTES:
                return None
            buf = buffer_cls(size)
            result_buf = await stream.read_async(buf, size, input_stream_options.NONE)
            active_buf = result_buf or buf
            mv = memoryview(active_buf)
            raw_len = getattr(active_buf, "length", size)
            actual_len = len(mv) if raw_len is None else max(0, min(int(raw_len), len(mv)))
            raw_bytes = bytes(mv[:actual_len])
            if not raw_bytes:
                return None
            self._thumb_cache[cache_key] = raw_bytes
            self._thumb_cache.move_to_end(cache_key)
            while len(self._thumb_cache) > _THUMB_CACHE_MAX_ENTRIES:
                self._thumb_cache.popitem(last=False)
            return raw_bytes
        except Exception as exc:
            logger.debug("Failed reading SMTC thumbnail for %s: %s", cache_key, exc)
            return None
        finally:
            if stream is not None:
                try:
                    stream.close()
                except Exception:
                    pass

    async def snapshot(self) -> MediaSnapshot:
        sessions = await self._collect_sessions()
        winner = select_active_session(item[0] for item in sessions)
        if winner is None:
            self._last_winner_track_key = None
            self._last_winner_session = None
            return MediaSnapshot.stopped()

        winner_session = None
        winner_props = None
        for cand, session, _, props in sessions:
            if cand.session_id == winner.session_id:
                winner_session = session
                winner_props = props
                break
        self._last_winner_session = winner_session

        art_cache_key = f"{winner.session_id}|{winner.title}|{winner.artist}"
        art_bytes = await self._read_thumbnail_bytes(winner_props, art_cache_key)
        if art_bytes is None and art_cache_key != self._last_winner_track_key:
            # Browser/SMTC thumbnail streams can be transiently empty right after track/video switch.
            await asyncio.sleep(self._retry_delay_sec)
            retry_props = winner_props
            if winner_session is not None and hasattr(winner_session, "try_get_media_properties_async"):
                try:
                    refreshed = await winner_session.try_get_media_properties_async()
                    if refreshed is not None:
                        retry_props = refreshed
                except Exception as exc:
                    logger.debug("SMTC retry media properties failed for %s: %s", art_cache_key, exc)
            art_bytes = await self._read_thumbnail_bytes(retry_props, art_cache_key)
        self._last_winner_track_key = art_cache_key

        return MediaSnapshot(
            status=winner.status,
            media_kind=winner.media_kind,
            aspect=winner.aspect,
            app=winner.raw_app,
            title=winner.title,
            artist=winner.artist,
            art_bytes=art_bytes,
            art_url=winner.art_url,
            art_cache_key=art_cache_key,
            page_url=winner.page_url,
            position_ms=winner.position_ms,
            duration_ms=winner.duration_ms,
        )

    async def _select_winner_session(self) -> tuple[MediaSessionCandidate, Any, Any] | None:
        sessions = await self._collect_sessions()
        winner = select_active_session(item[0] for item in sessions)
        if winner is None:
            self._last_winner_session = None
            return None
        for cand, session, playback_info, _ in sessions:
            if cand.session_id == winner.session_id:
                self._last_winner_session = session
                return cand, session, playback_info
        self._last_winner_session = None
        return None

    @staticmethod
    def _is_same_session(first: Any, second: Any) -> bool:
        if first is second:
            return True
        try:
            return bool(first == second)
        except Exception:
            return False

    def _get_cached_active_session(self) -> tuple[Any, Any, PlaybackStatus] | None:
        cached = self._last_winner_session
        if cached is None:
            return None
        try:
            _, _, status_enum, _, _ = self._import_winrt()
            playback_info = cached.get_playback_info()
            status = self._map_status(int(playback_info.playback_status), status_enum)
        except Exception as exc:
            logger.debug("SMTC cached session playback_info failed: %s", exc)
            self._last_winner_session = None
            return None
        if status == "stopped":
            self._last_winner_session = None
            return None
        return cached, playback_info, status

    async def _dispatch_command(
        self,
        action_name: str,
        invoke: Callable[[Any, Any, PlaybackStatus], Awaitable[Any]],
    ) -> bool:
        tried_session: Any = None
        cached_info = self._get_cached_active_session()
        if cached_info is not None:
            cached_session, playback_info, status = cached_info
            tried_session = cached_session
            label = str(getattr(cached_session, "source_app_user_model_id", "") or "cached")
            try:
                if bool(await invoke(cached_session, playback_info, status)):
                    return True
            except Exception as exc:
                logger.warning("SMTC %s failed for cached %s: %s", action_name, label, exc)
            self._last_winner_session = None

        selected = await self._select_winner_session()
        if selected is None:
            return False
        cand, session, playback_info = selected
        if tried_session is not None and self._is_same_session(session, tried_session):
            return False
        try:
            return bool(await invoke(session, playback_info, cand.status))
        except Exception as exc:
            logger.warning("SMTC %s failed for %s: %s", action_name, cand.session_id, exc)
            return False

    async def play_pause(self) -> bool:
        async def _invoke(session: Any, playback_info: Any, status: PlaybackStatus) -> bool:
            controls = getattr(playback_info, "controls", None)
            if controls is not None and getattr(controls, "is_play_pause_toggle_enabled", False):
                return bool(await session.try_toggle_play_pause_async())
            if status == "playing":
                return bool(await session.try_pause_async())
            if status == "paused":
                return bool(await session.try_play_async())
            return bool(await session.try_toggle_play_pause_async())

        return await self._dispatch_command("play_pause", _invoke)

    async def next(self) -> bool:
        return await self._dispatch_command(
            "next",
            lambda session, _info, _status: session.try_skip_next_async(),
        )

    async def previous(self) -> bool:
        return await self._dispatch_command(
            "previous",
            lambda session, _info, _status: session.try_skip_previous_async(),
        )

    async def seek(self, position_ms: int) -> bool:
        target_ms = max(0, int(position_ms))
        target_ticks = target_ms * 10_000  # WinRT TimeSpan ticks (100ns units)
        return await self._dispatch_command(
            "seek",
            lambda session, _info, _status: session.try_change_playback_position_async(target_ticks),
        )
