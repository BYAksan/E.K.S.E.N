"""Platform backend factory (Windows SMTC and Linux MPRIS2 only)."""

from __future__ import annotations

import sys

from .base import MediaBackend


class UnsupportedPlatformError(RuntimeError):
    """Raised when running on an unsupported OS (e.g., macOS / darwin)."""


def create_backend(platform: str | None = None) -> MediaBackend:
    """Create the OS-specific MediaBackend using lazy platform imports."""
    plat = (sys.platform if platform is None else platform).lower()
    if plat.startswith("win32"):
        from .windows_smtc import WindowsSmtcBackend

        return WindowsSmtcBackend()
    if plat.startswith("linux"):
        from .linux_mpris import LinuxMprisBackend

        return LinuxMprisBackend()
    raise UnsupportedPlatformError(
        f"Unsupported platform '{plat}': only Windows (win32) and Linux (linux) are supported."
    )
