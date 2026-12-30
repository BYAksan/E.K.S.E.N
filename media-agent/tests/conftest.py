import pytest

from vision_media_agent import client


@pytest.fixture(autouse=True)
def _short_roles_wait(monkeypatch):
    """The fake tablets in these tests mostly predate roles; do not wait long for them."""
    monkeypatch.setattr(client, "ROLES_WAIT_SEC", 0.2)
