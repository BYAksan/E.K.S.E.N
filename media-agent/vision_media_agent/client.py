"""Asyncio TCP NDJSON v2 client."""

from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import logging
import re
import secrets
import time
from collections.abc import Awaitable, Callable, Mapping
from pathlib import Path
from typing import Any

from .artwork import MAX_ART_B64_BYTES, ArtworkProcessor
from .backends.base import MediaBackend, MediaSnapshot
from .config import AgentConfig, save_config
from .pc_actions import async_focus_work_app, execute_system_action
from .discovery import DiscoveryError, resolve_tablet_endpoint
from .host_stats import HostStatsReader
from .presence import PresenceReader
from .agent_status import AgentStatusReader
from .teams_unread import TeamsUnreadReader
from .work_notifications import WorkNotificationReader

logger = logging.getLogger(__name__)

MAX_LINE_BYTES = 393_216  # 384 KB (NDJSON v2 cap)
PROTO_VERSION = 3
MIN_NONCE_LENGTH = 16
MAX_NONCE_LENGTH = 128
MAX_APP_BYTES = 512
MAX_TEXT_FIELD_BYTES = 4_096
PING_INTERVAL_SEC = 15.0
READ_TIMEOUT_SEC = 30.0
DEFAULT_POLL_INTERVAL_SEC = 0.5
DEFAULT_NOTIFICATION_POLL_INTERVAL_SEC = 2.0
DEFAULT_PRESENCE_POLL_INTERVAL_SEC = 2.5
POSITION_DRIFT_THRESHOLD_MS = 2_500
EXTENDED_VOLUME_ACTIONS = frozenset({"volume_up", "volume_down", "volume_mute"})
_PIN_RE = re.compile(r"^\d{6}$")

HOST_STATS_INTERVAL_SEC = 5.0
ROLES_WAIT_SEC = 5.0
COMMAND_QUEUE_MAXSIZE = 32
MDNS_FALLBACK_FAILURE_THRESHOLD = 2

class ProtocolError(RuntimeError):
    """Raised on malformed or oversized NDJSON protocol frames."""

class ServerAuthError(ProtocolError):
    """Raised when the remote server fails mutual identity verification."""

class PairingError(RuntimeError):
    """Raised when pairing with the tablet fails or is rejected."""

class AuthNotConfiguredError(RuntimeError):
    """Raised when ``run`` is attempted before pairing has persisted a token."""

class UnauthorizedError(RuntimeError):
    """Raised when the tablet rejects device authentication."""

def encode_ndjson_line(payload: Mapping[str, Any]) -> bytes:
    """Serialize a protocol object into a single UTF-8 NDJSON line within wire caps."""
    if payload.get("type") == "state" and "art_b64" in payload:
        art_b64 = payload.get("art_b64")
        if isinstance(art_b64, str) and len(art_b64.encode("ascii")) > MAX_ART_B64_BYTES:
            raise ProtocolError(f"art_b64 exceeds {MAX_ART_B64_BYTES} bytes")

    encoded = (json.dumps(payload, separators=(",", ":"), ensure_ascii=False) + "\n").encode("utf-8")
    if len(encoded) > MAX_LINE_BYTES:
        raise ProtocolError(f"NDJSON line exceeds {MAX_LINE_BYTES} bytes ({len(encoded)} bytes)")
    return encoded

def decode_ndjson_line(line: bytes) -> dict[str, Any]:
    """Parse a single UTF-8 NDJSON line enforcing the 384 KB line limit."""
    if len(line) > MAX_LINE_BYTES:
        raise ProtocolError(f"Incoming NDJSON line exceeds {MAX_LINE_BYTES} bytes")
    try:
        text = line.rstrip(b"\r\n").decode("utf-8", errors="strict")
    except UnicodeDecodeError as exc:
        raise ProtocolError("Invalid UTF-8 in incoming NDJSON line") from exc
    if not text:
        raise ProtocolError("Empty NDJSON line")
    try:
        parsed = json.loads(text)
    except json.JSONDecodeError as exc:
        raise ProtocolError(f"Malformed JSON in incoming NDJSON line: {exc}") from exc
    if not isinstance(parsed, dict):
        raise ProtocolError("NDJSON frame must be a JSON object")
    return parsed

def _truncate_utf8(text: str, max_bytes: int) -> str:
    """Clamp ``text`` to at most ``max_bytes`` UTF-8 bytes on a valid code-point boundary."""
    if not text:
        return text
    if max_bytes <= 0:
        return ""
    raw = text.encode("utf-8")
    if len(raw) <= max_bytes:
        return text
    if max_bytes <= 3:
        return raw[:max_bytes].decode("utf-8", errors="ignore")
    return raw[: max_bytes - 3].decode("utf-8", errors="ignore") + "..."

def build_state_payload(
    snapshot: MediaSnapshot,
    art_hash: str,
    art_b64: str | None,
    last_art_hash: str | None,
) -> tuple[dict[str, Any], str]:
    """Construct a delta-compressed ``state`` message and updated ``last_art_hash``."""
    effective_hash = art_hash or ""
    include_b64 = False

    if effective_hash:
        if effective_hash == last_art_hash:
            include_b64 = False
        elif art_b64 and len(art_b64.encode("ascii")) <= MAX_ART_B64_BYTES:
            include_b64 = True
        else:
            effective_hash = ""
            include_b64 = False

    payload: dict[str, Any] = {
        "type": "state",
        "status": snapshot.status,
        "media_kind": snapshot.media_kind,
        "aspect": snapshot.aspect,
        "app": _truncate_utf8(snapshot.app, MAX_APP_BYTES),
        "title": _truncate_utf8(snapshot.title, MAX_TEXT_FIELD_BYTES),
        "artist": _truncate_utf8(snapshot.artist, MAX_TEXT_FIELD_BYTES),
        "art_hash": effective_hash,
        "position_ms": max(0, int(getattr(snapshot, "position_ms", 0) or 0)),
        "duration_ms": max(0, int(getattr(snapshot, "duration_ms", 0) or 0)),
    }
    if len(snapshot.sources) > 1:
        payload["sources"] = [_truncate_utf8(name, MAX_APP_BYTES) for name in snapshot.sources[:6]]
    if include_b64 and art_b64 is not None:
        payload["art_b64"] = art_b64
        encoded_len = len((json.dumps(payload, separators=(",", ":"), ensure_ascii=False) + "\n").encode("utf-8"))
        if encoded_len > MAX_LINE_BYTES:
            payload.pop("art_b64", None)
            payload["art_hash"] = ""
            effective_hash = ""

    while len((json.dumps(payload, separators=(",", ":"), ensure_ascii=False) + "\n").encode("utf-8")) > MAX_LINE_BYTES:
        payload["title"] = _truncate_utf8(payload["title"], len(payload["title"].encode("utf-8")) // 2)
        payload["artist"] = _truncate_utf8(payload["artist"], len(payload["artist"].encode("utf-8")) // 2)
        payload["app"] = _truncate_utf8(payload["app"], len(payload["app"].encode("utf-8")) // 2)
        if not payload["title"] and not payload["artist"] and not payload["app"]:
            break

    return payload, effective_hash

def _update_last_host_if_changed(
    config: AgentConfig,
    host: str,
    port: int,
    config_path: Path | None,
) -> None:
    if config.last_host != host or config.port != port:
        config.last_host = host
        config.port = port
        save_config(config, config_path)


def _token_hash_hex(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def compute_client_auth_proof(
    token: str,
    device_id: str,
    client_nonce: str,
    server_nonce: str,
) -> str:
    """Compute client HMAC-SHA256 proof bound to both connection nonces."""
    token_hash = _token_hash_hex(token)
    message = f"client:{device_id.strip()}:{client_nonce.strip()}:{server_nonce.strip()}".encode("utf-8")
    return hmac.new(token_hash.encode("utf-8"), message, hashlib.sha256).hexdigest()


def compute_server_auth_proof(
    token: str,
    device_id: str,
    client_nonce: str,
    server_nonce: str,
) -> str:
    """Compute expected server HMAC-SHA256 proof bound to both connection nonces."""
    token_hash = _token_hash_hex(token)
    message = f"server:{device_id.strip()}:{client_nonce.strip()}:{server_nonce.strip()}".encode("utf-8")
    return hmac.new(token_hash.encode("utf-8"), message, hashlib.sha256).hexdigest()


def derive_session_key(
    token: str,
    device_id: str,
    client_nonce: str,
    server_nonce: str,
) -> str:
    """Derive a per-connection session key for authenticating command frames."""
    token_hash = _token_hash_hex(token)
    message = f"session:{device_id.strip()}:{client_nonce.strip()}:{server_nonce.strip()}".encode("utf-8")
    return hmac.new(token_hash.encode("utf-8"), message, hashlib.sha256).hexdigest()


def compute_command_mac(
    session_key: str,
    msg_type: str,
    seq: int,
    payload: Mapping[str, Any],
) -> str:
    """Compute HMAC-SHA256 tag for a server-to-client ``cmd`` or ``deck_exec`` frame."""
    if msg_type == "cmd":
        action = payload.get("action")
        if not isinstance(action, str) or not action.strip():
            raise ServerAuthError("Command frame missing valid action for MAC verification.")
        if action == "seek":
            raw_pos = payload.get("position_ms")
            if isinstance(raw_pos, bool) or not isinstance(raw_pos, (int, float)):
                raise ServerAuthError("Seek command frame missing numeric position_ms for MAC verification.")
            canonical = f"cmd:{seq}:seek:{max(0, int(raw_pos))}"
        elif action == "select_source":
            source = payload.get("source")
            if not isinstance(source, str) or not source.strip():
                raise ServerAuthError("select_source command frame missing source for MAC verification.")
            canonical = f"cmd:{seq}:select_source:{source.strip()}"
        else:
            canonical = f"cmd:{seq}:{action}"
    elif msg_type == "deck_exec":
        button_id = payload.get("button_id")
        if not isinstance(button_id, str) or not button_id.strip():
            raise ServerAuthError("deck_exec frame missing button_id for MAC verification.")
        canonical = f"deck_exec:{seq}:{button_id.strip()}"
    else:
        raise ServerAuthError(f"Unsupported authenticated command frame type: {msg_type!r}")
    return hmac.new(
        session_key.strip().lower().encode("utf-8"),
        canonical.encode("utf-8"),
        hashlib.sha256,
    ).hexdigest()


def _verify_command_frame_mac(
    session_key: str,
    msg_type: str,
    msg: Mapping[str, Any],
    last_seq: int,
) -> int:
    """Validate monotonic ``seq`` and HMAC ``mac`` on incoming ``cmd`` / ``deck_exec`` frames."""
    seq = msg.get("seq")
    if isinstance(seq, bool) or not isinstance(seq, int) or seq <= last_seq:
        raise ServerAuthError("Invalid or replayed command sequence number.")
    mac = msg.get("mac")
    if not isinstance(mac, str) or not mac.strip():
        raise ServerAuthError("Missing command MAC.")
    expected = compute_command_mac(session_key, msg_type, seq, msg)
    if not hmac.compare_digest(mac.strip().lower(), expected):
        raise ServerAuthError("Command MAC verification failed.")
    return seq


async def _read_handshake_frame(
    reader: asyncio.StreamReader,
    timeout: float,
    stage: str,
) -> dict[str, Any]:
    try:
        raw_line = await asyncio.wait_for(reader.readline(), timeout=timeout)
    except (asyncio.LimitOverrunError, ValueError) as exc:
        raise ServerAuthError(f"Server sent oversized {stage} response.") from exc
    except asyncio.TimeoutError as exc:
        raise ServerAuthError(f"Timed out waiting for {stage} response.") from exc

    if not raw_line:
        raise ServerAuthError(f"Server closed connection during {stage}.")

    try:
        return decode_ndjson_line(raw_line)
    except ProtocolError as exc:
        raise ServerAuthError(f"Invalid server response during {stage}: {exc}") from exc


async def authenticate_mutual_session(
    reader: asyncio.StreamReader,
    writer: asyncio.StreamWriter,
    config: AgentConfig,
    *,
    supports_roles: bool = True,
    timeout: float = 5.0,
) -> str:
    """Perform mutual challenge-response HMAC-SHA256 authentication without sending plaintext token.

    Returns the per-connection derived ``session_key``.
    """
    if not config.token or not config.token.strip():
        raise AuthNotConfiguredError("No pairing token configured; run 'pair' first.")

    client_nonce = secrets.token_hex(16)
    writer.write(encode_ndjson_line({
        "type": "auth_challenge",
        "device_id": config.device_id,
        "client_nonce": client_nonce,
        "proto": PROTO_VERSION,
    }))
    await writer.drain()

    resp = await _read_handshake_frame(reader, timeout, "auth_challenge")
    resp_type = resp.get("type")
    if resp_type == "error":
        reason = str(resp.get("reason") or "unknown")
        if reason == "unauthorized":
            raise UnauthorizedError(reason)
        raise ServerAuthError(f"Server rejected auth_challenge: {reason}")
    if resp_type == "auth_ok":
        raise ServerAuthError("Server uses legacy auth protocol; please update tablet app to protocol v3.")
    if resp_type != "auth_challenge_resp":
        raise ServerAuthError(f"Unexpected server response during auth_challenge: {resp_type!r}")

    if resp.get("client_nonce") != client_nonce:
        raise ServerAuthError("Server auth_challenge_resp client_nonce mismatch.")

    server_nonce = resp.get("server_nonce")
    if (
        not isinstance(server_nonce, str)
        or not (MIN_NONCE_LENGTH <= len(server_nonce.strip()) <= MAX_NONCE_LENGTH)
    ):
        raise ServerAuthError("Server auth_challenge_resp missing valid server_nonce.")
    server_nonce = server_nonce.strip()

    client_proof = compute_client_auth_proof(
        config.token,
        config.device_id,
        client_nonce,
        server_nonce,
    )
    auth_payload: dict[str, Any] = {
        "type": "auth",
        "device_id": config.device_id,
        "device_name": config.device_name,
        "proof": client_proof,
        "proto": PROTO_VERSION,
    }
    if supports_roles:
        auth_payload["roles"] = True
    writer.write(encode_ndjson_line(auth_payload))
    await writer.drain()

    ok_msg = await _read_handshake_frame(reader, timeout, "auth_ok")
    ok_type = ok_msg.get("type")
    if ok_type == "error":
        reason = str(ok_msg.get("reason") or "unknown")
        if reason == "unauthorized":
            raise UnauthorizedError(reason)
        raise ServerAuthError(f"Server rejected mutual auth: {reason}")
    if ok_type != "auth_ok":
        raise ServerAuthError(f"Unexpected server response during auth_ok: {ok_type!r}")

    if ok_msg.get("client_nonce") != client_nonce or ok_msg.get("server_nonce") != server_nonce:
        raise ServerAuthError("Server auth_ok nonce mismatch.")

    server_proof = ok_msg.get("proof")
    if not isinstance(server_proof, str) or not server_proof.strip():
        raise ServerAuthError("Server auth_ok missing proof.")

    expected_server_proof = compute_server_auth_proof(
        config.token,
        config.device_id,
        client_nonce,
        server_nonce,
    )
    if not hmac.compare_digest(server_proof.strip().lower(), expected_server_proof):
        raise ServerAuthError("Server identity proof verification failed.")

    return derive_session_key(config.token, config.device_id, client_nonce, server_nonce)

async def _close_writer(writer: asyncio.StreamWriter | None) -> None:
    if writer is None:
        return
    try:
        writer.close()
        await asyncio.wait_for(writer.wait_closed(), timeout=1.0)
    except Exception:
        pass

async def pair_once(
    host: str,
    port: int,
    config: AgentConfig,
    pin: str,
    timeout: float = 10.0,
    config_path: Path | None = None,
) -> str:
    """Connect to tablet, perform one-time PIN pairing, and persist token + last_host."""
    clean_pin = pin.strip()
    if not _PIN_RE.fullmatch(clean_pin):
        raise PairingError("PIN must be exactly 6 digits.")

    writer: asyncio.StreamWriter | None = None
    try:
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(host, port, limit=MAX_LINE_BYTES),
            timeout=timeout,
        )
        pair_msg = encode_ndjson_line({
            "type": "pair",
            "pin": clean_pin,
            "device_id": config.device_id,
            "device_name": config.device_name,
        })
        writer.write(pair_msg)
        await writer.drain()

        deadline = time.monotonic() + timeout
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise PairingError("Timed out waiting for pairing response from tablet.")
            try:
                raw_line = await asyncio.wait_for(reader.readline(), timeout=remaining)
            except (asyncio.LimitOverrunError, ValueError) as exc:
                raise PairingError("Tablet sent oversized NDJSON line") from exc
            except asyncio.TimeoutError as exc:
                raise PairingError("Timed out waiting for pairing response from tablet.") from exc

            if not raw_line:
                raise PairingError("Tablet closed connection before completing pairing.")

            try:
                msg = decode_ndjson_line(raw_line)
            except ProtocolError as exc:
                raise PairingError(f"Invalid pairing response from tablet: {exc}") from exc
            msg_type = msg.get("type")
            if msg_type == "ping":
                writer.write(encode_ndjson_line({"type": "pong"}))
                await writer.drain()
                continue
            if msg_type == "paired":
                token = msg.get("token")
                if not isinstance(token, str) or not token.strip():
                    raise PairingError("Tablet returned an empty pairing token.")
                config.token = token.strip()
                config.last_host = host
                config.port = port
                save_config(config, config_path)
                return config.token
            if msg_type == "error":
                reason = str(msg.get("reason") or "unknown")
                raise PairingError(f"Pairing rejected by tablet: {reason}")
    finally:
        await _close_writer(writer)

async def _dispatch_command(
    backend: MediaBackend,
    action: str,
    payload: Mapping[str, Any] | None = None,
) -> None:
    try:
        if action == "play_pause":
            await backend.play_pause()
        elif action == "next":
            await backend.next()
        elif action == "previous":
            await backend.previous()
        elif action == "seek":
            raw_pos = payload.get("position_ms") if payload is not None else None
            if isinstance(raw_pos, bool) or not isinstance(raw_pos, (int, float)):
                logger.debug("Ignoring seek command with invalid position_ms: %r", raw_pos)
                return
            pos_ms = max(0, int(raw_pos))
            await backend.seek(pos_ms)
        elif action == "select_source":
            source = payload.get("source") if payload is not None else None
            if isinstance(source, str):
                backend.select_source(source)
        elif action in EXTENDED_VOLUME_ACTIONS:
            ok, msg = await asyncio.to_thread(execute_system_action, action)
            if not ok:
                logger.debug("Extended volume command %r returned False: %s", action, msg)
        else:
            logger.debug("Ignoring unknown command action: %r", action)
    except Exception as exc:
        logger.warning("Command %r execution failed: %s", action, exc)

async def run_session(
    host: str,
    port: int,
    config: AgentConfig,
    backend: MediaBackend,
    artwork_processor: ArtworkProcessor | None = None,
    config_path: Path | None = None,
    ping_interval: float = PING_INTERVAL_SEC,
    read_timeout: float = READ_TIMEOUT_SEC,
    poll_interval: float = DEFAULT_POLL_INTERVAL_SEC,
    connect_timeout: float = 5.0,
    notification_reader: WorkNotificationReader | None = None,
    notification_poll_interval: float = DEFAULT_NOTIFICATION_POLL_INTERVAL_SEC,
    presence_reader: PresenceReader | None = None,
    presence_poll_interval: float = DEFAULT_PRESENCE_POLL_INTERVAL_SEC,
    command_queue_maxsize: int | None = None,
    verify_server: bool | None = None,
) -> None:
    """Run one authenticated TCP NDJSON v2.1 session until disconnect, error, or cancellation."""
    if not config.token or not config.token.strip():
        raise AuthNotConfiguredError("No pairing token configured; run 'pair' first.")

    processor = artwork_processor or ArtworkProcessor()
    active_notifier = notification_reader if notification_reader is not None else WorkNotificationReader()
    active_notifier.reset()
    active_presence = presence_reader if presence_reader is not None else PresenceReader()
    active_presence.reset()
    writer: asyncio.StreamWriter | None = None

    if verify_server is False:
        logger.warning("verify_server=False is ignored; mutual HMAC authentication is mandatory.")

    try:
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(host, port, limit=MAX_LINE_BYTES),
            timeout=connect_timeout,
        )

        session_key = await authenticate_mutual_session(
            reader,
            writer,
            config,
            supports_roles=True,
            timeout=connect_timeout,
        )
        _update_last_host_if_changed(config, host, port, config_path)

        write_lock = asyncio.Lock()
        last_write_ts = time.monotonic()
        wake_poller = asyncio.Event()
        queue_maxsize = max(
            1,
            COMMAND_QUEUE_MAXSIZE if command_queue_maxsize is None else command_queue_maxsize,
        )
        command_queue: asyncio.Queue[tuple[str, dict[str, Any]]] = asyncio.Queue(maxsize=queue_maxsize)

        # Reset per-connection delta state so newly connected/restarted tablet receives artwork.
        last_art_hash: str | None = None
        last_sent_key: tuple[Any, ...] | None = None
        last_sent_pos_ms: int = 0
        last_sent_pos_ts: float = 0.0
        last_cmd_seq: int = 0

        async def send_json(payload: Mapping[str, Any]) -> None:
            nonlocal last_write_ts
            raw = encode_ndjson_line(payload)
            async with write_lock:
                writer.write(raw)
                await writer.drain()
                last_write_ts = time.monotonic()

        # The tablet says what this PC is for right after auth; a disabled role is never sent.
        # A tablet that predates roles stays silent, so everything is sent as before.
        roles = {"work": True, "homelab": True}
        roles_known = asyncio.Event()

        async def wait_for_role(name: str) -> bool:
            try:
                await asyncio.wait_for(roles_known.wait(), timeout=ROLES_WAIT_SEC)
            except asyncio.TimeoutError:
                pass
            return roles[name]

        async def reader_loop() -> None:
            nonlocal last_cmd_seq
            while True:
                try:
                    raw_line = await asyncio.wait_for(reader.readline(), timeout=read_timeout)
                except (asyncio.LimitOverrunError, ValueError) as exc:
                    raise ProtocolError("Tablet sent oversized NDJSON line") from exc
                if not raw_line:
                    return
                msg = decode_ndjson_line(raw_line)
                msg_type = msg.get("type")
                if msg_type == "ping":
                    await send_json({"type": "pong"})
                elif msg_type == "pong":
                    continue
                elif msg_type == "roles":
                    for name in roles:
                        roles[name] = msg.get(name) is not False
                    roles_known.set()
                elif msg_type in ("cmd", "deck_exec"):
                    last_cmd_seq = _verify_command_frame_mac(
                        session_key,
                        msg_type,
                        msg,
                        last_cmd_seq,
                    )
                    try:
                        command_queue.put_nowait((msg_type, msg))
                    except asyncio.QueueFull:
                        logger.warning(
                            "Command queue full (maxsize=%d); dropping incoming %r frame",
                            queue_maxsize,
                            msg_type,
                        )
                elif msg_type == "error":
                    reason = str(msg.get("reason") or "unknown")
                    logger.warning("Tablet returned error frame: %s", reason)
                    if reason == "unauthorized":
                        raise UnauthorizedError(reason)
                    return

        async def command_worker_loop() -> None:
            while True:
                msg_type, msg = await command_queue.get()
                try:
                    if msg_type == "cmd":
                        action = msg.get("action")
                        action_str = action if isinstance(action, str) else ""
                        await _dispatch_command(backend, action_str, payload=msg)
                        wake_poller.set()
                    elif msg_type == "deck_exec":
                        raw_button_id = msg.get("button_id")
                        button_id = raw_button_id if isinstance(raw_button_id, str) else ""
                        ok, message = await async_focus_work_app(button_id)
                        if not ok:
                            logger.warning("Focus request %r failed: %s", button_id, message)
                except Exception as exc:
                    logger.warning("Command worker failed handling %r frame: %s", msg_type, exc)
                finally:
                    command_queue.task_done()

        async def keepalive_loop() -> None:
            while True:
                elapsed = time.monotonic() - last_write_ts
                wait_sec = max(0.05, ping_interval - elapsed)
                await asyncio.sleep(wait_sec)
                if time.monotonic() - last_write_ts >= ping_interval:
                    await send_json({"type": "ping"})

        async def publisher_loop() -> None:
            nonlocal last_art_hash, last_sent_key, last_sent_pos_ms, last_sent_pos_ts
            while True:
                snap = await backend.snapshot()
                art_hash, art_b64 = await processor.resolve_artwork(snap)
                cur_pos = max(0, int(getattr(snap, "position_ms", 0) or 0))
                cur_dur = max(0, int(getattr(snap, "duration_ms", 0) or 0))
                state_key = (
                    snap.status,
                    snap.media_kind,
                    snap.aspect,
                    snap.app,
                    snap.title,
                    snap.artist,
                    art_hash,
                    cur_dur,
                    snap.sources,
                )
                now_mono = time.monotonic()
                pos_jumped = False
                if state_key == last_sent_key and cur_dur > 0:
                    expected = last_sent_pos_ms + (
                        int((now_mono - last_sent_pos_ts) * 1000) if snap.status == "playing" else 0
                    )
                    pos_jumped = abs(cur_pos - expected) >= POSITION_DRIFT_THRESHOLD_MS

                if state_key != last_sent_key or pos_jumped:
                    payload, new_art_hash = build_state_payload(
                        snap,
                        art_hash=art_hash,
                        art_b64=art_b64,
                        last_art_hash=last_art_hash,
                    )
                    await send_json(payload)
                    last_art_hash = new_art_hash
                    last_sent_key = state_key
                    last_sent_pos_ms = cur_pos
                    last_sent_pos_ts = now_mono

                wake_poller.clear()
                try:
                    await asyncio.wait_for(wake_poller.wait(), timeout=poll_interval)
                except asyncio.TimeoutError:
                    pass

        async def notifications_loop() -> None:
            if not await wait_for_role("work"):
                await asyncio.Event().wait()  # disabled until the next connection
            first_poll = True
            interval = max(0.1, notification_poll_interval)
            teams = TeamsUnreadReader()
            while True:
                unread = await asyncio.to_thread(teams.poll_if_changed)
                if unread is not None:
                    if unread["read"]:
                        await asyncio.to_thread(active_notifier.hide_app, "Teams")
                    await send_json(unread)
                payload = await asyncio.to_thread(active_notifier.poll_if_changed, first_poll)
                first_poll = False
                if payload is not None:
                    await send_json(payload)
                await asyncio.sleep(interval)

        async def presence_loop() -> None:
            if not await wait_for_role("work"):
                await asyncio.Event().wait()  # disabled until the next connection
            first_poll = True
            interval = max(0.2, presence_poll_interval)
            while True:
                payload = await asyncio.to_thread(active_presence.poll_if_changed, first_poll)
                first_poll = False
                if payload is not None:
                    await send_json(payload)
                await asyncio.sleep(interval)

        async def host_stats_loop() -> None:
            if not await wait_for_role("homelab"):
                await asyncio.Event().wait()  # disabled until the next connection
            reader = HostStatsReader()
            while True:
                payload = await asyncio.to_thread(reader.poll)
                if payload is not None:
                    await send_json(payload)
                await asyncio.sleep(HOST_STATS_INTERVAL_SEC)

        async def agents_loop() -> None:
            if not await wait_for_role("homelab"):
                await asyncio.Event().wait()  # disabled until the next connection
            reader = AgentStatusReader()
            while True:
                payload = await asyncio.to_thread(reader.poll)
                if payload is not None:
                    await send_json(payload)
                await asyncio.sleep(1.0)

        tasks = [
            asyncio.create_task(reader_loop(), name="vision-reader"),
            asyncio.create_task(command_worker_loop(), name="vision-command-worker"),
            asyncio.create_task(keepalive_loop(), name="vision-keepalive"),
            asyncio.create_task(publisher_loop(), name="vision-publisher"),
            asyncio.create_task(notifications_loop(), name="vision-notifications"),
            asyncio.create_task(presence_loop(), name="vision-presence"),
            asyncio.create_task(host_stats_loop(), name="vision-host-stats"),
            asyncio.create_task(agents_loop(), name="vision-agents"),
        ]
        try:
            done, pending = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            for task in pending:
                task.cancel()
            await asyncio.gather(*pending, return_exceptions=True)
            for task in done:
                exc = task.exception()
                if exc is not None:
                    raise exc
        except BaseException:
            for task in tasks:
                if not task.done():
                    task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            raise
    finally:
        await _close_writer(writer)

async def run_forever(
    config: AgentConfig,
    backend: MediaBackend,
    host_override: str | None = None,
    config_path: Path | None = None,
    artwork_processor: ArtworkProcessor | None = None,
    ping_interval: float = PING_INTERVAL_SEC,
    read_timeout: float = READ_TIMEOUT_SEC,
    poll_interval: float = DEFAULT_POLL_INTERVAL_SEC,
    stop_event: asyncio.Event | None = None,
    notification_reader: WorkNotificationReader | None = None,
    notification_poll_interval: float = DEFAULT_NOTIFICATION_POLL_INTERVAL_SEC,
    presence_reader: PresenceReader | None = None,
    presence_poll_interval: float = DEFAULT_PRESENCE_POLL_INTERVAL_SEC,
    mdns_fn: Callable[[float], Awaitable[tuple[str, int] | None]] | None = None,
) -> None:
    """Continuously discover and maintain the tablet TCP session with backoff."""
    if not config.token or not config.token.strip():
        raise AuthNotConfiguredError("No pairing token configured; run 'pair' first.")

    processor = artwork_processor or ArtworkProcessor()
    backoff = 1.0
    # The tablet only listens while E.K.S.E.N is on screen; retry soon so it fills quickly on return.
    max_backoff = 2.0
    rejected_delay = 15.0
    last_failure = ""
    consecutive_connect_failures = 0

    while stop_event is None or not stop_event.is_set():
        session_start = time.monotonic()
        try:
            has_override = bool(host_override and host_override.strip())
            has_pinned = bool(config.last_host and config.last_host.strip())
            use_mdns_fallback = (
                not has_override
                and has_pinned
                and consecutive_connect_failures >= MDNS_FALLBACK_FAILURE_THRESHOLD
            )
            host, port = await resolve_tablet_endpoint(
                config,
                host_override=host_override,
                mdns_fn=mdns_fn,
                prefer_mdns=use_mdns_fallback,
            )
            await run_session(
                host=host,
                port=port,
                config=config,
                backend=backend,
                artwork_processor=processor,
                config_path=config_path,
                ping_interval=ping_interval,
                read_timeout=read_timeout,
                poll_interval=poll_interval,
                notification_reader=notification_reader,
                notification_poll_interval=notification_poll_interval,
                presence_reader=presence_reader,
                presence_poll_interval=presence_poll_interval,
            )
            consecutive_connect_failures = 0
            if time.monotonic() - session_start >= 5.0:
                backoff = 1.0
        except asyncio.CancelledError:
            raise
        except UnauthorizedError:
            consecutive_connect_failures = 0
            logger.error("Authentication rejected by tablet (unauthorized); retrying in %.0fs", rejected_delay)
            backoff = rejected_delay
        except ServerAuthError as exc:
            logger.warning("Server identity verification failed (%s); keeping pinned endpoint", exc)
        except (DiscoveryError, OSError, TimeoutError, asyncio.TimeoutError, ProtocolError) as exc:
            if isinstance(exc, (OSError, TimeoutError, asyncio.TimeoutError)):
                consecutive_connect_failures += 1
            # A tablet that is away fails the same way every few seconds: say it once.
            log = logger.debug if str(exc) == last_failure else logger.warning
            log("Connection cycle ended (%s); reconnecting in %.1fs", exc, backoff)
            last_failure = str(exc)
            if time.monotonic() - session_start >= 5.0:
                backoff = 1.0

        if stop_event is not None and stop_event.is_set():
            break

        sleep_for = backoff
        backoff = min(max_backoff, backoff * 2.0)
        if stop_event is None:
            await asyncio.sleep(sleep_for)
        else:
            try:
                await asyncio.wait_for(stop_event.wait(), timeout=sleep_for)
            except asyncio.TimeoutError:
                pass
