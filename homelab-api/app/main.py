"""Homelab API — FastAPI uygulaması.

Güvenlik: tüm `/api/*` uçları `X-API-Key` başlığını zorunlu kılar
(`secrets.compare_digest` ile zamanlama saldırısına karşı güvenli).
`GET /health` kimlik doğrulaması gerektirmez (Docker healthcheck için).
Sunucu tabletten asla serbest shell komutu almaz; yalnızca `app/actions.py`
içindeki allowlist aksiyon kimlikleri çalışır.
"""

import logging
import secrets
from datetime import datetime, timezone
from typing import Annotated

from fastapi import Depends, FastAPI, Header, HTTPException

from .actions import list_actions, run_action
from .config import get_settings, parse_configured_apps
from .metrics import check_services, get_host_metrics
from .models import ActionResult, AppShortcutItem, HomelabState, NotificationCreate, NotificationItem, ServiceItem, TodoCreate, TodoItem
from .notifications import NotificationStore
from .todos import TodoStore

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("homelab-api")

app = FastAPI(title="Homelab API", version="1.0.0")

if not get_settings().api_key:
    logger.warning(
        "HOMELAB_API_KEY ortam değişkeni ayarlanmamış! Tüm /api/* istekleri "
        "503 dönecek. Lütfen .env oluşturun (bkz. .env.example)."
    )

# Yollar her işlemde güncel ayarlardan çözümlenir (testlerde monkeypatch uyumlu)
todo_store = TodoStore(path_provider=lambda: get_settings().todos_file)
notification_store = NotificationStore(path_provider=lambda: get_settings().notifications_file)


def verify_api_key(x_api_key: Annotated[str | None, Header()] = None) -> None:
    settings = get_settings()
    if not settings.api_key:
        raise HTTPException(status_code=503, detail="Server misconfigured: HOMELAB_API_KEY is not set")
    if x_api_key is None or not secrets.compare_digest(x_api_key, settings.api_key):
        raise HTTPException(status_code=401, detail="Invalid or missing API key")


ApiKeyDep = Depends(verify_api_key)


@app.get("/health")
def health() -> dict:
    return {"status": "ok"}


@app.get("/api/state", response_model=HomelabState, dependencies=[ApiKeyDep])
def get_state() -> HomelabState:
    settings = get_settings()
    return HomelabState(
        timestamp=datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        host=get_host_metrics(),
        services=[
            ServiceItem(name=name, status=status)
            for name, status in check_services(
                settings.monitored_services,
                settings.docker_timeout,
                ttl_seconds=settings.services_cache_ttl,
            )
        ],
        actions=list_actions(),
        todos=todo_store.list(),
        notifications=notification_store.list(),
        tickers=[],
        news=[],
        apps=[AppShortcutItem(**item) for item in parse_configured_apps(settings.apps_json)],
    )


@app.post("/api/actions/{action_id}", response_model=ActionResult, dependencies=[ApiKeyDep])
def execute_action(action_id: str) -> ActionResult:
    result = run_action(action_id)
    if result is None:
        raise HTTPException(status_code=404, detail="Unknown action")
    return result


@app.post("/api/todos", response_model=TodoItem, status_code=201, dependencies=[ApiKeyDep])
def create_todo(payload: TodoCreate) -> TodoItem:
    return todo_store.add(payload.title, due_time=payload.due_time, category=payload.category)


@app.post("/api/todos/{todo_id}/toggle", response_model=TodoItem, dependencies=[ApiKeyDep])
def toggle_todo(todo_id: str) -> TodoItem:
    item = todo_store.toggle(todo_id)
    if item is None:
        raise HTTPException(status_code=404, detail="Todo not found")
    return item


@app.delete("/api/todos/{todo_id}", dependencies=[ApiKeyDep])
def delete_todo(todo_id: str) -> dict:
    if not todo_store.delete(todo_id):
        raise HTTPException(status_code=404, detail="Todo not found")
    return {"ok": True}


@app.post("/api/notifications", response_model=NotificationItem, status_code=201, dependencies=[ApiKeyDep])
def create_notification(payload: NotificationCreate) -> NotificationItem:
    return notification_store.add(
        payload.source,
        payload.title,
        body=payload.body,
        priority=payload.priority,
        timestamp=payload.timestamp,
    )


@app.delete("/api/notifications/{notification_id}", dependencies=[ApiKeyDep])
def delete_notification(notification_id: str) -> dict:
    if not notification_store.delete(notification_id):
        raise HTTPException(status_code=404, detail="Notification not found")
    return {"ok": True}


@app.delete("/api/notifications", dependencies=[ApiKeyDep])
def clear_notifications() -> dict:
    return {"ok": True, "cleared": notification_store.clear()}
