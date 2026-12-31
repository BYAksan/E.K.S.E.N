"""Headless CLI entrypoint for E.K.S.E.N Media Agent (``pair`` and ``run``)."""

from __future__ import annotations

import argparse
import asyncio
import logging
import re
import signal
import sys
from pathlib import Path

from .backends.factory import UnsupportedPlatformError, create_backend
from .client import (
    DEFAULT_POLL_INTERVAL_SEC,
    AuthNotConfiguredError,
    PairingError,
    pair_once,
    run_forever,
)
from .config import load_config
from .discovery import DiscoveryError, resolve_tablet_endpoint
from .presence import PresenceReader
from .work_notifications import WorkNotificationReader

logger = logging.getLogger(__name__)
_PIN_RE = re.compile(r"^\d{6}$")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="vision-media-agent",
        description="Headless PC media controller daemon for E.K.S.E.N Android Kiosk.",
    )
    subparsers = parser.add_subparsers(dest="command", required=True)

    pair_parser = subparsers.add_parser(
        "pair",
        help="Pair this PC with the E.K.S.E.N tablet using a 6-digit PIN.",
    )
    pair_parser.add_argument(
        "--pin",
        required=True,
        help="6-digit pairing PIN displayed on the tablet Medya tab.",
    )
    pair_parser.add_argument(
        "--host",
        default=None,
        help="Optional tablet IP address (or host:port) to bypass mDNS.",
    )
    pair_parser.add_argument(
        "--name",
        default=None,
        help="Optional display name for this PC (defaults to hostname).",
    )
    pair_parser.add_argument(
        "--config",
        type=Path,
        default=None,
        help="Optional path to config.json.",
    )

    run_parser = subparsers.add_parser(
        "run",
        help="Run the headless background media agent daemon.",
    )
    run_parser.add_argument(
        "--host",
        default=None,
        help="Optional tablet IP address (or host:port) to bypass mDNS.",
    )
    run_parser.add_argument(
        "--config",
        type=Path,
        default=None,
        help="Optional path to config.json.",
    )
    run_parser.add_argument(
        "--poll-interval",
        type=float,
        default=DEFAULT_POLL_INTERVAL_SEC,
        help="Media polling interval in seconds (default: 0.5).",
    )
    return parser


async def _run_daemon_async(
    config_path: Path | None,
    host_override: str | None,
    poll_interval: float,
) -> int:
    config = load_config(config_path)
    if not config.token or not config.token.strip():
        print(
            "Error: Agent is not paired yet. Run: vision-media-agent pair --pin <6_DIGIT>",
            file=sys.stderr,
        )
        return 1

    try:
        backend = create_backend()
    except UnsupportedPlatformError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1

    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()
    daemon_task = asyncio.current_task()

    def _request_stop() -> None:
        # The event alone is only seen between sessions; a live session must be cancelled.
        stop_event.set()
        if daemon_task is not None:
            daemon_task.cancel()

    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, _request_stop)
        except (NotImplementedError, RuntimeError):
            pass

    notification_reader = WorkNotificationReader()
    presence_reader = PresenceReader()
    try:
        await run_forever(
            config=config,
            backend=backend,
            host_override=host_override,
            config_path=config_path,
            poll_interval=max(0.1, poll_interval),
            stop_event=stop_event,
            notification_reader=notification_reader,
            presence_reader=presence_reader,
        )
    except AuthNotConfiguredError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1
    except asyncio.CancelledError:
        if not stop_event.is_set():
            raise
    finally:
        await backend.close()
    return 0


async def _run_pair_async(
    pin: str,
    host_override: str | None,
    name_override: str | None,
    config_path: Path | None,
) -> int:
    clean_pin = pin.strip()
    if not _PIN_RE.fullmatch(clean_pin):
        print("Error: --pin must be exactly 6 digits (e.g. --pin 482917).", file=sys.stderr)
        return 2

    config = load_config(config_path)
    if name_override is not None and name_override.strip():
        config.device_name = name_override.strip()

    try:
        host, port = await resolve_tablet_endpoint(
            config,
            host_override=host_override,
            prefer_mdns=True,
        )
        await pair_once(
            host=host,
            port=port,
            config=config,
            pin=clean_pin,
            config_path=config_path,
        )
    except (DiscoveryError, PairingError, OSError, TimeoutError) as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1

    print(
        f"Paired '{config.device_name}' ({config.device_id}) with tablet at {host}:{port}.",
    )
    return 0


def main(argv: list[str] | None = None) -> int:
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
    )
    parser = build_parser()
    args = parser.parse_args(argv)

    try:
        if args.command == "pair":
            return asyncio.run(
                _run_pair_async(
                    pin=args.pin,
                    host_override=args.host,
                    name_override=args.name,
                    config_path=args.config,
                )
            )
        if args.command == "run":
            return asyncio.run(
                _run_daemon_async(
                    config_path=args.config,
                    host_override=args.host,
                    poll_interval=args.poll_interval,
                )
            )
    except KeyboardInterrupt:
        return 0

    parser.print_help(sys.stderr)
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
