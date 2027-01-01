"""JSON dosya tabanlı, thread-safe liste deposu taban sınıfı.

Yazma işlemleri `_write_lock` ile serileştirilir ve atomik yapılır (aynı dizinde
temp dosya + `os.fsync` + `os.replace`). Okuma işlemleri yazma kilidini almadan
`os.stat()` imzasına bağlı değişmez bellek içi anlık görüntüden (`_state_lock`)
hizmet verir.
"""

import json
import os
import tempfile
import threading
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from typing import Any

FileSignature = tuple[str, int, int, int] | tuple[str, None]


@dataclass(frozen=True, slots=True)
class _Snapshot:
    signature: FileSignature
    items: tuple[Any, ...]


class JsonListStore:
    def __init__(self, path_provider: Callable[[], str]):
        self._path_provider = path_provider
        self._write_lock = threading.Lock()
        self._state_lock = threading.Lock()
        self._snapshot: _Snapshot | None = None

    def _path(self) -> Path:
        return Path(self._path_provider())

    @staticmethod
    def _resolved_path(path: Path) -> str:
        return str(path) if path.is_absolute() else os.path.abspath(path)

    def _stat_signature(self, path: Path) -> FileSignature:
        resolved_path = self._resolved_path(path)
        try:
            st = os.stat(path)
        except OSError:
            return (resolved_path, None)
        return (resolved_path, st.st_mtime_ns, st.st_size, st.st_ino)

    def _build_snapshot(self, raw_items: list[dict]) -> tuple[Any, ...]:
        return tuple(raw_items)

    def _load_with_signature(self, path: Path) -> tuple[list[dict], FileSignature]:
        resolved_path = self._resolved_path(path)
        sig: FileSignature = (resolved_path, None)
        try:
            with open(path, "r", encoding="utf-8") as f:
                st = os.fstat(f.fileno())
                sig = (resolved_path, st.st_mtime_ns, st.st_size, st.st_ino)
                data = json.load(f)
            if isinstance(data, list):
                return data, sig
            return [], sig
        except json.JSONDecodeError:
            return [], sig
        except OSError:
            return [], (resolved_path, None)

    def _load_unlocked(self) -> list[dict]:
        raw_items, _ = self._load_with_signature(self._path())
        return raw_items

    def _get_snapshot(self) -> tuple[Any, ...]:
        path = self._path()
        sig = self._stat_signature(path)
        with self._state_lock:
            snap = self._snapshot
            if snap is not None and snap.signature == sig:
                return snap.items

        raw_items, loaded_sig = self._load_with_signature(path)
        built = self._build_snapshot(raw_items)
        if self._stat_signature(path) == loaded_sig:
            new_snap = _Snapshot(signature=loaded_sig, items=built)
            with self._state_lock:
                self._snapshot = new_snap
        return built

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

        sig = self._stat_signature(path)
        snapshot = _Snapshot(signature=sig, items=self._build_snapshot(items))
        with self._state_lock:
            self._snapshot = snapshot

    def _delete_by_id(self, item_id: str) -> bool:
        with self._write_lock:
            items = self._load_unlocked()
            remaining = [item for item in items if item.get("id") != item_id]
            if len(remaining) == len(items):
                return False
            self._save_unlocked(remaining)
            return True
