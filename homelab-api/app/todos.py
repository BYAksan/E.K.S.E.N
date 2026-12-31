"""JSON dosya tabanlı, thread-safe To-Do deposu.

Yazma işlemleri `_write_lock` ve atomik yazma (aynı dizinde temp dosya + `os.replace`)
ile korunur; okuma işlemleri değişmez anlık görüntü önbelleğinden kilit beklemeden döner.
"""

import uuid

from .json_store import JsonListStore
from .models import TodoItem


class TodoStore(JsonListStore):
    def _build_snapshot(self, raw_items: list[dict]) -> tuple[TodoItem, ...]:
        return tuple(TodoItem.model_validate(t) for t in raw_items)

    def list(self) -> list[TodoItem]:
        return list(self._get_snapshot())

    def add(self, title: str, due_time: str | None = None, category: str | None = None) -> TodoItem:
        with self._write_lock:
            todos = self._load_unlocked()
            item = TodoItem(id=uuid.uuid4().hex[:8], title=title, done=False, due_time=due_time, category=category)
            todos.append(item.model_dump())
            self._save_unlocked(todos)
            return item

    def toggle(self, todo_id: str) -> TodoItem | None:
        with self._write_lock:
            todos = self._load_unlocked()
            for t in todos:
                if t.get("id") == todo_id:
                    t["done"] = not bool(t.get("done", False))
                    self._save_unlocked(todos)
                    return TodoItem.model_validate(t)
            return None

    def delete(self, todo_id: str) -> bool:
        return self._delete_by_id(todo_id)
