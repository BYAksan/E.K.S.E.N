"""Reads the per-session files written by ``agent_hook.py`` for the tablet."""

from __future__ import annotations

import json
import time
from pathlib import Path
from typing import Any

from .agent_hook import state_dir

RESEND_SEC = 10.0
MAX_ITEMS = 12
_KEEP_SEC = {"working": 30 * 60, "waiting": 12 * 3600, "done": 5 * 60, "error": 30 * 60}
# Antigravity has no hook for "waiting for approval": a tool that does not finish is a hint.
_MAYBE_WAITING_AFTER_SEC = 60.0
_ORDER = {"waiting": 0, "maybe_waiting": 1, "error": 2, "working": 3, "done": 4}
_APP_NAMES = {"claude": "Claude", "antigravity": "Antigravity"}


class AgentStatusReader:
    def __init__(self, directory: Path | None = None) -> None:
        self._directory = directory or state_dir()
        self._last: list[dict[str, Any]] = []
        self._sent_at = 0.0

    def reset(self) -> None:
        self._last = []
        self._sent_at = 0.0

    def read_items(self, now: float | None = None) -> list[dict[str, Any]]:
        now = time.time() if now is None else now
        found: list[tuple[int, float, dict[str, Any]]] = []
        for path in self._directory.glob("*.json"):
            try:
                record = json.loads(path.read_text(encoding="utf-8"))
                state, updated = str(record["state"]), float(record["updated"])
                app = _APP_NAMES[record["app"]]
            except (OSError, ValueError, KeyError, TypeError):
                continue
            if now - updated > _KEEP_SEC.get(state, 0):
                if now - updated > 24 * 3600:
                    path.unlink(missing_ok=True)
                continue
            since = record.get("tool_since")
            if app == "Antigravity" and state == "working" and since and now - float(since) > _MAYBE_WAITING_AFTER_SEC:
                state = "maybe_waiting"
            item = {
                "id": path.stem,
                "app": app,
                "title": str(record.get("title") or record.get("folder") or ""),
                "state": state,
            }
            if state == "done":
                item["left"] = max(1, int(_KEEP_SEC["done"] - (now - updated)))  # tablet counts down
            found.append((_ORDER.get(state, 9), -updated, item))
        return [item for _, _, item in sorted(found, key=lambda entry: entry[:2])][:MAX_ITEMS]

    def poll(self, now: float | None = None) -> dict[str, Any] | None:
        """A frame when the list changes, repeated while non-empty so the tablet can expire it."""
        now = time.time() if now is None else now
        items = self.read_items(now)
        unchanged = [{**i, "left": 0} for i in items] == [{**i, "left": 0} for i in self._last]
        if unchanged and (not items or now - self._sent_at < RESEND_SEC):
            return None
        self._last, self._sent_at = items, now
        return {"type": "agents", "items": items}
