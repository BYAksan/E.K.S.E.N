"""Artwork resizing, JPEG encoding, SHA-256 hashing, and non-blocking URL fetching."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import http.client
import io
import ipaddress
import logging
import math
import os
import re
import socket
import stat
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import OrderedDict
from collections.abc import Iterable
from pathlib import Path

from PIL import Image, ImageChops, ImageOps, UnidentifiedImageError

from .backends.base import MediaSnapshot

logger = logging.getLogger(__name__)

MAX_ART_B64_BYTES = 262_144  # 256 KB wire cap matching MediaProtocol.kt (v2)
JPEG_QUALITY = 84
ASPECT_MAX_BOXES: dict[str, tuple[int, int]] = {
    "1:1": (640, 640),
    "16:9": (1280, 720),
}
HTTP_TIMEOUT_SECONDS = 3.0
MAX_SOURCE_IMAGE_BYTES = 10 * 1024 * 1024
MAX_HTTP_REDIRECTS = 3
NEGATIVE_CACHE_TTL_SECONDS = 15.0
PERMANENT_NEGATIVE_CACHE_TTL_SECONDS = 3600.0
MAX_CACHE_ENTRIES = 64


def _prepare_rgb_image(img: Image.Image) -> Image.Image:
    """Apply EXIF orientation when needed and alpha-composite RGBA/LA/P onto an RGB canvas."""
    orientation = img.getexif().get(274, 1)
    if orientation in (2, 3, 4, 5, 6, 7, 8):
        prepared = ImageOps.exif_transpose(img)
    else:
        prepared = img

    if prepared.mode in ("RGBA", "LA") or (
        prepared.mode == "P" and "transparency" in prepared.info
    ):
        rgba = prepared.convert("RGBA")
        background = Image.new("RGB", rgba.size, (0, 0, 0))
        background.paste(rgba, mask=rgba.split()[3])
        return background
    if prepared.mode != "RGB":
        return prepared.convert("RGB")
    if prepared is img:
        prepared.load()
    return prepared


def _encode_jpeg_bytes(img: Image.Image, quality: int, *, optimize: bool = False) -> bytes:
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=quality, optimize=optimize)
    return buf.getvalue()


_YOUTUBE_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")
_YOUTUBE_HOSTS = frozenset({
    "youtube.com",
    "www.youtube.com",
    "m.youtube.com",
    "music.youtube.com",
    "youtube-nocookie.com",
    "www.youtube-nocookie.com",
})


def extract_youtube_video_id(url: str | None) -> str | None:
    """Extract an 11-character YouTube video ID from common watch/short/embed URLs."""
    if not url or not isinstance(url, str):
        return None
    stripped = url.strip()
    if not stripped:
        return None
    try:
        parsed = urllib.parse.urlparse(stripped)
    except ValueError:
        return None

    host = (parsed.hostname or "").lower()
    path = parsed.path or ""

    if host == "youtu.be":
        candidate = path.strip("/").split("/", 1)[0]
        return candidate if _YOUTUBE_ID_RE.fullmatch(candidate) else None

    if host in _YOUTUBE_HOSTS:
        if path == "/watch":
            qs = urllib.parse.parse_qs(parsed.query)
            for item in qs.get("v", ()):
                if _YOUTUBE_ID_RE.fullmatch(item):
                    return item
            return None
        parts = [p for p in path.split("/") if p]
        if len(parts) >= 2 and parts[0] in ("shorts", "embed", "live", "v"):
            candidate = parts[1]
            return candidate if _YOUTUBE_ID_RE.fullmatch(candidate) else None
    return None


def youtube_thumbnail_url(url: str | None) -> str | None:
    """Return the high-quality YouTube thumbnail fallback URL for a video page URL."""
    video_id = extract_youtube_video_id(url)
    if not video_id:
        return None
    return f"https://i.ytimg.com/vi/{video_id}/hqdefault.jpg"


def _crop_letterbox_bars(
    img: Image.Image,
    pixel_threshold: int = 24,
    mean_threshold: float = 16.0,
) -> Image.Image:
    """Trim dark top/bottom letterbox bars from 16:9 thumbnails safely."""
    width, height = img.size
    if width < 16 or height < 16:
        return img

    sample_w = min(width, 64)
    sample_h = min(height, 360)
    if sample_w != width or sample_h != height:
        gray = img.resize((sample_w, sample_h), Image.Resampling.BILINEAR, reducing_gap=1.0).convert("L")
    else:
        gray = img.convert("L")
    raw = gray.tobytes()

    def _is_dark_row(y: int) -> bool:
        start = y * sample_w
        row = raw[start : start + sample_w]
        if max(row) > pixel_threshold:
            return False
        return (sum(row) / sample_w) <= mean_threshold

    top_s = 0
    while top_s < sample_h and _is_dark_row(top_s):
        top_s += 1

    bottom_s = sample_h
    while bottom_s > top_s and _is_dark_row(bottom_s - 1):
        bottom_s -= 1

    if sample_h == height:
        top = top_s
        bottom = bottom_s
    else:
        scale_y = height / sample_h
        top = max(0, min(height, int(round(top_s * scale_y))))
        bottom = max(top, min(height, int(round(bottom_s * scale_y))))

    # Bail out on all-dark images or if bars are negligible
    min_bar = max(4, int(height * 0.04))
    remaining_h = bottom - top
    if top < min_bar and (height - bottom) < min_bar:
        return img
    if remaining_h < int(height * 0.45):
        return img

    return img.crop((0, top, width, bottom))


def _trim_flat_border(img: Image.Image, tolerance: int = 28, margin: float = 0.06) -> Image.Image:
    """Zoom into a picture that sits on a wide single-colour field.

    A thin margin of that colour is kept, because the tablet paints its screen from the edge.
    """
    colour = img.getpixel((0, 0))
    max_dim = max(img.width, img.height)
    if max_dim > 256:
        scale = 256 / max_dim
        proxy_w = max(1, int(round(img.width * scale)))
        proxy_h = max(1, int(round(img.height * scale)))
        proxy = img.resize((proxy_w, proxy_h), Image.Resampling.BILINEAR, reducing_gap=1.0)
    else:
        proxy = img

    difference = ImageChops.difference(proxy, Image.new("RGB", proxy.size, colour)).convert("L")
    box = difference.point(lambda value: 255 if value > tolerance else 0).getbbox()
    if box is None:
        return img

    left, top, right, bottom = box
    if proxy is not img:
        scale_x = img.width / proxy.width
        scale_y = img.height / proxy.height
        left = max(0, math.floor(left * scale_x))
        top = max(0, math.floor(top * scale_y))
        right = min(img.width, math.ceil(right * scale_x))
        bottom = min(img.height, math.ceil(bottom * scale_y))

    pad = int(max(right - left, bottom - top) * margin) + 1
    left, top = max(0, left - pad), max(0, top - pad)
    right, bottom = min(img.width, right + pad), min(img.height, bottom + pad)
    # Only worth it when the field really is wide.
    if right - left > img.width * 0.8 and bottom - top > img.height * 0.8:
        return img
    if right - left < 64 or bottom - top < 64:
        return img
    return img.crop((left, top, right, bottom))


def process_artwork_bytes(
    raw_bytes: bytes,
    aspect: str = "1:1",
    max_art_b64_bytes: int = MAX_ART_B64_BYTES,
    trim_border: bool = False,
) -> tuple[str, str] | None:
    """Scale image proportionally (trimming 16:9 letterbox bars) and encode as JPEG + SHA-256."""
    if not raw_bytes:
        return None

    try:
        with Image.open(io.BytesIO(raw_bytes)) as opened:
            rgb_img = _prepare_rgb_image(opened)
    except (UnidentifiedImageError, OSError, ValueError, SyntaxError, Image.DecompressionBombError) as exc:
        logger.debug("Invalid artwork image bytes: %s", exc)
        return None

    if aspect == "16:9":
        rgb_img = _crop_letterbox_bars(rgb_img)
    if trim_border:
        rgb_img = _trim_flat_border(rgb_img)

    max_w, max_h = ASPECT_MAX_BOXES.get(aspect, ASPECT_MAX_BOXES["1:1"])
    rgb_img.thumbnail((max_w, max_h), Image.Resampling.LANCZOS)

    for quality in (JPEG_QUALITY, 74, 64, 52):
        jpeg_bytes = _encode_jpeg_bytes(rgb_img, quality)
        if 4 * ((len(jpeg_bytes) + 2) // 3) <= max_art_b64_bytes:
            b64_str = base64.b64encode(jpeg_bytes).decode("ascii")
            art_hash = hashlib.sha256(jpeg_bytes).hexdigest()
            return art_hash, b64_str

    shrunk: Image.Image | None = None
    for scale in (0.75, 0.5):
        new_w = max(1, int(rgb_img.width * scale))
        new_h = max(1, int(rgb_img.height * scale))
        shrunk = rgb_img.resize((new_w, new_h), Image.Resampling.LANCZOS)
        for quality in (60, 50):
            jpeg_bytes = _encode_jpeg_bytes(shrunk, quality)
            if 4 * ((len(jpeg_bytes) + 2) // 3) <= max_art_b64_bytes:
                b64_str = base64.b64encode(jpeg_bytes).decode("ascii")
                art_hash = hashlib.sha256(jpeg_bytes).hexdigest()
                return art_hash, b64_str

    if shrunk is not None:
        jpeg_bytes = _encode_jpeg_bytes(shrunk, 50, optimize=True)
        if 4 * ((len(jpeg_bytes) + 2) // 3) <= max_art_b64_bytes:
            b64_str = base64.b64encode(jpeg_bytes).decode("ascii")
            art_hash = hashlib.sha256(jpeg_bytes).hexdigest()
            return art_hash, b64_str

    logger.warning("Artwork exceeded %d-byte base64 limit after downscaling; omitting", max_art_b64_bytes)
    return None


def youtube_hires_thumbnail_urls(url: str | None) -> tuple[str, ...]:
    """Largest YouTube thumbnails, best first; not every video has them."""
    video_id = extract_youtube_video_id(url)
    if not video_id:
        return ()
    return tuple(f"https://i.ytimg.com/vi/{video_id}/{name}.jpg" for name in ("maxresdefault", "hq720"))


_BROWSER_COVER_PREFIXES = (".com.google.Chrome.", ".org.chromium.Chromium.")


def _default_allowed_file_roots() -> tuple[Path, ...]:
    """Return known local media player / browser artwork cache roots."""
    home = Path.home()
    roots: list[Path] = [
        home / ".cache" / "spotify",
        home / ".cache" / "chromium",
        home / ".cache" / "google-chrome",
        home / ".cache" / "mozilla",
        home / ".cache" / "vlc",
        home / ".cache" / "rhythmbox",
        home / ".cache" / "BraveSoftware",
        home / ".cache" / "microsoft-edge",
        home / ".config" / "spotify",
        home / ".config" / "chromium",
        home / ".config" / "google-chrome",
        home / ".var" / "app" / "com.spotify.Client" / "cache",
        home / "snap" / "spotify",
        Path(tempfile.gettempdir()) / "firefox-mpris",
    ]
    xdg_cache = os.environ.get("XDG_CACHE_HOME", "").strip()
    if xdg_cache:
        xdg_path = Path(xdg_cache)
        for name in ("spotify", "chromium", "google-chrome", "mozilla", "vlc", "rhythmbox"):
            roots.append(xdg_path / name)
    return tuple(roots)


def _normalize_allowed_file_roots(roots: Iterable[Path | str] | None) -> tuple[Path, ...]:
    raw_roots = _default_allowed_file_roots() if roots is None else tuple(Path(r) for r in roots)
    resolved: list[Path] = []
    for root in raw_roots:
        try:
            resolved.append(root.expanduser().resolve())
        except OSError:
            continue
    return tuple(resolved)


def _normalize_allowed_http_hosts(hosts: Iterable[str] | None) -> frozenset[str] | None:
    if hosts is None:
        return None
    return frozenset(h.strip().lower().rstrip(".") for h in hosts if h and h.strip())


def _is_public_ip(raw_ip: str) -> bool:
    """Return True only if raw_ip is a globally routable, non-multicast public IP."""
    cleaned = raw_ip.split("%", 1)[0]
    try:
        ip = ipaddress.ip_address(cleaned)
    except ValueError:
        return False
    if isinstance(ip, ipaddress.IPv6Address) and ip.ipv4_mapped is not None:
        ip = ip.ipv4_mapped
    return (
        ip.is_global
        and not ip.is_multicast
        and not ip.is_private
        and not ip.is_loopback
        and not ip.is_link_local
        and not ip.is_reserved
        and not ip.is_unspecified
    )


def _is_host_allowed(host: str, allowed_http_hosts: frozenset[str] | None) -> bool:
    normalized = host.strip().lower().rstrip(".")
    if not normalized:
        return False
    if allowed_http_hosts is None:
        return True
    return any(normalized == allowed or normalized.endswith(f".{allowed}") for allowed in allowed_http_hosts)


def _resolve_and_validate_host(
    host: str,
    port: int,
    *,
    allow_private_hosts: bool = False,
    allowed_http_hosts: frozenset[str] | None = None,
) -> list[tuple[int, int, int, tuple]]:
    """Resolve host and verify every returned IP satisfies the egress policy."""
    if not _is_host_allowed(host, allowed_http_hosts):
        raise urllib.error.URLError(f"Artwork host not allowed: {host}")

    infos = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
    if not infos:
        raise urllib.error.URLError(f"No addresses resolved for artwork host: {host}")

    validated: list[tuple[int, int, int, tuple]] = []
    for family, socktype, proto, _canonname, sockaddr in infos:
        ip_str = str(sockaddr[0])
        if not allow_private_hosts and not _is_public_ip(ip_str):
            raise urllib.error.URLError(f"Artwork host {host} resolved to non-public IP: {ip_str}")
        validated.append((family, socktype, proto, sockaddr))
    return validated


def _connect_validated_socket(
    host: str,
    port: int,
    *,
    timeout: float | None,
    source_address: tuple[str, int] | None,
    allow_private_hosts: bool,
    allowed_http_hosts: frozenset[str] | None,
) -> socket.socket:
    """Connect directly to a validated IP address to prevent DNS rebinding."""
    addrs = _resolve_and_validate_host(
        host,
        port,
        allow_private_hosts=allow_private_hosts,
        allowed_http_hosts=allowed_http_hosts,
    )
    last_err: OSError | None = None
    for family, socktype, proto, sockaddr in addrs:
        sock: socket.socket | None = None
        try:
            sock = socket.socket(family, socktype, proto)
            if timeout is not None:
                sock.settimeout(timeout)
            if source_address is not None:
                sock.bind(source_address)
            sock.connect(sockaddr)
            return sock
        except OSError as exc:
            last_err = exc
            if sock is not None:
                sock.close()
    if last_err is not None:
        raise last_err
    raise urllib.error.URLError(f"Could not connect to artwork host: {host}")


def _make_safe_http_handlers(
    *,
    allow_private_hosts: bool,
    allowed_http_hosts: frozenset[str] | None,
    max_redirects: int,
) -> tuple[urllib.request.BaseHandler, ...]:
    class _ValidatedHTTPConnection(http.client.HTTPConnection):
        def connect(self) -> None:
            self.sock = _connect_validated_socket(
                self.host,
                self.port,
                timeout=self.timeout,
                source_address=self.source_address,
                allow_private_hosts=allow_private_hosts,
                allowed_http_hosts=allowed_http_hosts,
            )

    class _ValidatedHTTPSConnection(http.client.HTTPSConnection):
        def connect(self) -> None:
            raw_sock = _connect_validated_socket(
                self.host,
                self.port,
                timeout=self.timeout,
                source_address=self.source_address,
                allow_private_hosts=allow_private_hosts,
                allowed_http_hosts=allowed_http_hosts,
            )
            try:
                self.sock = self._context.wrap_socket(raw_sock, server_hostname=self.host)
            except BaseException:
                raw_sock.close()
                raise

    class _SafeHTTPHandler(urllib.request.HTTPHandler):
        def http_open(self, req: urllib.request.Request):
            return self.do_open(_ValidatedHTTPConnection, req)

    class _SafeHTTPSHandler(urllib.request.HTTPSHandler):
        def https_open(self, req: urllib.request.Request):
            return self.do_open(_ValidatedHTTPSConnection, req, context=self._context)

    class _SafeRedirectHandler(urllib.request.HTTPRedirectHandler):
        max_redirections = max_redirects

        def __init__(self) -> None:
            self._redirect_count = 0

        def redirect_request(self, req, fp, code, msg, headers, newurl):
            self._redirect_count += 1
            if self._redirect_count > max_redirects:
                raise urllib.error.URLError(f"Too many artwork redirects (>{max_redirects})")

            resolved_url = urllib.parse.urljoin(req.full_url, newurl)
            parsed = urllib.parse.urlparse(resolved_url)
            scheme = parsed.scheme.lower()
            if scheme not in ("http", "https"):
                raise urllib.error.URLError(f"Disallowed redirect scheme: {scheme}")

            host = parsed.hostname
            if not host:
                raise urllib.error.URLError("Redirect URL missing hostname")
            port = parsed.port or (443 if scheme == "https" else 80)
            _resolve_and_validate_host(
                host,
                port,
                allow_private_hosts=allow_private_hosts,
                allowed_http_hosts=allowed_http_hosts,
            )
            return super().redirect_request(req, fp, code, msg, headers, resolved_url)

    return (
        urllib.request.ProxyHandler({}),
        _SafeHTTPHandler(),
        _SafeHTTPSHandler(),
        _SafeRedirectHandler(),
    )


def _read_file_url(
    parsed: urllib.parse.ParseResult,
    max_bytes: int,
    *,
    allowed_file_roots: tuple[Path, ...] | None = None,
) -> bytes | None:
    if parsed.netloc and parsed.netloc.lower() != "localhost":
        return None
    raw_path = urllib.request.url2pathname(parsed.path)
    if not raw_path or "\x00" in raw_path:
        return None

    roots = _normalize_allowed_file_roots(allowed_file_roots)
    if not roots:
        return None

    try:
        resolved_path = Path(raw_path).resolve(strict=True)
    except (OSError, RuntimeError):
        return None

    is_browser_cover = (
        resolved_path.parent == Path(tempfile.gettempdir()).resolve()
        and resolved_path.name.startswith(_BROWSER_COVER_PREFIXES)
    )
    if not is_browser_cover and not any(resolved_path.is_relative_to(root) for root in roots):
        return None

    try:
        st = resolved_path.stat()
        if not stat.S_ISREG(st.st_mode):
            return None
        if st.st_size > max_bytes:
            return None
        with open(resolved_path, "rb") as fh:
            fd_stat = os.fstat(fh.fileno())
            if not stat.S_ISREG(fd_stat.st_mode):
                return None
            data = fh.read(max_bytes + 1)
    except OSError:
        return None

    if len(data) > max_bytes:
        return None
    return data


def _fetch_http_url(
    url: str,
    timeout: float,
    max_bytes: int,
    *,
    allow_private_hosts: bool = False,
    allowed_http_hosts: frozenset[str] | None = None,
    max_redirects: int = MAX_HTTP_REDIRECTS,
) -> bytes | None:
    parsed = urllib.parse.urlparse(url)
    scheme = parsed.scheme.lower()
    if scheme not in ("http", "https"):
        raise urllib.error.URLError(f"Disallowed artwork scheme: {scheme}")
    host = parsed.hostname
    if not host:
        raise urllib.error.URLError("Artwork URL missing hostname")
    # Access port early so invalid ports raise ValueError before opening.
    _ = parsed.port

    opener = urllib.request.build_opener(
        *_make_safe_http_handlers(
            allow_private_hosts=allow_private_hosts,
            allowed_http_hosts=allowed_http_hosts,
            max_redirects=max_redirects,
        )
    )
    req = urllib.request.Request(
        url,
        headers={"User-Agent": "vision-media-agent/0.1"},
    )
    with opener.open(req, timeout=timeout) as resp:
        chunks: list[bytes] = []
        total = 0
        while True:
            chunk = resp.read(65_536)
            if not chunk:
                break
            total += len(chunk)
            if total > max_bytes:
                return None
            chunks.append(chunk)
        return b"".join(chunks)


class ArtworkProcessor:
    """Async artwork resolver with LRU URL cache and negative failure cache."""

    def __init__(
        self,
        http_timeout: float = HTTP_TIMEOUT_SECONDS,
        negative_ttl: float = NEGATIVE_CACHE_TTL_SECONDS,
        max_cache_entries: int = MAX_CACHE_ENTRIES,
        *,
        permanent_negative_ttl: float = PERMANENT_NEGATIVE_CACHE_TTL_SECONDS,
        allowed_file_roots: Iterable[Path | str] | None = None,
        allow_private_hosts: bool = False,
        allowed_http_hosts: Iterable[str] | None = None,
        max_redirects: int = MAX_HTTP_REDIRECTS,
    ) -> None:
        self.http_timeout = http_timeout
        self.negative_ttl = negative_ttl
        self.permanent_negative_ttl = permanent_negative_ttl
        self.max_cache_entries = max_cache_entries
        self.allowed_file_roots = _normalize_allowed_file_roots(allowed_file_roots)
        self.allow_private_hosts = allow_private_hosts
        self.allowed_http_hosts = _normalize_allowed_http_hosts(allowed_http_hosts)
        self.max_redirects = max_redirects
        self._cache: OrderedDict[tuple[str, str], tuple[str, str]] = OrderedDict()
        self._negative_cache: OrderedDict[tuple[str, str], tuple[float, bool]] = OrderedDict()
        self._resolved_cache: OrderedDict[tuple[str, str, str], tuple[str, str]] = OrderedDict()

    def _put_cache(self, key: tuple[str, str], value: tuple[str, str]) -> None:
        self._cache[key] = value
        self._cache.move_to_end(key)
        while len(self._cache) > self.max_cache_entries:
            self._cache.popitem(last=False)
        self._negative_cache.pop(key, None)

    def _put_resolved_cache(self, key: tuple[str, str, str], value: tuple[str, str]) -> None:
        self._resolved_cache[key] = value
        self._resolved_cache.move_to_end(key)
        while len(self._resolved_cache) > self.max_cache_entries:
            self._resolved_cache.popitem(last=False)

    def _prune_expired_negative(self, now: float) -> None:
        expired = [k for k, (expiry, _transient) in self._negative_cache.items() if now >= expiry]
        for k in expired:
            self._negative_cache.pop(k, None)

    def _negative_cache_lookup(self, key: tuple[str, str]) -> bool | None:
        entry = self._negative_cache.get(key)
        if entry is None:
            return None
        expiry, transient = entry
        if time.monotonic() < expiry:
            self._negative_cache.move_to_end(key)
            return transient
        self._negative_cache.pop(key, None)
        return None

    def _is_negatively_cached(self, key: tuple[str, str]) -> bool:
        return self._negative_cache_lookup(key) is not None

    def _put_negative(
        self,
        key: tuple[str, str],
        *,
        ttl: float | None = None,
        transient: bool = True,
    ) -> None:
        now = time.monotonic()
        self._prune_expired_negative(now)
        effective_ttl = self.negative_ttl if ttl is None else ttl
        self._negative_cache[key] = (now + effective_ttl, transient)
        self._negative_cache.move_to_end(key)
        while len(self._negative_cache) > self.max_cache_entries:
            self._negative_cache.popitem(last=False)

    async def _resolve_url(self, art_url: str, aspect: str) -> tuple[tuple[str, str] | None, bool]:
        url_key = (art_url, aspect)
        if url_key in self._cache:
            self._cache.move_to_end(url_key)
            return self._cache[url_key], False
        neg_transient = self._negative_cache_lookup(url_key)
        if neg_transient is not None:
            return None, neg_transient

        parsed = urllib.parse.urlparse(art_url)
        scheme = parsed.scheme.lower()
        raw_bytes: bytes | None = None

        try:
            if scheme == "file":
                raw_bytes = await asyncio.to_thread(
                    _read_file_url,
                    parsed,
                    MAX_SOURCE_IMAGE_BYTES,
                    allowed_file_roots=self.allowed_file_roots,
                )
            elif scheme in ("http", "https"):
                raw_bytes = await asyncio.wait_for(
                    asyncio.to_thread(
                        _fetch_http_url,
                        art_url,
                        self.http_timeout,
                        MAX_SOURCE_IMAGE_BYTES,
                        allow_private_hosts=self.allow_private_hosts,
                        allowed_http_hosts=self.allowed_http_hosts,
                        max_redirects=self.max_redirects,
                    ),
                    timeout=self.http_timeout + 0.5,
                )
            else:
                return None, False
        except urllib.error.HTTPError as exc:
            status_code = exc.code
            try:
                exc.close()
            except Exception:
                pass
            logger.debug("Artwork HTTP error %s for %s: %s", status_code, art_url, exc)
            if status_code in (404, 410):
                self._put_negative(url_key, ttl=self.permanent_negative_ttl, transient=False)
                return None, False
            self._put_negative(url_key, ttl=self.negative_ttl, transient=True)
            return None, True
        except (
            OSError,
            TimeoutError,
            asyncio.TimeoutError,
            urllib.error.URLError,
            http.client.HTTPException,
            ValueError,
        ) as exc:
            logger.debug("Artwork fetch failed for %s: %s", art_url, exc)
            self._put_negative(url_key, ttl=self.negative_ttl, transient=True)
            return None, True

        if not raw_bytes:
            self._put_negative(url_key, ttl=self.negative_ttl, transient=True)
            return None, True

        processed = await asyncio.to_thread(
            process_artwork_bytes, raw_bytes, aspect, trim_border=parsed.hostname == "i.ytimg.com"
        )
        if processed is None:
            self._put_negative(url_key, ttl=self.negative_ttl, transient=True)
            return None, True

        self._put_cache(url_key, processed)
        return processed, False

    async def resolve_artwork(self, snapshot: MediaSnapshot) -> tuple[str, str | None]:
        """Resolve ``(art_hash, art_b64)`` for a snapshot without raising on failure."""
        if snapshot.status == "stopped":
            return ("", None)

        if snapshot.art_bytes:
            cache_key = (f"bytes:{snapshot.art_cache_key}", snapshot.aspect) if snapshot.art_cache_key else None
            if cache_key and cache_key in self._cache:
                self._cache.move_to_end(cache_key)
                return self._cache[cache_key]
            processed = await asyncio.to_thread(process_artwork_bytes, snapshot.art_bytes, snapshot.aspect)
            if processed is not None:
                if cache_key:
                    self._put_cache(cache_key, processed)
                return processed

        page_url = getattr(snapshot, "page_url", None)
        art_url = (snapshot.art_url or "").strip()
        video_id = extract_youtube_video_id(page_url)
        page_key = f"yt:{video_id}" if video_id else ((page_url or "").strip() if isinstance(page_url, str) else "")
        resolved_key = (page_key, art_url, snapshot.aspect) if (page_key or art_url) else None

        if resolved_key is not None and resolved_key in self._resolved_cache:
            self._resolved_cache.move_to_end(resolved_key)
            return self._resolved_cache[resolved_key]

        saw_transient_failure = False

        # YouTube videosunun küçük resmi, tarayıcının verdiği 150x83 kapaktan çok daha nettir.
        for hires_url in youtube_hires_thumbnail_urls(page_url):
            resolved, is_transient = await self._resolve_url(hires_url, snapshot.aspect)
            if resolved is not None:
                if resolved_key is not None and not saw_transient_failure:
                    self._put_resolved_cache(resolved_key, resolved)
                return resolved
            saw_transient_failure = saw_transient_failure or is_transient

        if art_url:
            resolved, is_transient = await self._resolve_url(art_url, snapshot.aspect)
            if resolved is not None:
                if resolved_key is not None and not saw_transient_failure:
                    self._put_resolved_cache(resolved_key, resolved)
                return resolved
            saw_transient_failure = saw_transient_failure or is_transient

        fallback_url = youtube_thumbnail_url(page_url)
        if fallback_url and fallback_url != art_url:
            resolved, is_transient = await self._resolve_url(fallback_url, snapshot.aspect)
            if resolved is not None:
                if resolved_key is not None and not saw_transient_failure:
                    self._put_resolved_cache(resolved_key, resolved)
                return resolved

        return ("", None)
