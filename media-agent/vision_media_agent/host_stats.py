"""CPU, memory, disk and battery readings sent to the tablet's Homelab screen (Linux and Windows)."""

from __future__ import annotations

import shutil
import sys
from pathlib import Path
from typing import Any


class HostStatsReader:
    """Reads /proc and /sys; returns None where that is not possible."""

    def __init__(self, root: str = "/", platform: str = sys.platform) -> None:
        self._root = Path(root)
        self._linux = platform.startswith("linux")
        self._windows = platform == "win32"
        self._previous: tuple[int, int] | None = None

    def _read(self, path: str) -> str:
        return (self._root / path).read_text(encoding="utf-8")

    def _cpu_times(self) -> tuple[int, int]:
        values = [int(v) for v in self._read("proc/stat").splitlines()[0].split()[1:9]]
        return sum(values), values[3] + values[4]  # total, idle + iowait

    def _poll_windows(self) -> dict[str, Any] | None:
        import ctypes

        class FileTime(ctypes.Structure):
            _fields_ = [("low", ctypes.c_uint32), ("high", ctypes.c_uint32)]

            def value(self) -> int:
                return (self.high << 32) | self.low

        class Memory(ctypes.Structure):
            _fields_ = [("length", ctypes.c_uint32), ("load", ctypes.c_uint32)] + [
                (name, ctypes.c_uint64)
                for name in ("total", "available", "tp", "ap", "tv", "av", "aev")
            ]

        class Power(ctypes.Structure):
            _fields_ = [("ac", ctypes.c_ubyte), ("flag", ctypes.c_ubyte), ("percent", ctypes.c_ubyte),
                        ("saver", ctypes.c_ubyte), ("life", ctypes.c_uint32), ("full", ctypes.c_uint32)]

        kernel = ctypes.windll.kernel32  # type: ignore[attr-defined]
        idle_t, kernel_t, user_t = FileTime(), FileTime(), FileTime()
        if not kernel.GetSystemTimes(ctypes.byref(idle_t), ctypes.byref(kernel_t), ctypes.byref(user_t)):
            return None
        total, idle = kernel_t.value() + user_t.value(), idle_t.value()  # kernel time includes idle
        previous, self._previous = self._previous, (total, idle)
        if previous is None or total <= previous[0]:
            return None
        memory = Memory(length=ctypes.sizeof(Memory))
        if not kernel.GlobalMemoryStatusEx(ctypes.byref(memory)):
            return None
        kernel.GetTickCount64.restype = ctypes.c_uint64
        disk = shutil.disk_usage("C:\\")
        busy = 1.0 - (idle - previous[1]) / (total - previous[0])
        payload: dict[str, Any] = {
            "type": "host_stats",
            "cpu_percent": round(max(0.0, min(1.0, busy)) * 100, 1),
            "ram_used_mb": (memory.total - memory.available) // (1024 * 1024),
            "ram_total_mb": memory.total // (1024 * 1024),
            "disk_used_percent": round(disk.used * 100 / disk.total, 1),
            "uptime_hours": round(kernel.GetTickCount64() / 3_600_000, 2),
        }
        power = Power()
        if kernel.GetSystemPowerStatus(ctypes.byref(power)) and power.percent <= 100 and power.flag != 128:
            payload["battery_percent"] = int(power.percent)
            payload["charging"] = power.ac == 1
        return payload

    def poll(self) -> dict[str, Any] | None:
        if self._windows:
            try:
                return self._poll_windows()
            except (OSError, AttributeError, ZeroDivisionError):
                return None
        if not self._linux:
            return None
        try:
            total, idle = self._cpu_times()
            previous, self._previous = self._previous, (total, idle)
            if previous is None or total <= previous[0]:
                return None
            busy = 1.0 - (idle - previous[1]) / (total - previous[0])

            memory = {}
            for line in self._read("proc/meminfo").splitlines():
                key, _, rest = line.partition(":")
                memory[key] = int(rest.split()[0])
            disk = shutil.disk_usage(self._root)

            payload: dict[str, Any] = {
                "type": "host_stats",
                "cpu_percent": round(max(0.0, min(1.0, busy)) * 100, 1),
                "ram_used_mb": (memory["MemTotal"] - memory["MemAvailable"]) // 1024,
                "ram_total_mb": memory["MemTotal"] // 1024,
                "disk_used_percent": round(disk.used * 100 / (disk.used + disk.free), 1),
                "uptime_hours": round(float(self._read("proc/uptime").split()[0]) / 3600, 2),
            }
        except (OSError, ValueError, KeyError, IndexError, ZeroDivisionError):
            return None
        for supply in sorted(self._root.glob("sys/class/power_supply/BAT*")):
            try:
                payload["battery_percent"] = int((supply / "capacity").read_text().strip())
                payload["charging"] = (supply / "status").read_text().strip() != "Discharging"
                break
            except (OSError, ValueError):
                continue
        return payload
