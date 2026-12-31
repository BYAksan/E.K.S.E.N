"""Tests for artwork resizing, JPEG encoding, SHA-256 hashing, and URL fetching."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import http.server
import io
import threading
import time
from pathlib import Path

from PIL import Image

from vision_media_agent.artwork import (
    MAX_ART_B64_BYTES,
    ArtworkProcessor,
    process_artwork_bytes,
)
from vision_media_agent.backends.base import MediaSnapshot


def _make_png_bytes(width: int, height: int, mode: str = "RGB", color: tuple[int, ...] = (40, 120, 210)) -> bytes:
    img = Image.new(mode, (width, height), color)
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def test_process_artwork_1_to_1_preserves_aspect_and_caps() -> None:
    raw = _make_png_bytes(1000, 1000, "RGB", (20, 90, 180))
    result = process_artwork_bytes(raw, aspect="1:1")
    assert result is not None
    art_hash, art_b64 = result

    assert len(art_hash) == 64
    assert len(art_b64.encode("ascii")) <= MAX_ART_B64_BYTES

    jpeg_bytes = base64.b64decode(art_b64)
    assert hashlib.sha256(jpeg_bytes).hexdigest() == art_hash

    with Image.open(io.BytesIO(jpeg_bytes)) as decoded:
        assert decoded.format == "JPEG"
        assert decoded.size == (640, 640)


def test_process_artwork_16_to_9_preserves_aspect_without_cropping() -> None:
    raw = _make_png_bytes(1920, 1080, "RGB", (200, 60, 40))
    result = process_artwork_bytes(raw, aspect="16:9")
    assert result is not None
    art_hash, art_b64 = result

    jpeg_bytes = base64.b64decode(art_b64)
    assert hashlib.sha256(jpeg_bytes).hexdigest() == art_hash
    with Image.open(io.BytesIO(jpeg_bytes)) as decoded:
        assert decoded.format == "JPEG"
        assert decoded.width <= 1280
        assert decoded.height <= 720
        assert decoded.size == (1280, 720)


def test_process_artwork_handles_rgba_la_and_palette_transparency() -> None:
    rgba_bytes = _make_png_bytes(600, 300, "RGBA", (255, 100, 0, 128))
    res_rgba = process_artwork_bytes(rgba_bytes, aspect="1:1")
    assert res_rgba is not None
    with Image.open(io.BytesIO(base64.b64decode(res_rgba[1]))) as decoded:
        assert decoded.mode == "RGB"
        assert decoded.size == (600, 300)

    la_bytes = _make_png_bytes(400, 400, "LA", (180, 120))
    assert process_artwork_bytes(la_bytes, aspect="1:1") is not None

    p_img = Image.new("RGBA", (500, 500), (0, 200, 120, 0)).convert("P")
    p_buf = io.BytesIO()
    p_img.save(p_buf, format="PNG", transparency=0)
    assert process_artwork_bytes(p_buf.getvalue(), aspect="1:1") is not None


def test_process_artwork_does_not_upscale_small_image() -> None:
    raw = _make_png_bytes(180, 180, "RGB", (10, 200, 10))
    result = process_artwork_bytes(raw, aspect="1:1")
    assert result is not None
    with Image.open(io.BytesIO(base64.b64decode(result[1]))) as decoded:
        assert decoded.size == (180, 180)


def test_process_artwork_corrupt_or_empty_returns_none() -> None:
    assert process_artwork_bytes(b"", aspect="1:1") is None
    assert process_artwork_bytes(b"not-an-image-at-all", aspect="1:1") is None


def test_process_artwork_applies_exif_transpose() -> None:
    # Wide 400x200 image with EXIF Orientation=6 (90 deg CW -> should become 200x400 tall)
    img = Image.new("RGB", (400, 200), (100, 150, 200))
    exif = Image.Exif()
    exif[0x0112] = 6
    buf = io.BytesIO()
    img.save(buf, format="JPEG", exif=exif)

    result = process_artwork_bytes(buf.getvalue(), aspect="1:1")
    assert result is not None
    with Image.open(io.BytesIO(base64.b64decode(result[1]))) as decoded:
        assert decoded.height > decoded.width
        assert decoded.size == (200, 400)


def test_process_artwork_enforces_96kb_b64_cap_via_quality_stepdown() -> None:
    # Build high-frequency noisy 480x270 image to exceed small cap at q=80
    noisy = Image.effect_noise((480, 270), 100.0).convert("RGB")
    buf = io.BytesIO()
    noisy.save(buf, format="PNG")
    result = process_artwork_bytes(buf.getvalue(), aspect="16:9", max_art_b64_bytes=20_000)
    assert result is not None
    assert len(result[1].encode("ascii")) <= 20_000


def test_process_artwork_calls_b64encode_only_once_during_quality_stepdown(monkeypatch) -> None:
    from vision_media_agent import artwork as artwork_mod

    noisy = Image.effect_noise((480, 270), 100.0).convert("RGB")
    buf = io.BytesIO()
    noisy.save(buf, format="PNG")
    raw = buf.getvalue()

    orig_encode_jpeg = artwork_mod._encode_jpeg_bytes
    orig_b64encode = base64.b64encode
    jpeg_calls = 0
    b64_calls = 0

    def _counting_jpeg(img: Image.Image, quality: int) -> bytes:
        nonlocal jpeg_calls
        jpeg_calls += 1
        return orig_encode_jpeg(img, quality)

    def _counting_b64(data: bytes) -> bytes:
        nonlocal b64_calls
        b64_calls += 1
        return orig_b64encode(data)

    monkeypatch.setattr(artwork_mod, "_encode_jpeg_bytes", _counting_jpeg)
    monkeypatch.setattr(artwork_mod.base64, "b64encode", _counting_b64)

    result = process_artwork_bytes(raw, aspect="16:9", max_art_b64_bytes=20_000)
    assert result is not None
    assert len(result[1].encode("ascii")) <= 20_000
    assert jpeg_calls > 1
    assert b64_calls == 1

    # When even the smallest downscaled candidate exceeds the cap, b64encode is never called.
    b64_calls = 0
    assert process_artwork_bytes(raw, aspect="16:9", max_art_b64_bytes=100) is None
    assert b64_calls == 0


def test_resolve_artwork_file_url_and_missing_file(tmp_path: Path) -> None:
    img_path = tmp_path / "cover art.png"
    img_path.write_bytes(_make_png_bytes(500, 500, "RGB", (80, 40, 160)))

    processor = ArtworkProcessor()
    snap = MediaSnapshot(
        status="playing",
        media_kind="music",
        aspect="1:1",
        app="Spotify",
        title="Track",
        artist="Artist",
        art_url=img_path.as_uri(),
    )
    art_hash, art_b64 = asyncio.run(processor.resolve_artwork(snap))
    assert len(art_hash) == 64
    assert art_b64 is not None

    missing_snap = MediaSnapshot(
        status="playing",
        media_kind="music",
        aspect="1:1",
        app="Spotify",
        title="Track",
        artist="Artist",
        art_url=(tmp_path / "does_not_exist.png").as_uri(),
    )
    missing_hash, missing_b64 = asyncio.run(processor.resolve_artwork(missing_snap))
    assert missing_hash == ""
    assert missing_b64 is None


def test_resolve_artwork_http_caching_404_and_timeout() -> None:
    png_bytes = _make_png_bytes(640, 360, "RGB", (15, 140, 220))
    request_counts = {"/ok.png": 0, "/missing.png": 0, "/slow.png": 0}

    class _Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            request_counts[self.path] = request_counts.get(self.path, 0) + 1
            if self.path == "/ok.png":
                self.send_response(200)
                self.send_header("Content-Type", "image/png")
                self.send_header("Content-Length", str(len(png_bytes)))
                self.end_headers()
                self.wfile.write(png_bytes)
            elif self.path == "/slow.png":
                time.sleep(0.5)
                try:
                    self.send_response(200)
                    self.end_headers()
                except BrokenPipeError:
                    pass
            else:
                self.send_response(404)
                self.end_headers()

        def log_message(self, format: str, *args: object) -> None:
            return None

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    port = server.server_address[1]

    try:
        processor = ArtworkProcessor(http_timeout=0.15, negative_ttl=5.0)

        ok_snap = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Video 1",
            artist="Channel",
            art_url=f"http://127.0.0.1:{port}/ok.png",
        )
        h1, b1 = asyncio.run(processor.resolve_artwork(ok_snap))
        h2, b2 = asyncio.run(processor.resolve_artwork(ok_snap))
        assert h1 == h2 and len(h1) == 64
        assert b1 == b2 and b1 is not None
        assert request_counts["/ok.png"] == 1

        miss_snap = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Video 2",
            artist="Channel",
            art_url=f"http://127.0.0.1:{port}/missing.png",
        )
        assert asyncio.run(processor.resolve_artwork(miss_snap)) == ("", None)
        assert asyncio.run(processor.resolve_artwork(miss_snap)) == ("", None)
        assert request_counts["/missing.png"] == 1

        slow_snap = MediaSnapshot(
            status="playing",
            media_kind="video",
            aspect="16:9",
            app="YouTube",
            title="Video 3",
            artist="Channel",
            art_url=f"http://127.0.0.1:{port}/slow.png",
        )
        assert asyncio.run(processor.resolve_artwork(slow_snap)) == ("", None)
    finally:
        server.shutdown()
        server.server_close()
