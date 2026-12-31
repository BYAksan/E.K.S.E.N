"""Tests for v2 artwork caps, 16:9 letterbox trimming, YouTube fallback, and SMTC retry."""

from __future__ import annotations

import asyncio
import base64
import http.server
import io
import threading

from PIL import Image, ImageDraw

from vision_media_agent.artwork import (
    ASPECT_MAX_BOXES,
    JPEG_QUALITY,
    MAX_ART_B64_BYTES,
    ArtworkProcessor,
    _crop_letterbox_bars,
    extract_youtube_video_id,
    process_artwork_bytes,
    youtube_thumbnail_url,
)
from vision_media_agent.backends.base import MediaSnapshot
from vision_media_agent.backends.linux_mpris import LinuxMprisBackend
from vision_media_agent.backends.windows_smtc import WindowsSmtcBackend


def _make_letterboxed_4_3_png() -> bytes:
    """Create a 480x360 image with 45px black top/bottom bars around 480x270 content."""
    img = Image.new("RGB", (480, 360), (0, 0, 0))
    draw = ImageDraw.Draw(img)
    draw.rectangle((0, 45, 480, 314), fill=(30, 140, 220))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def test_v2_artwork_constants() -> None:
    assert MAX_ART_B64_BYTES == 262_144
    assert ASPECT_MAX_BOXES == {"1:1": (640, 640), "16:9": (1280, 720)}
    assert JPEG_QUALITY == 84


def test_crop_letterbox_bars_trims_16_9_and_guards_dark_images() -> None:
    raw = _make_letterboxed_4_3_png()
    result_16_9 = process_artwork_bytes(raw, aspect="16:9")
    assert result_16_9 is not None
    with Image.open(io.BytesIO(base64.b64decode(result_16_9[1]))) as decoded:
        # 480x360 minus 45px top & 45px bottom == 480x270 (16:9)
        assert decoded.width == 480
        assert 266 <= decoded.height <= 274

    # 1:1 artwork must NOT crop black bars
    result_1_1 = process_artwork_bytes(raw, aspect="1:1")
    assert result_1_1 is not None
    with Image.open(io.BytesIO(base64.b64decode(result_1_1[1]))) as decoded:
        assert decoded.size == (480, 360)

    # All-black image must stay intact (never crop to empty)
    all_black = Image.new("RGB", (480, 360), (0, 0, 0))
    assert _crop_letterbox_bars(all_black).size == (480, 360)


def test_crop_letterbox_bars_scales_proxy_on_high_res_image() -> None:
    # 1280x720 (> 360px height) with 90px top/bottom black bars -> ~1280x540
    img = Image.new("RGB", (1280, 720), (0, 0, 0))
    draw = ImageDraw.Draw(img)
    draw.rectangle((0, 90, 1280, 629), fill=(40, 160, 220))
    cropped = _crop_letterbox_bars(img)
    assert cropped.width == 1280
    assert 536 <= cropped.height <= 544

    # High-res all-black image must also stay intact
    all_black_hd = Image.new("RGB", (1280, 720), (0, 0, 0))
    assert _crop_letterbox_bars(all_black_hd).size == (1280, 720)


def test_extract_youtube_video_id_variants() -> None:
    vid = "dQw4w9WgXcQ"
    assert extract_youtube_video_id(f"https://www.youtube.com/watch?v={vid}&t=10s") == vid
    assert extract_youtube_video_id(f"https://m.youtube.com/watch?v={vid}") == vid
    assert extract_youtube_video_id(f"https://music.youtube.com/watch?v={vid}") == vid
    assert extract_youtube_video_id(f"https://youtu.be/{vid}?si=abc") == vid
    assert extract_youtube_video_id(f"https://www.youtube.com/shorts/{vid}") == vid
    assert extract_youtube_video_id(f"https://www.youtube.com/embed/{vid}") == vid
    assert extract_youtube_video_id(f"https://www.youtube.com/live/{vid}") == vid
    assert extract_youtube_video_id("https://example.com/watch?v=dQw4w9WgXcQ") is None
    assert extract_youtube_video_id("https://www.youtube.com/watch?v=short") is None
    assert youtube_thumbnail_url(f"https://youtu.be/{vid}") == f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"


def test_artwork_processor_uses_youtube_fallback_when_art_url_missing(monkeypatch) -> None:
    from vision_media_agent import artwork as artwork_mod

    img = Image.new("RGB", (480, 360), (120, 40, 200))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    png_bytes = buf.getvalue()
    requested: list[str] = []

    class _Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            requested.append(self.path)
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(png_bytes)))
            self.end_headers()
            self.wfile.write(png_bytes)

        def log_message(self, format: str, *args: object) -> None:
            return None

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    port = server.server_address[1]

    try:
        monkeypatch.setattr(artwork_mod, "youtube_hires_thumbnail_urls", lambda url: ())
        monkeypatch.setattr(
            artwork_mod,
            "youtube_thumbnail_url",
            lambda url: f"http://127.0.0.1:{port}/vi/dQw4w9WgXcQ/hqdefault.jpg" if url else None,
        )
        processor = ArtworkProcessor(allow_private_hosts=True)
        snap = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Demo Video",
            artist="Channel",
            art_url=None,
            page_url="https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        )
        art_hash, art_b64 = asyncio.run(processor.resolve_artwork(snap))
        assert len(art_hash) == 64
        assert art_b64 is not None
        assert requested == ["/vi/dQw4w9WgXcQ/hqdefault.jpg"]
    finally:
        server.shutdown()
        server.server_close()


def test_linux_mpris_propagates_xesam_url_to_snapshot() -> None:
    class _FakePropsIface:
        async def call_get_all(self, iface: str) -> dict:
            if iface == "org.mpris.MediaPlayer2":
                return {"Identity": "Chrome"}
            return {
                "PlaybackStatus": "Playing",
                "CanControl": True,
                "Metadata": {
                    "xesam:title": "Cool Video",
                    "xesam:artist": ["Creator"],
                    "xesam:url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                    "mpris:artUrl": "",
                },
            }

    class _FakeDbusIface:
        async def call_list_names(self) -> list[str]:
            return ["org.mpris.MediaPlayer2.chromium.instance1"]

    class _FakeProxy:
        def get_interface(self, iface: str):
            if iface == "org.freedesktop.DBus":
                return _FakeDbusIface()
            return _FakePropsIface()

    class _FakeBus:
        connected = True

        async def introspect(self, _bus_name: str, _path: str) -> str:
            return "ok"

        def get_proxy_object(self, _bus_name: str, _path: str, _i: str):
            return _FakeProxy()

    async def _run() -> None:
        backend = LinuxMprisBackend()
        backend._bus = _FakeBus()
        snap = await backend.snapshot()
        assert snap.app == "YouTube"
        assert snap.aspect == "16:9"
        assert snap.art_url is None
        assert snap.page_url == "https://www.youtube.com/watch?v=dQw4w9WgXcQ"

    asyncio.run(_run())


def test_windows_smtc_retries_thumbnail_once_on_track_switch() -> None:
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
        def __init__(self, payload: bytes) -> None:
            self.size = len(payload)
            self._payload = payload

        async def read_async(self, _buf: _FakeBuffer, size: int, _opts: int) -> _FakeBuffer:
            return _FakeBuffer(size, length=len(self._payload), data=self._payload)

        def close(self) -> None:
            return None

    class _FakeThumbRef:
        def __init__(self, payload: bytes) -> None:
            self._payload = payload

        async def open_read_async(self) -> _FakeStream:
            return _FakeStream(self._payload)

    class _FakeMediaProps:
        def __init__(self, title: str, thumb: _FakeThumbRef | None) -> None:
            self.title = title
            self.artist = "Artist"
            self.album_artist = ""
            self.playback_type = _FakePlaybackType.VIDEO
            self.thumbnail = thumb

    class _FakePlaybackInfo:
        playback_status = _FakeStatus.PLAYING
        playback_type = _FakePlaybackType.VIDEO
        controls = None

    class _FakeSession:
        source_app_user_model_id = "msedge.exe"

        def __init__(self) -> None:
            self.calls = 0

        def get_playback_info(self) -> _FakePlaybackInfo:
            return _FakePlaybackInfo()

        async def try_get_media_properties_async(self) -> _FakeMediaProps:
            self.calls += 1
            # First call on switch has no thumbnail; retry call succeeds!
            if self.calls == 1:
                return _FakeMediaProps("New Video", thumb=None)
            return _FakeMediaProps("New Video", thumb=_FakeThumbRef(b"THUMB_OK"))

        def get_timeline_properties(self):
            return None

    class _FakeManager:
        def __init__(self, session: _FakeSession) -> None:
            self._session = session

        def get_sessions(self) -> list[_FakeSession]:
            return [self._session]

    async def _run() -> None:
        session = _FakeSession()
        backend = WindowsSmtcBackend(retry_delay_sec=0.01)
        backend._manager = _FakeManager(session)
        backend._import_winrt = lambda: (  # type: ignore[method-assign]
            _FakePlaybackType,
            None,
            _FakeStatus,
            _FakeBuffer,
            _FakeInputStreamOptions,
        )
        snap = await backend.snapshot()
        assert snap.art_bytes == b"THUMB_OK"
        assert session.calls == 2

    asyncio.run(_run())
