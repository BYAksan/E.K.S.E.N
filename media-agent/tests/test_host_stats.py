from vision_media_agent.host_stats import HostStatsReader


def _write(root, path, text):
    target = root / path
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text)


def test_reports_usage_between_two_polls(tmp_path):
    _write(tmp_path, "proc/stat", "cpu 100 0 0 900 0 0 0 0\n")
    _write(tmp_path, "proc/meminfo", "MemTotal: 8192000 kB\nMemAvailable: 4096000 kB\n")
    _write(tmp_path, "proc/uptime", "7200.0 1.0\n")
    _write(tmp_path, "sys/class/power_supply/BAT0/capacity", "81\n")
    _write(tmp_path, "sys/class/power_supply/BAT0/status", "Discharging\n")
    reader = HostStatsReader(str(tmp_path), platform="linux")

    assert reader.poll() is None
    _write(tmp_path, "proc/stat", "cpu 150 0 0 950 0 0 0 0\n")
    stats = reader.poll()

    assert stats["cpu_percent"] == 50.0
    assert stats["ram_used_mb"] == 4000
    assert stats["ram_total_mb"] == 8000
    assert stats["uptime_hours"] == 2.0
    assert stats["battery_percent"] == 81
    assert stats["charging"] is False


def test_is_silent_on_other_systems(tmp_path):
    assert HostStatsReader(str(tmp_path), platform="darwin").poll() is None
