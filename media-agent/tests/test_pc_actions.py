"""Tests for the allowlisted PC actions (volume keys, focusing Teams/Mail)."""

from __future__ import annotations

import subprocess
import types
from pathlib import Path

import pytest

from vision_media_agent import pc_actions as pc
from vision_media_agent.pc_actions import execute_system_action, focus_work_app

def test_focus_work_app_focuses_then_launches_and_rejects_unknown_ids() -> None:
    launched: list[tuple[str, ...]] = []
    found: list[str | None] = ["Microsoft Teams", None]

    def fake_launch(argv: tuple[str, ...]) -> tuple[bool, str]:
        launched.append(argv)
        return True, "ok"

    def run(button_id: str):
        return focus_work_app(button_id, platform="win32", focus_fn=lambda _p: found.pop(0), launch_fn=fake_launch)

    first = run("focus_teams")
    assert first[0] is True and "öne getirildi" in first[1]
    assert launched == []

    second = run("focus_teams")
    assert second[0] is True and "başlatıldı" in second[1]
    assert launched == [("explorer.exe", "ms-teams:")]

    assert focus_work_app("rm_everything", platform="win32")[0] is False

    # Static invariant: pc_actions.py never uses shell=True
    assert "shell=True" not in Path(pc.__file__).read_text(encoding="utf-8")

def test_execute_system_action_linux_uses_wpctl_then_pactl_without_shell(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    calls: list[tuple[list[str], bool]] = []

    def fake_which(name: str) -> str | None:
        return f"/usr/bin/{name}" if name in ("wpctl", "pactl") else None

    def fake_run(argv: list[str], shell: bool = False, **_kwargs):
        calls.append((argv, shell))
        # Fail wpctl so we verify pactl fallback works
        rc = 1 if argv[0].endswith("wpctl") else 0
        return subprocess.CompletedProcess(argv, rc)

    monkeypatch.setattr(pc.shutil, "which", fake_which)
    monkeypatch.setattr(pc.subprocess, "run", fake_run)

    ok, msg = execute_system_action("volume_up", platform="linux")
    assert ok is True and msg
    assert len(calls) == 2
    assert calls[0][0][0].endswith("wpctl") and calls[0][1] is False
    assert calls[1][0][0].endswith("pactl") and calls[1][1] is False

def test_execute_system_action_windows_sends_volume_keys(monkeypatch: pytest.MonkeyPatch) -> None:
    events: list[tuple[int, int]] = []

    class _FakeFn:
        def __init__(self, fn):
            self._fn = fn
            self.argtypes = None
            self.restype = None

        def __call__(self, *args):
            return self._fn(*args)

    keybd_fn = _FakeFn(lambda vk, _scan, flags, _extra: events.append((vk, flags)))
    fake_user32 = types.SimpleNamespace(keybd_event=keybd_fn)
    fake_windll = types.SimpleNamespace(user32=fake_user32)
    monkeypatch.setattr(pc.ctypes, "windll", fake_windll, raising=False)

    assert execute_system_action("volume_up", platform="win32")[0] is True
    assert execute_system_action("volume_down", platform="win32")[0] is True
    assert execute_system_action("volume_mute", platform="win32")[0] is True
    assert execute_system_action("mic_mute", platform="win32")[0] is False

    # 64-bit safe argtypes must be configured on keybd_event
    assert keybd_fn.argtypes is not None and len(keybd_fn.argtypes) == 4
    assert keybd_fn.restype is None

    # Volume up/down/mute key down + up pairs
    assert (0xAF, 0) in events and (0xAF, 0x0002) in events
    assert (0xAE, 0) in events and (0xAE, 0x0002) in events
    assert (0xAD, 0) in events and (0xAD, 0x0002) in events

def test_windows_focus_window_declares_64bit_hwnd_argtypes(monkeypatch: pytest.MonkeyPatch) -> None:
    import ctypes
    from ctypes import wintypes

    big_hwnd = 0x1_0000_1234  # > 32-bit signed/unsigned range
    focused: list[int] = []
    shown: list[tuple[int, int]] = []

    class _FakeFn:
        def __init__(self, fn):
            self._fn = fn
            self.argtypes = None
            self.restype = None

        def __call__(self, *args):
            return self._fn(*args)

    def _fake_get_text(hwnd, buf, _max_count):
        assert hwnd == big_hwnd
        text = "Microsoft Teams"
        buf.value = text
        return len(text)

    fake_user32 = types.SimpleNamespace(
        IsWindowVisible=_FakeFn(lambda hwnd: hwnd == big_hwnd),
        GetWindowTextLengthW=_FakeFn(lambda hwnd: len("Microsoft Teams") if hwnd == big_hwnd else 0),
        GetWindowTextW=_FakeFn(_fake_get_text),
        IsIconic=_FakeFn(lambda _hwnd: True),
        ShowWindow=_FakeFn(lambda hwnd, cmd: shown.append((hwnd, cmd)) or True),
        SetForegroundWindow=_FakeFn(lambda hwnd: focused.append(hwnd) or True),
        EnumWindows=_FakeFn(lambda cb, lparam: cb(big_hwnd, lparam)),
    )
    fake_windll = types.SimpleNamespace(user32=fake_user32)
    monkeypatch.setattr(pc.ctypes, "windll", fake_windll, raising=False)
    monkeypatch.setattr(pc.ctypes, "WINFUNCTYPE", lambda *args: (lambda fn: fn), raising=False)

    title = pc._windows_focus_window(("Teams",))
    assert title == "Microsoft Teams"
    assert focused == [big_hwnd]
    assert shown == [(big_hwnd, pc._SW_RESTORE)]

    for name in (
        "IsWindowVisible",
        "GetWindowTextLengthW",
        "GetWindowTextW",
        "IsIconic",
        "ShowWindow",
        "SetForegroundWindow",
        "EnumWindows",
    ):
        fn = getattr(fake_user32, name)
        assert fn.argtypes is not None, f"{name}.argtypes not configured"
        assert fn.restype is not None, f"{name}.restype not configured"

    assert fake_user32.IsWindowVisible.argtypes == [wintypes.HWND]
    assert fake_user32.GetWindowTextW.argtypes == [wintypes.HWND, wintypes.LPWSTR, ctypes.c_int]
    assert fake_user32.ShowWindow.argtypes == [wintypes.HWND, ctypes.c_int]
    assert fake_user32.SetForegroundWindow.argtypes == [wintypes.HWND]
    assert fake_user32.EnumWindows.restype is wintypes.BOOL


@pytest.mark.parametrize("tool", ["kdotool", "xdotool"])
def test_focus_window_search_tool_returns_none_when_missing(
    monkeypatch: pytest.MonkeyPatch,
    tool: str,
) -> None:
    calls: list[list[str]] = []

    monkeypatch.setattr(pc.shutil, "which", lambda _name: None)
    monkeypatch.setattr(
        pc.subprocess,
        "run",
        lambda argv, **_kwargs: calls.append(argv) or subprocess.CompletedProcess(argv, 0, stdout="123\n"),
    )
    monkeypatch.setenv("XDG_SESSION_TYPE", "wayland" if tool == "kdotool" else "x11")

    assert pc._focus_window_with_search_tool(tool, ("Microsoft Teams",)) is None
    if tool == "kdotool":
        assert pc._linux_focus_window_wayland(("Microsoft Teams",)) is None
    else:
        assert pc._linux_focus_window(("Microsoft Teams",)) is None
    assert calls == []


@pytest.mark.parametrize("tool", ["kdotool", "xdotool"])
def test_linux_focus_window_search_tool_skips_blank_patterns_and_activates_first_wid(
    monkeypatch: pytest.MonkeyPatch,
    tool: str,
) -> None:
    calls: list[tuple[list[str], bool, float | None]] = []

    monkeypatch.setattr(pc.shutil, "which", lambda name: f"/usr/bin/{name}" if name == tool else None)
    monkeypatch.setenv("XDG_SESSION_TYPE", "wayland" if tool == "kdotool" else "x11")

    def fake_run(argv: list[str], shell: bool = False, timeout: float | None = None, **_kwargs):
        calls.append((argv, shell, timeout))
        if argv[1:3] == ["search", "--name"]:
            return subprocess.CompletedProcess(argv, 0, stdout="\n  101  \n202\n")
        return subprocess.CompletedProcess(argv, 0)

    monkeypatch.setattr(pc.subprocess, "run", fake_run)

    focus = pc._linux_focus_window_wayland if tool == "kdotool" else pc._linux_focus_window
    matched = focus(("", "   ", "Microsoft Teams", "Teams"))

    assert matched == "Microsoft Teams"
    assert calls == [
        ([f"/usr/bin/{tool}", "search", "--name", "Microsoft Teams"], False, pc._SUBPROCESS_TIMEOUT_SEC),
        ([f"/usr/bin/{tool}", "windowactivate", "101"], False, pc._SUBPROCESS_TIMEOUT_SEC),
    ]


@pytest.mark.parametrize("tool", ["kdotool", "xdotool"])
def test_linux_focus_window_search_tool_continues_after_errors_and_empty_stdout(
    monkeypatch: pytest.MonkeyPatch,
    tool: str,
) -> None:
    calls: list[list[str]] = []

    monkeypatch.setattr(pc.shutil, "which", lambda name: f"/usr/bin/{name}" if name == tool else None)
    monkeypatch.setenv("XDG_SESSION_TYPE", "wayland" if tool == "kdotool" else "x11")

    def fake_run(argv: list[str], shell: bool = False, **_kwargs):
        assert shell is False
        calls.append(argv)
        if argv[1:3] == ["search", "--name"]:
            pattern = argv[3]
            if pattern == "timeout_pat":
                raise subprocess.TimeoutExpired(argv, pc._SUBPROCESS_TIMEOUT_SEC)
            if pattern == "oserror_pat":
                raise OSError("exec failed")
            if pattern == "nonzero_pat":
                return subprocess.CompletedProcess(argv, 1, stdout="999\n")
            if pattern == "empty_stdout_pat":
                return subprocess.CompletedProcess(argv, 0, stdout="  \n\t\n")
            if pattern == "activate_fail_pat":
                return subprocess.CompletedProcess(argv, 0, stdout="303\n")
            if pattern == "ok_pat":
                return subprocess.CompletedProcess(argv, 0, stdout="404\n505\n")
        if argv[1] == "windowactivate":
            rc = 1 if argv[2] == "303" else 0
            return subprocess.CompletedProcess(argv, rc)
        raise AssertionError(f"Unexpected command: {argv}")

    monkeypatch.setattr(pc.subprocess, "run", fake_run)

    focus = pc._linux_focus_window_wayland if tool == "kdotool" else pc._linux_focus_window
    matched = focus(
        (
            "timeout_pat",
            "oserror_pat",
            "nonzero_pat",
            "empty_stdout_pat",
            "activate_fail_pat",
            "ok_pat",
        )
    )

    assert matched == "ok_pat"
    assert calls == [
        [f"/usr/bin/{tool}", "search", "--name", "timeout_pat"],
        [f"/usr/bin/{tool}", "search", "--name", "oserror_pat"],
        [f"/usr/bin/{tool}", "search", "--name", "nonzero_pat"],
        [f"/usr/bin/{tool}", "search", "--name", "empty_stdout_pat"],
        [f"/usr/bin/{tool}", "search", "--name", "activate_fail_pat"],
        [f"/usr/bin/{tool}", "windowactivate", "303"],
        [f"/usr/bin/{tool}", "search", "--name", "ok_pat"],
        [f"/usr/bin/{tool}", "windowactivate", "404"],
    ]

