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
