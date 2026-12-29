"""Allowlisted PC actions the tablet may trigger: volume keys and focusing Teams/Mail.

The tablet never sends a command line, only an action name or a ``button_id``.
"""

from __future__ import annotations

import asyncio
import ctypes
from ctypes import wintypes
import json
import logging
import os
import shutil
import subprocess
import sys
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from typing import Any

logger = logging.getLogger(__name__)

_VK_VOLUME_MUTE = 0xAD
_VK_VOLUME_DOWN = 0xAE
_VK_VOLUME_UP = 0xAF
_KEYEVENTF_KEYUP = 0x0002
_SW_SHOW = 5
_SW_RESTORE = 9

_SUBPROCESS_TIMEOUT_SEC = 3.0

@dataclass(frozen=True)
class FocusTarget:
    """A window that a work notification may bring to the front."""

    label: str
    window_match: tuple[str, ...]
    launch: tuple[str, ...]

# Work notifications are only read on Windows, so these are the only targets.
WINDOWS_FOCUS_TARGETS: dict[str, FocusTarget] = {
    "focus_teams": FocusTarget("Teams", ("Microsoft Teams", "Teams"), ("explorer.exe", "ms-teams:")),
    "focus_mail": FocusTarget("Mail", ("Outlook", "Mail"), ("outlook.exe",)),
}

def current_os_name(platform: str | None = None) -> str:
    """Return normalized OS label (``windows``, ``linux``, or platform fallback)."""
    plat = (sys.platform if platform is None else platform).lower()
    if plat.startswith("win"):
        return "windows"
    if plat.startswith("linux"):
        return "linux"
    return plat or "unknown"

def _configure_user32_keybd(user32: Any) -> None:
    user32.keybd_event.argtypes = [
        wintypes.BYTE,
        wintypes.BYTE,
        wintypes.DWORD,
        ctypes.c_size_t,
    ]
    user32.keybd_event.restype = None

def _configure_user32_windows(user32: Any, enum_proc_type: Any) -> None:
    user32.IsWindowVisible.argtypes = [wintypes.HWND]
    user32.IsWindowVisible.restype = wintypes.BOOL
    user32.GetWindowTextLengthW.argtypes = [wintypes.HWND]
    user32.GetWindowTextLengthW.restype = ctypes.c_int
    user32.GetWindowTextW.argtypes = [wintypes.HWND, wintypes.LPWSTR, ctypes.c_int]
    user32.GetWindowTextW.restype = ctypes.c_int
    user32.IsIconic.argtypes = [wintypes.HWND]
    user32.IsIconic.restype = wintypes.BOOL
    user32.ShowWindow.argtypes = [wintypes.HWND, ctypes.c_int]
    user32.ShowWindow.restype = wintypes.BOOL
    user32.SetForegroundWindow.argtypes = [wintypes.HWND]
    user32.SetForegroundWindow.restype = wintypes.BOOL
    user32.EnumWindows.argtypes = [enum_proc_type, wintypes.LPARAM]
    user32.EnumWindows.restype = wintypes.BOOL

def _windows_send_vk_tap(vk_code: int) -> bool:
    user32 = ctypes.windll.user32  # type: ignore[attr-defined]
    _configure_user32_keybd(user32)
    user32.keybd_event(vk_code, 0, 0, 0)
    user32.keybd_event(vk_code, 0, _KEYEVENTF_KEYUP, 0)
    return True

def _windows_focus_window(patterns: tuple[str, ...]) -> str | None:
    if not patterns:
        return None
    lowered = tuple(p.lower() for p in patterns if p.strip())
    if not lowered:
        return None

    user32 = ctypes.windll.user32  # type: ignore[attr-defined]
    matched: list[tuple[int, str]] = []

    enum_proc_type = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)  # type: ignore[attr-defined]
    _configure_user32_windows(user32, enum_proc_type)

    def _callback(hwnd: int, _lparam: int) -> bool:
        try:
            if not user32.IsWindowVisible(hwnd):
                return True
            length = user32.GetWindowTextLengthW(hwnd)
            if length <= 0:
                return True
            buf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, buf, length + 1)
            title = buf.value.strip()
            if not title:
                return True
            lower_title = title.lower()
            if any(pat in lower_title for pat in lowered):
                matched.append((hwnd, title))
                return False
        except Exception:
            return True
        return True

    user32.EnumWindows(enum_proc_type(_callback), 0)
    if not matched:
        return None

    hwnd, title = matched[0]
    if user32.IsIconic(hwnd):
        user32.ShowWindow(hwnd, _SW_RESTORE)
    else:
        user32.ShowWindow(hwnd, _SW_SHOW)
    user32.SetForegroundWindow(hwnd)
    return title

def _run_safe_command(argv: list[str]) -> bool:
    try:
        completed = subprocess.run(
            argv,
            shell=False,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            timeout=_SUBPROCESS_TIMEOUT_SEC,
            check=False,
        )
        return completed.returncode == 0
    except (OSError, subprocess.SubprocessError) as exc:
        logger.debug("Command %r failed: %s", argv, exc)
        return False

def _launch_safe_argv(argv: tuple[str, ...]) -> tuple[bool, str]:
    if not argv:
        return False, "Başlatılacak uygulama tanımlı değil"
    exe = argv[0]
    resolved = shutil.which(exe) if not os.path.isabs(exe) else (exe if Path(exe).exists() else None)
    cmd = [resolved or exe, *argv[1:]]
    if resolved is None and not os.path.isabs(exe):
        return False, f"Uygulama bulunamadı: {exe}"
    try:
        subprocess.Popen(
            cmd,
            shell=False,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=(os.name == "posix"),
        )
        return True, f"Başlatıldı: {exe}"
    except OSError as exc:
        logger.warning("Failed launching %r: %s", cmd, exc)
        return False, f"Başlatılamadı: {exe}"

def _is_wayland_session() -> bool:
    return os.environ.get("XDG_SESSION_TYPE", "").strip().lower() == "wayland"

def _is_process_running(launch_argv: tuple[str, ...], window_match: tuple[str, ...] = ()) -> bool:
    """Return True if a Linux process matching ``launch_argv[0]`` appears active in ``/proc``."""
    candidates: list[str] = []
    if launch_argv:
        exe = Path(launch_argv[0]).name.lower()
        if exe and exe not in ("xdg-open", "x-terminal-emulator", "sh", "bash", "env"):
            candidates.append(exe)
    if not candidates:
        return False
    proc_root = Path("/proc")
    if not proc_root.is_dir():
        return False
    my_pid = str(os.getpid())
    try:
        for entry in proc_root.iterdir():
            if not entry.name.isdigit() or entry.name == my_pid:
                continue
            try:
                comm = (entry / "comm").read_text(encoding="utf-8", errors="ignore").strip().lower()
                if any(cand == comm or (len(cand) >= 4 and cand in comm) for cand in candidates):
                    return True
            except OSError:
                continue
    except OSError:
        return False
    return False

def _linux_focus_window_wayland(patterns: tuple[str, ...]) -> str | None:
    lowered = tuple(p.lower() for p in patterns if p.strip())
    if not lowered:
        return None

    swaymsg = shutil.which("swaymsg")
    if swaymsg:
        for pattern in patterns:
            if not pattern.strip():
                continue
            if _run_safe_command([swaymsg, f'[title="{pattern}"]', "focus"]):
                return pattern

    hyprctl = shutil.which("hyprctl")
    if hyprctl:
        try:
            res = subprocess.run(
                [hyprctl, "clients", "-j"],
                shell=False,
                capture_output=True,
                text=True,
                timeout=_SUBPROCESS_TIMEOUT_SEC,
                check=False,
            )
            if res.returncode == 0:
                clients = json.loads(res.stdout)
                if isinstance(clients, list):
                    for client in clients:
                        if not isinstance(client, dict):
                            continue
                        title = str(client.get("title") or "")
                        win_class = str(client.get("class") or "")
                        addr = str(client.get("address") or "").strip()
                        haystack = f"{title} {win_class}".lower()
                        if addr and any(pat in haystack for pat in lowered):
                            if _run_safe_command([hyprctl, "dispatch", "focuswindow", f"address:{addr}"]):
                                return title or win_class
        except (OSError, subprocess.SubprocessError, ValueError):
            pass

    kdotool = shutil.which("kdotool")
    if kdotool:
        for pattern in patterns:
            if not pattern.strip():
                continue
            try:
                res = subprocess.run(
                    [kdotool, "search", "--name", pattern],
                    shell=False,
                    capture_output=True,
                    text=True,
                    timeout=_SUBPROCESS_TIMEOUT_SEC,
                    check=False,
                )
                if res.returncode == 0:
                    wids = [line.strip() for line in res.stdout.splitlines() if line.strip()]
                    if wids and _run_safe_command([kdotool, "windowactivate", wids[0]]):
                        return pattern
            except (OSError, subprocess.SubprocessError):
                pass

    return None

def _linux_focus_window(patterns: tuple[str, ...]) -> str | None:
    if not patterns:
        return None
    lowered = tuple(p.lower() for p in patterns if p.strip())
    if not lowered:
        return None

    if _is_wayland_session():
        wayland_hit = _linux_focus_window_wayland(patterns)
        if wayland_hit:
            return wayland_hit

    wmctrl = shutil.which("wmctrl")
    if wmctrl:
        try:
            res = subprocess.run(
                [wmctrl, "-l"],
                shell=False,
                capture_output=True,
                text=True,
                timeout=_SUBPROCESS_TIMEOUT_SEC,
                check=False,
            )
            if res.returncode == 0:
                for line in res.stdout.splitlines():
                    parts = line.split(None, 3)
                    if len(parts) < 4:
                        continue
                    wid, title = parts[0], parts[3]
                    if any(pat in title.lower() for pat in lowered):
                        if _run_safe_command([wmctrl, "-ia", wid]):
                            return title
        except (OSError, subprocess.SubprocessError):
            pass

    xdotool = shutil.which("xdotool")
    if xdotool:
        for pattern in patterns:
            if not pattern.strip():
                continue
            try:
                res = subprocess.run(
                    [xdotool, "search", "--name", pattern],
                    shell=False,
                    capture_output=True,
                    text=True,
                    timeout=_SUBPROCESS_TIMEOUT_SEC,
                    check=False,
                )
                if res.returncode == 0:
                    wids = [line.strip() for line in res.stdout.splitlines() if line.strip()]
                    if wids and _run_safe_command([xdotool, "windowactivate", wids[0]]):
                        return pattern
            except (OSError, subprocess.SubprocessError):
                pass
    return None

def execute_system_action(action: str, platform: str | None = None) -> tuple[bool, str]:
    """Execute a safe allowlisted volume action (``volume_up/down/mute``)."""
    os_name = current_os_name(platform)
    if os_name == "windows":
        keys = {
            "volume_up": (_VK_VOLUME_UP, "Ses artırıldı"),
            "volume_down": (_VK_VOLUME_DOWN, "Ses azaltıldı"),
            "volume_mute": (_VK_VOLUME_MUTE, "Ses susturma değiştirildi"),
        }
        if action not in keys:
            return False, f"Desteklenmeyen sistem aksiyonu: {action}"
        try:
            _windows_send_vk_tap(keys[action][0])
            return True, keys[action][1]
        except Exception as exc:
            logger.warning("Windows audio action %r failed: %s", action, exc)
            return False, f"Ses komutu başarısız: {action}"

    if os_name == "linux":
        wpctl = shutil.which("wpctl")
        pactl = shutil.which("pactl")
        commands: dict[str, list[list[str]]] = {
            "volume_up": [
                *([[wpctl, "set-volume", "-l", "1.5", "@DEFAULT_AUDIO_SINK@", "5%+"]] if wpctl else []),
                *([[pactl, "set-sink-volume", "@DEFAULT_SINK@", "+5%"]] if pactl else []),
            ],
            "volume_down": [
                *([[wpctl, "set-volume", "@DEFAULT_AUDIO_SINK@", "5%-"]] if wpctl else []),
                *([[pactl, "set-sink-volume", "@DEFAULT_SINK@", "-5%"]] if pactl else []),
            ],
            "volume_mute": [
                *([[wpctl, "set-mute", "@DEFAULT_AUDIO_SINK@", "toggle"]] if wpctl else []),
                *([[pactl, "set-sink-mute", "@DEFAULT_SINK@", "toggle"]] if pactl else []),
            ],
        }
        labels = {
            "volume_up": "Ses artırıldı",
            "volume_down": "Ses azaltıldı",
            "volume_mute": "Ses susturma değiştirildi",
        }
        candidates = commands.get(action)
        if candidates is None:
            return False, f"Desteklenmeyen sistem aksiyonu: {action}"
        for argv in candidates:
            if _run_safe_command(argv):
                return True, labels[action]
        return False, f"Ses aracı bulunamadı veya komut başarısız: {action}"

    return False, f"Desteklenmeyen platform: {os_name}"

def focus_work_app(
    button_id: str,
    platform: str | None = None,
    focus_fn: Callable[[tuple[str, ...]], str | None] | None = None,
    launch_fn: Callable[[tuple[str, ...]], tuple[bool, str]] | None = None,
) -> tuple[bool, str]:
    """Bring Teams/Mail to the front (or start it), strictly by ``button_id``."""
    os_name = current_os_name(platform)
    clean_id = button_id.strip() if isinstance(button_id, str) else ""
    target = WINDOWS_FOCUS_TARGETS.get(clean_id)
    if target is None:
        return False, f"Bilinmeyen buton: {clean_id or '(boş)'}"

    try:
        focus = focus_fn or (_windows_focus_window if os_name == "windows" else _linux_focus_window)
        if focus(target.window_match):
            return True, f"{target.label} öne getirildi"
        if os_name == "linux" and _is_process_running(target.launch, target.window_match):
            return False, f"{target.label} zaten çalışıyor (odaklama aracı bulunamadı)"
        ok, msg = (launch_fn or _launch_safe_argv)(target.launch)
        return ok, f"{target.label} başlatıldı" if ok else msg
    except Exception as exc:
        logger.warning("Focus action %r failed: %s", clean_id, exc)
        return False, f"Aksiyon hatası: {target.label}"

async def async_focus_work_app(button_id: str) -> tuple[bool, str]:
    """Run :func:`focus_work_app` off the asyncio event loop."""
    return await asyncio.to_thread(focus_work_app, button_id)
