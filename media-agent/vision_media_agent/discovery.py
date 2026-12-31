"""Tablet endpoint discovery: --host override -> pinned last_host -> mDNS fallback."""

from __future__ import annotations

import asyncio
import logging
from collections.abc import Awaitable, Callable

from .config import DEFAULT_PORT, AgentConfig

logger = logging.getLogger(__name__)

SERVICE_TYPE = "_vision-media._tcp.local."


class DiscoveryError(RuntimeError):
    """Raised when no tablet host can be resolved."""


def parse_host_override(host_override: str, default_port: int = DEFAULT_PORT) -> tuple[str, int]:
    """Parse ``--host`` value, optionally supporting ``host:port``."""
    raw = host_override.strip()
    if not raw:
        raise DiscoveryError("Host override cannot be empty.")

    if raw.startswith("["):
        end_bracket = raw.find("]")
        if end_bracket != -1:
            host = raw[1:end_bracket].strip()
            if not host:
                raise DiscoveryError("Host override cannot be empty.")
            rest = raw[end_bracket + 1 :].strip()
            if rest.startswith(":"):
                port = _parse_port(rest[1:])
                return host, port
            if rest:
                raise DiscoveryError(f"Invalid host override '{host_override}'")
            return host, default_port

    if raw.count(":") == 1:
        host_part, port_part = raw.split(":", 1)
        clean_host = host_part.strip()
        if not clean_host:
            raise DiscoveryError("Host override cannot be empty.")
        return clean_host, _parse_port(port_part)

    return raw, default_port


def _parse_port(raw_port: str) -> int:
    clean = raw_port.strip()
    if not clean or not clean.isascii() or not clean.isdigit():
        raise DiscoveryError(f"Invalid port '{raw_port}'")
    port = int(clean)
    if not (1 <= port <= 65535):
        raise DiscoveryError(f"Port out of range: {port}")
    return port


async def discover_via_mdns(
    timeout: float = 3.0,
    service_type: str = SERVICE_TYPE,
) -> tuple[str, int] | None:
    """Browse mDNS for ``_vision-media._tcp.local.`` preferring IPv4 addresses."""
    try:
        from zeroconf import IPVersion, ServiceStateChange
        from zeroconf.asyncio import AsyncServiceBrowser, AsyncServiceInfo, AsyncZeroconf
    except ImportError:  # tabletten indirilen paket zeroconf içermez; kayıtlı adres kullanılır
        return None

    azc: AsyncZeroconf | None = None
    browser: AsyncServiceBrowser | None = None
    found_event = asyncio.Event()
    discovered: list[tuple[str, str]] = []

    browse_type = service_type

    def _on_state_change(
        zeroconf: object,
        service_type: str,
        name: str,
        state_change: ServiceStateChange,
    ) -> None:
        if state_change in (ServiceStateChange.Added, ServiceStateChange.Updated):
            discovered.append((service_type, name))
            found_event.set()

    try:
        azc = AsyncZeroconf(ip_version=IPVersion.V4Only)
        browser = AsyncServiceBrowser(azc.zeroconf, browse_type, handlers=[_on_state_change])
        try:
            await asyncio.wait_for(found_event.wait(), timeout=timeout)
        except asyncio.TimeoutError:
            return None

        for svc_type, svc_name in discovered:
            info = AsyncServiceInfo(svc_type, svc_name)
            loaded = await info.async_request(azc.zeroconf, int(min(timeout, 2.0) * 1000))
            if not loaded:
                continue
            v4_addrs = info.parsed_addresses(version=IPVersion.V4Only)
            non_link_local = [addr for addr in v4_addrs if not addr.startswith("169.254.")]
            chosen_addrs = non_link_local or v4_addrs
            if chosen_addrs:
                port = int(info.port) if info.port and 1 <= info.port <= 65535 else DEFAULT_PORT
                return chosen_addrs[0], port
        return None
    except Exception as exc:
        logger.debug("mDNS discovery failed (%s); falling back to cached host", exc)
        return None
    finally:
        if browser is not None:
            try:
                await browser.async_cancel()
            except Exception:
                pass
        if azc is not None:
            try:
                await azc.async_close()
            except Exception:
                pass


async def resolve_tablet_endpoint(
    config: AgentConfig,
    host_override: str | None = None,
    mdns_timeout: float = 3.0,
    mdns_fn: Callable[[float], Awaitable[tuple[str, int] | None]] | None = None,
    *,
    prefer_mdns: bool = False,
) -> tuple[str, int]:
    """Resolve tablet ``(host, port)`` with pinned ``last_host`` priority for paired agents."""
    if host_override is not None and host_override.strip():
        return parse_host_override(host_override, default_port=config.port)

    is_paired = bool(config.token and config.token.strip())
    pinned_host = config.last_host.strip() if config.last_host and config.last_host.strip() else None

    if is_paired and pinned_host is not None and not prefer_mdns:
        return pinned_host, config.port

    mdns_lookup = discover_via_mdns if mdns_fn is None else mdns_fn
    mdns_result = await mdns_lookup(mdns_timeout)
    if mdns_result is not None:
        return mdns_result

    if pinned_host is not None:
        return pinned_host, config.port

    raise DiscoveryError(
        "Tablet not found via mDNS (_vision-media._tcp.local.) or cached config.json; pass --host <IP>."
    )
