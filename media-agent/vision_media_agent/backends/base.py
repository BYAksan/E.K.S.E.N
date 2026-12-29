"""Media backend abstractions, session priority rules, and normalization."""

from __future__ import annotations

from abc import ABC, abstractmethod
from collections.abc import Iterable
from dataclasses import dataclass
from typing import Literal

PlaybackStatus = Literal["playing", "paused", "stopped"]
MediaKind = Literal["music", "video"]
AspectRatio = Literal["1:1", "16:9"]

_STATUS_RANK: dict[PlaybackStatus, int] = {
    "playing": 2,
    "paused": 1,
    "stopped": 0,
}

_BROWSER_KEYWORDS = (
    "msedge",
    "microsoftedge",
    "microsoft.edge",
    "chrome",
    "chromium",
    "firefox",
    "308046b0af4a39cb",
    "mozilla",
    "brave",
    "opera",
    "vivaldi",
)

_APP_MAPPINGS: tuple[tuple[str, str], ...] = (
    ("spotify", "Spotify"),
    ("tidal", "Tidal"),
    ("applemusic", "Apple Music"),
    ("itunes", "Apple Music"),
    ("rhythmbox", "Rhythmbox"),
    ("strawberry", "Strawberry"),
    ("clementine", "Clementine"),
    ("elisa", "Elisa"),
    ("foobar2000", "foobar2000"),
    ("musicbee", "MusicBee"),
    ("aimp", "AIMP"),
    ("vlc", "VLC"),
    ("mpv", "mpv"),
    ("totem", "Videos"),
    ("celluloid", "Celluloid"),
    ("kodi", "Kodi"),
    ("msedge", "Edge"),
    ("microsoftedge", "Edge"),
    ("microsoft.edge", "Edge"),
    ("chromium", "Chromium"),
    ("chrome", "Chrome"),
    ("firefox", "Firefox"),
    ("308046b0af4a39cb", "Firefox"),
    ("mozilla", "Firefox"),
    ("brave", "Brave"),
    ("opera", "Opera"),
    ("vivaldi", "Vivaldi"),
)

_MUSIC_APPS = frozenset({
    "Spotify",
    "Tidal",
    "Apple Music",
    "YouTube Music",
    "Rhythmbox",
    "Strawberry",
    "Clementine",
    "Elisa",
    "foobar2000",
    "MusicBee",
    "AIMP",
})

_VIDEO_APPS = frozenset({
    "YouTube",
    "VLC",
    "mpv",
    "Videos",
    "Celluloid",
    "Kodi",
    "Netflix",
    "Twitch",
})


@dataclass(frozen=True)
class MediaSnapshot:
    """Normalized media state produced by an OS backend."""

    status: PlaybackStatus
    media_kind: MediaKind
    aspect: AspectRatio
    app: str
    title: str
    artist: str
    art_bytes: bytes | None = None
    art_url: str | None = None
    art_cache_key: str = ""
    page_url: str | None = None
    position_ms: int = 0
    duration_ms: int = 0
    # Çalan/duraklatılmış tüm kaynakların adları (tablette seçim için).
    sources: tuple[str, ...] = ()

    @classmethod
    def stopped(cls) -> MediaSnapshot:
        return cls(
            status="stopped",
            media_kind="music",
            aspect="1:1",
            app="",
            title="",
            artist="",
        )


@dataclass(frozen=True)
class MediaSessionCandidate:
    """Candidate media session evaluated by pure-Python selection rules."""

    session_id: str
    raw_app: str
    status: PlaybackStatus
    title: str
    artist: str
    media_kind: MediaKind
    aspect: AspectRatio
    last_active_ts: float
    art_url: str | None = None
    page_url: str | None = None
    position_ms: int = 0
    duration_ms: int = 0


def is_ghost_session(candidate: MediaSessionCandidate) -> bool:
    """Return True if candidate is stopped or has no meaningful metadata."""
    if candidate.status == "stopped":
        return True
    if not candidate.title.strip() and not candidate.artist.strip():
        return True
    return False


def select_active_session(
    candidates: Iterable[MediaSessionCandidate],
) -> MediaSessionCandidate | None:
    """Select the active session using 'PLAYING > most recent PAUSED > None'.

    Ghost/stopped candidates are excluded. Within the same status tier,
    the candidate with the highest ``last_active_ts`` wins (with ``session_id``
    used as a deterministic tie-breaker).
    """
    valid = [c for c in candidates if not is_ghost_session(c)]
    if not valid:
        return None
    return max(
        valid,
        key=lambda c: (_STATUS_RANK.get(c.status, 0), c.last_active_ts, c.session_id),
    )


def normalize_app_name(raw_app: str, title: str = "", url: str = "") -> str:
    """Normalize an AUMID / D-Bus name / MPRIS identity into a concise app label."""
    raw = (raw_app or "").strip()
    lower_raw = raw.lower()
    lower_url = (url or "").lower()
    lower_title = (title or "").lower()

    is_browser = any(key in lower_raw for key in _BROWSER_KEYWORDS)
    if is_browser:
        if "music.youtube.com" in lower_url or lower_title.endswith(" - youtube music"):
            return "YouTube Music"
        if (
            "youtube.com" in lower_url
            or "youtu.be" in lower_url
            or "ytimg.com" in lower_url
            or lower_title.endswith(" - youtube")
        ):
            return "YouTube"
        if "open.spotify.com" in lower_url:
            return "Spotify"
        if "twitch.tv" in lower_url:
            return "Twitch"
        if "netflix.com" in lower_url:
            return "Netflix"

    for pattern, normalized in _APP_MAPPINGS:
        if pattern in lower_raw:
            return normalized

    cleaned = raw
    if cleaned.startswith("org.mpris.MediaPlayer2."):
        cleaned = cleaned[len("org.mpris.MediaPlayer2.") :]
        if ".instance" in cleaned:
            cleaned = cleaned.split(".instance", 1)[0]

    if "!" in cleaned and "_" in cleaned.split("!", 1)[0]:
        prefix, app_part = cleaned.split("!", 1)
        if app_part and app_part.lower() not in {"app", "application"}:
            cleaned = app_part
        else:
            cleaned = prefix.split("_", 1)[0]

    if cleaned.lower().endswith(".exe"):
        cleaned = cleaned[:-4]

    cleaned = cleaned.strip(" ._")
    if not cleaned:
        return "Media"
    if cleaned.islower() and " " not in cleaned:
        return cleaned.capitalize()
    return cleaned


def infer_media_kind_and_aspect(
    app: str,
    playback_type: str | None = None,
    url: str = "",
    art_url: str = "",
) -> tuple[MediaKind, AspectRatio]:
    """Infer ``(media_kind, aspect)`` from explicit playback type, app, or URLs."""
    if playback_type:
        pt = playback_type.strip().lower()
        if pt == "video":
            return ("video", "16:9")
        if pt == "music":
            return ("music", "1:1")

    if app in _MUSIC_APPS:
        return ("music", "1:1")
    if app in _VIDEO_APPS:
        return ("video", "16:9")

    combined = f"{url} {art_url}".lower()
    if "music.youtube.com" in combined or "i.scdn.co" in combined or "lh3.googleusercontent.com" in combined:
        return ("music", "1:1")
    if any(token in combined for token in ("youtube.com", "youtu.be", "ytimg.com", "vimeo.com", "twitch.tv", "netflix.com")):
        return ("video", "16:9")

    return ("music", "1:1")


class MediaBackend(ABC):
    """Abstract interface implemented by Windows SMTC and Linux MPRIS2 backends."""

    @abstractmethod
    async def snapshot(self) -> MediaSnapshot:
        """Return the current active media snapshot or ``MediaSnapshot.stopped()``."""

    @abstractmethod
    async def play_pause(self) -> bool:
        """Toggle play/pause on the active session."""

    @abstractmethod
    async def next(self) -> bool:
        """Skip to the next item on the active session."""

    @abstractmethod
    async def previous(self) -> bool:
        """Skip to the previous item on the active session."""

    def select_source(self, app: str) -> None:
        """Prefer the named source (e.g. "Spotify"); ignored if unsupported."""
        return None

    async def seek(self, position_ms: int) -> bool:
        """Seek the active session to ``position_ms`` (>= 0); returns False if unsupported."""
        return False

    async def close(self) -> None:
        """Release backend resources."""
        return None
