"""Reads the per-session files written by ``agent_hook.py`` for the tablet."""

from __future__ import annotations

import json
import os
import re
import stat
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
_BRIDGE_SESSION_RE = re.compile(r"session_[A-Za-z0-9]+")

_StatSig = tuple[int, int]
_SessionEntry = tuple[str, str, str]  # (session_id, display_name, bridge)
_AgentEntry = tuple[str, float, str, dict[str, Any]]  # (state, updated, app, record)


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
        # Stat-signed ((st_mtime_ns, st_size)) caches to avoid re-reading unchanged files.
        self._projects_cache: tuple[_StatSig, dict[str, Any]] | None = None
        self._session_cache: dict[str, tuple[_StatSig, _SessionEntry]] = {}
        self._agent_cache: dict[str, tuple[_StatSig, _AgentEntry | None]] = {}

    def reset(self) -> None:
        self._last = None
        self._sent_at = 0.0

    def _read_projects(self) -> dict[str, Any]:
        try:
            st = os.stat(self._projects)
        except OSError:
            self._projects_cache = None
            return {}
        sig: _StatSig = (st.st_mtime_ns, st.st_size)
        if self._projects_cache is not None and self._projects_cache[0] == sig:
            return self._projects_cache[1]
        try:
            with open(self._projects, encoding="utf-8") as fh:
                raw = fh.read()
        except OSError:
            self._projects_cache = None
            return {}
        try:
            value = json.loads(raw)
        except ValueError:
            value = {}
        aliases = value if isinstance(value, dict) else {}
        self._projects_cache = (sig, aliases)
        return aliases

    def read_items(self, now: float | None = None) -> list[dict[str, Any]]:
        now = time.time() if now is None else now
        found: list[tuple[int, float, dict[str, Any]]] = []
        names = self._chat_names()
        aliases = self._read_projects()
        chats: dict[str, str] = {}
        seen: set[str] = set()
        agent_sessions: set[str] = set()
        try:
            scanner = os.scandir(self._directory)
        except OSError:
            self._agent_cache.clear()
            self._prune_bridges(names.keys())
            return []
        with scanner:
            for entry in scanner:
                name = entry.name
                if not name.endswith(".json"):
                    continue
                try:
                    st = entry.stat()
                except OSError:
                    continue
                if not stat.S_ISREG(st.st_mode):
                    continue
                sig: _StatSig = (st.st_mtime_ns, st.st_size)
                cached = self._agent_cache.get(name)
                if cached is not None and cached[0] == sig:
                    parsed = cached[1]
                else:
                    try:
                        with open(entry.path, encoding="utf-8") as fh:
                            raw = fh.read()
                    except OSError:
                        continue
                    try:
                        record = json.loads(raw)
                        parsed = (str(record["state"]), float(record["updated"]), _APP_NAMES[record["app"]], record)
                    except (ValueError, KeyError, TypeError):
                        parsed = None
                    self._agent_cache[name] = (sig, parsed)
                seen.add(name)
                stem = name[:-5]
                session_id = stem.removeprefix("claude-")
                agent_sessions.add(session_id)
                if parsed is None:
                    continue
                state, updated, app, record = parsed
                if now - updated > _KEEP_SEC.get(state, 0):
                    if now - updated > 24 * 3600:
                        try:
                            os.unlink(entry.path)
                        except FileNotFoundError:
                            seen.discard(name)
                            agent_sessions.discard(session_id)
                        except OSError:
                            pass
                        else:
                            seen.discard(name)
                            agent_sessions.discard(session_id)
                    continue
                since = record.get("tool_since")
                if app == "Antigravity" and state == "working" and since and now - float(since) > _MAYBE_WAITING_AFTER_SEC:
                    state = "maybe_waiting"
                item = {
                    "id": stem,
                    "app": app,
                    "state": state,
                }
                url = self._url(session_id, record) if app == "Claude" else ""
                if url:
                    item["url"] = url
                chat = names.get(session_id) or str(record.get("title") or "")
                project_id = str(record.get("project_id") or "")
                folder = str(record.get("folder") or "")
                if project_id:  # a project thread is named after its project
                    item["title"] = str(aliases.get(project_id) or aliases.get(folder) or folder or chat)
                    chats[item["id"]] = chat
                elif app == "Antigravity" and folder and Path(str(record.get("cwd") or "")) != Path.home():
                    item["title"] = str(aliases.get(folder) or folder)
                    chats[item["id"]] = chat
                elif names.get(session_id) == "" and folder:
                    # Claude gave this session no title: its folder names it better than a raw prompt.
                    item["title"] = str(aliases.get(folder) or folder)
                    chats[item["id"]] = str(record.get("title") or "")
                else:  # a plain chat is named as Claude named it
                    item["title"] = _short(chat or folder)
                if state == "done":
                    item["left"] = max(1, int(_KEEP_SEC["done"] - (now - updated)))  # tablet counts down
                found.append((_ORDER.get(state, 9), -updated, item))
        for stale in self._agent_cache.keys() - seen:
            del self._agent_cache[stale]
        self._prune_bridges(names.keys() | agent_sessions)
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

    def _prune_bridges(self, active_sessions: Any) -> None:
        for stale in self._bridges.keys() - active_sessions:
            del self._bridges[stale]

    def _url(self, session: str, record: dict[str, Any]) -> str:
        """The claude.ai page of this conversation, for the tablet's Claude app."""
        if session in self._bridges:
            return f"https://claude.ai/code/{self._bridges[session]}"
        project, thread = str(record.get("project_id") or ""), str(record.get("thread_id") or "")
        if project and thread:
            return f"https://claude.ai/code/project/{project}?thread={thread}"
        return ""

    def _chat_names(self) -> dict[str, str]:
        names: dict[str, str] = {}
        seen: set[str] = set()
        try:
            scanner = os.scandir(self._sessions)
        except OSError:
            self._session_cache.clear()
            return names
        with scanner:
            for entry in scanner:
                name = entry.name
                if not name.endswith(".json"):
                    continue
                try:
                    st = entry.stat()
                except OSError:
                    continue
                if not stat.S_ISREG(st.st_mode):
                    continue
                sig: _StatSig = (st.st_mtime_ns, st.st_size)
                cached = self._session_cache.get(name)
                if cached is not None and cached[0] == sig:
                    session_id, display_name, bridge = cached[1]
                else:
                    try:
                        with open(entry.path, encoding="utf-8") as fh:
                            raw = fh.read()
                    except OSError:
                        continue
                    try:
                        data = json.loads(raw)
                    except ValueError:
                        data = {}
                    if not isinstance(data, dict):
                        data = {}
                    # "derived" names are made from the folder ("repo-71"), not a title Claude wrote.
                    derived = data.get("nameSource") == "derived"
                    session_id = str(data.get("sessionId"))
                    display_name = "" if derived else str(data.get("name") or "")
                    raw_bridge = str(data.get("bridgeSessionId") or "")
                    bridge = raw_bridge if _BRIDGE_SESSION_RE.fullmatch(raw_bridge) else ""
                    self._session_cache[name] = (sig, (session_id, display_name, bridge))
                seen.add(name)
                names[session_id] = display_name
                if bridge:
                    self._bridges[session_id] = bridge
        for stale in self._session_cache.keys() - seen:
            del self._session_cache[stale]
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
