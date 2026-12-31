"""Shared pytest fixtures for Vision Stage 9 E2E suite."""

from __future__ import annotations

import os
from collections.abc import Iterator
from pathlib import Path

import pytest

from helpers import (
    ANDROID_ROOT,
    E2E_DIR,
    MEDIA_AGENT_ROOT,
    PROJECT_ROOT,
    JvmBridgeServer,
    ReferenceTabletServer,
    compile_jvm_bridge,
    ensure_debug_apk,
    ensure_gradle_unit_tests,
    get_connected_adb_serial,
)


@pytest.fixture(scope="session")
def project_root() -> Path:
    return PROJECT_ROOT


@pytest.fixture(scope="session")
def android_root() -> Path:
    return ANDROID_ROOT


@pytest.fixture(scope="session")
def media_agent_root() -> Path:
    return MEDIA_AGENT_ROOT


@pytest.fixture(scope="session")
def e2e_dir() -> Path:
    return E2E_DIR


@pytest.fixture(scope="session")
def jvm_bridge_dir(tmp_path_factory: pytest.TempPathFactory) -> Path:
    build_dir = tmp_path_factory.mktemp("jvm_bridge_classes")
    return compile_jvm_bridge(build_dir)


@pytest.fixture(scope="session")
def gradle_results() -> dict:
    return ensure_gradle_unit_tests()


@pytest.fixture(scope="session")
def debug_apk() -> Path:
    return ensure_debug_apk()


@pytest.fixture
def ref_server() -> Iterator[ReferenceTabletServer]:
    srv = ReferenceTabletServer()
    srv.start()
    try:
        yield srv
    finally:
        srv.stop()


@pytest.fixture
def jvm_server(jvm_bridge_dir: Path) -> Iterator[JvmBridgeServer]:
    srv = JvmBridgeServer(jvm_bridge_dir)
    srv.start()
    try:
        yield srv
    finally:
        srv.stop()


@pytest.fixture
def isolated_home(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> Path:
    home_dir = tmp_path / "home"
    xdg_dir = home_dir / ".config"
    xdg_dir.mkdir(parents=True, exist_ok=True)
    monkeypatch.setenv("HOME", str(home_dir))
    monkeypatch.setenv("XDG_CONFIG_HOME", str(xdg_dir))
    return home_dir


@pytest.fixture
def isolated_config_path(isolated_home: Path) -> Path:
    return isolated_home / ".config" / "vision-media-agent" / "config.json"


@pytest.fixture
def adb_serial() -> str:
    serial = get_connected_adb_serial()
    if serial:
        return serial
    if os.environ.get("E2E_REQUIRE_ADB", "0") == "1":
        pytest.fail("E2E_REQUIRE_ADB=1 set, but no connected ADB device was found.")
    pytest.skip("No ADB device attached — live SM-T530 checks skipped (never fabricated)")
