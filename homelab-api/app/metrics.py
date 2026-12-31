"""psutil tabanlı host metrikleri + opsiyonel Docker/systemd servis kontrolü.

Bu modüldeki hiçbir fonksiyon asla çökmez; sensör/CLI yoksa makul
varsayılanlar (0.0, "unknown") döner.
"""

from collections.abc import Iterable
from concurrent.futures import ThreadPoolExecutor
import shutil
import subprocess
import threading
import time

import psutil

from .config import get_settings
from .models import HostMetrics

# Bloklamayan CPU örneklemesi için minimum pencere ve eşzamanlılık kilidi
_CPU_SAMPLE_MIN_INTERVAL_SEC = 0.5
_cpu_lock = threading.Lock()
_cpu_last_value: float = 0.0
_cpu_last_sampled_at: float | None = None

# Servis durum önbelleği, single-flight tablosu ve sınırlı iş parçacığı havuzu
_ServicesCacheKey = tuple[tuple[str, ...], int]


class _InFlightServicesCheck:
    __slots__ = ("event", "result")

    def __init__(self) -> None:
        self.event = threading.Event()
        self.result: dict[str, str] = {}


_services_cache_lock = threading.Lock()
_services_cache: dict[_ServicesCacheKey, tuple[float, dict[str, str]]] = {}
_services_in_flight: dict[_ServicesCacheKey, _InFlightServicesCheck] = {}
_services_cache_generation: int = 0
_service_check_executor = ThreadPoolExecutor(max_workers=4, thread_name_prefix="service-check")


def invalidate_services_cache() -> None:
    """Servis durum önbelleğini sıfırlar; devam eden eski yenilemelerin önbelleği kirletmesini önler."""
    global _services_cache_generation
    with _services_cache_lock:
        _services_cache_generation += 1
        _services_cache.clear()
        _services_in_flight.clear()


def _prime_cpu_percent() -> None:
    """Modül yüklenirken psutil.cpu_percent(interval=None) başlangıç ölçümünü hazırlar."""
    try:
        psutil.cpu_percent(interval=None)
    except Exception:
        pass


_prime_cpu_percent()

# Tercih sırasına göre CPU/package/core sensör anahtarları
_PREFERRED_SENSOR_KEYS = (
    "coretemp",
    "k10temp",
    "cpu_thermal",
    "zenpower",
    "acpitz",
    "nvme",
    "drivetemp",
)


def _temperature_from_psutil() -> float | None:
    sensors = psutil.sensors_temperatures()
    if not sensors:
        return None
    for key in _PREFERRED_SENSOR_KEYS:
        entries = sensors.get(key)
        if entries:
            return float(entries[0].current)
    readings = [
        float(s.current)
        for entries in sensors.values()
        for s in entries
        if s.current is not None
    ]
    return max(readings) if readings else None


def _temperature_from_sysfs() -> float | None:
    try:
        with open("/sys/class/thermal/thermal_zone0/temp", "r", encoding="ascii") as f:
            value = float(f.read().strip())
    except (OSError, ValueError):
        return None
    if value > 1000:  # millicelsius cinsinden okunur
        value /= 1000.0
    return value


def get_temperature_c() -> float:
    """En uygun CPU/package/core sıcaklığı; sensör yoksa 0.0 döner."""
    for getter in (_temperature_from_psutil, _temperature_from_sysfs):
        try:
            temp = getter()
        except Exception:
            temp = None
        if temp is not None and -40.0 <= temp <= 150.0:  # makul aralık dışı değerleri reddet
            return temp
    return 0.0


def _get_cpu_percent() -> float:
    """Bloklamayan, kilitli ve en az 0.5 sn pencereli CPU yüzdesi okuyucu."""
    global _cpu_last_value, _cpu_last_sampled_at
    with _cpu_lock:
        now = time.monotonic()
        if (
            _cpu_last_sampled_at is None
            or (now - _cpu_last_sampled_at) >= _CPU_SAMPLE_MIN_INTERVAL_SEC
        ):
            try:
                _cpu_last_value = float(psutil.cpu_percent(interval=None))
                _cpu_last_sampled_at = now
            except Exception:
                return 0.0
        return _cpu_last_value


def get_host_metrics() -> HostMetrics:
    cpu_percent = _get_cpu_percent()
    vm = psutil.virtual_memory()
    disk = psutil.disk_usage("/")
    uptime_hours = int((time.time() - psutil.boot_time()) / 3600)
    return HostMetrics(
        cpu_percent=round(cpu_percent, 1),
        ram_used_mb=int(vm.used / (1024 * 1024)),
        ram_total_mb=int(vm.total / (1024 * 1024)),
        temp_c=round(get_temperature_c(), 1),
        disk_used_percent=round(float(disk.percent), 1),
        uptime_hours=uptime_hours,
    )


def _docker_service_status(name: str, timeout: int) -> str | None:
    """Docker konteyner durumunu döner; bu isimde konteyner yoksa None."""
    if shutil.which("docker") is None:
        return None
    try:
        result = subprocess.run(
            ["docker", "inspect", "-f", "{{.State.Status}}", name],
            capture_output=True,
            text=True,
            timeout=timeout,
            shell=False,
            check=False,
        )
    except (subprocess.TimeoutExpired, OSError):
        return None
    if result.returncode != 0:
        return None
    status = result.stdout.strip()
    if not status:
        return None
    return "running" if status == "running" else "stopped"


def _systemd_service_status(name: str, timeout: int) -> str | None:
    if shutil.which("systemctl") is None:
        return None
    try:
        result = subprocess.run(
            ["systemctl", "is-active", name],
            capture_output=True,
            text=True,
            timeout=timeout,
            shell=False,
            check=False,
        )
    except (subprocess.TimeoutExpired, OSError):
        return None
    state = result.stdout.strip()
    if state == "active":
        return "running"
    if state in ("inactive", "failed", "deactivating"):
        return "stopped"
    return None


def check_service(name: str, timeout: int = 10) -> str:
    """Önce Docker, sonra systemd; ikisi de yoksa/erişilemiyorsa 'unknown'."""
    for checker in (_docker_service_status, _systemd_service_status):
        try:
            status = checker(name, timeout)
        except Exception:
            status = None
        if status is not None:
            return status
    return "unknown"


def _docker_services_status(
    names: list[str], timeout: int, *, _check_which: bool = True
) -> dict[str, str]:
    """Tek `docker inspect` çağrısıyla birden fazla konteyner durumunu döner."""
    if not names or (_check_which and shutil.which("docker") is None):
        return {}
    try:
        result = subprocess.run(
            ["docker", "inspect", "-f", "{{.Name}}\t{{.State.Status}}", *names],
            capture_output=True,
            text=True,
            timeout=timeout,
            shell=False,
            check=False,
        )
    except (subprocess.TimeoutExpired, OSError):
        return {}
    statuses: dict[str, str] = {}
    for raw_line in (result.stdout or "").splitlines():
        if "\t" not in raw_line:
            continue
        raw_name, raw_status = raw_line.split("\t", 1)
        container_name = raw_name.strip().lstrip("/")
        status = raw_status.strip()
        if not container_name or not status:
            continue
        statuses[container_name] = "running" if status == "running" else "stopped"
    return statuses


def _systemd_services_status(
    names: list[str], timeout: int, *, _check_which: bool = True
) -> dict[str, str]:
    """Tek `systemctl is-active` çağrısıyla birden fazla birim durumunu döner."""
    if not names or (_check_which and shutil.which("systemctl") is None):
        return {}
    try:
        result = subprocess.run(
            ["systemctl", "is-active", *names],
            capture_output=True,
            text=True,
            timeout=timeout,
            shell=False,
            check=False,
        )
    except (subprocess.TimeoutExpired, OSError):
        return {}
    lines = (result.stdout or "").splitlines()
    if len(lines) != len(names):
        return {}
    statuses: dict[str, str] = {}
    for name, raw_line in zip(names, lines):
        state = raw_line.strip()
        if state == "active":
            statuses[name] = "running"
        elif state in ("inactive", "failed", "deactivating"):
            statuses[name] = "stopped"
    return statuses


def _fetch_services_status(unique_names: list[str], timeout: int) -> dict[str, str]:
    """Docker ve systemd kontrollerini mevcutsa paralel yürütür; Docker durumuna öncelik verir."""
    try:
        has_docker = shutil.which("docker") is not None
    except Exception:
        has_docker = False
    try:
        has_systemd = shutil.which("systemctl") is not None
    except Exception:
        has_systemd = False

    if has_docker and has_systemd:
        docker_future = _service_check_executor.submit(
            _docker_services_status, unique_names, timeout, _check_which=False
        )
        systemd_future = _service_check_executor.submit(
            _systemd_services_status, unique_names, timeout, _check_which=False
        )
        try:
            systemd_statuses = systemd_future.result()
        except Exception:
            systemd_statuses = {}
        try:
            docker_statuses = docker_future.result()
        except Exception:
            docker_statuses = {}
        resolved: dict[str, str] = {}
        resolved.update(systemd_statuses)
        resolved.update(docker_statuses)
        return resolved

    if has_docker:
        try:
            return _docker_services_status(unique_names, timeout, _check_which=False)
        except Exception:
            return {}

    if has_systemd:
        try:
            return _systemd_services_status(unique_names, timeout, _check_which=False)
        except Exception:
            return {}

    return {}


def check_services(
    names: Iterable[str], timeout: int = 10, ttl_seconds: float | None = None
) -> list[tuple[str, str]]:
    """Servis durumlarını TTL önbellekli, single-flight ve paralel Docker/systemd çağrılarıyla çözümler.

    `names` sırasını koruyarak her servis için `(name, status)` ikilisi döner.
    Durum değeri her zaman 'running', 'stopped' veya 'unknown' olur.
    """
    name_list = list(names)
    if not name_list:
        return []

    unique_names = list(dict.fromkeys(name_list))
    ttl = get_settings().services_cache_ttl if ttl_seconds is None else ttl_seconds
    cache_key: _ServicesCacheKey = (tuple(unique_names), timeout)

    with _services_cache_lock:
        if ttl > 0:
            cached = _services_cache.get(cache_key)
            if cached is not None:
                cached_at, cached_resolved = cached
                if (time.monotonic() - cached_at) < ttl:
                    return [(name, cached_resolved.get(name, "unknown")) for name in name_list]

        existing_in_flight = _services_in_flight.get(cache_key)
        if existing_in_flight is not None:
            in_flight = existing_in_flight
            is_leader = False
            generation = 0
        else:
            in_flight = _InFlightServicesCheck()
            _services_in_flight[cache_key] = in_flight
            is_leader = True
            generation = _services_cache_generation

    if not is_leader:
        in_flight.event.wait()
        resolved = in_flight.result
        return [(name, resolved.get(name, "unknown")) for name in name_list]

    resolved: dict[str, str] = {}
    try:
        resolved = _fetch_services_status(unique_names, timeout)
    except Exception:
        resolved = {}
    finally:
        in_flight.result = resolved
        with _services_cache_lock:
            if _services_in_flight.get(cache_key) is in_flight:
                del _services_in_flight[cache_key]
            if ttl > 0 and _services_cache_generation == generation:
                _services_cache[cache_key] = (time.monotonic(), dict(resolved))
        in_flight.event.set()

    return [(name, resolved.get(name, "unknown")) for name in name_list]
