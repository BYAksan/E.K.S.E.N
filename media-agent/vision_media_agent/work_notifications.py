"""Silent Windows Teams & Mail notification reader (read-only temp-copy mode).

On Linux/non-Windows platforms this module is a safe no-op returning an empty list.
"""

from __future__ import annotations

import datetime as _dt
import hashlib
import logging
import os
import re
import shutil
import sqlite3
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Any

logger = logging.getLogger(__name__)

MAX_NOTIFICATIONS = 20
_MAX_QUERY_ROWS = 150
_MAX_TITLE_CHARS = 140
_MAX_BODY_CHARS = 280
_FILETIME_EPOCH_DIFF_SEC = 11_644_473_600
_FILETIME_THRESHOLD = 10_000_000_000_000_000
_WAL_RETRY_DELAY_SEC = 0.05

_TOKEN_SPLIT_RE = re.compile(r"[^a-z0-9]+")


@dataclass(frozen=True)
class WorkNotification:
    """Normalized silent notification summary sent over NDJSON v2."""

    id: str
    app: str
    title: str
    body: str
    timestamp: str
    focus_button_id: str

    def to_dict(self) -> dict[str, str]:
        return {
            "id": self.id,
            "app": self.app,
            "title": self.title,
            "body": self.body,
            "timestamp": self.timestamp,
            "focus_button_id": self.focus_button_id,
        }


def default_wpn_db_path(platform: str | None = None) -> Path | None:
    """Return ``%LOCALAPPDATA%\\Microsoft\\Windows\\Notifications\\wpndatabase.db`` on Windows."""
    plat = (sys.platform if platform is None else platform).lower()
    if not plat.startswith("win"):
        return None
    local_appdata = os.environ.get("LOCALAPPDATA", "").strip()
    if not local_appdata:
        return None
    return Path(local_appdata) / "Microsoft" / "Windows" / "Notifications" / "wpndatabase.db"


def match_work_app(handler_id: str) -> tuple[str, str] | None:
    """Map an allowlisted notification handler id to ``(display_app, focus_button_id)``."""
    raw = (handler_id or "").strip()
    if not raw:
        return None
    lower = raw.lower()
    tokens = {tok for tok in _TOKEN_SPLIT_RE.split(lower) if tok}

    if "msteams" in tokens or "msteams" in lower or "teams" in tokens:
        return ("Teams", "focus_teams")
    if "microsoft.office.outlook" in lower or "outlook" in lower or "olk" in tokens:
        return ("Outlook", "focus_mail")
    if "thunderbird" in tokens or "thunderbird" in lower:
        return ("Thunderbird", "focus_mail")
    if "mail" in tokens:
        return ("Mail", "focus_mail")
    return None


def _truncate_text(text: str, limit: int) -> str:
    cleaned = " ".join(text.split())
    if len(cleaned) <= limit:
        return cleaned
    return cleaned[: max(0, limit - 1)].rstrip() + "…"


def parse_toast_xml(payload: bytes | str | None) -> tuple[str, str] | None:
    """Extract ``(title, body)`` from a Windows Toast XML payload's ``<text>`` nodes."""
    if payload is None:
        return None
    if isinstance(payload, bytes):
        try:
            xml_text = payload.decode("utf-8", errors="ignore").strip()
        except Exception:
            return None
    else:
        xml_text = str(payload).strip()
    if not xml_text:
        return None

    try:
        root = ET.fromstring(xml_text)
    except ET.ParseError:
        return None

    texts: list[str] = []
    for elem in root.iter():
        tag = elem.tag
        local_name = tag.rsplit("}", 1)[-1] if isinstance(tag, str) else ""
        if local_name.lower() == "text" and elem.text:
            cleaned = " ".join(elem.text.split())
            if cleaned:
                texts.append(cleaned)

    if not texts:
        return None

    title = _truncate_text(texts[0], _MAX_TITLE_CHARS)
    body = _truncate_text(" — ".join(texts[1:]), _MAX_BODY_CHARS) if len(texts) > 1 else ""
    return title, body


def format_notification_timestamp(raw_ts: Any) -> str:
    """Convert Windows FILETIME or Unix epoch timestamp into ``HH:MM`` local time."""
    if raw_ts is None:
        return ""
    if isinstance(raw_ts, str):
        stripped = raw_ts.strip()
        if not stripped:
            return ""
        if re.fullmatch(r"\d{2}:\d{2}", stripped):
            return stripped
        try:
            raw_ts = float(stripped)
        except ValueError:
            return stripped[:16]

    if not isinstance(raw_ts, (int, float)) or isinstance(raw_ts, bool):
        return ""
    if raw_ts <= 0:
        return ""

    try:
        if raw_ts >= _FILETIME_THRESHOLD:
            unix_sec = (float(raw_ts) / 10_000_000.0) - _FILETIME_EPOCH_DIFF_SEC
        elif raw_ts >= 1_000_000_000_000:
            unix_sec = float(raw_ts) / 1000.0
        else:
            unix_sec = float(raw_ts)
        dt = _dt.datetime.fromtimestamp(unix_sec)
        return dt.strftime("%H:%M")
    except (OSError, OverflowError, ValueError):
        return ""


def _stat_file(path: Path) -> tuple[int, int] | None:
    try:
        st = path.stat()
        return (st.st_mtime_ns, st.st_size)
    except OSError:
        return None


def _stat_wpn_bundle(db_path: Path) -> tuple[tuple[int, int], tuple[int, int] | None] | None:
    """Return ``(db_stat, wal_stat)`` fingerprint, or ``None`` if DB file does not exist."""
    db_stat = _stat_file(db_path)
    if db_stat is None:
        return None
    wal_stat = _stat_file(db_path.with_name(db_path.name + "-wal"))
    return (db_stat, wal_stat)


def _copy_sqlite_bundle(source_db: Path, temp_dir: Path) -> Path:
    """Copy SQLite db (+ optional WAL/SHM companions) to a temp dir so live DB is never locked."""
    dest_db = temp_dir / source_db.name
    shutil.copy2(source_db, dest_db)
    for suffix in ("-wal", "-shm"):
        companion = source_db.with_name(source_db.name + suffix)
        if companion.is_file():
            try:
                shutil.copy2(companion, temp_dir / companion.name)
            except OSError:
                pass
    return dest_db


def _query_wpn_rows(db_path: Path) -> list[tuple[Any, Any, Any, Any]] | None:
    """Copy WPN bundle to temp dir and run read-only query.

    Returns ``None`` if the schema is missing/unsupported (non-transient).
    Raises ``sqlite3.DatabaseError`` on transient corruption / mid-checkpoint WAL races.
    """
    conn: sqlite3.Connection | None = None
    try:
        with tempfile.TemporaryDirectory(prefix="vision-wpn-") as tmp_dir_name:
            tmp_db = _copy_sqlite_bundle(db_path, Path(tmp_dir_name))
            uri = f"{tmp_db.resolve().as_uri()}?mode=ro"
            conn = sqlite3.connect(uri, uri=True, timeout=2.0)
            cur = conn.cursor()

            try:
                return cur.execute(
                    """
                    SELECT n.Id, h.PrimaryId, n.Payload, n.ArrivalTime
                    FROM Notification n
                    JOIN NotificationHandler h ON n.HandlerId = h.RecordId
                    WHERE n.Payload IS NOT NULL
                    ORDER BY n.ArrivalTime DESC
                    LIMIT ?
                    """,
                    (_MAX_QUERY_ROWS,),
                ).fetchall()
            except sqlite3.OperationalError as exc:
                msg = str(exc).lower()
                if "no such table" in msg or "no such column" in msg:
                    return None
                raise
            finally:
                conn.close()
                conn = None
    finally:
        if conn is not None:
            try:
                conn.close()
            except sqlite3.Error:
                pass


def _rows_to_notifications(
    rows: list[tuple[Any, Any, Any, Any]],
    max_items: int,
) -> list[WorkNotification]:
    items: list[WorkNotification] = []
    seen_dedup: set[tuple[str, str, str]] = set()
    limit = max(0, max_items)
    if limit == 0:
        return []

    for row_id, primary_id, payload, arrival_time in rows:
        matched = match_work_app(str(primary_id or ""))
        if matched is None:
            continue
        parsed = parse_toast_xml(payload)
        if parsed is None:
            continue
        app_label, focus_button_id = matched
        title, body = parsed
        dedup_key = (app_label, title, body)
        if dedup_key in seen_dedup:
            continue
        seen_dedup.add(dedup_key)

        timestamp = format_notification_timestamp(arrival_time)
        if row_id is not None and str(row_id).strip():
            notif_id = f"wn-{str(row_id).strip()}"
        else:
            digest = hashlib.sha1(f"{app_label}|{title}|{body}|{timestamp}".encode("utf-8")).hexdigest()[:10]
            notif_id = f"wn-{digest}"

        items.append(
            WorkNotification(
                id=notif_id,
                app=app_label,
                title=title,
                body=body,
                timestamp=timestamp,
                focus_button_id=focus_button_id,
            )
        )
        if len(items) >= limit:
            break

    return items


def _read_wpn_with_retry(
    db_path: Path,
    max_items: int = MAX_NOTIFICATIONS,
    retry_delay_sec: float = _WAL_RETRY_DELAY_SEC,
) -> list[WorkNotification] | None:
    """Read notifications with a single 50ms retry on transient ``sqlite3.DatabaseError``.

    Returns ``None`` if both attempts hit a transient database/OS error so callers
    can keep previously cached notifications.
    """
    if not db_path.is_file():
        return []

    for attempt in range(2):
        try:
            rows = _query_wpn_rows(db_path)
            if rows is None:
                return []
            return _rows_to_notifications(rows, max_items=max_items)
        except sqlite3.DatabaseError as exc:
            logger.debug("WPN SQLite read attempt %d failed for %s: %s", attempt + 1, db_path, exc)
            if attempt == 0 and retry_delay_sec > 0:
                time.sleep(retry_delay_sec)
        except OSError as exc:
            logger.debug("Unable to copy Windows notification DB %s: %s", db_path, exc)
            if attempt == 0 and retry_delay_sec > 0:
                time.sleep(retry_delay_sec)
    return None


def read_wpn_notifications(
    db_path: Path,
    max_items: int = MAX_NOTIFICATIONS,
    retry_delay_sec: float = _WAL_RETRY_DELAY_SEC,
) -> list[WorkNotification]:
    """Read, filter, parse, deduplicate, and cap notifications from a WPN SQLite database."""
    result = _read_wpn_with_retry(db_path, max_items=max_items, retry_delay_sec=retry_delay_sec)
    return [] if result is None else result


def to_protocol_payload(items: list[WorkNotification]) -> dict[str, Any]:
    """Serialize work notification items into the NDJSON v2 wire frame."""
    return {
        "type": "work_notifications",
        "items": [item.to_dict() for item in items],
    }


class WorkNotificationReader:
    """Delta-emitting reader for silent Windows Teams & Mail summaries with stat gating."""

    def __init__(
        self,
        db_path: Path | None = None,
        platform: str | None = None,
        max_items: int = MAX_NOTIFICATIONS,
        retry_delay_sec: float = _WAL_RETRY_DELAY_SEC,
    ) -> None:
        plat = (sys.platform if platform is None else platform).lower()
        self._is_windows = plat.startswith("win")
        self._db_path = db_path if db_path is not None else default_wpn_db_path(plat)
        self._max_items = max_items
        self._retry_delay_sec = retry_delay_sec
        self._last_signature: tuple[tuple[str, str, str, str, str, str], ...] | None = None
        self._last_stat: tuple[tuple[int, int], tuple[int, int] | None] | None = None
        self._last_items: list[WorkNotification] = []
        self._hidden_ids: set[str] = set()

    def hide_app(self, app: str) -> None:
        """Stop reporting the notifications of ``app`` that exist now (they were read)."""
        self._hidden_ids.update(item.id for item in self.read_items() if item.app == app)

    def read_items(self) -> list[WorkNotification]:
        """Return current Teams/Mail notifications (empty list on Linux; cached on transient WAL error)."""
        if not self._is_windows or self._db_path is None:
            return []
        try:
            current_stat = _stat_wpn_bundle(self._db_path)
            if current_stat is None:
                self._last_stat = None
                self._last_items = []
                return []
            if self._last_stat is not None and current_stat == self._last_stat:
                return list(self._last_items)

            result = _read_wpn_with_retry(
                self._db_path,
                max_items=self._max_items,
                retry_delay_sec=self._retry_delay_sec,
            )
            if result is None:
                return list(self._last_items)
            self._last_stat = current_stat
            self._last_items = result
            return list(result)
        except Exception as exc:
            logger.debug("WorkNotificationReader failed safely: %s", exc)
            return list(self._last_items)

    def reset(self) -> None:
        """Reset delta tracking so the next poll emits an initial snapshot."""
        self._last_signature = None

    def poll_if_changed(self, force: bool = False) -> dict[str, Any] | None:
        """Return a ``work_notifications`` payload only when changed (or ``force=True``)."""
        items = [item for item in self.read_items() if item.id not in self._hidden_ids]
        signature = tuple(
            (item.id, item.app, item.title, item.body, item.timestamp, item.focus_button_id)
            for item in items
        )
        if not force and self._last_signature == signature:
            return None
        self._last_signature = signature
        return to_protocol_payload(items)
