"""Chrome'da oynayan YouTube videosunun adresini yerel geçmişten bulur.

Chrome, MPRIS üzerinden video adresini vermez ve kapağı 150x83 gönderir. Adres yerel
geçmiş dosyasından yalnızca oynayan başlıkla ve yalnızca YouTube kayıtları içinde aranır;
başlık bilgisayardan dışarı çıkmaz.
"""

from __future__ import annotations

import logging
import re
import sqlite3
import time
from pathlib import Path

logger = logging.getLogger(__name__)

_BROWSER_DIRS = (".config/google-chrome", ".config/chromium")
_UNREAD_PREFIX = re.compile(r"^\(\d+\+?\)\s*")
_SUFFIXES = (" - YouTube Music", " - YouTube")
# Geçmiş kaydı videodan birkaç saniye sonra yazılabilir; bulunamayan başlık yeniden denenir.
_RETRY_SECONDS = 2.0
_MAX_CACHE = 64


def _video_title(page_title: str) -> str:
    text = _UNREAD_PREFIX.sub("", page_title.strip())
    for suffix in _SUFFIXES:
        if text.endswith(suffix):
            return text[: -len(suffix)].strip()
    return text


def _history_files(home: Path) -> list[Path]:
    files: list[Path] = []
    for base in _BROWSER_DIRS:
        files.extend((home / base).glob("*/History"))
    return sorted(files, key=lambda p: p.stat().st_mtime, reverse=True)


def _query(history: Path, title: str) -> tuple[int, str] | None:
    pattern = "%" + title.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
    # immutable: tarayıcı dosyayı kilitli tutar; kopya çıkarmadan salt okunur açılır.
    connection = sqlite3.connect(f"{history.as_uri()}?mode=ro&immutable=1", uri=True)
    try:
        rows = connection.execute(
            "SELECT last_visit_time, url, title FROM urls "
            "WHERE (url LIKE 'https://www.youtube.com/%' OR url LIKE 'https://music.youtube.com/%') "
            "AND title LIKE ? ESCAPE '\\' ORDER BY last_visit_time DESC LIMIT 20",
            (pattern,),
        ).fetchall()
    finally:
        connection.close()
    for visited, url, page_title in rows:
        if _video_title(page_title) == title and ("/watch?" in url or "/shorts/" in url or "/live/" in url):
            return visited, url
    return None


class YoutubeUrlFinder:
    def __init__(self, home: Path | None = None) -> None:
        self._home = home or Path.home()
        self._cache: dict[str, tuple[str | None, float]] = {}

    def find(self, title: str) -> str | None:
        title = title.strip()
        if not title:
            return None
        cached = self._cache.get(title)
        now = time.monotonic()
        if cached and (cached[0] or now - cached[1] < _RETRY_SECONDS):
            return cached[0]
        best: tuple[int, str] | None = None
        try:
            for history in _history_files(self._home):
                found = _query(history, title)
                if found and (best is None or found[0] > best[0]):
                    best = found
        except (OSError, sqlite3.Error) as exc:
            logger.debug("Tarayıcı geçmişi okunamadı: %s", exc)
        url = best[1] if best else None
        if len(self._cache) >= _MAX_CACHE:
            self._cache.clear()
        self._cache[title] = (url, now)
        return url
