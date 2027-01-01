"""`JsonListStore` için birim ve uç durum testleri."""

import json
import os

import pytest

from app.json_store import JsonListStore


def test_load_missing_file_returns_empty_list(tmp_path):
    store = JsonListStore(lambda: str(tmp_path / "missing.json"))
    assert store._load_unlocked() == []


def test_load_corrupt_json_returns_empty_list(tmp_path):
    target = tmp_path / "corrupt.json"
    target.write_text("{not valid json", encoding="utf-8")
    store = JsonListStore(lambda: str(target))
    assert store._load_unlocked() == []


@pytest.mark.parametrize("payload", ['{"key": "value"}', '"just a string"', "42", "null"])
def test_load_non_list_json_returns_empty_list(tmp_path, payload):
    target = tmp_path / "non_list.json"
    target.write_text(payload, encoding="utf-8")
    store = JsonListStore(lambda: str(target))
    assert store._load_unlocked() == []


def test_save_creates_parent_dirs_and_leaves_no_tmp_files(tmp_path):
    target = tmp_path / "nested" / "dir" / "items.json"
    store = JsonListStore(lambda: str(target))
    items = [{"id": "1", "title": "Türkçe karakter: ğüşıöç"}]

    store._save_unlocked(items)

    assert target.exists()
    assert json.loads(target.read_text(encoding="utf-8")) == items
    assert list(target.parent.glob("*.tmp")) == []


def test_save_cleans_up_tmp_file_on_serialization_error(tmp_path):
    target = tmp_path / "items.json"
    original = [{"id": "keep"}]
    target.write_text(json.dumps(original), encoding="utf-8")
    store = JsonListStore(lambda: str(target))

    with pytest.raises(TypeError):
        store._save_unlocked([{"id": "bad", "unserializable": object()}])

    assert json.loads(target.read_text(encoding="utf-8")) == original
    assert list(tmp_path.glob("*.tmp")) == []


def test_save_cleans_up_tmp_file_on_replace_base_exception(tmp_path, monkeypatch):
    target = tmp_path / "items.json"
    original = [{"id": "keep"}]
    target.write_text(json.dumps(original), encoding="utf-8")
    store = JsonListStore(lambda: str(target))

    def fail_replace(src, dst):
        raise KeyboardInterrupt("simulated interrupt")

    monkeypatch.setattr(os, "replace", fail_replace)

    with pytest.raises(KeyboardInterrupt, match="simulated interrupt"):
        store._save_unlocked([{"id": "new"}])

    assert json.loads(target.read_text(encoding="utf-8")) == original
    assert list(tmp_path.glob("*.tmp")) == []


def test_delete_by_id_removes_matching_item_and_saves(tmp_path):
    target = tmp_path / "items.json"
    store = JsonListStore(lambda: str(target))
    store._save_unlocked([{"id": "a"}, {"id": "b"}])

    assert store._delete_by_id("a") is True
    assert store._load_unlocked() == [{"id": "b"}]


def test_delete_by_id_returns_false_without_writing_when_not_found(tmp_path, monkeypatch):
    target = tmp_path / "items.json"
    store = JsonListStore(lambda: str(target))
    store._save_unlocked([{"id": "a"}])

    save_called = False

    def spy_save(items):
        nonlocal save_called
        save_called = True

    monkeypatch.setattr(store, "_save_unlocked", spy_save)

    assert store._delete_by_id("nonexistent") is False
    assert save_called is False


def test_todo_and_notification_list_cache_hit_calls_json_load_once(tmp_path, monkeypatch):
    from app.notifications import NotificationStore
    from app.todos import TodoStore

    todos_file = tmp_path / "todos.json"
    notifs_file = tmp_path / "notifications.json"
    todos_file.write_text(
        json.dumps([{"id": "t1", "title": "Görev 1", "done": False}]),
        encoding="utf-8",
    )
    notifs_file.write_text(
        json.dumps(
            [
                {
                    "id": "n1",
                    "source": "agent",
                    "title": "Bildirim 1",
                    "body": "",
                    "timestamp": "2026-01-01T10:00:00Z",
                    "priority": "high",
                }
            ]
        ),
        encoding="utf-8",
    )

    todo_store = TodoStore(lambda: str(todos_file))
    notif_store = NotificationStore(lambda: str(notifs_file))

    real_json_load = json.load
    load_calls = 0

    def counting_json_load(fp, *args, **kwargs):
        nonlocal load_calls
        load_calls += 1
        return real_json_load(fp, *args, **kwargs)

    monkeypatch.setattr(json, "load", counting_json_load)

    for _ in range(5):
        todos = todo_store.list()
        assert len(todos) == 1 and todos[0].id == "t1"
    assert load_calls == 1

    load_calls = 0
    for _ in range(5):
        notifs = notif_store.list()
        assert len(notifs) == 1 and notifs[0].id == "n1"
    assert load_calls == 1


def test_list_returns_fresh_copy_so_caller_mutation_does_not_corrupt_cache(tmp_path):
    from app.notifications import NotificationStore
    from app.todos import TodoStore

    todo_store = TodoStore(lambda: str(tmp_path / "todos.json"))
    notif_store = NotificationStore(lambda: str(tmp_path / "notifications.json"))

    todo_store.add("Kalıcı görev")
    notif_store.add("agent", "Kalıcı bildirim")

    todos = todo_store.list()
    todos.clear()
    assert len(todo_store.list()) == 1
    assert todo_store.list()[0].title == "Kalıcı görev"

    notifs = notif_store.list()
    notifs.clear()
    assert len(notif_store.list()) == 1
    assert notif_store.list()[0].title == "Kalıcı bildirim"


def test_cache_invalidates_on_external_file_update_deletion_and_env_path_change(tmp_path, monkeypatch):
    from app.config import get_settings
    from app.notifications import NotificationStore
    from app.todos import TodoStore

    file_a = tmp_path / "todos_a.json"
    file_b = tmp_path / "todos_b.json"
    monkeypatch.setenv("TODOS_FILE", str(file_a))

    todo_store = TodoStore(lambda: get_settings().todos_file)
    # Dosya yokken boş liste döner
    assert todo_store.list() == []

    # Harici oluşturma / güncelleme
    file_a.write_text(
        json.dumps([{"id": "ext1", "title": "Harici 1", "done": False}]),
        encoding="utf-8",
    )
    assert [t.title for t in todo_store.list()] == ["Harici 1"]

    # Harici atomik değiştirme
    tmp_replace = tmp_path / "todos_a.new"
    tmp_replace.write_text(
        json.dumps(
            [
                {"id": "ext1", "title": "Harici 1", "done": True},
                {"id": "ext2", "title": "Harici 2", "done": False},
            ]
        ),
        encoding="utf-8",
    )
    os.replace(tmp_replace, file_a)
    assert [(t.id, t.done) for t in todo_store.list()] == [("ext1", True), ("ext2", False)]

    # Ortam değişkeni ile yol değişimi
    file_b.write_text(
        json.dumps([{"id": "b1", "title": "B Dosyası", "done": False}]),
        encoding="utf-8",
    )
    monkeypatch.setenv("TODOS_FILE", str(file_b))
    assert [t.title for t in todo_store.list()] == ["B Dosyası"]

    # Harici silme
    file_b.unlink()
    assert todo_store.list() == []

    # NotificationStore için de ortam değişkeni yol değişimi doğrulanır
    notif_a = tmp_path / "notifs_a.json"
    notif_b = tmp_path / "notifs_b.json"
    monkeypatch.setenv("NOTIFICATIONS_FILE", str(notif_a))
    notif_store = NotificationStore(lambda: get_settings().notifications_file)
    notif_store.add("s", "A Bildirimi")
    assert [n.title for n in notif_store.list()] == ["A Bildirimi"]

    monkeypatch.setenv("NOTIFICATIONS_FILE", str(notif_b))
    assert notif_store.list() == []


def test_concurrent_list_reads_do_not_block_during_slow_fsync(tmp_path, monkeypatch):
    import threading
    import time

    from app.notifications import NotificationStore
    from app.todos import TodoStore

    todo_store = TodoStore(lambda: str(tmp_path / "todos.json"))
    notif_store = NotificationStore(lambda: str(tmp_path / "notifications.json"))
    todo_store.add("Başlangıç görevi")
    notif_store.add("agent", "Başlangıç bildirimi")

    # Önbellekleri ısıt
    assert len(todo_store.list()) == 1
    assert len(notif_store.list()) == 1

    real_fsync = os.fsync
    fsync_entered = threading.Event()

    def slow_fsync(fd: int) -> None:
        fsync_entered.set()
        time.sleep(0.05)
        real_fsync(fd)

    monkeypatch.setattr(os, "fsync", slow_fsync)

    # TodoStore eşzamanlı okuma
    writer_errors: list[BaseException] = []

    def write_todo() -> None:
        try:
            todo_store.add("Yazılan görev")
        except BaseException as exc:
            writer_errors.append(exc)

    t_todo = threading.Thread(target=write_todo)
    t_todo.start()
    assert fsync_entered.wait(timeout=2.0)

    t0 = time.perf_counter()
    todos_during_write = todo_store.list()
    todo_elapsed_ms = (time.perf_counter() - t0) * 1000.0
    t_todo.join(timeout=2.0)

    assert not writer_errors
    assert len(todos_during_write) == 1
    assert todo_elapsed_ms < 5.0, f"TodoStore.list() fsync sırasında {todo_elapsed_ms:.2f}ms bloklandı"
    assert len(todo_store.list()) == 2

    # NotificationStore eşzamanlı okuma
    fsync_entered.clear()

    def write_notif() -> None:
        try:
            notif_store.add("agent", "Yazılan bildirim")
        except BaseException as exc:
            writer_errors.append(exc)

    t_notif = threading.Thread(target=write_notif)
    t_notif.start()
    assert fsync_entered.wait(timeout=2.0)

    t0 = time.perf_counter()
    notifs_during_write = notif_store.list()
    notif_elapsed_ms = (time.perf_counter() - t0) * 1000.0
    t_notif.join(timeout=2.0)

    assert not writer_errors
    assert len(notifs_during_write) == 1
    assert notif_elapsed_ms < 5.0, f"NotificationStore.list() fsync sırasında {notif_elapsed_ms:.2f}ms bloklandı"
    assert len(notif_store.list()) == 2


def test_write_failure_preserves_cached_snapshot_and_cleans_tmp(tmp_path, monkeypatch):
    from app.todos import TodoStore

    target = tmp_path / "todos.json"
    store = TodoStore(lambda: str(target))
    first = store.add("İlk geçerli görev")
    assert [t.id for t in store.list()] == [first.id]

    # Serileştirme hatasında önbellek bozulmaz
    with pytest.raises(TypeError):
        store._save_unlocked([{"id": "bad", "title": object(), "done": False}])
    assert [t.id for t in store.list()] == [first.id]
    assert list(tmp_path.glob("*.tmp")) == []

    # os.replace hatasında önbellek ve disk eski tutarlı durumda kalır
    def fail_replace(src, dst):
        raise OSError("disk full")

    monkeypatch.setattr(os, "replace", fail_replace)
    with pytest.raises(OSError, match="disk full"):
        store.add("Başarısız görev")

    assert [t.id for t in store.list()] == [first.id]
    assert list(tmp_path.glob("*.tmp")) == []


def test_notification_single_pass_sort_matches_priority_timestamp_and_insertion_order(tmp_path):
    from app.notifications import NotificationStore

    store = NotificationStore(lambda: str(tmp_path / "notifications.json"))
    raw = [
        {"id": "n1", "source": "s", "title": "n-old", "body": "", "timestamp": "2026-01-01T10:00:00Z", "priority": "normal"},
        {"id": "n2", "source": "s", "title": "n-same-ts-first", "body": "", "timestamp": "2026-01-02T10:00:00Z", "priority": "normal"},
        {"id": "n3", "source": "s", "title": "n-same-ts-second", "body": "", "timestamp": "2026-01-02T10:00:00Z", "priority": "normal"},
        {"id": "n4", "source": "s", "title": "h-empty-ts", "body": "", "timestamp": "", "priority": "high"},
        {"id": "n5", "source": "s", "title": "h-with-ts", "body": "", "timestamp": "2026-01-01T00:00:00Z", "priority": "high"},
        {"id": "n6", "source": "s", "title": "c-first", "body": "", "timestamp": "2026-01-01T12:00:00Z", "priority": "critical"},
        {"id": "n7", "source": "s", "title": "c-second", "body": "", "timestamp": "2026-01-01T12:00:00Z", "priority": "critical"},
        {"id": "n8", "source": "s", "title": "unknown-prio", "body": "", "timestamp": "2026-01-03T00:00:00Z", "priority": "weird"},
    ]

    ordered = store._sorted_unlocked(raw)
    assert [item["id"] for item in ordered] == ["n7", "n6", "n5", "n4", "n8", "n3", "n2", "n1"]
