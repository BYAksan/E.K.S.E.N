"""Tests for artwork resizing, JPEG encoding, SHA-256 hashing, and URL fetching."""

from __future__ import annotations

import threading
import asyncio
import base64
import hashlib
import http.server
import io
import socket
import time
import urllib.parse
from pathlib import Path

from PIL import Image

from tests.helpers import local_http_server, make_png_handler
from vision_media_agent import artwork as artwork_mod
from vision_media_agent.artwork import (
    MAX_ART_B64_BYTES,
    ArtworkProcessor,
    _is_public_ip,
    _read_file_url,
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

    def _counting_jpeg(img: Image.Image, quality: int, *, optimize: bool = False) -> bytes:
        nonlocal jpeg_calls
        jpeg_calls += 1
        return orig_encode_jpeg(img, quality, optimize=optimize)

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


def test_process_artwork_skips_exif_transpose_when_not_rotated(monkeypatch) -> None:
    transpose_calls = 0
    orig_transpose = artwork_mod.ImageOps.exif_transpose

    def _spy_transpose(img: Image.Image) -> Image.Image:
        nonlocal transpose_calls
        transpose_calls += 1
        return orig_transpose(img)

    monkeypatch.setattr(artwork_mod.ImageOps, "exif_transpose", _spy_transpose)

    # PNG without EXIF should skip exif_transpose and still decode/resize cleanly.
    png_raw = _make_png_bytes(800, 450, "RGB", (30, 90, 150))
    res_png = process_artwork_bytes(png_raw, aspect="16:9")
    assert res_png is not None
    assert transpose_calls == 0

    # JPEG with EXIF Orientation=1 should also skip exif_transpose.
    img = Image.new("RGB", (400, 200), (100, 150, 200))
    exif_normal = Image.Exif()
    exif_normal[0x0112] = 1
    buf_normal = io.BytesIO()
    img.save(buf_normal, format="JPEG", exif=exif_normal)
    res_normal = process_artwork_bytes(buf_normal.getvalue(), aspect="1:1")
    assert res_normal is not None
    assert transpose_calls == 0

    # JPEG with EXIF Orientation=6 must invoke exif_transpose and rotate to 200x400.
    exif_rot = Image.Exif()
    exif_rot[0x0112] = 6
    buf_rot = io.BytesIO()
    img.save(buf_rot, format="JPEG", exif=exif_rot)
    res_rot = process_artwork_bytes(buf_rot.getvalue(), aspect="1:1")
    assert res_rot is not None
    assert transpose_calls == 1
    with Image.open(io.BytesIO(base64.b64decode(res_rot[1]))) as decoded:
        assert decoded.size == (200, 400)


def test_process_artwork_uses_single_pass_jpeg_and_optimize_fallback(monkeypatch) -> None:
    calls: list[tuple[tuple[int, int], int, bool]] = []
    orig_encode = artwork_mod._encode_jpeg_bytes

    def _recording_encode(img: Image.Image, quality: int, *, optimize: bool = False) -> bytes:
        calls.append((img.size, quality, optimize))
        return orig_encode(img, quality, optimize=optimize)

    monkeypatch.setattr(artwork_mod, "_encode_jpeg_bytes", _recording_encode)

    # Normal image fits on the first single-pass attempt (optimize=False).
    normal_raw = _make_png_bytes(640, 360, "RGB", (50, 120, 200))
    res_normal = process_artwork_bytes(normal_raw, aspect="16:9")
    assert res_normal is not None
    assert calls == [((640, 360), artwork_mod.JPEG_QUALITY, False)]

    # When single-pass candidates all exceed the cap, the final fallback triggers optimize=True at quality=50.
    noisy = Image.effect_noise((480, 270), 100.0).convert("RGB")
    buf = io.BytesIO()
    noisy.save(buf, format="PNG")
    noisy_raw = buf.getvalue()

    calls.clear()
    assert process_artwork_bytes(noisy_raw, aspect="16:9", max_art_b64_bytes=100) is None
    assert len(calls) == 9
    assert all(opt is False for _, _, opt in calls[:-1])
    assert calls[-1] == ((240, 135), 50, True)

    # Verify the optimize=True fallback rescues an image whose single-pass q=50 output is just above the cap.
    shrunk_half = noisy.resize((240, 135), Image.Resampling.LANCZOS)
    single_pass_b64_len = 4 * ((len(orig_encode(shrunk_half, 50, optimize=False)) + 2) // 3)
    optimized_b64_len = 4 * ((len(orig_encode(shrunk_half, 50, optimize=True)) + 2) // 3)
    assert optimized_b64_len < single_pass_b64_len

    calls.clear()
    rescued = process_artwork_bytes(noisy_raw, aspect="16:9", max_art_b64_bytes=optimized_b64_len)
    assert rescued is not None
    assert len(rescued[1].encode("ascii")) <= optimized_b64_len
    assert all(opt is False for _, _, opt in calls[:-1])
    assert calls[-1] == ((240, 135), 50, True)


def test_resolve_artwork_file_url_and_missing_file(tmp_path: Path) -> None:
    img_path = tmp_path / "cover art.png"
    img_path.write_bytes(_make_png_bytes(500, 500, "RGB", (80, 40, 160)))

    processor = ArtworkProcessor(allowed_file_roots=(tmp_path,))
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

    def _handle_get(req: http.server.BaseHTTPRequestHandler) -> bool:
        request_counts[req.path] = request_counts.get(req.path, 0) + 1
        if req.path == "/ok.png":
            return False
        if req.path == "/slow.png":
            time.sleep(0.5)
            try:
                req.send_response(200)
                req.end_headers()
            except BrokenPipeError:
                pass
            return True
        req.send_response(404)
        req.end_headers()
        return True

    with local_http_server(make_png_handler(png_bytes, on_get=_handle_get)) as port:
        processor = ArtworkProcessor(http_timeout=0.15, negative_ttl=5.0, allow_private_hosts=True)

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


def test_is_public_ip_rejects_non_public_and_ipv4_mapped_ranges() -> None:
    blocked = (
        "127.0.0.1",
        "127.0.0.2",
        "::1",
        "::ffff:127.0.0.1",
        "::ffff:10.0.0.1",
        "::ffff:169.254.169.254",
        "10.0.0.1",
        "172.16.0.1",
        "192.168.1.1",
        "169.254.169.254",
        "100.64.0.1",
        "0.0.0.0",
        "::",
        "224.0.0.1",
        "ff02::1",
        "fe80::1",
        "fe80::1%eth0",
        "fc00::1",
        "not-an-ip",
    )
    for addr in blocked:
        assert _is_public_ip(addr) is False, f"Expected {addr} to be rejected"

    allowed = (
        "8.8.8.8",
        "1.1.1.1",
        "2606:4700:4700::1111",
        "::ffff:8.8.8.8",
    )
    for addr in allowed:
        assert _is_public_ip(addr) is True, f"Expected {addr} to be allowed"


def test_default_processor_rejects_loopback_ssrf_unc_and_outside_file_urls(tmp_path: Path) -> None:
    png_bytes = _make_png_bytes(320, 320, "RGB", (50, 150, 90))
    received_paths: list[str] = []

    def _handle_get(req: http.server.BaseHTTPRequestHandler) -> bool:
        received_paths.append(req.path)
        if req.path == "/redirect-to-internal":
            req.send_response(302)
            req.send_header("Location", f"http://127.0.0.1:{req.server.server_address[1]}/ssrf-marker")
            req.end_headers()
            return True
        return False

    canary_file = tmp_path / "canary.png"
    canary_file.write_bytes(png_bytes)

    with local_http_server(make_png_handler(png_bytes, on_get=_handle_get)) as port:
        processor = ArtworkProcessor(http_timeout=2.0, negative_ttl=1.0)

        ssrf_snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="SSRF Direct",
            artist="Test",
            art_url=f"http://127.0.0.1:{port}/ssrf-marker",
        )
        assert asyncio.run(processor.resolve_artwork(ssrf_snap)) == ("", None)

        redir_snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="SSRF Redirect",
            artist="Test",
            art_url=f"http://127.0.0.1:{port}/redirect-to-internal",
        )
        assert asyncio.run(processor.resolve_artwork(redir_snap)) == ("", None)
        assert received_paths == []

        unc_snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="UNC Read",
            artist="Test",
            art_url="file://attacker.invalid/share/cover.png",
        )
        assert asyncio.run(processor.resolve_artwork(unc_snap)) == ("", None)

        outside_file_snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="File Read",
            artist="Test",
            art_url=canary_file.as_uri(),
        )
        assert asyncio.run(processor.resolve_artwork(outside_file_snap)) == ("", None)


def test_http_redirects_validate_target_ip_scheme_and_hop_limit(monkeypatch) -> None:
    png_bytes = _make_png_bytes(320, 320, "RGB", (90, 60, 210))
    internal_hits: list[str] = []

    internal_handler = make_png_handler(png_bytes, on_get=lambda req: internal_hits.append(req.path))
    with local_http_server(internal_handler) as internal_port:
        redirects = {
            "/to-loopback": f"http://127.0.0.1:{internal_port}/secret",
            "/to-file": "file:///etc/passwd",
            "/hop1": "/hop2",
            "/hop2": "/hop3",
            "/hop3": "/hop4",
            "/hop4": "/ok.png",
            "/short-hop": "/ok.png",
        }

        def _handle_public(req: http.server.BaseHTTPRequestHandler) -> bool:
            if req.path in redirects:
                req.send_response(302)
                req.send_header("Location", redirects[req.path])
                req.end_headers()
                return True
            if req.path == "/ok.png":
                return False
            req.send_response(404)
            req.end_headers()
            return True

        public_handler = make_png_handler(png_bytes, on_get=_handle_public)
        with local_http_server(public_handler, host="127.0.0.2") as public_port:
            real_is_public = artwork_mod._is_public_ip
            monkeypatch.setattr(
                artwork_mod,
                "_is_public_ip",
                lambda raw_ip: True if raw_ip == "127.0.0.2" else real_is_public(raw_ip),
            )

            processor = ArtworkProcessor(http_timeout=2.0, negative_ttl=1.0, max_redirects=3)

            def _snap(path: str) -> MediaSnapshot:
                return MediaSnapshot(
                    status="playing",
                    media_kind="music",
                    aspect="1:1",
                    app="Spotify",
                    title="Redirect Test",
                    artist="Test",
                    art_url=f"http://127.0.0.2:{public_port}{path}",
                )

            assert asyncio.run(processor.resolve_artwork(_snap("/to-loopback"))) == ("", None)
            assert internal_hits == []
            assert asyncio.run(processor.resolve_artwork(_snap("/to-file"))) == ("", None)
            assert asyncio.run(processor.resolve_artwork(_snap("/hop1"))) == ("", None)

            ok_hash, ok_b64 = asyncio.run(processor.resolve_artwork(_snap("/short-hop")))
            assert len(ok_hash) == 64
            assert ok_b64 is not None


def test_file_url_blocks_symlink_escape_and_enforces_size_limit(tmp_path: Path) -> None:
    png_bytes = _make_png_bytes(200, 200, "RGB", (20, 180, 120))
    allowed_root = tmp_path / "cache"
    allowed_root.mkdir()
    outside_file = tmp_path / "outside.png"
    outside_file.write_bytes(png_bytes)

    symlink_escape = allowed_root / "escape.png"
    symlink_escape.symlink_to(outside_file)

    inside_file = allowed_root / "inside.png"
    inside_file.write_bytes(png_bytes)

    processor = ArtworkProcessor(allowed_file_roots=(allowed_root,))

    escape_snap = MediaSnapshot(
        status="playing",
        media_kind="music",
        aspect="1:1",
        app="Spotify",
        title="Symlink Escape",
        artist="Test",
        art_url=symlink_escape.as_uri(),
    )
    assert asyncio.run(processor.resolve_artwork(escape_snap)) == ("", None)

    inside_snap = MediaSnapshot(
        status="playing",
        media_kind="music",
        aspect="1:1",
        app="Spotify",
        title="Valid Cache File",
        artist="Test",
        art_url=inside_file.as_uri(),
    )
    art_hash, art_b64 = asyncio.run(processor.resolve_artwork(inside_snap))
    assert len(art_hash) == 64
    assert art_b64 is not None

    # Bounded read rejects files exceeding max_bytes
    parsed_inside = urllib.parse.urlparse(inside_file.as_uri())
    assert _read_file_url(parsed_inside, max_bytes=10, allowed_file_roots=(allowed_root,)) is None


def test_allowed_http_hosts_and_host_header_preservation(monkeypatch) -> None:
    png_bytes = _make_png_bytes(240, 240, "RGB", (200, 120, 40))
    seen_hosts: list[str | None] = []

    handler = make_png_handler(png_bytes, on_get=lambda req: seen_hosts.append(req.headers.get("Host")))

    def _fake_getaddrinfo(host: str, p: int, *args, **kwargs):
        return [(socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", ("127.0.0.1", int(p)))]

    monkeypatch.setattr(socket, "getaddrinfo", _fake_getaddrinfo)

    with local_http_server(handler) as port:
        processor = ArtworkProcessor(
            http_timeout=2.0,
            negative_ttl=1.0,
            allow_private_hosts=True,
            allowed_http_hosts=("i.scdn.co",),
        )

        allowed_snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="Allowed CDN",
            artist="Test",
            art_url=f"http://i.scdn.co:{port}/cover.png",
        )
        art_hash, art_b64 = asyncio.run(processor.resolve_artwork(allowed_snap))
        assert len(art_hash) == 64
        assert art_b64 is not None
        assert seen_hosts == [f"i.scdn.co:{port}"]

        blocked_snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="Blocked Host",
            artist="Test",
            art_url=f"http://evil.example:{port}/cover.png",
        )
        assert asyncio.run(processor.resolve_artwork(blocked_snap)) == ("", None)
        assert len(seen_hosts) == 1


def test_chrome_mpris_cover_in_temp_dir_is_readable(tmp_path, monkeypatch) -> None:
    """Chrome writes its MPRIS cover as a dot-file directly in the temp directory."""
    import tempfile
    from urllib.parse import urlparse

    from vision_media_agent.artwork import _read_file_url

    monkeypatch.setattr(tempfile, "tempdir", str(tmp_path))
    cover = tmp_path / ".com.google.Chrome.AbC123"
    cover.write_bytes(b"cover")
    other = tmp_path / "other.png"
    other.write_bytes(b"secret")
    roots = (tmp_path / "allowed",)

    assert _read_file_url(urlparse(cover.as_uri()), 100, allowed_file_roots=roots) == b"cover"
    assert _read_file_url(urlparse(other.as_uri()), 100, allowed_file_roots=roots) is None


def test_negative_cache_distinguishes_permanent_404_410_from_transient_503() -> None:
    png_bytes = _make_png_bytes(320, 180, "RGB", (40, 180, 90))
    request_counts: dict[str, int] = {}
    flaky_ready = False

    class _Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            request_counts[self.path] = request_counts.get(self.path, 0) + 1
            if self.path == "/not-found.png":
                self.send_response(404)
                self.end_headers()
            elif self.path == "/gone.png":
                self.send_response(410)
                self.end_headers()
            elif self.path == "/flaky.png":
                if not flaky_ready:
                    self.send_response(503)
                    self.end_headers()
                else:
                    self.send_response(200)
                    self.send_header("Content-Type", "image/png")
                    self.send_header("Content-Length", str(len(png_bytes)))
                    self.end_headers()
                    self.wfile.write(png_bytes)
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
        processor = ArtworkProcessor(
            http_timeout=0.5,
            negative_ttl=0.05,
            permanent_negative_ttl=60.0,
            allow_private_hosts=True,
        )

        def _snap(path: str) -> MediaSnapshot:
            return MediaSnapshot(
                status="playing",
                media_kind="video",
                aspect="16:9",
                app="YouTube",
                title="Test",
                artist="Channel",
                art_url=f"http://127.0.0.1:{port}{path}",
            )

        assert asyncio.run(processor.resolve_artwork(_snap("/not-found.png"))) == ("", None)
        assert asyncio.run(processor.resolve_artwork(_snap("/gone.png"))) == ("", None)
        assert asyncio.run(processor.resolve_artwork(_snap("/flaky.png"))) == ("", None)
        # Immediately retrying flaky hits the transient negative cache.
        assert asyncio.run(processor.resolve_artwork(_snap("/flaky.png"))) == ("", None)
        assert request_counts["/flaky.png"] == 1

        flaky_ready = True
        time.sleep(0.08)

        # 404 and 410 remain negatively cached across negative_ttl expiry.
        assert asyncio.run(processor.resolve_artwork(_snap("/not-found.png"))) == ("", None)
        assert asyncio.run(processor.resolve_artwork(_snap("/gone.png"))) == ("", None)
        assert request_counts["/not-found.png"] == 1
        assert request_counts["/gone.png"] == 1

        # 503 is transient and succeeds once negative_ttl expires.
        art_hash, art_b64 = asyncio.run(processor.resolve_artwork(_snap("/flaky.png")))
        assert len(art_hash) == 64
        assert art_b64 is not None
        assert request_counts["/flaky.png"] == 2
    finally:
        server.shutdown()
        server.server_close()


def test_negative_cache_prunes_expired_and_enforces_max_entries() -> None:
    processor = ArtworkProcessor(
        negative_ttl=0.03,
        permanent_negative_ttl=60.0,
        max_cache_entries=2,
    )
    processor._put_negative(("http://example.com/a.jpg", "16:9"), transient=True)
    processor._put_negative(("http://example.com/b.jpg", "16:9"), transient=True)
    assert len(processor._negative_cache) == 2

    time.sleep(0.05)
    processor._put_negative(("http://example.com/c.jpg", "16:9"), ttl=60.0, transient=False)
    assert list(processor._negative_cache.keys()) == [("http://example.com/c.jpg", "16:9")]

    processor._put_negative(("http://example.com/d.jpg", "16:9"), ttl=60.0, transient=False)
    processor._put_negative(("http://example.com/e.jpg", "16:9"), ttl=60.0, transient=False)
    assert len(processor._negative_cache) == 2
    assert ("http://example.com/c.jpg", "16:9") not in processor._negative_cache
    assert list(processor._negative_cache.keys()) == [
        ("http://example.com/d.jpg", "16:9"),
        ("http://example.com/e.jpg", "16:9"),
    ]

