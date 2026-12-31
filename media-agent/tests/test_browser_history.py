import os
import sqlite3

from vision_media_agent import browser_history
from vision_media_agent.browser_history import YoutubeUrlFinder


def _history(home, rows, *, profile=".config/google-chrome/Default", with_index=False):
    folder = home / profile
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / "History"
    db = sqlite3.connect(path)
    db.execute("CREATE TABLE IF NOT EXISTS urls (url TEXT, title TEXT, last_visit_time INTEGER)")
    if with_index:
        db.execute("CREATE INDEX IF NOT EXISTS urls_url_index ON urls (url)")
    db.executemany("INSERT INTO urls VALUES (?, ?, ?)", rows)
    db.commit()
    db.close()
    return path


def test_finds_newest_youtube_url_with_exact_title(tmp_path):
    _history(tmp_path, [
        ("https://www.youtube.com/watch?v=old00000000", "Vice City - YouTube", 1),
        ("https://www.youtube.com/watch?v=new00000000", "(3) Vice City - YouTube", 2),
        ("https://www.youtube.com/watch?v=other000000", "Vice City Stories - YouTube", 3),
        ("https://example.com/watch?v=x", "Vice City - YouTube", 4),
    ])
    finder = YoutubeUrlFinder(tmp_path)
    assert finder.find("Vice City") == "https://www.youtube.com/watch?v=new00000000"


def test_unknown_title_returns_none(tmp_path):
    _history(tmp_path, [("https://www.youtube.com/watch?v=a", "Başka - YouTube", 1)])
    assert YoutubeUrlFinder(tmp_path).find("100%_yok") is None


def test_query_plan_uses_urls_url_index_and_filters_hosts(tmp_path):
    path = _history(
        tmp_path,
        [
            ("https://music.youtube.com/watch?v=music111111", "Synthwave - YouTube Music", 5),
            ("https://www.youtube.com.evil.com/watch?v=bad", "Synthwave - YouTube", 10),
            ("https://www.youtube.com0/watch?v=bad2", "Synthwave - YouTube", 11),
        ],
        with_index=True,
    )
    conn = sqlite3.connect(f"{path.as_uri()}?mode=ro&immutable=1", uri=True)
    try:
        plan_lines = [
            row[-1]
            for row in conn.execute(f"EXPLAIN QUERY PLAN {browser_history._QUERY_SQL}", ("%Synthwave%",)).fetchall()
        ]
    finally:
        conn.close()

    plan_text = "\n".join(plan_lines)
    assert "urls_url_index" in plan_text
    assert "SCAN urls" not in plan_text

    finder = YoutubeUrlFinder(tmp_path)
    assert finder.find("Synthwave") == "https://music.youtube.com/watch?v=music111111"


def test_multi_profile_early_exit(tmp_path, monkeypatch):
    older = _history(
        tmp_path,
        [("https://www.youtube.com/watch?v=older000000", "Track A - YouTube", 100)],
        profile=".config/google-chrome/Default",
    )
    newer = _history(
        tmp_path,
        [
            ("https://www.youtube.com/watch?v=newer000000", "Track A - YouTube", 50),
            ("https://www.youtube.com/watch?v=onlynew0000", "Track B - YouTube", 60),
        ],
        profile=".config/google-chrome/Profile 1",
    )
    os.utime(older, (1_000_000, 1_000_000))
    os.utime(newer, (2_000_000, 2_000_000))

    queried: list[str] = []
    real_query = browser_history._query

    def spy_query(history, title):
        queried.append(history.parent.name)
        return real_query(history, title)

    monkeypatch.setattr(browser_history, "_query", spy_query)

    finder = YoutubeUrlFinder(tmp_path)
    assert finder.find("Track A") == "https://www.youtube.com/watch?v=newer000000"
    assert queried == ["Profile 1"]


def test_history_files_isolates_oserror(tmp_path, monkeypatch):
    good = _history(
        tmp_path,
        [("https://www.youtube.com/watch?v=good0000000", "Good - YouTube", 1)],
        profile=".config/google-chrome/Default",
    )
    bad = _history(
        tmp_path,
        [("https://www.youtube.com/watch?v=bad00000000", "Bad - YouTube", 1)],
        profile=".config/google-chrome/Profile 2",
    )

    real_stat = type(bad).stat

    def flaky_stat(self, *args, **kwargs):
        if self == bad:
            raise OSError("permission denied")
        return real_stat(self, *args, **kwargs)

    monkeypatch.setattr(type(bad), "stat", flaky_stat)

    entries = browser_history._history_files(tmp_path)
    assert [path for path, _, _ in entries] == [good]


def test_unchanged_history_skips_sqlite_and_change_requeries_immediately(tmp_path, monkeypatch):
    path = _history(tmp_path, [("https://www.youtube.com/watch?v=other000000", "Other - YouTube", 1)])

    now = [100.0]
    monkeypatch.setattr(browser_history.time, "monotonic", lambda: now[0])

    calls = 0
    real_query = browser_history._query

    def spy_query(history, title):
        nonlocal calls
        calls += 1
        return real_query(history, title)

    monkeypatch.setattr(browser_history, "_query", spy_query)

    finder = YoutubeUrlFinder(tmp_path)
    assert finder.find("Pending") is None
    assert calls == 1

    # Even well past the retry delay, unchanged History skips SQLite.
    now[0] = 110.0
    assert finder.find("Pending") is None
    assert calls == 1

    # Writing the new row changes (st_mtime_ns, st_size); re-query happens immediately.
    _history(tmp_path, [("https://www.youtube.com/watch?v=found000000", "Pending - YouTube", 2)])
    stat = path.stat()
    os.utime(path, ns=(stat.st_atime_ns, stat.st_mtime_ns + 1_000_000))

    now[0] = 110.1
    assert finder.find("Pending") == "https://www.youtube.com/watch?v=found000000"
    assert calls == 2


def test_exponential_backoff_and_reset_on_signature_change(tmp_path, monkeypatch):
    assert [browser_history._retry_delay(i) for i in range(1, 7)] == [2.0, 4.0, 8.0, 16.0, 30.0, 30.0]

    path = _history(tmp_path, [("https://www.youtube.com/watch?v=a", "Other - YouTube", 1)])

    now = [0.0]
    monkeypatch.setattr(browser_history.time, "monotonic", lambda: now[0])

    calls = 0

    def failing_query(history, title):
        nonlocal calls
        calls += 1
        raise sqlite3.OperationalError("database is locked")

    monkeypatch.setattr(browser_history, "_query", failing_query)

    finder = YoutubeUrlFinder(tmp_path)
    assert finder.find("Flaky") is None
    assert calls == 1

    # Backoff schedule: +2.0 (2.0), +4.0 (6.0), +8.0 (14.0), +16.0 (30.0), +30.0 (60.0)
    for expected_retry in (2.0, 6.0, 14.0, 30.0, 60.0):
        now[0] = expected_retry - 0.1
        assert finder.find("Flaky") is None
        prev_calls = calls
        now[0] = expected_retry
        assert finder.find("Flaky") is None
        assert calls == prev_calls + 1

    # Next retry would be at 90.0; changing History signature resets backoff and retries immediately.
    stat = path.stat()
    os.utime(path, ns=(stat.st_atime_ns, stat.st_mtime_ns + 1_000_000))
    now[0] = 61.0
    assert finder.find("Flaky") is None
    assert calls == 7

    # Backoff was reset to 2.0s (next retry at 63.0).
    now[0] = 62.9
    assert finder.find("Flaky") is None
    assert calls == 7
    now[0] = 63.0
    assert finder.find("Flaky") is None
    assert calls == 8


def test_lru_cache_evicts_only_least_recently_used(tmp_path, monkeypatch):
    _history(
        tmp_path,
        [
            ("https://www.youtube.com/watch?v=v1", "Title 1 - YouTube", 1),
            ("https://www.youtube.com/watch?v=v2", "Title 2 - YouTube", 2),
            ("https://www.youtube.com/watch?v=v3", "Title 3 - YouTube", 3),
            ("https://www.youtube.com/watch?v=v4", "Title 4 - YouTube", 4),
        ],
    )
    monkeypatch.setattr(browser_history, "_MAX_CACHE", 3)

    queried: list[str] = []
    real_query = browser_history._query

    def spy_query(history, title):
        queried.append(title)
        return real_query(history, title)

    monkeypatch.setattr(browser_history, "_query", spy_query)

    finder = YoutubeUrlFinder(tmp_path)
    assert finder.find("Title 1") == "https://www.youtube.com/watch?v=v1"
    assert finder.find("Title 2") == "https://www.youtube.com/watch?v=v2"
    assert finder.find("Title 3") == "https://www.youtube.com/watch?v=v3"
    # Touch Title 1 so Title 2 becomes the least recently used entry.
    assert finder.find("Title 1") == "https://www.youtube.com/watch?v=v1"
    assert queried == ["Title 1", "Title 2", "Title 3"]

    # Inserting Title 4 should evict only Title 2.
    assert finder.find("Title 4") == "https://www.youtube.com/watch?v=v4"
    assert queried == ["Title 1", "Title 2", "Title 3", "Title 4"]

    # Title 1, Title 3, and Title 4 remain cached (no additional SQLite queries).
    assert finder.find("Title 1") == "https://www.youtube.com/watch?v=v1"
    assert finder.find("Title 3") == "https://www.youtube.com/watch?v=v3"
    assert finder.find("Title 4") == "https://www.youtube.com/watch?v=v4"
    assert queried == ["Title 1", "Title 2", "Title 3", "Title 4"]

    # Title 2 was evicted, so looking it up queries SQLite again.
    assert finder.find("Title 2") == "https://www.youtube.com/watch?v=v2"
    assert queried == ["Title 1", "Title 2", "Title 3", "Title 4", "Title 2"]
