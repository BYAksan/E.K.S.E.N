"""Persistent OS-appropriate configuration for Vision Media Agent."""

from __future__ import annotations

import json
import logging
import os
import socket
import sys
import tempfile
import uuid
from dataclasses import dataclass
from pathlib import Path
from typing import Any

logger = logging.getLogger(__name__)

APP_DIR_NAME = "vision-media-agent"
CONFIG_FILE_NAME = "config.json"
DEFAULT_PORT = 8765


def default_device_name() -> str:
    """Return a non-empty default display name for this PC."""
    try:
        hostname = socket.gethostname().strip()
    except OSError:
        hostname = ""
    return hostname or "PC"


def default_config_path(platform: str | None = None) -> Path:
    """Return the OS-appropriate config.json path.

    - Windows (``win32``): ``%APPDATA%\\vision-media-agent\\config.json``
    - Linux / POSIX: ``~/.config/vision-media-agent/config.json``
    """
    plat = (sys.platform if platform is None else platform).lower()
    if plat.startswith("win"):
        appdata = os.environ.get("APPDATA", "").strip()
        base = Path(appdata) if appdata else (Path.home() / "AppData" / "Roaming")
        return base / APP_DIR_NAME / CONFIG_FILE_NAME
    return Path.home() / ".config" / APP_DIR_NAME / CONFIG_FILE_NAME


@dataclass
class AgentConfig:
    """Persistent pairing and connection settings."""

    device_id: str
    device_name: str
    token: str | None = None
    last_host: str | None = None
    port: int = DEFAULT_PORT

    @classmethod
    def create_default(cls) -> AgentConfig:
        return cls(
            device_id=str(uuid.uuid4()),
            device_name=default_device_name(),
            token=None,
            last_host=None,
            port=DEFAULT_PORT,
        )

    def to_dict(self) -> dict[str, Any]:
        return {
            "device_id": self.device_id,
            "device_name": self.device_name,
            "token": self.token,
            "last_host": self.last_host,
            "port": self.port,
        }


def _clean_optional_str(value: Any) -> str | None:
    if isinstance(value, str):
        stripped = value.strip()
        return stripped or None
    return None


def _clean_port(value: Any) -> int:
    if isinstance(value, int) and not isinstance(value, bool) and 1 <= value <= 65535:
        return value
    if value is not None:
        logger.warning("Invalid port %r in config; falling back to %d", value, DEFAULT_PORT)
    return DEFAULT_PORT


def load_config(path: Path | None = None) -> AgentConfig:
    """Load config.json safely, falling back gracefully on missing or corrupt data."""
    target = default_config_path() if path is None else path
    if not target.exists():
        return AgentConfig.create_default()

    try:
        raw_text = target.read_text(encoding="utf-8")
        data = json.loads(raw_text)
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        logger.warning("Failed to read config %s (%s); using defaults", target, exc)
        return AgentConfig.create_default()

    if not isinstance(data, dict):
        logger.warning("Config %s root is not a JSON object; using defaults", target)
        return AgentConfig.create_default()

    raw_device_id = data.get("device_id")
    if isinstance(raw_device_id, str) and raw_device_id.strip():
        device_id = raw_device_id.strip()
    else:
        logger.warning("Missing/invalid device_id in %s; generating a new UUID4", target)
        device_id = str(uuid.uuid4())

    raw_device_name = data.get("device_name")
    if isinstance(raw_device_name, str) and raw_device_name.strip():
        device_name = raw_device_name.strip()
    else:
        device_name = default_device_name()

    return AgentConfig(
        device_id=device_id,
        device_name=device_name,
        token=_clean_optional_str(data.get("token")),
        last_host=_clean_optional_str(data.get("last_host")),
        port=_clean_port(data.get("port")),
    )


def save_config(config: AgentConfig, path: Path | None = None) -> Path:
    """Atomically write config.json with 0o600 permissions on POSIX."""
    target = default_config_path() if path is None else path
    target.parent.mkdir(parents=True, exist_ok=True)

    payload = json.dumps(config.to_dict(), indent=2, ensure_ascii=False) + "\n"
    fd, tmp_name = tempfile.mkstemp(
        prefix=f".{target.name}.",
        suffix=".tmp",
        dir=str(target.parent),
    )
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(payload)
            handle.flush()
            os.fsync(handle.fileno())
        if os.name == "posix":
            os.chmod(tmp_path, 0o600)
        os.replace(tmp_path, target)
    except Exception:
        try:
            tmp_path.unlink(missing_ok=True)
        except OSError:
            pass
        raise
    return target
