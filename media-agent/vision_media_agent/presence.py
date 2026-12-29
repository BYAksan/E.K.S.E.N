"""Silent microphone-activity / meeting presence detector (On Air / Toplantıda)."""

from __future__ import annotations

import logging
import re
import shutil
import subprocess
import sys
from collections.abc import Callable
from dataclasses import dataclass
from typing import Any

logger = logging.getLogger(__name__)

_SUBPROCESS_TIMEOUT_SEC = 2.0

_CONSENT_STORE_PATH = (
    r"SOFTWARE\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\microphone"
)

_PRESENCE_APP_PATTERNS: tuple[tuple[str, str], ...] = (
    ("msteams", "Teams"),
    ("teams", "Teams"),
    ("zoom", "Zoom"),
    ("webex", "Webex"),
    ("skype", "Skype"),
    ("discord", "Discord"),
    ("slack", "Slack"),
    ("google meet", "Meet"),
    ("meet", "Meet"),
    ("msedge", "Edge"),
    ("chrome", "Chrome"),
    ("chromium", "Chromium"),
    ("firefox", "Firefox"),
    ("brave", "Brave"),
    ("opera", "Opera"),
    ("vivaldi", "Vivaldi"),
    ("obs", "OBS"),
    ("audacity", "Audacity"),
)

_MEETING_APPS = frozenset({
    "Teams",
    "Zoom",
    "Webex",
    "Skype",
    "Discord",
    "Slack",
    "Meet",
    "Edge",
    "Chrome",
    "Chromium",
    "Firefox",
    "Brave",
    "Opera",
    "Vivaldi",
})

_IGNORED_CAPTURE_APPS = frozenset({
    "pavucontrol",
    "pulseaudio volume control",
    "cava",
    "gnome-control-center",
    "plasma-pa",
    "kmix",
    "alsamixer",
})

_PACTL_PROP_RE = re.compile(r'^\s*(application\.name|media\.name)\s*=\s*"([^"]*)"', re.IGNORECASE)


@dataclass(frozen=True)
class PresenceState:
    """Normalized meeting / microphone presence snapshot."""

    in_meeting: bool = False
    mic_active: bool = False
    app: str = ""

    def to_protocol_dict(self) -> dict[str, Any]:
        return {
            "type": "presence",
            "in_meeting": self.in_meeting,
            "mic_active": self.mic_active,
            "app": self.app,
        }


def normalize_presence_app(raw: str | None) -> str:
    """Map raw AUMID / executable path / stream name into a concise app label."""
    if not raw or not isinstance(raw, str):
        return ""
    cleaned = raw.strip()
    if not cleaned:
        return ""
    # Windows NonPackaged registry keys encode paths using '#' instead of '\'.
    normalized_path = cleaned.replace("#", "\\")
    lower = normalized_path.lower()
    for pattern, label in _PRESENCE_APP_PATTERNS:
        if pattern in lower:
            return label
    tail = re.split(r"[\\/!]", normalized_path)[-1].strip()
    if tail.lower().endswith(".exe"):
        tail = tail[:-4]
    if "_" in tail and len(tail) > 20:
        tail = tail.split("_", 1)[0]
    return tail.strip()


def _is_meeting_app(app_label: str) -> bool:
    return app_label in _MEETING_APPS


def _scan_consent_subkey(winreg_mod: Any, base_key: Any, subkey_name: str, active: list[tuple[int, str]]) -> None:
    try:
        sub = winreg_mod.OpenKey(base_key, subkey_name, 0, winreg_mod.KEY_READ)
    except OSError:
        return
    try:
        stop_val, _ = winreg_mod.QueryValueEx(sub, "LastUsedTimeStop")
        start_val, _ = winreg_mod.QueryValueEx(sub, "LastUsedTimeStart")
        if int(stop_val) == 0 and int(start_val) > 0:
            active.append((int(start_val), normalize_presence_app(subkey_name)))
    except (OSError, ValueError, TypeError):
        pass
    finally:
        winreg_mod.CloseKey(sub)


def detect_windows_presence() -> PresenceState:
    """Read-only Windows microphone ConsentStore registry check (``LastUsedTimeStop == 0``)."""
    try:
        import winreg  # type: ignore[import-not-found]
    except ImportError:
        return PresenceState()

    active: list[tuple[int, str]] = []
    try:
        root = winreg.OpenKey(winreg.HKEY_CURRENT_USER, _CONSENT_STORE_PATH, 0, winreg.KEY_READ)
    except OSError:
        return PresenceState()

    try:
        idx = 0
        while True:
            try:
                name = winreg.EnumKey(root, idx)
            except OSError:
                break
            idx += 1
            if name.lower() == "nonpackaged":
                try:
                    np_key = winreg.OpenKey(root, name, 0, winreg.KEY_READ)
                except OSError:
                    continue
                try:
                    np_idx = 0
                    while True:
                        try:
                            np_name = winreg.EnumKey(np_key, np_idx)
                        except OSError:
                            break
                        np_idx += 1
                        _scan_consent_subkey(winreg, np_key, np_name, active)
                finally:
                    winreg.CloseKey(np_key)
            else:
                _scan_consent_subkey(winreg, root, name, active)
    finally:
        winreg.CloseKey(root)

    if not active:
        return PresenceState()
    active.sort(key=lambda item: item[0], reverse=True)
    app_label = active[0][1]
    return PresenceState(
        in_meeting=_is_meeting_app(app_label),
        mic_active=True,
        app=app_label,
    )


def parse_pactl_source_outputs(output: str | None) -> PresenceState:
    """Parse ``pactl list source-outputs`` text into a ``PresenceState``."""
    if not output or not isinstance(output, str):
        return PresenceState()

    blocks = re.split(r"(?m)^Source Output #\d+", output)
    candidates: list[str] = []
    for block in blocks[1:]:
        app_name = ""
        media_name = ""
        for line in block.splitlines():
            match = _PACTL_PROP_RE.match(line)
            if not match:
                continue
            key, value = match.group(1).lower(), match.group(2).strip()
            if key == "application.name" and value:
                app_name = value
            elif key == "media.name" and value:
                media_name = value
        raw_name = app_name or media_name
        if not raw_name:
            continue
        if raw_name.lower() in _IGNORED_CAPTURE_APPS or "peak detect" in media_name.lower():
            continue
        candidates.append(normalize_presence_app(raw_name))

    if not candidates:
        return PresenceState()
    # Prefer a recognized meeting app if multiple capture streams are open.
    chosen = next((c for c in candidates if _is_meeting_app(c)), candidates[0])
    return PresenceState(
        in_meeting=_is_meeting_app(chosen),
        mic_active=True,
        app=chosen,
    )


def parse_wpctl_status_capture(output: str | None) -> PresenceState:
    """Fallback parser for ``wpctl status`` Streams section detecting active mic capture."""
    if not output or not isinstance(output, str):
        return PresenceState()

    in_audio = False
    in_streams = False
    candidates: list[str] = []
    current_app = ""

    for line in output.splitlines():
        stripped = line.strip()
        if not stripped:
            continue
        if stripped.startswith("Audio"):
            in_audio = True
            in_streams = False
            continue
        if stripped.startswith("Video") or stripped.startswith("Settings"):
            in_audio = False
            in_streams = False
            continue
        if not in_audio:
            continue
        if "Streams:" in stripped:
            in_streams = True
            continue
        if not in_streams:
            continue

        # Stream header line looks like: "│      78. Google Chrome"
        header = re.sub(r"^[│├└─\s]+", "", line)
        lower_header = header.lower()
        # Active capture line typically contains "input_" and "[active]" (must check before header regex!)
        if "input_" in lower_header and "[active]" in lower_header and current_app:
            if current_app.lower() not in _IGNORED_CAPTURE_APPS:
                candidates.append(normalize_presence_app(current_app))
            continue
        if any(tok in lower_header for tok in ("output_", "monitor_", "input_")):
            continue
        m = re.match(r"^\d+\.\s+(.+)$", header)
        if m:
            current_app = m.group(1).strip()

    if not candidates:
        return PresenceState()
    chosen = next((c for c in candidates if _is_meeting_app(c)), candidates[0])
    return PresenceState(
        in_meeting=_is_meeting_app(chosen),
        mic_active=True,
        app=chosen,
    )


def detect_linux_presence() -> PresenceState:
    """Query Linux audio stack (``pactl`` then ``wpctl``) for active mic capture."""
    pactl = shutil.which("pactl")
    if pactl:
        try:
            res = subprocess.run(
                [pactl, "list", "source-outputs"],
                shell=False,
                capture_output=True,
                text=True,
                timeout=_SUBPROCESS_TIMEOUT_SEC,
                check=False,
            )
            if res.returncode == 0:
                return parse_pactl_source_outputs(res.stdout)
        except (OSError, subprocess.SubprocessError) as exc:
            logger.debug("pactl list source-outputs failed: %s", exc)

    wpctl = shutil.which("wpctl")
    if wpctl:
        try:
            res = subprocess.run(
                [wpctl, "status"],
                shell=False,
                capture_output=True,
                text=True,
                timeout=_SUBPROCESS_TIMEOUT_SEC,
                check=False,
            )
            if res.returncode == 0:
                return parse_wpctl_status_capture(res.stdout)
        except (OSError, subprocess.SubprocessError) as exc:
            logger.debug("wpctl status failed: %s", exc)

    return PresenceState()


class PresenceReader:
    """Delta-emitting reader for silent meeting / microphone presence."""

    def __init__(
        self,
        platform: str | None = None,
        detect_fn: Callable[[], PresenceState] | None = None,
    ) -> None:
        plat = (sys.platform if platform is None else platform).lower()
        self._platform = plat
        self._detect_fn = detect_fn
        self._last_state: PresenceState | None = None

    def read_state(self) -> PresenceState:
        """Return current presence state safely (never raises)."""
        try:
            if self._detect_fn is not None:
                return self._detect_fn()
            if self._platform.startswith("win"):
                return detect_windows_presence()
            if self._platform.startswith("linux"):
                return detect_linux_presence()
        except Exception as exc:
            logger.debug("PresenceReader detect failed safely: %s", exc)
        return PresenceState()

    def reset(self) -> None:
        """Reset delta tracking so the next poll emits an initial snapshot."""
        self._last_state = None

    def poll_if_changed(self, force: bool = False) -> dict[str, Any] | None:
        """Return a ``presence`` frame only when changed (or ``force=True``)."""
        state = self.read_state()
        if not force and self._last_state == state:
            return None
        self._last_state = state
        return state.to_protocol_dict()
