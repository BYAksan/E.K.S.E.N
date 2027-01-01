"""Kapsamlı pytest + TestClient testleri.

Çalıştırma: homelab-api/ dizininde `python -m pytest -v`.
Her test `tmp_path` içinde izole TODOS_FILE ve NOTIFICATIONS_FILE kullanır.
"""

import os
import subprocess
import threading
import time

# Uygulama import edilmeden önce test anahtarı tanımlanır
os.environ["HOMELAB_API_KEY"] = "test-secret-key"
os.environ["ENABLE_DOCKER_ACTIONS"] = "false"
os.environ["DOCKER_TIMEOUT_SECONDS"] = "2"

import pytest
from fastapi.testclient import TestClient

from app import metrics
from app.main import app

API_KEY = "test-secret-key"
AUTH = {"X-API-Key": API_KEY}


@pytest.fixture(autouse=True)
def isolated_data_files(tmp_path, monkeypatch):
    """Her test için izole TODOS_FILE, NOTIFICATIONS_FILE ve temiz servis önbelleği."""
    monkeypatch.setenv("TODOS_FILE", str(tmp_path / "todos.json"))
    monkeypatch.setenv("NOTIFICATIONS_FILE", str(tmp_path / "notifications.json"))
    metrics.invalidate_services_cache()
    yield
    metrics.invalidate_services_cache()


@pytest.fixture()
def client():
    return TestClient(app)


# --- GET /health ---


def test_health_requires_no_auth(client):
    r = client.get("/health")
    assert r.status_code == 200
    assert r.json() == {"status": "ok"}


# --- Kimlik doğrulama ---


def test_state_without_api_key_returns_401(client):
    r = client.get("/api/state")
    assert r.status_code == 401
    assert r.json() == {"detail": "Invalid or missing API key"}


def test_state_with_wrong_api_key_returns_401(client):
    r = client.get("/api/state", headers={"X-API-Key": "wrong-key"})
    assert r.status_code == 401
    assert r.json() == {"detail": "Invalid or missing API key"}


def test_all_api_endpoints_require_auth(client):
    assert client.get("/api/state").status_code == 401
    assert client.post("/api/actions/disk_summary").status_code == 401
    assert client.post("/api/todos", json={"title": "x"}).status_code == 401
    assert client.post("/api/todos/abc/toggle").status_code == 401
    assert client.delete("/api/todos/abc").status_code == 401
    assert client.post("/api/notifications", json={"source": "s", "title": "t"}).status_code == 401
    assert client.delete("/api/notifications").status_code == 401
    assert client.delete("/api/notifications/abc").status_code == 401


# --- GET /api/state sözleşmesi ---


def test_state_ok_and_contract_types(client):
    r = client.get("/api/state", headers=AUTH)
    assert r.status_code == 200
    body = r.json()

    for key in ("timestamp", "host", "services", "actions", "todos", "notifications", "tickers", "news"):
        assert key in body, f"eksik alan: {key}"

    assert isinstance(body["timestamp"], str) and body["timestamp"].endswith("Z")

    host = body["host"]
    assert isinstance(host["cpu_percent"], (int, float))
    assert isinstance(host["ram_used_mb"], int)
    assert isinstance(host["ram_total_mb"], int)
    assert isinstance(host["temp_c"], (int, float))
    assert isinstance(host["disk_used_percent"], (int, float))
    assert isinstance(host["uptime_hours"], int)
    assert host["ram_total_mb"] > 0
    assert 0.0 <= host["disk_used_percent"] <= 100.0

    assert isinstance(body["services"], list)
    for s in body["services"]:
        assert isinstance(s["name"], str) and s["name"]
        assert isinstance(s["status"], str) and s["status"]

    assert isinstance(body["actions"], list)
    action_ids = {a["id"] for a in body["actions"]}
    assert {"disk_summary", "memory_summary", "docker_status", "restart_jellyfin"} <= action_ids
    for a in body["actions"]:
        assert isinstance(a["id"], str)
        assert isinstance(a["label"], str)
        assert isinstance(a["category"], str)
        assert isinstance(a["confirm_required"], bool)

    assert isinstance(body["todos"], list)
    for t in body["todos"]:
        assert isinstance(t["id"], str)
        assert isinstance(t["title"], str)
        assert isinstance(t["done"], bool)

    assert body["notifications"] == []
    assert body["tickers"] == []
    assert body["news"] == []


# --- To-Do uçları ---


def test_create_todo_201_and_title_trimmed(client):
    r = client.post("/api/todos", headers=AUTH, json={"title": "  Sunucu disk temizliği  "})
    assert r.status_code == 201
    body = r.json()
    assert body["title"] == "Sunucu disk temizliği"
    assert body["done"] is False
    assert isinstance(body["id"], str) and body["id"]


def test_create_todo_blank_title_422(client):
    assert client.post("/api/todos", headers=AUTH, json={"title": ""}).status_code == 422
    assert client.post("/api/todos", headers=AUTH, json={"title": "   "}).status_code == 422


def test_toggle_and_delete_flow(client):
    created = client.post("/api/todos", headers=AUTH, json={"title": "Görev"}).json()
    tid = created["id"]

    r = client.post(f"/api/todos/{tid}/toggle", headers=AUTH)
    assert r.status_code == 200
    assert r.json()["id"] == tid
    assert r.json()["done"] is True

    r = client.post(f"/api/todos/{tid}/toggle", headers=AUTH)
    assert r.status_code == 200
    assert r.json()["done"] is False

    r = client.delete(f"/api/todos/{tid}", headers=AUTH)
    assert r.status_code == 200
    assert r.json() == {"ok": True}

    assert client.post(f"/api/todos/{tid}/toggle", headers=AUTH).status_code == 404
    assert client.delete(f"/api/todos/{tid}", headers=AUTH).status_code == 404


def test_toggle_unknown_404(client):
    assert client.post("/api/todos/nope/toggle", headers=AUTH).status_code == 404


def test_delete_unknown_404(client):
    assert client.delete("/api/todos/nope", headers=AUTH).status_code == 404


def test_state_reflects_created_todos(client):
    client.post("/api/todos", headers=AUTH, json={"title": "Listede görünmeli"})
    body = client.get("/api/state", headers=AUTH).json()
    titles = [t["title"] for t in body["todos"]]
    assert "Listede görünmeli" in titles


# --- Aksiyon uçları ---


def test_disk_summary_action_ok(client):
    r = client.post("/api/actions/disk_summary", headers=AUTH)
    assert r.status_code == 200
    body = r.json()
    assert body["ok"] is True
    assert isinstance(body["message"], str) and body["message"]


def test_memory_summary_action_ok(client):
    r = client.post("/api/actions/memory_summary", headers=AUTH)
    assert r.status_code == 200
    assert r.json()["ok"] is True


def test_docker_status_action_returns_200_with_message(client):
    r = client.post("/api/actions/docker_status", headers=AUTH)
    assert r.status_code == 200
    body = r.json()
    assert isinstance(body["ok"], bool)
    assert isinstance(body["message"], str) and body["message"]


def test_restart_jellyfin_disabled_by_default(client):
    r = client.post("/api/actions/restart_jellyfin", headers=AUTH)
    assert r.status_code == 200
    body = r.json()
    assert body["ok"] is False
    assert "ENABLE_DOCKER_ACTIONS=true" in body["message"]


@pytest.mark.parametrize(
    "evil",
    [
        "rm-rf",
        "disk_summary; rm -rf /",
        "disk_summary && reboot",
        "../../etc/passwd",
        "restart_jellyfin%20||%20id",
        "unknown_action",
    ],
)
def test_unknown_or_injection_action_ids_return_404(client, evil):
    """Allowlist dışı her action_id 404 olur; asla shell'e ulaşmaz."""
    r = client.post(f"/api/actions/{evil}", headers=AUTH)
    assert r.status_code == 404


# --- Bildirim uçları (AI ajanı) ---


def test_create_notification_201_with_defaults(client):
    r = client.post("/api/notifications", headers=AUTH, json={"source": "whatsapp", "title": "Yeni mesaj"})
    assert r.status_code == 201
    body = r.json()
    assert isinstance(body["id"], str) and body["id"]
    assert body["source"] == "whatsapp"
    assert body["title"] == "Yeni mesaj"
    assert body["body"] == ""
    assert body["priority"] == "normal"
    assert isinstance(body["timestamp"], str) and body["timestamp"].endswith("Z")


def test_notifications_sorted_critical_high_normal_in_state(client):
    client.post(
        "/api/notifications",
        headers=AUTH,
        json={"source": "mail", "title": "normal bildirim", "priority": "normal"},
    )
    client.post(
        "/api/notifications",
        headers=AUTH,
        json={"source": "teams", "title": "high bildirim", "priority": "high"},
    )
    client.post(
        "/api/notifications",
        headers=AUTH,
        json={"source": "pagerduty", "title": "critical bildirim", "priority": "critical"},
    )
    body = client.get("/api/state", headers=AUTH).json()
    assert [n["priority"] for n in body["notifications"]] == ["critical", "high", "normal"]
    assert [n["title"] for n in body["notifications"]] == [
        "critical bildirim",
        "high bildirim",
        "normal bildirim",
    ]
    for n in body["notifications"]:
        for key in ("id", "source", "title", "body", "timestamp", "priority"):
            assert key in n, f"eksik alan: {key}"


def test_notifications_same_priority_newest_first(client):
    client.post(
        "/api/notifications",
        headers=AUTH,
        json={"source": "s", "title": "eski", "timestamp": "2024-01-01T10:00:00Z"},
    )
    client.post(
        "/api/notifications",
        headers=AUTH,
        json={"source": "s", "title": "yeni", "timestamp": "2024-01-02T10:00:00Z"},
    )
    body = client.get("/api/state", headers=AUTH).json()
    assert [n["title"] for n in body["notifications"]] == ["yeni", "eski"]


def test_delete_single_notification_and_unknown_404(client):
    created = client.post(
        "/api/notifications", headers=AUTH, json={"source": "s", "title": "silinecek"}
    ).json()
    nid = created["id"]

    r = client.delete(f"/api/notifications/{nid}", headers=AUTH)
    assert r.status_code == 200
    assert r.json() == {"ok": True}

    body = client.get("/api/state", headers=AUTH).json()
    assert all(n["id"] != nid for n in body["notifications"])

    r = client.delete(f"/api/notifications/{nid}", headers=AUTH)
    assert r.status_code == 404
    assert r.json() == {"detail": "Notification not found"}


def test_delete_unknown_notification_404(client):
    r = client.delete("/api/notifications/olmayan-id", headers=AUTH)
    assert r.status_code == 404
    assert r.json() == {"detail": "Notification not found"}


def test_clear_notifications_returns_cleared_count(client):
    for i in range(3):
        r = client.post("/api/notifications", headers=AUTH, json={"source": "s", "title": f"bildirim {i}"})
        assert r.status_code == 201

    r = client.delete("/api/notifications", headers=AUTH)
    assert r.status_code == 200
    assert r.json() == {"ok": True, "cleared": 3}

    assert client.get("/api/state", headers=AUTH).json()["notifications"] == []
    assert client.delete("/api/notifications", headers=AUTH).json() == {"ok": True, "cleared": 0}


def test_notification_blank_source_or_title_422(client):
    assert client.post("/api/notifications", headers=AUTH, json={"source": "", "title": "x"}).status_code == 422
    assert client.post("/api/notifications", headers=AUTH, json={"source": "   ", "title": "x"}).status_code == 422
    assert client.post("/api/notifications", headers=AUTH, json={"source": "x", "title": ""}).status_code == 422
    assert client.post("/api/notifications", headers=AUTH, json={"source": "x", "title": "  "}).status_code == 422
    assert client.post("/api/notifications", headers=AUTH, json={"title": "x"}).status_code == 422
    assert client.post("/api/notifications", headers=AUTH, json={"source": "x"}).status_code == 422


def test_notification_invalid_priority_422(client):
    r = client.post(
        "/api/notifications", headers=AUTH, json={"source": "x", "title": "y", "priority": "urgent"}
    )
    assert r.status_code == 422


def test_notifications_max_items_prunes_oldest_low_priority(client):
    for i in range(50):
        client.post("/api/notifications", headers=AUTH, json={"source": "s", "title": f"normal {i}"})
    client.post(
        "/api/notifications",
        headers=AUTH,
        json={"source": "pagerduty", "title": "critical kalmalı", "priority": "critical"},
    )
    # 51 kayıt -> 50 sınırına budanır: en eski normal kayıt gider, critical korunur
    r = client.post("/api/notifications", headers=AUTH, json={"source": "s", "title": "son normal"})
    assert r.status_code == 201

    body = client.get("/api/state", headers=AUTH).json()
    assert len(body["notifications"]) == 50
    titles = [n["title"] for n in body["notifications"]]
    assert "critical kalmalı" in titles
    assert "normal 0" not in titles
    assert "son normal" in titles
    assert body["notifications"][0]["priority"] == "critical"


# --- Ajanda: opsiyonel due_time / category alanları ---


def test_create_todo_with_due_time_and_category_persisted(client):
    r = client.post(
        "/api/todos",
        headers=AUTH,
        json={"title": "Toplantı", "due_time": "14:30", "category": "İş"},
    )
    assert r.status_code == 201
    body = r.json()
    assert body["due_time"] == "14:30"
    assert body["category"] == "İş"

    state = client.get("/api/state", headers=AUTH).json()
    todo = next(t for t in state["todos"] if t["id"] == body["id"])
    assert todo["due_time"] == "14:30"
    assert todo["category"] == "İş"


def test_create_todo_without_optional_fields_still_works(client):
    r = client.post("/api/todos", headers=AUTH, json={"title": "Sadece başlık"})
    assert r.status_code == 201
    body = r.json()
    assert body["due_time"] is None
    assert body["category"] is None

    state = client.get("/api/state", headers=AUTH).json()
    todo = next(t for t in state["todos"] if t["id"] == body["id"])
    assert todo["due_time"] is None
    assert todo["category"] is None


# --- Toplu Docker / systemd servis kontrolleri ---


def test_state_batches_10_mixed_services_into_at_most_two_subprocesses(client, monkeypatch):
    """5 Docker + 5 systemd servisinde toplam subprocess.run çağrısı 2 olmalıdır."""
    services = [
        "adguard",
        "sshd",
        "jellyfin",
        "cron",
        "nginx",
        "systemd-journald",
        "redis",
        "fail2ban",
        "postgres",
        "dockerd",
    ]
    monkeypatch.setenv("MONITORED_SERVICES", ",".join(services))
    monkeypatch.setenv("DOCKER_TIMEOUT_SECONDS", "7")

    which_calls: list[str] = []

    def fake_which(cmd: str) -> str | None:
        which_calls.append(cmd)
        return f"/usr/bin/{cmd}"

    run_calls: list[tuple[list[str], dict]] = []

    def fake_run(cmd, **kwargs):
        run_calls.append((list(cmd), kwargs))
        if cmd[0] == "docker":
            return subprocess.CompletedProcess(
                args=cmd,
                returncode=1,  # kısmi hata kodu: 5 konteyner var, 5 servis yok
                stdout=(
                    "/adguard\trunning\n"
                    "/jellyfin\texited\n"
                    "/nginx\trunning\n"
                    "/redis\tpaused\n"
                    "/postgres\trunning\n"
                ),
                stderr="Error: No such object: sshd\n",
            )
        if cmd[0] == "systemctl":
            return subprocess.CompletedProcess(
                args=cmd,
                returncode=3,  # inactive/failed birimler nedeniyle 3 döner
                stdout=(
                    "unknown\n"
                    "active\n"
                    "unknown\n"
                    "inactive\n"
                    "unknown\n"
                    "failed\n"
                    "unknown\n"
                    "deactivating\n"
                    "unknown\n"
                    "unknown\n"
                ),
                stderr="",
            )
        raise AssertionError(f"Beklenmeyen komut: {cmd}")

    monkeypatch.setattr(metrics.shutil, "which", fake_which)
    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    r = client.get("/api/state", headers=AUTH)
    assert r.status_code == 200
    body = r.json()

    assert len(run_calls) == 2
    assert set(which_calls) == {"docker", "systemctl"}

    by_cmd = {cmd[0]: (cmd, kwargs) for cmd, kwargs in run_calls}
    docker_cmd, docker_kwargs = by_cmd["docker"]
    assert docker_cmd == ["docker", "inspect", "-f", "{{.Name}}\t{{.State.Status}}", *services]
    assert docker_kwargs["shell"] is False
    assert docker_kwargs["timeout"] == 7

    systemd_cmd, systemd_kwargs = by_cmd["systemctl"]
    assert systemd_cmd == ["systemctl", "is-active", *services]
    assert systemd_kwargs["shell"] is False
    assert systemd_kwargs["timeout"] == 7

    assert [(s["name"], s["status"]) for s in body["services"]] == [
        ("adguard", "running"),
        ("sshd", "running"),
        ("jellyfin", "stopped"),
        ("cron", "stopped"),
        ("nginx", "running"),
        ("systemd-journald", "stopped"),
        ("redis", "stopped"),
        ("fail2ban", "stopped"),
        ("postgres", "running"),
        ("dockerd", "unknown"),
    ]


def test_check_services_docker_only_skips_systemctl(monkeypatch):
    """Her iki ikili dosya varken paralel sorgulama yapılır ve Docker durumu önceliklidir."""
    which_calls: list[str] = []
    run_calls: list[list[str]] = []

    def fake_which(cmd: str) -> str | None:
        which_calls.append(cmd)
        return f"/usr/bin/{cmd}"

    def fake_run(cmd, **kwargs):
        run_calls.append(list(cmd))
        assert kwargs["shell"] is False
        if cmd[0] == "docker":
            return subprocess.CompletedProcess(
                args=cmd,
                returncode=0,
                stdout="/adguard\trunning\n/jellyfin\texited\n",
                stderr="",
            )
        return subprocess.CompletedProcess(
            args=cmd,
            returncode=3,
            stdout="inactive\nactive\n",  # çakışan systemd yanıtı Docker tarafından ezilmeli
            stderr="",
        )

    monkeypatch.setattr(metrics.shutil, "which", fake_which)
    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    result = metrics.check_services(["adguard", "jellyfin"], timeout=5)
    assert result == [("adguard", "running"), ("jellyfin", "stopped")]
    assert len(run_calls) == 2
    assert {cmd[0] for cmd in run_calls} == {"docker", "systemctl"}
    assert set(which_calls) == {"docker", "systemctl"}


def test_check_services_without_docker_calls_only_systemctl(monkeypatch):
    """Docker kurulu değilse yalnızca tek bir systemctl is-active çağrısı çalışır."""
    run_calls: list[list[str]] = []

    def fake_which(cmd: str) -> str | None:
        return None if cmd == "docker" else "/usr/bin/systemctl"

    def fake_run(cmd, **kwargs):
        run_calls.append(list(cmd))
        assert kwargs["shell"] is False
        return subprocess.CompletedProcess(
            args=cmd,
            returncode=3,
            stdout="active\ninactive\nactivating\n",
            stderr="",
        )

    monkeypatch.setattr(metrics.shutil, "which", fake_which)
    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    result = metrics.check_services(["sshd", "cron", "booting"], timeout=5)
    assert result == [("sshd", "running"), ("cron", "stopped"), ("booting", "unknown")]
    assert len(run_calls) == 1
    assert run_calls[0] == ["systemctl", "is-active", "sshd", "cron", "booting"]


def test_check_services_deduplicates_cli_args_and_preserves_order(monkeypatch):
    """Tekrar eden servis adları CLI çağrısında tekilleştirilir, çıktı sırası korunur."""
    run_calls: list[list[str]] = []
    which_calls: list[str] = []

    def fake_which(cmd: str) -> str | None:
        which_calls.append(cmd)
        return f"/usr/bin/{cmd}"

    def fake_run(cmd, **kwargs):
        run_calls.append(list(cmd))
        if cmd[0] == "docker":
            return subprocess.CompletedProcess(
                args=cmd,
                returncode=1,
                stdout="/adguard\trunning\n",
                stderr="",
            )
        return subprocess.CompletedProcess(
            args=cmd,
            returncode=0,
            stdout="unknown\nactive\n",
            stderr="",
        )

    monkeypatch.setattr(metrics.shutil, "which", fake_which)
    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    result = metrics.check_services(["adguard", "sshd", "adguard", "sshd"])
    assert result == [
        ("adguard", "running"),
        ("sshd", "running"),
        ("adguard", "running"),
        ("sshd", "running"),
    ]
    assert set(which_calls) == {"docker", "systemctl"}
    by_cmd = {cmd[0]: cmd for cmd in run_calls}
    assert by_cmd == {
        "docker": ["docker", "inspect", "-f", "{{.Name}}\t{{.State.Status}}", "adguard", "sshd"],
        "systemctl": ["systemctl", "is-active", "adguard", "sshd"],
    }


def test_check_services_systemd_line_mismatch_falls_back_to_unknown(monkeypatch):
    """systemctl satır sayısı eşleşmezse çözülemeyen servisler unknown olur."""
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: f"/usr/bin/{cmd}")

    def fake_run(cmd, **kwargs):
        if cmd[0] == "docker":
            return subprocess.CompletedProcess(
                args=cmd,
                returncode=1,
                stdout="/adguard\trunning\n",
                stderr="",
            )
        return subprocess.CompletedProcess(
            args=cmd,
            returncode=3,
            stdout="active\n",  # 2 servis soruldu, 1 satır döndü
            stderr="",
        )

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    result = metrics.check_services(["adguard", "sshd", "cron"])
    assert result == [("adguard", "running"), ("sshd", "unknown"), ("cron", "unknown")]


def test_check_services_handles_timeout_oserror_and_unexpected_errors(monkeypatch):
    """TimeoutExpired, OSError ve beklenmeyen hatalar sızmaz; servisler unknown olur."""
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: f"/usr/bin/{cmd}")

    # 1) Docker zaman aşımına uğrarsa systemd yine de çalışabilir
    def fake_run_docker_timeout(cmd, **kwargs):
        if cmd[0] == "docker":
            raise subprocess.TimeoutExpired(cmd=cmd, timeout=2)
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="active\n", stderr="")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run_docker_timeout)
    assert metrics.check_services(["sshd"], timeout=2) == [("sshd", "running")]

    # 2) Systemd OSError fırlatırsa Docker sonuçları korunur, kalanlar unknown olur
    def fake_run_systemd_oserror(cmd, **kwargs):
        if cmd[0] == "docker":
            return subprocess.CompletedProcess(
                args=cmd, returncode=1, stdout="/adguard\trunning\n", stderr=""
            )
        raise OSError("systemctl failed")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run_systemd_oserror)
    assert metrics.check_services(["adguard", "sshd"], timeout=2) == [
        ("adguard", "running"),
        ("sshd", "unknown"),
    ]

    # 3) Beklenmeyen istisnada hiçbir hata sızmaz
    metrics.invalidate_services_cache()

    def fake_run_unexpected(cmd, **kwargs):
        raise RuntimeError("unexpected")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run_unexpected)
    assert metrics.check_services(["adguard", "sshd"], timeout=2) == [
        ("adguard", "unknown"),
        ("sshd", "unknown"),
    ]


def test_check_services_empty_list_makes_no_subprocess_calls(monkeypatch):
    """Boş servis listesi hiçbir CLI veya which çağrısı yapmaz."""
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: (_ for _ in ()).throw(AssertionError(cmd)))
    monkeypatch.setattr(metrics.subprocess, "run", lambda *a, **kw: (_ for _ in ()).throw(AssertionError(a)))
    assert metrics.check_services([]) == []


def test_single_check_service_backward_compatible(monkeypatch):
    """Tekil check_service() geriye dönük uyumluluk için mevcut davranışını korur."""
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: f"/usr/bin/{cmd}")

    def fake_run(cmd, **kwargs):
        if cmd[0] == "docker":
            return subprocess.CompletedProcess(args=cmd, returncode=1, stdout="", stderr="")
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="active\n", stderr="")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)
    assert metrics.check_service("sshd", timeout=3) == "running"


def test_check_service_docker_running_and_stopped(monkeypatch):
    """Tekil check_service() Docker running ve stopped durumlarını toplu yol üzerinden döner."""
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: f"/usr/bin/{cmd}")
    calls = []

    def fake_run(cmd, **kwargs):
        if cmd[0] != "docker":  # Docker ile systemd paralel sorgulanır
            return subprocess.CompletedProcess(args=cmd, returncode=1, stdout="", stderr="")
        calls.append((cmd, kwargs.get("timeout")))
        target = cmd[-1]
        if target == "adguard":
            return subprocess.CompletedProcess(
                args=cmd, returncode=0, stdout="/adguard\trunning\n", stderr=""
            )
        return subprocess.CompletedProcess(
            args=cmd, returncode=0, stdout="/jellyfin\texited\n", stderr=""
        )

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    assert metrics.check_service("adguard", timeout=4) == "running"
    assert metrics.check_service("jellyfin", timeout=7) == "stopped"
    assert calls == [
        (["docker", "inspect", "-f", "{{.Name}}\t{{.State.Status}}", "adguard"], 4),
        (["docker", "inspect", "-f", "{{.Name}}\t{{.State.Status}}", "jellyfin"], 7),
    ]


def test_check_service_returns_unknown_on_timeout_and_errors(monkeypatch):
    """Tekil check_service() zaman aşımı, OSError, beklenmeyen hata veya eksik CLI durumunda unknown döner."""
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: f"/usr/bin/{cmd}")

    # 1) Zaman aşımı
    def fake_timeout(cmd, **kwargs):
        raise subprocess.TimeoutExpired(cmd=cmd, timeout=2)

    monkeypatch.setattr(metrics.subprocess, "run", fake_timeout)
    assert metrics.check_service("adguard", timeout=2) == "unknown"

    # 2) OSError
    def fake_oserror(cmd, **kwargs):
        raise OSError("cli failed")

    monkeypatch.setattr(metrics.subprocess, "run", fake_oserror)
    assert metrics.check_service("adguard", timeout=2) == "unknown"

    # 3) Beklenmeyen istisna
    def fake_unexpected(cmd, **kwargs):
        raise RuntimeError("unexpected")

    monkeypatch.setattr(metrics.subprocess, "run", fake_unexpected)
    assert metrics.check_service("adguard", timeout=2) == "unknown"

    # 4) Docker ve systemctl yok
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: None)
    assert metrics.check_service("adguard", timeout=2) == "unknown"


# --- Bloklamayan CPU ölçümü ---


def test_host_metrics_and_state_use_non_blocking_cpu_percent(client, monkeypatch):
    import app.metrics as metrics

    calls = []
    clock = [100.0]

    def fake_cpu_percent(*args, **kwargs):
        calls.append((args, kwargs))
        return 23.456 if len(calls) == 1 else 41.789

    monkeypatch.setattr(metrics.psutil, "cpu_percent", fake_cpu_percent)
    monkeypatch.setattr(metrics.time, "monotonic", lambda: clock[0])
    monkeypatch.setattr(metrics, "_cpu_last_sampled_at", None)
    monkeypatch.setattr(metrics, "_cpu_last_value", 0.0)

    # Doğrudan get_host_metrics() çağrısı interval=None kullanmalı
    m1 = metrics.get_host_metrics()
    assert m1.cpu_percent == 23.5
    assert calls == [((), {"interval": None})]

    # 0.5 sn dolmadan gelen istek önbellekteki değeri kullanmalı (tekrar çağırmamalı)
    clock[0] = 100.2
    r1 = client.get("/api/state", headers=AUTH)
    assert r1.status_code == 200
    assert r1.json()["host"]["cpu_percent"] == 23.5
    assert len(calls) == 1

    # 0.5 sn geçtikten sonra GET /api/state tekrar interval=None ile ölçmeli
    clock[0] = 100.6
    r2 = client.get("/api/state", headers=AUTH)
    assert r2.status_code == 200
    assert r2.json()["host"]["cpu_percent"] == 41.8
    assert calls == [((), {"interval": None}), ((), {"interval": None})]


def test_host_metrics_cpu_percent_error_falls_back_to_zero(monkeypatch):
    import app.metrics as metrics

    def broken_cpu_percent(*args, **kwargs):
        raise RuntimeError("psutil failure")

    monkeypatch.setattr(metrics.psutil, "cpu_percent", broken_cpu_percent)
    monkeypatch.setattr(metrics, "_cpu_last_sampled_at", None)
    monkeypatch.setattr(metrics, "_cpu_last_value", 55.5)

    m = metrics.get_host_metrics()
    assert m.cpu_percent == 0.0


def test_get_host_metrics_is_non_blocking():
    import time
    import app.metrics as metrics

    start = time.perf_counter()
    for _ in range(5):
        metrics.get_host_metrics()
    elapsed_ms = (time.perf_counter() - start) * 1000.0
    # Önceden 5 çağrı en az 500ms sürüyordu; artık çağrı başına 100ms bekleme yok (sensör okuma süresi makineye göre değişir)
    assert elapsed_ms < 400.0, f"get_host_metrics 5 çağrıda {elapsed_ms:.1f}ms sürdü"


# --- Servis kontrolü TTL önbelleği, single-flight, paralel yürütme ve geçersiz kılma ---


def test_check_services_ttl_cache_reuses_result_and_expires(monkeypatch):
    """Aynı servis listesiyle TTL içindeki 10 çağrı yalnızca 1 yenileme yapar; süre dolunca yenilenir."""
    monkeypatch.setenv("SERVICES_CACHE_TTL_SECONDS", "5.0")
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: f"/usr/bin/{cmd}")

    clock = [1000.0]
    monkeypatch.setattr(metrics.time, "monotonic", lambda: clock[0])

    run_calls: list[list[str]] = []

    def fake_run(cmd, **kwargs):
        run_calls.append(list(cmd))
        if cmd[0] == "docker":
            status = "running" if len(run_calls) <= 2 else "exited"
            return subprocess.CompletedProcess(args=cmd, returncode=0, stdout=f"/adguard\t{status}\n", stderr="")
        return subprocess.CompletedProcess(args=cmd, returncode=3, stdout="unknown\n", stderr="")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    for i in range(10):
        clock[0] = 1000.0 + i * 0.4  # toplam 3.6 sn (< 5.0 sn TTL)
        assert metrics.check_services(["adguard"], timeout=5) == [("adguard", "running")]

    # 10 çağrıda yalnızca 1 docker + 1 systemctl alt süreci çalışmış olmalı
    assert len(run_calls) == 2

    # Farklı timeout farklı önbellek anahtarı üretmeli
    assert metrics.check_services(["adguard"], timeout=9) == [("adguard", "stopped")]
    assert len(run_calls) == 4

    # TTL dolduğunda orijinal anahtar yenilenmeli
    clock[0] = 1005.1
    assert metrics.check_services(["adguard"], timeout=5) == [("adguard", "stopped")]
    assert len(run_calls) == 6


@pytest.mark.parametrize("ttl_value", ["0", "-2.5"])
def test_check_services_cache_disabled_when_ttl_zero_or_negative(monkeypatch, ttl_value):
    """SERVICES_CACHE_TTL_SECONDS <= 0 iken her çağrı taze kontrol yürütür."""
    monkeypatch.setenv("SERVICES_CACHE_TTL_SECONDS", ttl_value)
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: "/usr/bin/docker" if cmd == "docker" else None)

    call_count = 0

    def fake_run(cmd, **kwargs):
        nonlocal call_count
        call_count += 1
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="/adguard\trunning\n", stderr="")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    for _ in range(3):
        assert metrics.check_services(["adguard"], timeout=5) == [("adguard", "running")]

    assert call_count == 3


def test_check_services_single_flight_deduplicates_5_concurrent_calls(monkeypatch):
    """5 eşzamanlı check_services çağrısı toplamda en fazla 1 docker ve 1 systemctl alt süreci başlatır."""
    monkeypatch.setenv("SERVICES_CACHE_TTL_SECONDS", "5.0")
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: f"/usr/bin/{cmd}")

    run_lock = threading.Lock()
    run_cmds: list[str] = []

    def fake_run(cmd, **kwargs):
        with run_lock:
            run_cmds.append(cmd[0])
        time.sleep(0.03)
        if cmd[0] == "docker":
            return subprocess.CompletedProcess(args=cmd, returncode=1, stdout="/adguard\trunning\n", stderr="")
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="unknown\nactive\n", stderr="")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    barrier = threading.Barrier(5)
    results: list[list[tuple[str, str]]] = []
    results_lock = threading.Lock()

    def worker():
        barrier.wait()
        res = metrics.check_services(["adguard", "sshd"], timeout=5)
        with results_lock:
            results.append(res)

    threads = [threading.Thread(target=worker) for _ in range(5)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(timeout=5)
        assert not t.is_alive()

    assert len(results) == 5
    for res in results:
        assert res == [("adguard", "running"), ("sshd", "running")]
    assert run_cmds.count("docker") == 1
    assert run_cmds.count("systemctl") == 1


def test_check_services_runs_docker_and_systemd_in_parallel(monkeypatch):
    """40 ms Docker ve 20 ms systemd gecikmesinde önbellek kaçırması paralel yürür (< 55 ms)."""
    monkeypatch.setenv("SERVICES_CACHE_TTL_SECONDS", "5.0")
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: f"/usr/bin/{cmd}")

    def fake_run(cmd, **kwargs):
        if cmd[0] == "docker":
            time.sleep(0.04)
            return subprocess.CompletedProcess(args=cmd, returncode=1, stdout="/adguard\trunning\n", stderr="")
        time.sleep(0.02)
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="inactive\nactive\n", stderr="")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    start = time.perf_counter()
    res = metrics.check_services(["adguard", "sshd"], timeout=5)
    elapsed_ms = (time.perf_counter() - start) * 1000.0

    assert res == [("adguard", "running"), ("sshd", "running")]
    assert elapsed_ms < 58.0, f"Paralel servis kontrolü beklenenden uzun sürdü: {elapsed_ms:.1f} ms"


def test_restart_jellyfin_invalidates_services_cache_for_next_state(client, monkeypatch):
    """POST /api/actions/restart_jellyfin servis önbelleğini sıfırlar; sonraki GET /api/state taze durumu döner."""
    monkeypatch.setenv("MONITORED_SERVICES", "jellyfin")
    monkeypatch.setenv("ENABLE_DOCKER_ACTIONS", "true")
    monkeypatch.setenv("SERVICES_CACHE_TTL_SECONDS", "60.0")
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: "/usr/bin/docker" if cmd == "docker" else None)

    jellyfin_state = ["exited"]
    inspect_calls = 0

    def fake_run(cmd, **kwargs):
        nonlocal inspect_calls
        if cmd[:2] == ["docker", "inspect"]:
            inspect_calls += 1
            return subprocess.CompletedProcess(
                args=cmd, returncode=0, stdout=f"/jellyfin\t{jellyfin_state[0]}\n", stderr=""
            )
        if cmd[:2] == ["docker", "restart"]:
            jellyfin_state[0] = "running"
            return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="jellyfin\n", stderr="")
        raise AssertionError(f"Beklenmeyen komut: {cmd}")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    # 1) İlk GET /api/state -> stopped (önbelleğe alınır)
    r1 = client.get("/api/state", headers=AUTH)
    assert r1.status_code == 200
    assert [(s["name"], s["status"]) for s in r1.json()["services"]] == [("jellyfin", "stopped")]
    assert inspect_calls == 1

    # 2) İkinci GET /api/state -> önbellekten döner (ek alt süreç yok)
    r2 = client.get("/api/state", headers=AUTH)
    assert r2.status_code == 200
    assert [(s["name"], s["status"]) for s in r2.json()["services"]] == [("jellyfin", "stopped")]
    assert inspect_calls == 1

    # 3) Bilgi aksiyonu (category='info') servis önbelleğini sıfırlamaz
    r_info = client.post("/api/actions/disk_summary", headers=AUTH)
    assert r_info.status_code == 200
    r3 = client.get("/api/state", headers=AUTH)
    assert [(s["name"], s["status"]) for s in r3.json()["services"]] == [("jellyfin", "stopped")]
    assert inspect_calls == 1

    # 4) Servis aksiyonu (restart_jellyfin) önbelleği sıfırlar
    r_restart = client.post("/api/actions/restart_jellyfin", headers=AUTH)
    assert r_restart.status_code == 200
    assert r_restart.json()["ok"] is True

    # 5) Sonraki ilk GET /api/state taze durumu okur
    r4 = client.get("/api/state", headers=AUTH)
    assert r4.status_code == 200
    assert [(s["name"], s["status"]) for s in r4.json()["services"]] == [("jellyfin", "running")]
    assert inspect_calls == 2


def test_invalidate_services_cache_during_in_flight_prevents_stale_cache_write(monkeypatch):
    """Yenileme sürerken invalidate_services_cache() çağrılırsa eski sonuç önbelleğe yazılmaz."""
    monkeypatch.setenv("SERVICES_CACHE_TTL_SECONDS", "60.0")
    monkeypatch.setattr(metrics.shutil, "which", lambda cmd: "/usr/bin/docker" if cmd == "docker" else None)

    started = threading.Event()
    release = threading.Event()
    call_num = 0

    def fake_run(cmd, **kwargs):
        nonlocal call_num
        call_num += 1
        current = call_num
        if current == 1:
            started.set()
            release.wait(timeout=2)
            return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="/jellyfin\texited\n", stderr="")
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="/jellyfin\trunning\n", stderr="")

    monkeypatch.setattr(metrics.subprocess, "run", fake_run)

    first_result: list[tuple[str, str]] = []
    t = threading.Thread(target=lambda: first_result.extend(metrics.check_services(["jellyfin"], timeout=5)))
    t.start()
    assert started.wait(timeout=2)

    # Yenileme devam ederken önbellek geçersiz kılınır
    metrics.invalidate_services_cache()
    release.set()
    t.join(timeout=2)

    assert first_result == [("jellyfin", "stopped")]

    # Sonraki çağrı eski sonucu önbellekten almamalı, taze kontrol yapmalı
    assert metrics.check_services(["jellyfin"], timeout=5) == [("jellyfin", "running")]
    assert call_num == 2

