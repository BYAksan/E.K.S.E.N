import sqlite3

from vision_media_agent.browser_history import YoutubeUrlFinder


def _history(home, rows):
    folder = home / ".config/google-chrome/Default"
    folder.mkdir(parents=True)
    db = sqlite3.connect(folder / "History")
    db.execute("CREATE TABLE urls (url TEXT, title TEXT, last_visit_time INTEGER)")
    db.executemany("INSERT INTO urls VALUES (?, ?, ?)", rows)
    db.commit()
    db.close()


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
