from vision_media_agent.agent_hook import handle, make_title
import json

import pytest

from vision_media_agent.agent_status import AgentStatusReader


@pytest.fixture(autouse=True)
def isolated_home(tmp_path, monkeypatch):
    monkeypatch.setenv("HOME", str(tmp_path / "home"))


def claude(tmp_path, event, now, **data):
    handle("claude", event, {"session_id": "s1", **data}, tmp_path, now)


def states(tmp_path, now):
    return [(i["app"], i["title"], i["state"]) for i in AgentStatusReader(tmp_path).read_items(now)]


def test_claude_lifecycle_keeps_first_title(tmp_path):
    claude(tmp_path, "UserPromptSubmit", 100, prompt="Logo tasarla\nayrıntılar")
    claude(tmp_path, "PreToolUse", 101, tool_name="AskUserQuestion", tool_input={"q": "gizli"})
    assert states(tmp_path, 102) == [("Claude", "Logo tasarla", "waiting")]
    assert "gizli" not in (tmp_path / "claude-s1.json").read_text()
    claude(tmp_path, "PostToolUse", 103, tool_name="AskUserQuestion")
    claude(tmp_path, "UserPromptSubmit", 104, prompt="başka bir şey")
    claude(tmp_path, "Stop", 105)
    assert states(tmp_path, 106) == [("Claude", "Logo tasarla", "done")]


def test_permission_error_and_decision_card(tmp_path):
    claude(tmp_path, "PermissionRequest", 100, tool_name="Bash")
    assert states(tmp_path, 101)[0][2] == "waiting"
    claude(tmp_path, "StopFailure", 102)
    assert states(tmp_path, 103)[0][2] == "error"
    claude(tmp_path, "UserPromptSubmit", 104)
    claude(tmp_path, "PostToolUse", 105, tool_name="mcp__hearthbot__request_decision")
    claude(tmp_path, "Stop", 106)
    assert states(tmp_path, 107)[0][2] == "waiting"


def test_antigravity_maybe_waiting_and_cancel(tmp_path):
    data = {"conversationId": "c1", "lastUserInput": "<x>meta</x>\nX konusu"}
    handle("antigravity", "PreInvocation", data, tmp_path, 100)
    handle("antigravity", "PreToolUse", {**data, "toolCall": {"name": "run_command"}}, tmp_path, 100)
    assert states(tmp_path, 110) == [("Antigravity", "X konusu", "working")]
    assert states(tmp_path, 200)[0][2] == "maybe_waiting"
    handle("antigravity", "Stop", {**data, "terminationReason": "USER_CANCELED"}, tmp_path, 201)
    assert states(tmp_path, 202) == []


def test_old_entries_disappear_and_poll_reports_emptying(tmp_path):
    claude(tmp_path, "Stop", 100)
    reader = AgentStatusReader(tmp_path)
    assert reader.poll(101)["items"]
    assert reader.poll(102) is None
    assert reader.poll(100 + 31 * 60)["items"] == []


def test_title_from_project_thread_wrapper():
    wake = '<wake><message trigger="true" from="human">Teams&#39;i bağla</message></wake>'
    assert make_title(wake) == "Teams'i bağla"
    assert make_title("<task-notification>x</task-notification>") == ""


def test_done_counts_down_and_leaves_after_five_minutes(tmp_path):
    claude(tmp_path, "Stop", 100)
    reader = AgentStatusReader(tmp_path)
    assert reader.poll(160)["items"][0]["left"] == 240
    assert reader.poll(161) is None
    assert reader.read_items(401) == []


def test_slash_commands_are_not_titles():
    assert make_title("/compact") == ""
    assert make_title("/review şu dosya") == ""
    assert make_title("/home/x klasörünü tara") == "/home/x klasörünü tara"


def test_plain_chat_uses_claudes_name_and_project_thread_uses_project(tmp_path):
    sessions, aliases = tmp_path / "sessions", tmp_path / "projects.json"
    sessions.mkdir()
    (sessions / "1.json").write_text(json.dumps({"sessionId": "a", "name": "Claude'un verdiği ad"}))
    (sessions / "2.json").write_text(json.dumps({"sessionId": "b", "name": "repo-71", "nameSource": "derived"}))
    (sessions / "3.json").write_text(json.dumps({"sessionId": "c", "name": "İkinci iş"}))
    aliases.write_text(json.dumps({"chan_X1": "E.K.S.E.N"}))
    wake = '<project id="chan_X1"><message trigger="true">ilk istek</message></project>'
    for sid, prompt in (("a", "ham istek"), ("b", "**Kalın** istek"), ("c", wake)):
        handle("claude", "UserPromptSubmit", {"session_id": sid, "prompt": prompt, "cwd": "/x/repo"}, tmp_path, 100)
    read = lambda: sorted(i["title"] for i in AgentStatusReader(tmp_path, sessions, aliases).read_items(101))
    assert read() == ["Claude'un verdiği ad", "E.K.S.E.N", "repo"]
    handle("claude", "UserPromptSubmit", {"session_id": "d", "prompt": wake, "cwd": "/x/repo"}, tmp_path, 100)
    assert "E.K.S.E.N\nİkinci iş" in read() and "E.K.S.E.N\nilk istek" in read()


def test_an_answer_that_asks_stays_waiting(tmp_path):
    def answer(text):
        claude(tmp_path, "UserPromptSubmit", 100)
        claude(tmp_path, "PostToolUse", 101, tool_name="mcp__hearthbot__post_message", tool_input={"text": text})
        claude(tmp_path, "Stop", 102, last_assistant_message="Gönderdim.")
        return states(tmp_path, 103)[0][2]

    assert answer('Dosya yolunu istiyorsan **"yap"** yaz; hazırlarım.') == "waiting"
    assert answer("Hangisini istersin?") == "waiting"
    assert answer("Kurdum, tablette. [bağlantı](https://x.test/a?b=1)") == "done"
    claude(tmp_path, "UserPromptSubmit", 104)
    (tmp_path / "claude-s1.json").unlink()
    claude(tmp_path, "Stop", 105, last_assistant_message="Devam edeyim mi?")
    assert states(tmp_path, 106)[0][2] == "waiting"


def test_link_points_at_the_session_or_the_thread(tmp_path):
    sessions = tmp_path / "sessions"
    sessions.mkdir()
    (sessions / "1.json").write_text(json.dumps({"sessionId": "a", "bridgeSessionId": "session_01Ab"}))
    wake = '<project id="chan_X1"><thread ts="cmsg_Y2"><message trigger="true">iş</message></thread></project>'
    for sid in ("a", "b"):
        handle("claude", "UserPromptSubmit", {"session_id": sid, "prompt": wake}, tmp_path, 100)
    reader = AgentStatusReader(tmp_path, sessions, tmp_path / "none.json")
    urls = {i["id"]: i.get("url") for i in reader.read_items(101)}
    assert urls == {
        "claude-a": "https://claude.ai/code/session_01Ab",
        "claude-b": "https://claude.ai/code/project/chan_X1?thread=cmsg_Y2",
    }
    (sessions / "1.json").unlink()
    assert {i.get("url") for i in reader.read_items(102)} == set(urls.values())


def test_tiles_keep_their_place_while_agents_work(tmp_path):
    for now, sid in ((100, "a"), (101, "b"), (102, "a"), (103, "b")):
        handle("claude", "UserPromptSubmit", {"session_id": sid, "prompt": sid}, tmp_path, now)
        if now > 100:
            assert [i["id"] for i in AgentStatusReader(tmp_path).read_items(now)] == ["claude-a", "claude-b"]


def test_a_new_connection_gets_the_list_even_when_empty(tmp_path):
    reader = AgentStatusReader(tmp_path)
    assert reader.poll(100) == {"type": "agents", "items": []}
    assert reader.poll(101) is None
