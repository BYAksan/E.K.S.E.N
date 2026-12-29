"""Tests for meeting/microphone presence detection (Windows ConsentStore & Linux pactl/wpctl)."""

from __future__ import annotations

import sys
import types

import pytest

from vision_media_agent.presence import (
    PresenceReader,
    PresenceState,
    detect_windows_presence,
    normalize_presence_app,
    parse_pactl_source_outputs,
    parse_wpctl_status_capture,
)


def test_normalize_presence_app_and_parsers() -> None:
    assert normalize_presence_app("MSTeams_8wekyb3d8bbwe") == "Teams"
    assert normalize_presence_app("C:#Program Files#Google#Chrome#Application#chrome.exe") == "Chrome"
    assert normalize_presence_app("zoom.exe") == "Zoom"

    pactl_out = """
Source Output #42
    properties:
        application.name = "PulseAudio Volume Control"
        media.name = "Peak detect"

Source Output #43
    properties:
        application.name = "Google Chrome"
        media.name = "Audio Capture"
"""
    st = parse_pactl_source_outputs(pactl_out)
    assert st == PresenceState(in_meeting=True, mic_active=True, app="Chrome")
    assert parse_pactl_source_outputs("") == PresenceState()

    wpctl_out = """
Audio
 ├─ Sinks:
 │  *   45. Built-in Audio
 └─ Streams:
        78. Zoom
             79. input_FL       < ALC256:capture_FL [active]
Video
 └─ Streams:
"""
    st2 = parse_wpctl_status_capture(wpctl_out)
    assert st2 == PresenceState(in_meeting=True, mic_active=True, app="Zoom")


def test_detect_windows_presence_reads_consent_store(monkeypatch: pytest.MonkeyPatch) -> None:
    fake_tree = {
        "MSTeams_8wekyb3d8bbwe": {"LastUsedTimeStart": 100, "LastUsedTimeStop": 200},
        "NonPackaged": {
            "C:#Program Files#Zoom#Zoom.exe": {"LastUsedTimeStart": 500, "LastUsedTimeStop": 0},
        },
    }

    class _FakeKey:
        def __init__(self, data):
            self.data = data

    class _FakeWinreg:
        HKEY_CURRENT_USER = object()
        KEY_READ = 1

        @staticmethod
        def OpenKey(parent, name, _res, _access):
            if parent is _FakeWinreg.HKEY_CURRENT_USER:
                return _FakeKey(fake_tree)
            if name in parent.data:
                return _FakeKey(parent.data[name])
            raise OSError("missing")

        @staticmethod
        def EnumKey(key, idx):
            keys = [k for k, v in key.data.items() if isinstance(v, dict)]
            if idx >= len(keys):
                raise OSError("end")
            return keys[idx]

        @staticmethod
        def QueryValueEx(key, value_name):
            if value_name in key.data:
                return key.data[value_name], 11
            raise OSError("missing")

        @staticmethod
        def CloseKey(_key):
            return None

    monkeypatch.setitem(sys.modules, "winreg", _FakeWinreg)
    st = detect_windows_presence()
    assert st == PresenceState(in_meeting=True, mic_active=True, app="Zoom")


def test_presence_reader_delta_emission() -> None:
    state_holder = [PresenceState()]
    reader = PresenceReader(platform="linux", detect_fn=lambda: state_holder[0])

    assert reader.poll_if_changed(force=True) == {
        "type": "presence",
        "in_meeting": False,
        "mic_active": False,
        "app": "",
    }
    assert reader.poll_if_changed(force=False) is None

    state_holder[0] = PresenceState(in_meeting=True, mic_active=True, app="Teams")
    assert reader.poll_if_changed(force=False) == {
        "type": "presence",
        "in_meeting": True,
        "mic_active": True,
        "app": "Teams",
    }
    assert reader.poll_if_changed(force=False) is None
