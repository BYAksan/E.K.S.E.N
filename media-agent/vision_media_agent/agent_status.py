"""Reads the per-session files written by ``agent_hook.py`` for the tablet."""

from __future__ import annotations

import json
import re
import time
from pathlib import Path
from typing import Any

from .agent_hook import TITLE_CHARS, state_dir

RESEND_SEC = 10.0
MAX_ITEMS = 12
_KEEP_SEC = {"working": 30 * 60, "waiting": 12 * 3600, "done": 5 * 60, "error": 30 * 60}
# Antigravity has no hook for "waiting for approval": a tool that does not finish is a hint.
_MAYBE_WAITING_AFTER_SEC = 60.0
_ORDER = {"waiting": 0, "maybe_waiting": 1, "error": 2, "working": 3, "done": 4}
_APP_NAMES = {"claude": "Claude", "antigravity": "Antigravity"}


def _load(path: Path) -> dict[str, Any]:
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return value if isinstance(value, dict) else {}


def _short(text: str) -> str:
    return text if len(text) <= TITLE_CHARS else text[: TITLE_CHARS - 1].rstrip() + "…"


class AgentStatusReader:
    def __init__(
        self, directory: Path | None = None, sessions: Path | None = None, projects: Path | None = None
    ) -> None:
        self._directory = directory or state_dir()
        # Claude Code's own list of running sessions; it holds the name shown in its sidebar.
        self._sessions = sessions or Path.home() / ".claude" / "sessions"
        # Optional, user-written: {"<folder or project id>": "<project name to show>"}.
        self._projects = projects or Path.home() / ".config" / "vision-agent" / "projects.json"
        self._last: list[dict[str, Any]] | None = None  # None: nothing sent yet
        self._sent_at = 0.0
        # Remote Control session ids; kept here because a closed session leaves the list.
        self._bridges: dict[str, str] = {}

    def reset(self) -> None:
        self._last = None
        self._sent_at = 0.0

    def read_items(self, now: float | None = None) -> list[dict[str, Any]]:
        now = time.time() if now is None else now
        found: list[tuple[int, float, dict[str, Any]]] = []
        names = self._chat_names()
        aliases = _load(self._projects)
        chats: dict[str, str] = {}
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
                "state": state,
            }
            url = self._url(path.stem.removeprefix("claude-"), record) if app == "Claude" else ""
            if url:
                item["url"] = url
            chat = names.get(path.stem.removeprefix("claude-")) or str(record.get("title") or "")
            project_id = str(record.get("project_id") or "")
            folder = str(record.get("folder") or "")
            if project_id:  # a project thread is named after its project
                item["title"] = str(aliases.get(project_id) or aliases.get(folder) or folder or chat)
                chats[item["id"]] = chat
            elif app == "Antigravity" and folder and Path(str(record.get("cwd") or "")) != Path.home():
                item["title"] = str(aliases.get(folder) or folder)
                chats[item["id"]] = chat
            elif names.get(path.stem.removeprefix("claude-")) == "" and folder:
                # Claude gave this session no title: its folder names it better than a raw prompt.
                item["title"] = str(aliases.get(folder) or folder)
                chats[item["id"]] = str(record.get("title") or "")
            else:  # a plain chat is named as Claude named it
                item["title"] = _short(chat or folder)
            if state == "done":
                item["left"] = max(1, int(_KEEP_SEC["done"] - (now - updated)))  # tablet counts down
            found.append((_ORDER.get(state, 9), -updated, item))
        # The newest are kept when there are too many, but tiles must not swap places while
        # two agents keep working (a tap would open the wrong one): order by state, then id.
        kept = sorted(found, key=lambda entry: entry[:2])[:MAX_ITEMS]
        items = [item for _, _, item in sorted(kept, key=lambda entry: (entry[0], entry[2]["id"]))]
        # Two tiles of one project would look the same: add each one's chat name below.
        titles = [item["title"] for item in items]
        for item in items:
            chat = chats.get(item["id"])
            if chat and titles.count(item["title"]) > 1:
                item["title"] = f"{item['title']}\n{_short(chat)}"[:80]
        return items

    def _url(self, session: str, record: dict[str, Any]) -> str:
        """The claude.ai page of this conversation, for the tablet's Claude app."""
        if session in self._bridges:
            return f"https://claude.ai/code/{self._bridges[session]}"
        project, thread = str(record.get("project_id") or ""), str(record.get("thread_id") or "")
        if project and thread:
            return f"https://claude.ai/code/project/{project}?thread={thread}"
        return ""

    def _chat_names(self) -> dict[str, str]:
        names = {}
        for path in self._sessions.glob("*.json"):
            entry = _load(path)
            # "derived" names are made from the folder ("repo-71"), not a title Claude wrote.
            derived = entry.get("nameSource") == "derived"
            names[str(entry.get("sessionId"))] = "" if derived else str(entry.get("name") or "")
            bridge = str(entry.get("bridgeSessionId") or "")
            if re.fullmatch(r"session_[A-Za-z0-9]+", bridge):
                self._bridges[str(entry.get("sessionId"))] = bridge
        return names

    def poll(self, now: float | None = None) -> dict[str, Any] | None:
        """A frame when the list changes, repeated while non-empty so the tablet can expire it."""
        now = time.time() if now is None else now
        items = self.read_items(now)
        # The first frame is always sent, even when empty: it replaces what the tablet remembered.
        unchanged = self._last is not None and [{**i, "left": 0} for i in items] == [
            {**i, "left": 0} for i in self._last
        ]
        if unchanged and (not items or now - self._sent_at < RESEND_SEC):
            return None
        self._last, self._sent_at = items, now
        return {"type": "agents", "items": items}
