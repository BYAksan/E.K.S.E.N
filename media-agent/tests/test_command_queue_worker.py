"""Regression tests for decoupling reader_loop via a bounded command queue worker."""

from __future__ import annotations

import asyncio
import json
import logging
import time
from pathlib import Path

import pytest

from vision_media_agent import client as client_mod
from vision_media_agent.backends.base import MediaBackend, MediaSnapshot
from vision_media_agent.client import run_session
from vision_media_agent.config import AgentConfig

from tests.auth_helpers import accept_mutual_auth, sign_frame


class _SlowCommandBackend(MediaBackend):
    """Backend with configurable delay and FIFO call tracking."""

    def __init__(self, delay_sec: float = 0.0, gate: asyncio.Event | None = None) -> None:
        self.delay_sec = delay_sec
        self.gate = gate
        self.calls: list[tuple[str, int | None]] = []
        self.first_started = asyncio.Event()
        self.cancelled = asyncio.Event()
        self.snap = MediaSnapshot(
            status="playing",
            media_kind="music",
            aspect="1:1",
            app="Spotify",
            title="Track",
            artist="Artist",
            position_ms=10_000,
            duration_ms=180_000,
        )

    async def snapshot(self) -> MediaSnapshot:
        return self.snap

    async def _maybe_wait(self) -> None:
        self.first_started.set()
        try:
            if self.delay_sec > 0:
                await asyncio.sleep(self.delay_sec)
            if self.gate is not None:
                await self.gate.wait()
        except asyncio.CancelledError:
            self.cancelled.set()
            raise

    async def play_pause(self) -> bool:
        await self._maybe_wait()
        self.calls.append(("play_pause", None))
        return True

    async def next(self) -> bool:
        self.calls.append(("next", None))
        return True

    async def previous(self) -> bool:
        self.calls.append(("previous", None))
        return True

    async def seek(self, position_ms: int) -> bool:
        if not self.calls:
            await self._maybe_wait()
        self.calls.append(("seek", position_ms))
        return True


def test_ping_pong_survives_three_second_slow_deck_exec_under_read_timeout(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """3-second artificial deck_exec delay must not block ping/pong or trip read_timeout."""

    async def _run() -> None:
        backend = _SlowCommandBackend()
        focus_started = asyncio.Event()
        focus_finished = asyncio.Event()
        focused: list[str] = []

        async def slow_focus(button_id: str) -> tuple[bool, str]:
            focus_started.set()
            await asyncio.sleep(3.0)
            focused.append(button_id)
            focus_finished.set()
            return True, f"focused:{button_id}"

        monkeypatch.setattr(client_mod, "async_focus_work_app", slow_focus)

        pong_latencies_ms: list[float] = []

        async def read_until_pong(reader: asyncio.StreamReader, timeout: float = 1.0) -> None:
            deadline = time.monotonic() + timeout
            while True:
                remaining = deadline - time.monotonic()
                assert remaining > 0, "Timed out waiting for pong"
                raw = await asyncio.wait_for(reader.readline(), timeout=remaining)
                assert raw, "Connection closed before receiving pong"
                msg = json.loads(raw.decode("utf-8"))
                if msg.get("type") == "pong":
                    return

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                _, session_key = await accept_mutual_auth(reader, writer, "a" * 64)

                writer.write(sign_frame(session_key, 1, {"type": "deck_exec", "button_id": "focus_teams"}))
                await writer.drain()
                await asyncio.wait_for(focus_started.wait(), timeout=1.0)

                # Send pings repeatedly across the 3-second slow command (read_timeout is 1.0s).
                for _ in range(5):
                    await asyncio.sleep(0.5)
                    t0 = time.monotonic()
                    writer.write(b'{"type":"ping"}\n')
                    await writer.drain()
                    await read_until_pong(reader, timeout=0.5)
                    pong_latencies_ms.append((time.monotonic() - t0) * 1000.0)

                await asyncio.wait_for(focus_finished.wait(), timeout=2.0)
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg = AgentConfig(device_id="lin-slow-focus", device_name="Laptop", token="a" * 64)

        try:
            await run_session(
                host="127.0.0.1",
                port=port,
                config=cfg,
                backend=backend,
                config_path=tmp_path / "cfg.json",
                ping_interval=10.0,
                read_timeout=1.0,
                poll_interval=0.5,
            )
        finally:
            server.close()
            await server.wait_closed()

        assert focused == ["focus_teams"]
        assert len(pong_latencies_ms) == 5
        assert all(latency < 100.0 for latency in pong_latencies_ms), pong_latencies_ms

    asyncio.run(_run())


def test_ping_pong_responsive_during_slow_media_cmd_and_preserves_fifo(tmp_path: Path) -> None:
    """Slow MediaBackend command must not block ping/pong, and subsequent commands run FIFO."""

    async def _run() -> None:
        gate = asyncio.Event()
        backend = _SlowCommandBackend(gate=gate)
        pong_latency_ms: list[float] = []

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                _, session_key = await accept_mutual_auth(reader, writer, "b" * 64)

                writer.write(sign_frame(session_key, 1, {"type": "cmd", "action": "seek", "position_ms": 15000}))
                writer.write(sign_frame(session_key, 2, {"type": "cmd", "action": "seek", "position_ms": 45000}))
                writer.write(sign_frame(session_key, 3, {"type": "cmd", "action": "next"}))
                await writer.drain()

                await asyncio.wait_for(backend.first_started.wait(), timeout=1.0)

                t0 = time.monotonic()
                writer.write(b'{"type":"ping"}\n')
                await writer.drain()
                while True:
                    line = await asyncio.wait_for(reader.readline(), timeout=1.0)
                    assert line
                    if json.loads(line.decode("utf-8")).get("type") == "pong":
                        pong_latency_ms.append((time.monotonic() - t0) * 1000.0)
                        break

                # Unblock the first slow seek and let the queued commands drain in FIFO order.
                gate.set()
                deadline = time.monotonic() + 2.0
                while len(backend.calls) < 3 and time.monotonic() < deadline:
                    await asyncio.sleep(0.01)
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg = AgentConfig(device_id="lin-slow-cmd", device_name="Laptop", token="b" * 64)

        try:
            await run_session(
                host="127.0.0.1",
                port=port,
                config=cfg,
                backend=backend,
                config_path=tmp_path / "cfg.json",
                ping_interval=10.0,
                read_timeout=1.5,
                poll_interval=0.5,
            )
        finally:
            server.close()
            await server.wait_closed()

        assert len(pong_latency_ms) == 1
        assert pong_latency_ms[0] < 100.0
        assert backend.calls == [("seek", 15_000), ("seek", 45_000), ("next", None)]

    asyncio.run(_run())


def test_command_queue_full_drops_excess_without_blocking_reader(
    tmp_path: Path,
    caplog: pytest.LogCaptureFixture,
) -> None:
    """When queue capacity is exceeded, reader_loop logs a warning, drops excess, and stays responsive."""

    async def _run() -> None:
        gate = asyncio.Event()
        backend = _SlowCommandBackend(gate=gate)
        pong_received = False

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            nonlocal pong_received
            try:
                _, session_key = await accept_mutual_auth(reader, writer, "c" * 64)

                # First command is immediately picked up by the worker and blocks on gate.
                writer.write(sign_frame(session_key, 1, {"type": "cmd", "action": "seek", "position_ms": 1000}))
                await writer.drain()
                await asyncio.wait_for(backend.first_started.wait(), timeout=1.0)

                # With command_queue_maxsize=2, positions 2000 and 3000 fit; 4000 and 5000 must drop.
                for idx, pos in enumerate((2000, 3000, 4000, 5000), start=2):
                    writer.write(sign_frame(session_key, idx, {"type": "cmd", "action": "seek", "position_ms": pos}))
                writer.write(b'{"type":"ping"}\n')
                await writer.drain()

                while True:
                    line = await asyncio.wait_for(reader.readline(), timeout=1.0)
                    assert line
                    if json.loads(line.decode("utf-8")).get("type") == "pong":
                        pong_received = True
                        break

                gate.set()
                deadline = time.monotonic() + 2.0
                while len(backend.calls) < 3 and time.monotonic() < deadline:
                    await asyncio.sleep(0.01)
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg = AgentConfig(device_id="lin-queue-full", device_name="Laptop", token="c" * 64)

        try:
            with caplog.at_level(logging.WARNING, logger="vision_media_agent.client"):
                await run_session(
                    host="127.0.0.1",
                    port=port,
                    config=cfg,
                    backend=backend,
                    config_path=tmp_path / "cfg.json",
                    ping_interval=10.0,
                    read_timeout=1.5,
                    poll_interval=0.5,
                    command_queue_maxsize=2,
                )
        finally:
            server.close()
            await server.wait_closed()

        assert pong_received is True
        assert backend.calls == [("seek", 1000), ("seek", 2000), ("seek", 3000)]
        assert any("Command queue full" in rec.message for rec in caplog.records)

    asyncio.run(_run())


def test_command_worker_isolates_unexpected_exceptions(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    caplog: pytest.LogCaptureFixture,
) -> None:
    """An unexpected exception in a single command must not terminate the session."""

    async def _run() -> None:
        backend = _SlowCommandBackend()
        calls: list[str] = []

        async def flaky_focus(button_id: str) -> tuple[bool, str]:
            calls.append(button_id)
            if button_id == "boom":
                raise RuntimeError("unexpected focus crash")
            return True, "ok"

        monkeypatch.setattr(client_mod, "async_focus_work_app", flaky_focus)

        async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                _, session_key = await accept_mutual_auth(reader, writer, "d" * 64)

                writer.write(sign_frame(session_key, 1, {"type": "deck_exec", "button_id": "boom"}))
                writer.write(sign_frame(session_key, 2, {"type": "deck_exec", "button_id": "focus_mail"}))
                writer.write(sign_frame(session_key, 3, {"type": "cmd", "action": "next"}))
                await writer.drain()

                deadline = time.monotonic() + 2.0
                while len(backend.calls) < 1 and time.monotonic() < deadline:
                    await asyncio.sleep(0.01)
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg = AgentConfig(device_id="lin-worker-exc", device_name="Laptop", token="d" * 64)

        try:
            with caplog.at_level(logging.WARNING, logger="vision_media_agent.client"):
                await run_session(
                    host="127.0.0.1",
                    port=port,
                    config=cfg,
                    backend=backend,
                    config_path=tmp_path / "cfg.json",
                    ping_interval=10.0,
                    read_timeout=1.5,
                    poll_interval=0.5,
                )
        finally:
            server.close()
            await server.wait_closed()

        assert calls == ["boom", "focus_mail"]
        assert backend.calls == [("next", None)]
        assert any("unexpected focus crash" in rec.message for rec in caplog.records)

    asyncio.run(_run())


def test_command_worker_cleaned_up_on_disconnect_and_cancellation(tmp_path: Path) -> None:
    """Worker task must be cancelled and cleaned up without leaking on session close or cancellation."""

    async def _run() -> None:
        # Case 1: Session closes while worker is blocked on a slow command.
        gate_close = asyncio.Event()
        backend_close = _SlowCommandBackend(gate=gate_close)

        async def handle_close(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                _, session_key = await accept_mutual_auth(reader, writer, "e" * 64)
                writer.write(sign_frame(session_key, 1, {"type": "cmd", "action": "play_pause"}))
                await writer.drain()
                await asyncio.wait_for(backend_close.first_started.wait(), timeout=1.0)
                # Drain any already-buffered client frame (e.g. initial state) so closing sends FIN, not RST.
                try:
                    await asyncio.wait_for(reader.read(65536), timeout=0.05)
                except asyncio.TimeoutError:
                    pass
            finally:
                writer.close()
                await writer.wait_closed()

        server = await asyncio.start_server(handle_close, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        cfg = AgentConfig(device_id="lin-cleanup-1", device_name="Laptop", token="e" * 64)
        try:
            await run_session(
                host="127.0.0.1",
                port=port,
                config=cfg,
                backend=backend_close,
                config_path=tmp_path / "cfg1.json",
                ping_interval=10.0,
                read_timeout=1.5,
                poll_interval=0.5,
            )
        finally:
            server.close()
            await server.wait_closed()

        assert backend_close.cancelled.is_set()
        assert not [t for t in asyncio.all_tasks() if t.get_name() == "vision-command-worker"]

        # Case 2: run_session is cancelled externally while worker is blocked on a slow command.
        gate_cancel = asyncio.Event()
        backend_cancel = _SlowCommandBackend(gate=gate_cancel)
        server_done = asyncio.Event()

        async def handle_cancel(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
            try:
                _, session_key = await accept_mutual_auth(reader, writer, "e" * 64)
                writer.write(sign_frame(session_key, 1, {"type": "cmd", "action": "play_pause"}))
                await writer.drain()
                await server_done.wait()
            finally:
                writer.close()
                await writer.wait_closed()

        server2 = await asyncio.start_server(handle_cancel, "127.0.0.1", 0)
        port2 = server2.sockets[0].getsockname()[1]
        session_task = asyncio.create_task(
            run_session(
                host="127.0.0.1",
                port=port2,
                # Ayrı yapılandırma: ilk oturum kendi adresini cfg içine kaydetti.
                config=AgentConfig(device_id="lin-cleanup-2", device_name="Laptop", token="e" * 64),
                backend=backend_cancel,
                config_path=tmp_path / "cfg2.json",
                ping_interval=10.0,
                read_timeout=1.5,
                poll_interval=0.5,
            )
        )
        try:
            await asyncio.wait_for(backend_cancel.first_started.wait(), timeout=2.0)
            session_task.cancel()
            with pytest.raises(asyncio.CancelledError):
                await session_task
        finally:
            server_done.set()
            server2.close()
            await server2.wait_closed()

        assert backend_cancel.cancelled.is_set()
        assert not [t for t in asyncio.all_tasks() if t.get_name() == "vision-command-worker"]

    asyncio.run(_run())
