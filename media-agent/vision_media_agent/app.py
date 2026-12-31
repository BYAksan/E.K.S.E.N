"""Double-click entry point (Linux): connect to the tablet and keep the agent running.

The saved pairing is tried first. Only when the tablet rejects it (another PC took
over) is a new PIN asked, so the tablet's one-time PIN itself is never stored.
"""

from __future__ import annotations

import asyncio
import os
import shutil
import subprocess
import sys
from pathlib import Path

from vision_media_agent.client import (
    PairingError,
    ProtocolError,
    ServerAuthError,
    UnauthorizedError,
    decode_ndjson_line,
    encode_ndjson_line,
    pair_once,
    verify_server_identity,
)
from vision_media_agent.config import AgentConfig, load_config, save_config
from vision_media_agent.discovery import discover_via_mdns

TITLE = "E.K.S.E.N tablet"
SERVICE = "vision-media-agent.service"


def _has_display() -> bool:
    return bool(os.environ.get("DISPLAY") or os.environ.get("WAYLAND_DISPLAY"))


def ask(text: str, default: str = "") -> str | None:
    """Pop-up question, or a terminal prompt without a desktop. None means cancelled."""
    if _has_display() and shutil.which("zenity"):
        done = subprocess.run(
            ["zenity", "--entry", f"--title={TITLE}", f"--text={text}", f"--entry-text={default}", "--width=360"],
            capture_output=True,
            text=True,
        )
        return done.stdout.strip() if done.returncode == 0 else None
    try:
        return input(f"{text} ").strip() or default or None
    except (EOFError, KeyboardInterrupt):
        return None


def say(text: str) -> None:
    print(text)
    if _has_display() and shutil.which("notify-send"):
        subprocess.run(["notify-send", TITLE, text], check=False)


async def check_pairing(
    host: str,
    port: int,
    config: AgentConfig,
    wait: float = 2.0,
    *,
    verify_server: bool = False,
) -> str:
    """Return ``ok``, ``monitor``, ``unauthorized`` or ``unreachable`` for the saved token."""
    try:
        reader, writer = await asyncio.wait_for(asyncio.open_connection(host, port), timeout=5.0)
    except (OSError, asyncio.TimeoutError):
        return "unreachable"
    try:
        if verify_server:
            await verify_server_identity(reader, writer, config, timeout=max(wait, 2.0))
        writer.write(encode_ndjson_line({
            "type": "auth",
            "device_id": config.device_id,
            "device_name": config.device_name,
            "token": config.token,
        }))
        await writer.drain()
        try:
            line = await asyncio.wait_for(reader.readline(), timeout=wait)
        except asyncio.TimeoutError:
            return "ok"  # the tablet stays silent on success
        if not line:
            # A rejected token gets an error line first; a bare close means another
            # connection with our own id (the running agent) took the session over.
            return "ok"
        msg = decode_ndjson_line(line)
        if msg.get("type") == "role" and msg.get("role") == "monitor":
            return "monitor"
        return "unauthorized" if msg.get("type") == "error" else "ok"
    except UnauthorizedError:
        return "unauthorized"
    except (OSError, ProtocolError, ServerAuthError):
        return "unreachable"
    finally:
        writer.close()


async def connect(config: AgentConfig, config_path: Path | None = None) -> bool:
    """Make ``config`` hold a pairing the tablet accepts, asking the user when needed."""
    tried_mdns = False
    while True:
        if config.last_host:
            state = (
                await check_pairing(config.last_host, config.port, config)
                if config.token
                else "unauthorized"
            )
        else:
            state = "unreachable"

        if state == "unreachable" and not tried_mdns:
            tried_mdns = True
            found = await discover_via_mdns()
            if found and found != (config.last_host, config.port):
                if config.token:
                    mdns_state = await check_pairing(
                        found[0],
                        found[1],
                        config,
                        verify_server=True,
                    )
                    if mdns_state in ("ok", "monitor"):
                        config.last_host, config.port = found
                        state = mdns_state
                else:
                    config.last_host, config.port = found
                    state = "unauthorized"
        if state == "monitor":
            pin = ask(
                "Bu bilgisayar şu an yalnızca izleniyor. Medya kontrolünü almak için tabletteki "
                "PIN'i yazın, istemiyorsanız pencereyi kapatın:"
            )
            if pin:
                try:
                    await pair_once(config.last_host, config.port, config, pin, config_path=config_path)
                    return True
                except (PairingError, OSError, asyncio.TimeoutError):
                    say("PIN olmadı. Bilgisayar izlenmeye devam ediyor.")
        if state in ("ok", "monitor"):
            save_config(config, config_path)
            return True
        if state == "unreachable":
            answer = ask("Tablete ulaşılamadı. Ekranda yazan adresi girin:", config.last_host or "")
            if not answer:
                return False
            host, _, port = answer.removeprefix("http://").strip("/").partition(":")
            config.last_host = host
            config.port = int(port) if port.isdigit() else config.port
            continue
        note = "Tabletin ekranındaki 6 haneli PIN'i yazın:"
        while True:
            pin = ask(note)
            if not pin:
                return False
            try:
                await pair_once(config.last_host, config.port, config, pin, config_path=config_path)
                return True
            except (PairingError, OSError, asyncio.TimeoutError):
                note = "PIN olmadı. Tabletteki güncel PIN'i yazın:"


def _systemctl(*args: str) -> bool:
    try:
        return subprocess.run(["systemctl", "--user", *args], check=False).returncode == 0
    except OSError:
        return False


def _quote(value: str) -> str:
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("%", "%%") + '"'


def install(root: Path, home: Path) -> None:
    """Write the background service and the double-click launchers."""
    unit = home / ".config/systemd/user" / SERVICE
    unit.parent.mkdir(parents=True, exist_ok=True)
    unit.write_text(
        "[Unit]\nDescription=E.K.S.E.N tablet medya ajani\n"
        f"[Service]\nEnvironment={_quote(f'PYTHONPATH={root}')}\n"
        f"ExecStart={_quote(sys.executable)} -m vision_media_agent.cli run\n"
        "Restart=always\nRestartSec=5\nTimeoutStopSec=5\n"
        "[Install]\nWantedBy=default.target\n",
        encoding="utf-8",
    )
    terminal = "false" if shutil.which("zenity") else "true"
    entry = (
        "[Desktop Entry]\nType=Application\n"
        f"Name={TITLE}\nComment=Bu bilgisayarı tablete bağlar\n"
        f'Exec=env "PYTHONPATH={root}" "{sys.executable}" -m vision_media_agent.app\n'
        f"Icon=video-display\nTerminal={terminal}\n"
    )
    targets = [home / ".local/share/applications"]
    desktop = next((d for d in (home / "Masaüstü", home / "Desktop") if d.is_dir()), None)
    if desktop:
        targets.append(desktop)
    for folder in targets:
        folder.mkdir(parents=True, exist_ok=True)
        launcher = folder / "vision-tablet.desktop"
        launcher.write_text(entry, encoding="utf-8")
        launcher.chmod(0o755)


def main() -> int:
    root = Path(__file__).resolve().parents[1]
    config = load_config()
    say("Bağlanıyor…")
    _systemctl("stop", SERVICE)  # the check below would otherwise fight the running agent
    connected = asyncio.run(connect(config))
    if not connected:
        _systemctl("start", SERVICE)
        say("Bağlantı kurulmadı.")
        return 1
    install(root, Path.home())
    _systemctl("daemon-reload")
    if not (_systemctl("enable", SERVICE) and _systemctl("restart", SERVICE)):
        say("Arka plan servisi başlatılamadı.")
        return 1
    say("Tablete bağlandı.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
