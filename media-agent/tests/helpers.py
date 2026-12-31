"""Shared test helpers for media-agent tests: WinRT SMTC fakes, HTTP PNG server, and async TCP sessions."""

from __future__ import annotations

import asyncio
import datetime as dt
import http.server
import threading
from collections.abc import AsyncIterator, Awaitable, Callable, Iterator
from contextlib import asynccontextmanager, contextmanager
from pathlib import Path
from typing import Any

from vision_media_agent.backends.base import MediaBackend
from vision_media_agent.backends.windows_smtc import WindowsSmtcBackend
from vision_media_agent.client import run_session
from vision_media_agent.config import AgentConfig


class FakePlaybackType:
    VIDEO = 2
    MUSIC = 1


class FakeStatus:
    PLAYING = 4
    PAUSED = 5
    STOPPED = 2


class FakeInputStreamOptions:
    NONE = 0


class FakeBuffer:
    def __init__(self, capacity: int, length: int | None = None, data: bytes | None = None) -> None:
        self._buf = bytearray(data if data is not None else b"\x00" * capacity)
        self.length = capacity if length is None else length

    def __buffer__(self, flags: int) -> memoryview:
        return memoryview(self._buf)


class FakeStream:
    def __init__(self, payload: bytes, *, total_cap: int | None = None, pad_byte: bytes = b"\x99") -> None:
        self.size = len(payload) if total_cap is None else total_cap
        self._payload = payload
        self._pad_byte = pad_byte
        self.closed = False

    async def read_async(self, _buf: FakeBuffer, size: int, _opts: int) -> FakeBuffer:
        pad_len = max(0, size - len(self._payload))
        data = self._payload + self._pad_byte * pad_len
        return FakeBuffer(size, length=len(self._payload), data=data)

    def close(self) -> None:
        self.closed = True


class FakeThumbRef:
    def __init__(self, payload_or_stream: bytes | FakeStream) -> None:
        self._payload_or_stream = payload_or_stream

    async def open_read_async(self) -> FakeStream:
        if isinstance(self._payload_or_stream, FakeStream):
            return self._payload_or_stream
        return FakeStream(self._payload_or_stream)


class FakeMediaProps:
    def __init__(
        self,
        title: str,
        artist: str = "Artist",
        *,
        album_artist: str = "",
        playback_type: int = FakePlaybackType.MUSIC,
        thumbnail: FakeThumbRef | None = None,
    ) -> None:
        self.title = title
        self.artist = artist
        self.album_artist = album_artist
        self.playback_type = playback_type
        self.thumbnail = thumbnail


class FakePlaybackInfo:
    def __init__(
        self,
        playback_status: int = FakeStatus.PLAYING,
        playback_type: int = FakePlaybackType.MUSIC,
        controls: object = None,
    ) -> None:
        self.playback_status = playback_status
        self.playback_type = playback_type
        self.controls = controls


class FakeTimeline:
    def __init__(
        self,
        position: dt.timedelta,
        end_time: dt.timedelta,
        *,
        start_time: dt.timedelta = dt.timedelta(seconds=0),
        last_updated_time: dt.datetime | None = None,
    ) -> None:
        self.last_updated_time = last_updated_time
        self.position = position
        self.start_time = start_time
        self.end_time = end_time


class FakeSmtcSession:
    def __init__(
        self,
        aumid: str,
        *,
        status: int = FakeStatus.PLAYING,
        playback_type: int = FakePlaybackType.MUSIC,
        props: FakeMediaProps | None = None,
        props_factory: Callable[[int], FakeMediaProps] | None = None,
        timeline: FakeTimeline | None = None,
        on_seek: Callable[[int], bool] | None = None,
    ) -> None:
        self.source_app_user_model_id = aumid
        self._status = status
        self._playback_type = playback_type
        self._props = props or FakeMediaProps(title="", artist="", playback_type=playback_type)
        self._props_factory = props_factory
        self._timeline = timeline
        self._on_seek = on_seek
        self.calls = 0

    def get_playback_info(self) -> FakePlaybackInfo:
        return FakePlaybackInfo(self._status, self._playback_type)

    async def try_get_media_properties_async(self) -> FakeMediaProps:
        self.calls += 1
        if self._props_factory is not None:
            return self._props_factory(self.calls)
        return self._props

    def get_timeline_properties(self) -> FakeTimeline | None:
        return self._timeline

    async def try_change_playback_position_async(self, ticks: int) -> bool:
        if self._on_seek is not None:
            return self._on_seek(ticks)
        return False


class FakeSmtcManager:
    def __init__(self, sessions: list[FakeSmtcSession] | None = None) -> None:
        self.sessions: list[FakeSmtcSession] = list(sessions) if sessions is not None else []

    def get_sessions(self) -> list[FakeSmtcSession]:
        return list(self.sessions)


def bind_fake_winrt(backend: WindowsSmtcBackend, manager: FakeSmtcManager) -> FakeSmtcManager:
    backend._manager = manager
    backend._import_winrt = lambda: (  # type: ignore[method-assign]
        FakePlaybackType,
        None,
        FakeStatus,
        FakeBuffer,
        FakeInputStreamOptions,
    )
    return manager


def send_png_response(handler: http.server.BaseHTTPRequestHandler, png_bytes: bytes) -> None:
    handler.send_response(200)
    handler.send_header("Content-Type", "image/png")
    handler.send_header("Content-Length", str(len(png_bytes)))
    handler.end_headers()
    handler.wfile.write(png_bytes)


class SilentHTTPRequestHandler(http.server.BaseHTTPRequestHandler):
    def log_message(self, format: str, *args: object) -> None:
        return None


def make_png_handler(
    png_bytes: bytes,
    *,
    on_get: Callable[[http.server.BaseHTTPRequestHandler], bool | None] | None = None,
) -> type[http.server.BaseHTTPRequestHandler]:
    """Create a silent HTTP handler that delegates to *on_get* and defaults to 200 image/png."""

    class _PngHandler(SilentHTTPRequestHandler):
        def do_GET(self) -> None:
            if on_get is not None and on_get(self):
                return
            send_png_response(self, png_bytes)

    return _PngHandler


@contextmanager
def local_http_server(
    handler_cls: type[http.server.BaseHTTPRequestHandler],
    *,
    host: str = "127.0.0.1",
    port: int = 0,
) -> Iterator[int]:
    server = http.server.ThreadingHTTPServer((host, port), handler_cls)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield server.server_address[1]
    finally:
        server.shutdown()
        server.server_close()


@asynccontextmanager
async def tcp_server(
    client_cb: Callable[[asyncio.StreamReader, asyncio.StreamWriter], Awaitable[None]],
    *,
    host: str = "127.0.0.1",
    port: int = 0,
) -> AsyncIterator[int]:
    server = await asyncio.start_server(client_cb, host, port)
    try:
        yield server.sockets[0].getsockname()[1]
    finally:
        server.close()
        await server.wait_closed()


async def run_test_session(
    client_cb: Callable[[asyncio.StreamReader, asyncio.StreamWriter], Awaitable[None]],
    *,
    backend: MediaBackend,
    config_path: Path,
    device_id: str,
    token: str,
    device_name: str = "Laptop",
    host: str = "127.0.0.1",
    ping_interval: float = 10.0,
    read_timeout: float = 1.5,
    poll_interval: float = 0.5,
    **session_kwargs: Any,
) -> None:
    cfg = AgentConfig(device_id=device_id, device_name=device_name, token=token)
    async with tcp_server(client_cb, host=host) as port:
        await run_session(
            host=host,
            port=port,
            config=cfg,
            backend=backend,
            config_path=config_path,
            ping_interval=ping_interval,
            read_timeout=read_timeout,
            poll_interval=poll_interval,
            **session_kwargs,
        )
