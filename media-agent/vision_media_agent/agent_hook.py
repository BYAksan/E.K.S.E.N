#!/usr/bin/env python3
"""Claude Code / Antigravity hook: records which agent is working, waiting or done.

Run by the tools' documented hook mechanisms as ``agent_hook.py claude`` or
``agent_hook.py antigravity <Event>``. Standalone (stdlib only). It keeps one small
file per session holding the app, a short topic title and the state; questions and
answers are never stored. It must never block or change the agent's behaviour.
"""

from __future__ import annotations

import html
import json
import os
import re
import sys
import time
from pathlib import Path

TITLE_CHARS = 48
_QUESTION_TOOLS = {"AskUserQuestion", "ExitPlanMode", "ask_question"}


def state_dir() -> Path:
    override = os.environ.get("VISION_AGENT_STATE_DIR")
    return Path(override) if override else Path.home() / ".local" / "state" / "vision-agents"


def make_title(prompt: str) -> str:
    """First line of the user's own request, without any wrapper markup."""
    text = prompt or ""
    wrapped = re.search(r'<message [^>]*trigger="true"[^>]*>(.*?)</message>', text, re.S) or re.search(
        r'<cited [^>]*author="user"[^>]*>(.*?)</cited>', text, re.S
    )
    if wrapped:
        text = wrapped.group(1)
    else:
        text = re.sub(r"<([A-Za-z][\w-]*)[^>]*>.*?</\1>", " ", text, flags=re.S)
    text = html.unescape(re.sub(r"<[^>]*>", " ", text))
    text = re.sub(r"<!--.*?-->", " ", text, flags=re.S)  # an escaped comment is not a topic
    for line in text.splitlines():
        line = " ".join(line.replace("**", "").split()).lstrip("#>-* ")
        if line and not re.match(r"/[\w:-]+$|/[\w:-]+ ", line):  # slash commands are not a topic
            return line if len(line) <= TITLE_CHARS else line[: TITLE_CHARS - 1].rstrip() + "…"
    return ""


def asks_user(text: str) -> bool:
    """Whether a finished answer leaves a question for the user. A guess from its wording."""
    text = re.sub(r"```.*?```|`[^`]*`|https?://\S+", " ", text or "", flags=re.S)
    # '?' anywhere, or the Turkish «"yap" yaz» (write "go" to continue) without one.
    return "?" in text or bool(re.search(r'["”]\**\s+yaz(ın|man yeterli)?\b', text))


def apply_event(record: dict, app: str, event: str, data: dict, now: float) -> dict | None:
    """Return the updated record, or ``None`` when the session should be forgotten."""
    tool = data.get("tool_name") or (data.get("toolCall") or {}).get("name") or ""

    # Subagents share the parent's session id; only their permission requests matter.
    if data.get("agent_id") and event != "PermissionRequest":
        return record

    # A Claude Project thread announces its project id in the prompt that wakes it.
    project = re.search(r'<project id="(chan_[A-Za-z0-9]+)"', str(data.get("prompt") or ""))
    if project:
        record["project_id"] = project.group(1)
        thread = re.search(r'<thread ts="(cmsg_[A-Za-z0-9]+)"', str(data.get("prompt") or ""))
        if thread:
            record["thread_id"] = thread.group(1)

    if not record.get("title"):
        title = make_title(data.get("prompt") or data.get("lastUserInput") or data.get("session_title") or "")
        if title:
            record["title"] = title

    state = record.get("state")
    if event in ("UserPromptSubmit", "PreInvocation"):
        state = "working"
        record.pop("card", None)
        record.pop("asks", None)
        record.pop("tool_since", None)
    elif event == "PreToolUse":
        state = "waiting" if tool in _QUESTION_TOOLS else "working"
        record["tool_since"] = now
    elif event == "PostToolUse":
        state = "working"
        record.pop("tool_since", None)
        if tool.endswith("__request_decision"):
            record["card"] = True
        if tool.endswith("__post_message"):  # in a project thread this is the visible answer
            record["asks"] = asks_user(str((data.get("tool_input") or {}).get("text") or ""))
        if tool.endswith("__rename_thread"):
            title = make_title(str((data.get("tool_input") or {}).get("title") or ""))
            if title:
                record["title"] = title
    elif event == "PermissionRequest" or (
        event == "Notification" and data.get("notification_type") in ("permission_prompt", "agent_needs_input", "elicitation_dialog")
    ):
        state = "waiting"
    elif event == "Stop":
        record.pop("tool_since", None)
        if app == "antigravity":
            reason = data.get("terminationReason")
            if reason == "USER_CANCELED":
                return None
            if reason == "ERROR":
                state = "error"
            elif data.get("fullyIdle", True):
                state = "done"
        else:
            asks = record["asks"] if "asks" in record else asks_user(str(data.get("last_assistant_message") or ""))
            state = "waiting" if record.get("card") or asks else "done"
    elif event == "StopFailure":
        state = "error"
        record.pop("tool_since", None)
    elif event == "SessionEnd":
        if state in ("working", None):
            return None
    else:
        return record

    record.update(app=app, state=state, updated=now)
    cwd = data.get("cwd") or next(iter(data.get("workspacePaths") or []), "")
    if cwd:
        record.setdefault("folder", Path(cwd).name)  # where it started; agents change directory
        record.setdefault("cwd", cwd)
    return record


def handle(app: str, event: str, data: dict, directory: Path | None = None, now: float | None = None) -> None:
    session = str(data.get("session_id") or data.get("rootConversationId") or data.get("conversationId") or "")
    session = re.sub(r"[^A-Za-z0-9_-]", "", session)[:80]
    # Antigravity subagents have their own conversation; show only the top-level one.
    if not session or (app == "antigravity" and data.get("conversationId") not in (None, session)):
        return
    directory = directory or state_dir()
    path = directory / f"{app}-{session}.json"
    try:
        record = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        record = {}
    updated = apply_event(record, app, event, data, time.time() if now is None else now)
    if updated is None:
        path.unlink(missing_ok=True)
    elif updated.get("state"):
        directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        tmp = path.with_suffix(f".{os.getpid()}.tmp")
        tmp.write_text(json.dumps(updated, ensure_ascii=False), encoding="utf-8")
        os.chmod(tmp, 0o600)
        os.replace(tmp, path)


def main(argv: list[str]) -> None:
    app = argv[0] if argv else "claude"
    try:
        data = json.load(sys.stdin)
        event = argv[1] if len(argv) > 1 else str(data.get("hook_event_name") or data.get("hookEventName") or "")
        handle(app, event, data)
    except Exception:  # a status hook must never disturb the agent
        pass
    if app == "antigravity":
        print("{}")  # documented no-op answer: the normal permission flow is kept


if __name__ == "__main__":
    main(sys.argv[1:])
