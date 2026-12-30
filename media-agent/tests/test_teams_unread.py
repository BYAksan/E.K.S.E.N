from vision_media_agent.teams_unread import TeamsUnreadReader, parse_unread


def test_parse_unread():
    assert parse_unread([]) is None
    assert parse_unread(["Chat | Microsoft Teams"]) == 0
    assert parse_unread(["(2) Chat | Microsoft Teams", "Calendar | Microsoft Teams"]) == 2


def test_read_only_on_drop_to_zero():
    titles = ["Chat"]
    reader = TeamsUnreadReader(platform="win32", titles=lambda: titles)
    assert reader.poll_if_changed() == {"type": "teams_unread", "count": 0, "read": False}
    titles[:] = ["(2) Chat"]
    assert reader.poll_if_changed()["read"] is False
    titles[:] = []
    assert reader.poll_if_changed() is None
    titles[:] = ["Chat"]
    assert reader.poll_if_changed() == {"type": "teams_unread", "count": 0, "read": True}
