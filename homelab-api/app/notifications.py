"""JSON dosya tabanlı, thread-safe AI bildirim deposu.

Tüm okuma/değiştirme/yazma işlemleri `JsonListStore` taban sınıfındaki
`threading.Lock` ve atomik yazma (aynı dizinde temp dosya + `os.replace`)
katmanı ile korunur.

Sıralama: öncelik `critical` -> `high` -> `normal`; aynı öncelik içinde
en yeni (timestamp, eşitse eklenme sırası) en üstte olacak şekilde döner.
Depo `max_items` sınırını aşınca en eski / en düşük öncelikli kayıtlar budanır.
"""

import uuid
from collections.abc import Callable
from datetime import datetime, timezone

from .json_store import JsonListStore
from .models import NotificationItem, NotificationPriority

_PRIORITY_ORDER: dict[NotificationPriority, int] = {"critical": 0, "high": 1, "normal": 2}


def _priority_order(value: object) -> int:
    return _PRIORITY_ORDER.get(value, 2) if isinstance(value, str) else 2


class NotificationStore(JsonListStore):
    def __init__(self, path_provider: Callable[[], str], max_items: int = 50):
        super().__init__(path_provider)
        self._max_items = max_items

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
        return self._delete_by_id(notification_id)

    def clear(self) -> int:
        with self._lock:
            count = len(self._load_unlocked())
            self._save_unlocked([])
            return count
