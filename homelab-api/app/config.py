"""Ortam değişkeni ayarları (.env desteği).

`load_dotenv` yalnızca bir kez (import anında) çağrılır ve mevcut ortam
değişkenlerini asla ezmez; bu sayede testlerde `monkeypatch.setenv` her zaman
etkili olur.
"""

import json
import os
from dataclasses import dataclass

from dotenv import load_dotenv

load_dotenv()


@dataclass(frozen=True)
class Settings:
    api_key: str | None
    port: int
    todos_file: str
    notifications_file: str
    monitored_services: tuple[str, ...]
    enable_docker_actions: bool
    docker_timeout: int
    services_cache_ttl: float = 5.0
    apps_json: str = ""


def _parse_bool(value: str) -> bool:
    return value.strip().lower() in ("1", "true", "yes", "on")


def get_settings() -> Settings:
    """Her çağrıda güncel ortam değişkenlerini okur (test uyumlu, cache yok)."""
    services = os.environ.get("MONITORED_SERVICES", "adguard,jellyfin,nginx")
    return Settings(
        api_key=os.environ.get("HOMELAB_API_KEY") or None,
        port=int(os.environ.get("HOMELAB_PORT", "8080")),
        todos_file=os.environ.get("TODOS_FILE", "data/todos.json"),
        notifications_file=os.environ.get("NOTIFICATIONS_FILE", "data/notifications.json"),
        monitored_services=tuple(s.strip() for s in services.split(",") if s.strip()),
        enable_docker_actions=_parse_bool(os.environ.get("ENABLE_DOCKER_ACTIONS", "false")),
        docker_timeout=int(os.environ.get("DOCKER_TIMEOUT_SECONDS", "10")),
        services_cache_ttl=float(os.environ.get("SERVICES_CACHE_TTL_SECONDS", "5.0")),
        apps_json=os.environ.get("HOMELAB_APPS_JSON", ""),
    )


def parse_configured_apps(raw_json: str) -> list[dict]:
    """HOMELAB_APPS_JSON içinden yalnızca http/https URL'li geçerli uygulamaları döner."""
    if not raw_json or not raw_json.strip():
        return []
    try:
        data = json.loads(raw_json)
    except (ValueError, TypeError):
        return []
    if not isinstance(data, list):
        return []
    out: list[dict] = []
    for idx, item in enumerate(data):
        if not isinstance(item, dict):
            continue
        title = str(item.get("title") or item.get("name") or "").strip()
        url = str(item.get("url") or "").strip()
        lower = url.lower()
        if not title or not (lower.startswith("http://") or lower.startswith("https://")):
            continue
        authority = url.split("://", 1)[1].split("/", 1)[0].split("?", 1)[0].split("#", 1)[0]
        if not authority or " " in authority:
            continue
        out.append(
            {
                "id": str(item.get("id") or f"homelab_app_{idx}").strip() or f"homelab_app_{idx}",
                "title": title,
                "subtitle": str(item.get("subtitle") or "").strip(),
                "url": url,
                "icon_key": str(item.get("icon_key") or item.get("iconKey") or "web").strip() or "web",
            }
        )
    return out
