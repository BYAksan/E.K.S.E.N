"""JSON dosya tabanlı, thread-safe liste deposu taban sınıfı.

Tüm okuma/değiştirme/yazma işlemleri bir `threading.Lock` ile korunur;
yazma atomik yapılır (aynı dizinde temp dosya + `os.replace`).
"""

import json
import os
import tempfile
import threading
from collections.abc import Callable
from pathlib import Path


class JsonListStore:
    def __init__(self, path_provider: Callable[[], str]):
        self._path_provider = path_provider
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

    def _delete_by_id(self, item_id: str) -> bool:
        with self._lock:
            items = self._load_unlocked()
            remaining = [item for item in items if item.get("id") != item_id]
            if len(remaining) == len(items):
                return False
            self._save_unlocked(remaining)
            return True
