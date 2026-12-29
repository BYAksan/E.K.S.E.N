"""Pydantic v2 şemaları — tabletin beklediği JSON sözleşmesi.

Alan adları Android `HomelabJsonParser` tarafından okunan snake_case
alanlarla aynıdır: cpu_percent, ram_used_mb, ram_total_mb, temp_c,
disk_used_percent, uptime_hours, confirm_required, change_percent vb.
"""

from typing import Literal

from pydantic import BaseModel, field_validator

# Android tarafı (HomelabJsonParser) `priority` alanını aynı değerlerle okur:
# "critical" | "high" | "normal" (bilinmeyen/boş değer "normal" sayılır).
NotificationPriority = Literal["critical", "high", "normal"]


class HostMetrics(BaseModel):
    cpu_percent: float
    ram_used_mb: int
    ram_total_mb: int
    temp_c: float
    disk_used_percent: float
    uptime_hours: int


class ServiceItem(BaseModel):
    name: str
    status: str
    url: str | None = None
    subtitle: str | None = None
    icon_key: str = ""


class AppShortcutItem(BaseModel):
    id: str
    title: str
    subtitle: str = ""
    url: str
    icon_key: str = "web"


class ActionItem(BaseModel):
    id: str
    label: str
    category: str
    confirm_required: bool


class TodoItem(BaseModel):
    id: str
    title: str
    done: bool
    due_time: str | None = None
    category: str | None = None


class NotificationItem(BaseModel):
    id: str
    source: str
    title: str
    body: str
    timestamp: str
    priority: NotificationPriority = "normal"


class TickerItem(BaseModel):
    symbol: str
    price: float
    change_percent: float


class NewsItem(BaseModel):
    title: str
    source: str
    url: str


class HomelabState(BaseModel):
    timestamp: str
    host: HostMetrics
    services: list[ServiceItem]
    actions: list[ActionItem]
    todos: list[TodoItem]
    notifications: list[NotificationItem] = []
    tickers: list[TickerItem] = []
    news: list[NewsItem] = []
    apps: list[AppShortcutItem] = []


class ActionResult(BaseModel):
    ok: bool
    message: str


class NotificationCreate(BaseModel):
    source: str
    title: str
    body: str = ""
    priority: NotificationPriority = "normal"
    timestamp: str | None = None

    @field_validator("source", "title")
    @classmethod
    def must_not_be_blank(cls, v: str) -> str:
        v = v.strip()
        if not v:
            raise ValueError("boş olamaz")
        return v


class TodoCreate(BaseModel):
    title: str
    due_time: str | None = None
    category: str | None = None

    @field_validator("title")
    @classmethod
    def title_must_not_be_blank(cls, v: str) -> str:
        v = v.strip()
        if not v:
            raise ValueError("title boş olamaz")
        return v
