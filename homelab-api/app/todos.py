"""JSON dosya tabanlı, thread-safe To-Do deposu.

Tüm okuma/değiştirme/yazma işlemleri bir `threading.Lock` ile korunur;
yazma atomik yapılır (aynı dizinde temp dosya + `os.replace`).
"""

import json
import os
import tempfile
import threading
import uuid
from collections.abc import Callable
from pathlib import Path

from .models import TodoItem


class TodoStore:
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

    def _save_unlocked(self, todos: list[dict]) -> None:
        path = self._path()
        path.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp_name = tempfile.mkstemp(dir=str(path.parent), prefix=path.name + ".", suffix=".tmp")
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                json.dump(todos, f, ensure_ascii=False, indent=2)
                f.flush()
                os.fsync(f.fileno())
            os.replace(tmp_name, path)  # atomik rename
        except BaseException:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass
            raise

    def list(self) -> list[TodoItem]:
        with self._lock:
            return [TodoItem.model_validate(t) for t in self._load_unlocked()]

    def add(self, title: str, due_time: str | None = None, category: str | None = None) -> TodoItem:
        with self._lock:
            todos = self._load_unlocked()
            item = TodoItem(id=uuid.uuid4().hex[:8], title=title, done=False, due_time=due_time, category=category)
            todos.append(item.model_dump())
            self._save_unlocked(todos)
            return item

    def toggle(self, todo_id: str) -> TodoItem | None:
        with self._lock:
            todos = self._load_unlocked()
            for t in todos:
                if t.get("id") == todo_id:
                    t["done"] = not bool(t.get("done", False))
                    self._save_unlocked(todos)
                    return TodoItem.model_validate(t)
            return None

    def delete(self, todo_id: str) -> bool:
        with self._lock:
            todos = self._load_unlocked()
            remaining = [t for t in todos if t.get("id") != todo_id]
            if len(remaining) == len(todos):
                return False
            self._save_unlocked(remaining)
            return True
