"""Tests for v2 artwork caps, 16:9 letterbox trimming, YouTube fallback, and SMTC retry."""

from __future__ import annotations

import http.server
import asyncio
import base64
import io
import threading
import time

from PIL import Image, ImageDraw

from tests.helpers import (
    FakeMediaProps,
    FakePlaybackType,
    FakeSmtcManager,
    FakeSmtcSession,
    FakeThumbRef,
    bind_fake_winrt,
    local_http_server,
    make_png_handler,
)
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

    handler = make_png_handler(png_bytes, on_get=lambda req: requested.append(req.path))
    with local_http_server(handler) as port:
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
    def _props_for_call(call_count: int) -> FakeMediaProps:
        # First call on switch has no thumbnail; retry call succeeds!
        thumb = None if call_count == 1 else FakeThumbRef(b"THUMB_OK")
        return FakeMediaProps("New Video", playback_type=FakePlaybackType.VIDEO, thumbnail=thumb)

    async def _run() -> None:
        session = FakeSmtcSession(
            "msedge.exe",
            playback_type=FakePlaybackType.VIDEO,
            props_factory=_props_for_call,
        )
        backend = WindowsSmtcBackend(retry_delay_sec=0.01)
        bind_fake_winrt(backend, FakeSmtcManager([session]))
        snap = await backend.snapshot()
        assert snap.art_bytes == b"THUMB_OK"
        assert session.calls == 2

    asyncio.run(_run())


def _make_solid_png(width: int, height: int, color: tuple[int, int, int]) -> bytes:
    img = Image.new("RGB", (width, height), color)
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def test_youtube_404_hires_is_only_fetched_once_across_negative_ttl_windows(monkeypatch) -> None:
    from vision_media_agent import artwork as artwork_mod

    hq720_png = _make_solid_png(1280, 720, (30, 140, 210))
    hqdefault_png = _make_solid_png(480, 360, (190, 80, 40))
    counts: dict[str, int] = {}

    vid_a = "aaaaaaaaaaa"  # Scenario A: maxresdefault -> 404, hq720 -> 200
    vid_b = "bbbbbbbbbbb"  # Scenario B: maxresdefault -> 404, hq720 -> 404, hqdefault -> 200

    class _Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            counts[self.path] = counts.get(self.path, 0) + 1
            if self.path == f"/vi/{vid_a}/hq720.jpg":
                payload = hq720_png
            elif self.path == f"/vi/{vid_b}/hqdefault.jpg":
                payload = hqdefault_png
            else:
                self.send_response(404)
                self.end_headers()
                return
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def log_message(self, format: str, *args: object) -> None:
            return None

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    port = server.server_address[1]

    try:
        monkeypatch.setattr(
            artwork_mod,
            "youtube_hires_thumbnail_urls",
            lambda url: (
                (
                    f"http://127.0.0.1:{port}/vi/{vid}/maxresdefault.jpg",
                    f"http://127.0.0.1:{port}/vi/{vid}/hq720.jpg",
                )
                if (vid := extract_youtube_video_id(url))
                else ()
            ),
        )
        monkeypatch.setattr(
            artwork_mod,
            "youtube_thumbnail_url",
            lambda url: (
                f"http://127.0.0.1:{port}/vi/{vid}/hqdefault.jpg"
                if (vid := extract_youtube_video_id(url))
                else None
            ),
        )

        processor = ArtworkProcessor(
            http_timeout=0.5,
            negative_ttl=0.04,
            permanent_negative_ttl=60.0,
            allow_private_hosts=True,
        )

        snap_a = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Video A",
            artist="Channel",
            art_url=None,
            page_url=f"https://www.youtube.com/watch?v={vid_a}",
        )
        snap_b = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Video B",
            artist="Channel",
            art_url=None,
            page_url=f"https://www.youtube.com/watch?v={vid_b}",
        )

        # 1 initial call + 4 negative_ttl windows.
        first_a = asyncio.run(processor.resolve_artwork(snap_a))
        first_b = asyncio.run(processor.resolve_artwork(snap_b))
        assert len(first_a[0]) == 64 and first_a[1] is not None
        assert len(first_b[0]) == 64 and first_b[1] is not None

        for _ in range(4):
            time.sleep(0.05)
            assert asyncio.run(processor.resolve_artwork(snap_a)) == first_a
            assert asyncio.run(processor.resolve_artwork(snap_b)) == first_b

        assert counts[f"/vi/{vid_a}/maxresdefault.jpg"] == 1
        assert counts[f"/vi/{vid_a}/hq720.jpg"] == 1
        assert counts[f"/vi/{vid_b}/maxresdefault.jpg"] == 1
        assert counts[f"/vi/{vid_b}/hq720.jpg"] == 1
        assert counts[f"/vi/{vid_b}/hqdefault.jpg"] == 1

        # Short / timestamped YouTube URL variants hit _resolved_cache by video ID.
        snap_a_short = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Video A",
            artist="Channel",
            art_url=None,
            page_url=f"https://youtu.be/{vid_a}?si=xyz",
        )
        snap_b_ts = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Video B",
            artist="Channel",
            art_url=None,
            page_url=f"https://www.youtube.com/watch?v={vid_b}&t=42s",
        )
        assert asyncio.run(processor.resolve_artwork(snap_a_short)) == first_a
        assert asyncio.run(processor.resolve_artwork(snap_b_ts)) == first_b
        assert counts[f"/vi/{vid_a}/maxresdefault.jpg"] == 1
        assert counts[f"/vi/{vid_b}/maxresdefault.jpg"] == 1
        assert counts[f"/vi/{vid_b}/hq720.jpg"] == 1
    finally:
        server.shutdown()
        server.server_close()


def test_youtube_transient_failure_retries_hires_and_upgrades_artwork(monkeypatch) -> None:
    from vision_media_agent import artwork as artwork_mod

    hires_png = _make_solid_png(1280, 720, (20, 200, 90))
    fallback_png = _make_solid_png(480, 360, (210, 40, 40))
    counts: dict[str, int] = {}

    vid_503 = "ccccccccccc"
    vid_timeout = "ddddddddddd"
    hires_mode = {vid_503: "503", vid_timeout: "timeout"}

    class _Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            counts[self.path] = counts.get(self.path, 0) + 1
            for vid in (vid_503, vid_timeout):
                if self.path == f"/vi/{vid}/maxresdefault.jpg":
                    mode = hires_mode[vid]
                    if mode == "503":
                        self.send_response(503)
                        self.end_headers()
                        return
                    if mode == "timeout":
                        time.sleep(0.35)
                        try:
                            self.send_response(200)
                            self.end_headers()
                        except BrokenPipeError:
                            pass
                        return
                    self.send_response(200)
                    self.send_header("Content-Type", "image/png")
                    self.send_header("Content-Length", str(len(hires_png)))
                    self.end_headers()
                    self.wfile.write(hires_png)
                    return
                if self.path == f"/vi/{vid}/hqdefault.jpg":
                    self.send_response(200)
                    self.send_header("Content-Type", "image/png")
                    self.send_header("Content-Length", str(len(fallback_png)))
                    self.end_headers()
                    self.wfile.write(fallback_png)
                    return
            self.send_response(404)
            self.end_headers()

        def log_message(self, format: str, *args: object) -> None:
            return None

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    port = server.server_address[1]

    try:
        monkeypatch.setattr(
            artwork_mod,
            "youtube_hires_thumbnail_urls",
            lambda url: (
                (f"http://127.0.0.1:{port}/vi/{vid}/maxresdefault.jpg",)
                if (vid := extract_youtube_video_id(url))
                else ()
            ),
        )
        monkeypatch.setattr(
            artwork_mod,
            "youtube_thumbnail_url",
            lambda url: (
                f"http://127.0.0.1:{port}/vi/{vid}/hqdefault.jpg"
                if (vid := extract_youtube_video_id(url))
                else None
            ),
        )

        processor = ArtworkProcessor(
            http_timeout=0.1,
            negative_ttl=0.05,
            permanent_negative_ttl=60.0,
            allow_private_hosts=True,
        )

        # Case 1: 503 transient failure -> fallback served, not locked in _resolved_cache,
        # retried after negative_ttl, and upgraded to hires on 200.
        snap_503 = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Transient 503",
            artist="Channel",
            art_url=None,
            page_url=f"https://www.youtube.com/watch?v={vid_503}",
        )
        fallback_res = asyncio.run(processor.resolve_artwork(snap_503))
        assert len(fallback_res[0]) == 64 and fallback_res[1] is not None
        assert (f"yt:{vid_503}", "", "16:9") not in processor._resolved_cache

        # Repeated poll within negative_ttl still serves fallback without re-fetching or locking _resolved_cache.
        assert asyncio.run(processor.resolve_artwork(snap_503)) == fallback_res
        assert counts[f"/vi/{vid_503}/maxresdefault.jpg"] == 1
        assert (f"yt:{vid_503}", "", "16:9") not in processor._resolved_cache

        hires_mode[vid_503] = "200"
        time.sleep(0.07)

        upgraded_res = asyncio.run(processor.resolve_artwork(snap_503))
        assert len(upgraded_res[0]) == 64 and upgraded_res[1] is not None
        assert upgraded_res[0] != fallback_res[0]
        assert counts[f"/vi/{vid_503}/maxresdefault.jpg"] == 2
        assert (f"yt:{vid_503}", "", "16:9") in processor._resolved_cache

        # Subsequent call hits _resolved_cache without new HTTP requests.
        assert asyncio.run(processor.resolve_artwork(snap_503)) == upgraded_res
        assert counts[f"/vi/{vid_503}/maxresdefault.jpg"] == 2

        # Case 2: Timeout transient failure -> fallback served, retried after negative_ttl, upgraded on 200.
        snap_timeout = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Transient Timeout",
            artist="Channel",
            art_url=None,
            page_url=f"https://www.youtube.com/watch?v={vid_timeout}",
        )
        timeout_fallback = asyncio.run(processor.resolve_artwork(snap_timeout))
        assert len(timeout_fallback[0]) == 64 and timeout_fallback[1] is not None
        assert (f"yt:{vid_timeout}", "", "16:9") not in processor._resolved_cache

        hires_mode[vid_timeout] = "200"
        time.sleep(0.07)

        timeout_upgraded = asyncio.run(processor.resolve_artwork(snap_timeout))
        assert timeout_upgraded[0] != timeout_fallback[0]
        assert counts[f"/vi/{vid_timeout}/maxresdefault.jpg"] == 2
        assert (f"yt:{vid_timeout}", "", "16:9") in processor._resolved_cache
    finally:
        server.shutdown()
        server.server_close()

