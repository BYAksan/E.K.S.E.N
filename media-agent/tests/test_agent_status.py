from vision_media_agent.agent_hook import handle, make_title
from vision_media_agent.agent_status import AgentStatusReader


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
