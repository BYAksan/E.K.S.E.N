"""Unread count of the Windows Teams app, read from its window title ("(2) Chat | ...").

No message content is read or sent: only the number. A no-op on other platforms.
"""

from __future__ import annotations

import logging
import re
import sys
from collections.abc import Callable
from typing import Any

logger = logging.getLogger(__name__)

_TEAMS_PROCESSES = frozenset({"ms-teams.exe", "teams.exe"})
_COUNT_RE = re.compile(r"^\s*\((\d+)\+?\)")
_PROCESS_QUERY_LIMITED_INFORMATION = 0x1000


def parse_unread(titles: list[str]) -> int | None:
    """Highest leading "(N)" of the Teams windows; ``None`` when there is no window."""
    if not titles:
        return None
    counts = [int(m.group(1)) for m in map(_COUNT_RE.match, titles) if m]
    return max(counts, default=0)


def windows_teams_titles() -> list[str]:
    """Titles of the visible (including minimized) top-level Teams windows."""
    import ctypes
    from ctypes import wintypes

    user32 = ctypes.WinDLL("user32", use_last_error=True)
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.OpenProcess.restype = wintypes.HANDLE
    kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel32.QueryFullProcessImageNameW.argtypes = [
        wintypes.HANDLE, wintypes.DWORD, wintypes.LPWSTR, ctypes.POINTER(wintypes.DWORD)
    ]
    titles: list[str] = []

    def process_name(pid: int) -> str:
        handle = kernel32.OpenProcess(_PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
        if not handle:
            return ""
        try:
            buffer = ctypes.create_unicode_buffer(520)
            size = wintypes.DWORD(len(buffer))
            if not kernel32.QueryFullProcessImageNameW(handle, 0, buffer, ctypes.byref(size)):
                return ""
            return buffer.value.rsplit("\\", 1)[-1].lower()
        finally:
            kernel32.CloseHandle(handle)

    @ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
    def visit(hwnd: int, _param: int) -> bool:
        if user32.IsWindowVisible(hwnd):
            pid = wintypes.DWORD()
            user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
            if process_name(pid.value) in _TEAMS_PROCESSES:
                buffer = ctypes.create_unicode_buffer(512)
                if user32.GetWindowTextW(hwnd, buffer, len(buffer)):
                    titles.append(buffer.value)
        return True

    user32.EnumWindows(visit, 0)
    return titles


class TeamsUnreadReader:
    """Emits a ``teams_unread`` frame on change; ``read`` marks a drop from N>0 to 0."""

    def __init__(
        self,
        platform: str | None = None,
        titles: Callable[[], list[str]] = windows_teams_titles,
    ) -> None:
        plat = (sys.platform if platform is None else platform).lower()
        self._titles = titles if plat.startswith("win") else None
        self._last: int | None = None

    def poll_if_changed(self) -> dict[str, Any] | None:
        if self._titles is None:
            return None
        try:
            count = parse_unread(self._titles())
        except Exception as exc:
            logger.debug("TeamsUnreadReader failed safely: %s", exc)
            return None
        # A closed window says nothing about what was read.
        if count is None or count == self._last:
            return None
        read = count == 0 and bool(self._last)
        self._last = count
        return {"type": "teams_unread", "count": count, "read": read}
