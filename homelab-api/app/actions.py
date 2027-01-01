"""Sunucu tarafı allowlist aksiyonları.

GÜVENLİK KURALI: Tabletten gelen `action_id` asla shell'e verilmez
(`shell=True` asla kullanılmaz). Yalnızca bu modülde tanımlı
`ALLOWED_ACTIONS` kimlikleri çalıştırılabilir; tanımlı olmayan bir
kimlik `run_action` içinde `None` döner ve çağr tarafı 404 üretir.
"""

import shutil
import subprocess
from collections.abc import Callable
from dataclasses import dataclass

import psutil

from .config import get_settings
from .metrics import invalidate_services_cache
from .models import ActionItem, ActionResult


@dataclass(frozen=True)
class ActionDef:
    id: str
    label: str
    category: str
    confirm_required: bool
    handler: Callable[[], ActionResult]


def _disk_summary() -> ActionResult:
    usage = psutil.disk_usage("/")
    used_gb = usage.used / (1024**3)
    total_gb = usage.total / (1024**3)
    free_gb = usage.free / (1024**3)
    return ActionResult(
        ok=True,
        message=(
            f"Disk özeti: {used_gb:.1f} GB kullanımda, toplam {total_gb:.1f} GB, "
            f"boş {free_gb:.1f} GB (doluluk %{usage.percent:.1f})."
        ),
    )


def _memory_summary() -> ActionResult:
    vm = psutil.virtual_memory()
    sm = psutil.swap_memory()
    return ActionResult(
        ok=True,
        message=(
            f"RAM: {vm.used / (1024**3):.2f} GB / {vm.total / (1024**3):.2f} GB "
            f"(%{vm.percent:.1f} dolu). Swap: {sm.used / (1024**3):.2f} GB / "
            f"{sm.total / (1024**3):.2f} GB."
        ),
    )


def _docker_status() -> ActionResult:
    if shutil.which("docker") is None:
        return ActionResult(ok=False, message="Docker CLI bulunamadı; konteyner durumu alınamadı.")
    settings = get_settings()
    try:
        result = subprocess.run(
            ["docker", "ps", "-q"],
            capture_output=True,
            text=True,
            timeout=settings.docker_timeout,
            shell=False,
            check=False,
        )
    except subprocess.TimeoutExpired:
        return ActionResult(ok=False, message="Docker sorgusu zaman aşımına uğradı.")
    except OSError as exc:
        return ActionResult(ok=False, message=f"Docker çağrısı başlatılamadı: {exc}")
    if result.returncode != 0:
        return ActionResult(ok=False, message=f"Docker sorgusu başarısız: {result.stderr.strip()[:200]}")
    running = len([line for line in result.stdout.splitlines() if line.strip()])
    return ActionResult(ok=True, message=f"Çalışan konteyner sayısı: {running}.")


def _restart_jellyfin() -> ActionResult:
    settings = get_settings()
    if not settings.enable_docker_actions:
        return ActionResult(
            ok=False,
            message="Docker aksiyonları ENABLE_DOCKER_ACTIONS=true ile etkinleştirilmelidir.",
        )
    if shutil.which("docker") is None:
        return ActionResult(ok=False, message="Docker CLI bulunamadı; yeniden başlatma yapılamadı.")
    try:
        result = subprocess.run(
            ["docker", "restart", "jellyfin"],
            capture_output=True,
            text=True,
            timeout=settings.docker_timeout,
            shell=False,
            check=False,
        )
    except subprocess.TimeoutExpired:
        return ActionResult(ok=False, message="docker restart zaman aşımına uğradı.")
    except OSError as exc:
        return ActionResult(ok=False, message=f"docker restart başlatılamadı: {exc}")
    if result.returncode == 0:
        return ActionResult(ok=True, message="Jellyfin konteyneri yeniden başlatıldı.")
    return ActionResult(ok=False, message=f"docker restart başarısız: {result.stderr.strip()[:200]}")


ALLOWED_ACTIONS: dict[str, ActionDef] = {
    "disk_summary": ActionDef("disk_summary", "Disk Kullanım Özeti", "info", False, _disk_summary),
    "memory_summary": ActionDef("memory_summary", "Bellek Özeti", "info", False, _memory_summary),
    "docker_status": ActionDef("docker_status", "Konteyner Durumu", "service", False, _docker_status),
    "restart_jellyfin": ActionDef("restart_jellyfin", "Jellyfin Yeniden Başlat", "service", True, _restart_jellyfin),
}


def list_actions() -> list[ActionItem]:
    return [
        ActionItem(id=a.id, label=a.label, category=a.category, confirm_required=a.confirm_required)
        for a in ALLOWED_ACTIONS.values()
    ]


def run_action(action_id: str) -> ActionResult | None:
    """Yalnızca allowlist'te tanımlı kimliği çalıştırır; aksi halde None."""
    action = ALLOWED_ACTIONS.get(action_id)
    if action is None:
        return None
    try:
        return action.handler()
    except Exception as exc:  # bir aksiyon asla uygulamayı çökertmez
        return ActionResult(ok=False, message=f"Aksiyon hatası: {exc}")
    finally:
        if action.category == "service":
            invalidate_services_cache()
