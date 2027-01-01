"""Shared mutual HMAC handshake and command-signing helpers for mock tablet servers in tests."""

from __future__ import annotations

import asyncio
import hmac
import json
import secrets
from typing import Any

from vision_media_agent.client import (
    PROTO_VERSION,
    compute_client_auth_proof,
    compute_command_mac,
    compute_server_auth_proof,
    derive_session_key,
)


async def accept_mutual_auth(
    reader: asyncio.StreamReader,
    writer: asyncio.StreamWriter,
    token: str,
    *,
    received: list[dict[str, Any]] | None = None,
    timeout: float = 2.0,
) -> tuple[dict[str, Any], str]:
    """Perform server-side proto v3 mutual HMAC handshake and return ``(auth_msg, session_key)``."""
    raw_challenge = await asyncio.wait_for(reader.readline(), timeout=timeout)
    if not raw_challenge:
        raise EOFError("Client closed before auth_challenge")
    challenge = json.loads(raw_challenge.decode("utf-8"))
    if received is not None:
        received.append(challenge)
    assert challenge["type"] == "auth_challenge"
    device_id = challenge["device_id"]
    client_nonce = challenge["client_nonce"]
    server_nonce = secrets.token_hex(16)

    writer.write(
        (
            json.dumps({
                "type": "auth_challenge_resp",
                "client_nonce": client_nonce,
                "server_nonce": server_nonce,
                "proto": PROTO_VERSION,
            })
            + "\n"
        ).encode("utf-8")
    )
    await writer.drain()

    raw_auth = await asyncio.wait_for(reader.readline(), timeout=timeout)
    if not raw_auth:
        raise EOFError("Client closed before auth")
    auth_msg = json.loads(raw_auth.decode("utf-8"))
    if received is not None:
        received.append(auth_msg)
    assert auth_msg["type"] == "auth"
    assert "token" not in auth_msg

    expected_client = compute_client_auth_proof(token, device_id, client_nonce, server_nonce)
    if auth_msg.get("device_id") != device_id or not hmac.compare_digest(
        str(auth_msg.get("proof", "")).lower(),
        expected_client,
    ):
        writer.write(b'{"type":"error","reason":"unauthorized"}\n')
        await writer.drain()
        raise PermissionError("unauthorized")

    server_proof = compute_server_auth_proof(token, device_id, client_nonce, server_nonce)
    writer.write(
        (
            json.dumps({
                "type": "auth_ok",
                "client_nonce": client_nonce,
                "server_nonce": server_nonce,
                "proof": server_proof,
                "proto": PROTO_VERSION,
            })
            + "\n"
        ).encode("utf-8")
    )
    await writer.drain()
    session_key = derive_session_key(token, device_id, client_nonce, server_nonce)
    return auth_msg, session_key


def sign_frame(session_key: str, seq: int, payload: dict[str, Any]) -> bytes:
    """Attach monotonic ``seq`` and HMAC ``mac`` to a ``cmd`` or ``deck_exec`` frame."""
    signed = dict(payload)
    signed["seq"] = seq
    signed["mac"] = compute_command_mac(session_key, signed["type"], seq, signed)
    return (json.dumps(signed) + "\n").encode("utf-8")
