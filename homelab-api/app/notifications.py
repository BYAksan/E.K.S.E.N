"""JSON dosya tabanlı, thread-safe AI bildirim deposu.

Tüm okuma/değiştirme/yazma işlemleri bir `threading.Lock` ile korunur;
yazma atomik yapılır (aynı dizinde temp dosya + `os.replace`), tıpkı
`todos.py`'deki `TodoStore` gibi.

Sıralama: öncelik `critical` -> `high` -> `normal`; aynı öncelik içinde
en yeni (timestamp, eşitse eklenme sırası) en üstte olacak şekilde döner.
Depo `max_items` sınırını aşınca en eski / en düşük öncelikli kayıtlar budanır.
"""

import json
import os
import tempfile
import threading
import uuid
from collections.abc import Callable
from datetime import datetime, timezone
from pathlib import Path

from .models import NotificationItem, NotificationPriority

_PRIORITY_ORDER: dict[NotificationPriority, int] = {"critical": 0, "high": 1, "normal": 2}


def _priority_order(value: object) -> int:
    return _PRIORITY_ORDER.get(value, 2) if isinstance(value, str) else 2


class NotificationStore:
    def __init__(self, path_provider: Callable[[], str], max_items: int = 50):
        self._path_provider = path_provider
        self._max_items = max_items
        self._lock = threading.Lock()

    def _path(self) -> Path:
        return Path(self._path_provider())

    def _load_unlocked(self) -> list[dict]:
        try:
            with open(self._path(), "r", encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, list):
                return data
        except (FileNotFoundError, json.JSONDecodeError, OSError):
            pass
        return []

    def _save_unlocked(self, items: list[dict]) -> None:
        path = self._path()
        path.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp_name = tempfile.mkstemp(dir=str(path.parent), prefix=path.name + ".", suffix=".tmp")
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                json.dump(items, f, ensure_ascii=False, indent=2)
                f.flush()
                os.fsync(f.fileno())
            os.replace(tmp_name, path)  # atomik rename
        except BaseException:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass
            raise

    def _sorted_unlocked(self, items: list[dict]) -> list[dict]:
        """Öncelik artan, timestamp ve eklenme sırası azalan sıralı kopya döner.

        Çoklu geçişli stabil sort: önce eklenme sırası (en yeni ilk), sonra
        timestamp (en yeni ilk), en son öncelik (critical ilk). Python sort
        stable olduğundan ve `reverse=True` stabiliteyi koruduğundan her geçiş
        önceki sıralamayı bozmadan bağlayıcı anahtarı uygular.
        """
        indexed = list(enumerate(items))
        indexed.sort(key=lambda pair: -pair[0])
        indexed.sort(key=lambda pair: str(pair[1].get("timestamp") or ""), reverse=True)
        indexed.sort(key=lambda pair: _priority_order(pair[1].get("priority")))
        return [item for _, item in indexed]

    def _prune_unlocked(self, items: list[dict]) -> list[dict]:
        """Sınırı aşan kayıtları budar; en düşük öncelikli + en eski kayıtlar gider."""
        excess = len(items) - self._max_items
        if excess <= 0:
            return items
        ordered = self._sorted_unlocked(items)
        drop_ids = {n.get("id") for n in ordered[len(items) - excess :]}
        return [n for n in items if n.get("id") not in drop_ids]

    def list(self) -> list[NotificationItem]:
        with self._lock:
            return [NotificationItem.model_validate(n) for n in self._sorted_unlocked(self._load_unlocked())]

    def add(
        self,
        source: str,
        title: str,
        body: str = "",
        priority: NotificationPriority = "normal",
        timestamp: str | None = None,
    ) -> NotificationItem:
        with self._lock:
            items = self._load_unlocked()
            if not timestamp:
                timestamp = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
            item = NotificationItem(
                id=uuid.uuid4().hex[:8],
                source=source,
                title=title,
                body=body,
                timestamp=timestamp,
                priority=priority,
            )
            items.append(item.model_dump())
            self._save_unlocked(self._prune_unlocked(items))
            return item

    def delete(self, notification_id: str) -> bool:
        with self._lock:
            items = self._load_unlocked()
            remaining = [n for n in items if n.get("id") != notification_id]
            if len(remaining) == len(items):
                return False
            self._save_unlocked(remaining)
            return True

    def clear(self) -> int:
        with self._lock:
            count = len(self._load_unlocked())
            self._save_unlocked([])
            return count
