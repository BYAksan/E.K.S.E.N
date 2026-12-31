"""Chrome'da oynayan YouTube videosunun adresini yerel geçmişten bulur.

Chrome, MPRIS üzerinden video adresini vermez ve kapağı 150x83 gönderir. Adres yerel
geçmiş dosyasından yalnızca oynayan başlıkla ve yalnızca YouTube kayıtları içinde aranır;
başlık bilgisayardan dışarı çıkmaz.
"""

from __future__ import annotations

from collections import OrderedDict
from dataclasses import dataclass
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
_MAX_RETRY_SECONDS = 30.0
_MAX_CACHE = 64

_HistoryEntry = tuple[Path, int, int]
_HistorySignature = tuple[_HistoryEntry, ...]

_QUERY_SQL = (
    "SELECT last_visit_time, url, title FROM urls "
    "WHERE ((url >= 'https://www.youtube.com/' AND url < 'https://www.youtube.com0') "
    "OR (url >= 'https://music.youtube.com/' AND url < 'https://music.youtube.com0')) "
    "AND title LIKE ? ESCAPE '\\' ORDER BY last_visit_time DESC LIMIT 20"
)


@dataclass
class _CacheEntry:
    url: str | None
    next_retry: float
    failures: int = 0
    signature: _HistorySignature | None = None
    had_error: bool = False


def _retry_delay(failures: int) -> float:
    if failures <= 1:
        return _RETRY_SECONDS
    return min(_RETRY_SECONDS * (2 ** (failures - 1)), _MAX_RETRY_SECONDS)


def _video_title(page_title: str) -> str:
    text = _UNREAD_PREFIX.sub("", page_title.strip())
    for suffix in _SUFFIXES:
        if text.endswith(suffix):
            return text[: -len(suffix)].strip()
    return text


def _history_files(home: Path) -> list[_HistoryEntry]:
    entries: list[_HistoryEntry] = []
    for base in _BROWSER_DIRS:
        try:
            candidates = list((home / base).glob("*/History"))
        except OSError:
            continue
        for path in candidates:
            try:
                stat = path.stat()
            except OSError:
                continue
            entries.append((path, stat.st_mtime_ns, stat.st_size))
    entries.sort(key=lambda item: (-item[1], str(item[0])))
    return entries


def _query(history: Path, title: str) -> tuple[int, str] | None:
    pattern = "%" + title.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
    # immutable: tarayıcı dosyayı kilitli tutar; kopya çıkarmadan salt okunur açılır.
    connection = sqlite3.connect(f"{history.as_uri()}?mode=ro&immutable=1", uri=True)
    try:
        rows = connection.execute(_QUERY_SQL, (pattern,)).fetchall()
    finally:
        connection.close()
    for visited, url, page_title in rows:
        if _video_title(page_title) == title and ("/watch?" in url or "/shorts/" in url or "/live/" in url):
            return visited, url
    return None


class YoutubeUrlFinder:
    def __init__(self, home: Path | None = None) -> None:
        self._home = home or Path.home()
        self._cache: OrderedDict[str, _CacheEntry] = OrderedDict()

    def _put_cache(self, title: str, entry: _CacheEntry) -> None:
        self._cache[title] = entry
        self._cache.move_to_end(title)
        while len(self._cache) > _MAX_CACHE:
            self._cache.popitem(last=False)

    def find(self, title: str) -> str | None:
        title = title.strip()
        if not title:
            return None
        cached = self._cache.get(title)
        if cached and cached.url is not None:
            self._cache.move_to_end(title)
            return cached.url

        now = time.monotonic()
        entries = _history_files(self._home)
        signature: _HistorySignature = tuple(entries)

        failures = 0
        if cached is not None:
            if cached.signature == signature:
                if now < cached.next_retry:
                    self._cache.move_to_end(title)
                    return None
                if not cached.had_error:
                    next_failures = cached.failures + 1
                    self._put_cache(
                        title,
                        _CacheEntry(
                            url=None,
                            next_retry=now + _retry_delay(next_failures),
                            failures=next_failures,
                            signature=signature,
                            had_error=False,
                        ),
                    )
                    return None
                failures = cached.failures

        url: str | None = None
        had_error = False
        for history, _, _ in entries:
            try:
                found = _query(history, title)
            except (OSError, sqlite3.Error) as exc:
                had_error = True
                logger.debug("Tarayıcı geçmişi okunamadı: %s", exc)
                continue
            if found:
                url = found[1]
                break

        if url is not None:
            self._put_cache(title, _CacheEntry(url=url, next_retry=now))
        else:
            next_failures = failures + 1
            self._put_cache(
                title,
                _CacheEntry(
                    url=None,
                    next_retry=now + _retry_delay(next_failures),
                    failures=next_failures,
                    signature=signature,
                    had_error=had_error,
                ),
            )
        return url
