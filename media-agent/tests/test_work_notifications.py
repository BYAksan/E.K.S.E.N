"""Tests for silent Windows Teams & Mail notification reader and Linux no-op."""

from __future__ import annotations

import sqlite3
from pathlib import Path

from vision_media_agent.work_notifications import (
    MAX_NOTIFICATIONS,
    WorkNotificationReader,
    match_work_app,
    parse_toast_xml,
)


def _create_wpn_db(db_path: Path, rows: list[tuple[int, str, str | bytes, int]]) -> None:
    conn = sqlite3.connect(str(db_path))
    try:
        conn.execute(
            """
            CREATE TABLE NotificationHandler (
                RecordId INTEGER PRIMARY KEY,
                PrimaryId TEXT NOT NULL
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE Notification (
                Id INTEGER PRIMARY KEY,
                HandlerId INTEGER NOT NULL,
                Payload BLOB,
                ArrivalTime INTEGER
            )
            """
        )
        handler_ids: dict[str, int] = {}
        for row_id, primary_id, payload, arrival_time in rows:
            if primary_id not in handler_ids:
                hid = len(handler_ids) + 1
                handler_ids[primary_id] = hid
                conn.execute(
                    "INSERT INTO NotificationHandler (RecordId, PrimaryId) VALUES (?, ?)",
                    (hid, primary_id),
                )
            blob = payload.encode("utf-8") if isinstance(payload, str) else payload
            conn.execute(
                "INSERT INTO Notification (Id, HandlerId, Payload, ArrivalTime) VALUES (?, ?, ?, ?)",
                (row_id, handler_ids[primary_id], blob, arrival_time),
            )
        conn.commit()
    finally:
        conn.close()


def test_match_work_app_allowlist_and_focus_mapping() -> None:
    assert match_work_app("MSTeams_8wekyb3d8bbwe!MSTeams") == ("Teams", "focus_teams")
    assert match_work_app("com.squirrel.Teams.Teams") == ("Teams", "focus_teams")
    assert match_work_app("Microsoft.OutlookForWindows_8wekyb3d8bbwe!Microsoft.OutlookforWindows") == (
        "Outlook",
        "focus_mail",
    )
    assert match_work_app("Microsoft.Office.Outlook") == ("Outlook", "focus_mail")
    assert match_work_app("olk") == ("Outlook", "focus_mail")
    assert match_work_app("Mozilla.Thunderbird") == ("Thunderbird", "focus_mail")
    assert match_work_app("microsoft.windowscommunicationsapps_8wekyb3d8bbwe!microsoft.windowslive.mail") == (
        "Mail",
        "focus_mail",
    )
    assert match_work_app("SpotifyAB.SpotifyMusic") is None
    assert match_work_app("Google.Chrome") is None
    assert match_work_app("FolkApp") is None  # must not falsely match 'olk'


def test_parse_toast_xml_handles_namespaces_and_malformed_xml() -> None:
    xml = (
        '<toast xmlns="urn:example">'
        "<visual><binding template='ToastGeneric'>"
        "<text>Ahmet Yılmaz</text>"
        "<text>Toplantı 5 dk sonra</text>"
        "<text>Mühendislik</text>"
        "</binding></visual></toast>"
    )
    parsed = parse_toast_xml(xml)
    assert parsed == ("Ahmet Yılmaz", "Toplantı 5 dk sonra — Mühendislik")
    assert parse_toast_xml("<broken-xml") is None
    assert parse_toast_xml("<toast><visual/></toast>") is None


def test_linux_reader_is_safe_noop(tmp_path: Path) -> None:
    db = tmp_path / "wpndatabase.db"
    _create_wpn_db(
        db,
        [(1, "MSTeams", "<toast><visual><binding><text>Hi</text></binding></visual></toast>", 1_700_000_000)],
    )
    reader = WorkNotificationReader(db_path=db, platform="linux")
    assert reader.read_items() == []
    assert reader.poll_if_changed(force=True) == {"type": "work_notifications", "items": []}
    assert reader.poll_if_changed(force=False) is None


def test_wpn_reader_filters_deduplicates_caps_20_and_detects_deltas(tmp_path: Path) -> None:
    db = tmp_path / "wpndatabase.db"
    base_ts = 1_735_100_000
    rows: list[tuple[int, str, str | bytes, int]] = [
        # Non-allowlisted app must be ignored
        (1, "Google.Chrome", "<toast><visual><binding><text>Noise</text></binding></visual></toast>", base_ts + 500),
        # Duplicate Teams message: newest (id=102) must survive
        (
            101,
            "MSTeams_8wekyb3d8bbwe!MSTeams",
            "<toast><visual><binding><text>Ahmet</text><text>Aynı mesaj</text></binding></visual></toast>",
            base_ts + 100,
        ),
        (
            102,
            "MSTeams_8wekyb3d8bbwe!MSTeams",
            "<toast><visual><binding><text>Ahmet</text><text>Aynı mesaj</text></binding></visual></toast>",
            base_ts + 400,
        ),
        # Malformed XML ignored
        (103, "Outlook", "<bad-xml", base_ts + 390),
    ]
    # Add 25 distinct Outlook notifications to test cap=20
    for i in range(25):
        rows.append(
            (
                200 + i,
                "Microsoft.Office.Outlook",
                f"<toast><visual><binding><text>Rapor {i}</text><text>İçerik {i}</text></binding></visual></toast>",
                base_ts + i,
            )
        )
    _create_wpn_db(db, rows)

    items = WorkNotificationReader(
        db_path=db,
        platform="win32",
        max_items=MAX_NOTIFICATIONS,
        retry_delay_sec=0.0,
    ).read_items()
    assert len(items) == MAX_NOTIFICATIONS
    assert items[0].id == "wn-102"
    assert items[0].app == "Teams"
    assert items[0].focus_button_id == "focus_teams"
    assert all(it.id != "wn-101" for it in items)
    assert all(it.title != "Noise" for it in items)
    assert items[1].app == "Outlook"
    assert items[1].focus_button_id == "focus_mail"
    assert items[1].id == "wn-224"

    # Delta reader emits on force=True, then None until DB changes, then emits on change
    reader = WorkNotificationReader(db_path=db, platform="win32")
    initial = reader.poll_if_changed(force=True)
    assert initial is not None
    assert initial["type"] == "work_notifications"
    assert len(initial["items"]) == MAX_NOTIFICATIONS
    assert reader.poll_if_changed(force=False) is None

    # Update DB with a new message
    conn = sqlite3.connect(str(db))
    conn.execute(
        "INSERT INTO Notification (Id, HandlerId, Payload, ArrivalTime) VALUES (?, ?, ?, ?)",
        (
            999,
            2,  # MSTeams
            b"<toast><visual><binding><text>Yeni</text><text>Mesaj</text></binding></visual></toast>",
            base_ts + 999,
        ),
    )
    conn.commit()
    conn.close()

    changed = reader.poll_if_changed(force=False)
    assert changed is not None
    assert changed["items"][0]["id"] == "wn-999"
    assert reader.poll_if_changed(force=False) is None

    # Missing/corrupt DB returns empty safely
    corrupt = tmp_path / "corrupt.db"
    corrupt.write_bytes(b"not sqlite data")
    assert (
        WorkNotificationReader(
            db_path=corrupt,
            platform="win32",
            max_items=MAX_NOTIFICATIONS,
            retry_delay_sec=0.0,
        ).read_items()
        == []
    )
    assert (
        WorkNotificationReader(
            db_path=tmp_path / "missing.db",
            platform="win32",
            max_items=MAX_NOTIFICATIONS,
            retry_delay_sec=0.0,
        ).read_items()
        == []
    )


def test_wpn_reader_stat_gate_skips_copy_and_retries_transient_wal_error(
    tmp_path: Path,
    monkeypatch,
) -> None:
    import sqlite3

    from vision_media_agent import work_notifications as wn_mod

    db = tmp_path / "wpndatabase.db"
    base_ts = 1_735_200_000
    _create_wpn_db(
        db,
        [
            (
                10,
                "MSTeams_8wekyb3d8bbwe!MSTeams",
                "<toast><visual><binding><text>Ali</text><text>Selam</text></binding></visual></toast>",
                base_ts,
            )
        ],
    )

    real_copy = wn_mod._copy_sqlite_bundle
    copy_calls = 0

    def counting_copy(source: Path, dest: Path) -> Path:
        nonlocal copy_calls
        copy_calls += 1
        return real_copy(source, dest)

    monkeypatch.setattr(wn_mod, "_copy_sqlite_bundle", counting_copy)

    reader = WorkNotificationReader(db_path=db, platform="win32", retry_delay_sec=0.01)
    first = reader.read_items()
    assert len(first) == 1 and first[0].id == "wn-10"
    assert copy_calls == 1

    # Unchanged DB + WAL must skip _copy_sqlite_bundle completely!
    second = reader.read_items()
    assert len(second) == 1 and second[0].id == "wn-10"
    assert copy_calls == 1

    # Touch companion -wal file -> stat gate invalidates and re-reads!
    wal = db.with_name(db.name + "-wal")
    wal.write_bytes(b"wal-change")
    third = reader.read_items()
    assert len(third) == 1
    assert copy_calls == 2

    # Simulate transient DatabaseError on attempt 1, success on retry
    real_query = wn_mod._query_wpn_rows
    attempts = {"count": 0}

    def flaky_query(path: Path):
        attempts["count"] += 1
        if attempts["count"] == 1:
            raise sqlite3.DatabaseError("database disk image is malformed (checkpoint)")
        return real_query(path)

    monkeypatch.setattr(wn_mod, "_query_wpn_rows", flaky_query)
    wal.write_bytes(b"wal-change-2222")
    recovered = reader.read_items()
    assert len(recovered) == 1 and recovered[0].id == "wn-10"
    assert attempts["count"] == 2

    # Simulate persistent DatabaseError on both attempts -> keeps cached list
    def always_fail(_path: Path):
        raise sqlite3.DatabaseError("locked during checkpoint")

    monkeypatch.setattr(wn_mod, "_query_wpn_rows", always_fail)
    wal.write_bytes(b"wal-change-333333")
    preserved = reader.read_items()
    assert len(preserved) == 1 and preserved[0].id == "wn-10"
