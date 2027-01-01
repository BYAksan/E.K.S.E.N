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


def test_unchanged_files_skip_open_and_json_loads(tmp_path, monkeypatch):
    import builtins
    import io

    agents, sessions, aliases = tmp_path / "agents", tmp_path / "sessions", tmp_path / "projects.json"
    agents.mkdir()
    sessions.mkdir()
    (sessions / "1.json").write_text(json.dumps({"sessionId": "a", "name": "Sohbet A", "bridgeSessionId": "session_01Ab"}))
    (sessions / "bad.json").write_text("{broken json")
    aliases.write_text(json.dumps({"chan_X1": "Proje X"}))
    handle("claude", "UserPromptSubmit", {"session_id": "a", "prompt": "iş", "cwd": "/x/repo"}, agents, 100)
    (agents / "corrupt.json").write_text("{not valid json")

    reader = AgentStatusReader(agents, sessions, aliases)
    first = reader.poll(101)
    assert first is not None and len(first["items"]) == 1

    opens = 0
    loads = 0
    real_open = builtins.open
    real_io_open = io.open
    real_loads = json.loads

    def spy_open(*args, **kwargs):
        nonlocal opens
        opens += 1
        return real_open(*args, **kwargs)

    def spy_io_open(*args, **kwargs):
        nonlocal opens
        opens += 1
        return real_io_open(*args, **kwargs)

    def spy_loads(*args, **kwargs):
        nonlocal loads
        loads += 1
        return real_loads(*args, **kwargs)

    monkeypatch.setattr(builtins, "open", spy_open)
    monkeypatch.setattr(io, "open", spy_io_open)
    monkeypatch.setattr(json, "loads", spy_loads)

    assert reader.poll(102) is None
    assert reader.poll(115) is not None  # RESEND_SEC elapsed, still no disk reads
    assert opens == 0
    assert loads == 0


def test_cache_invalidation_on_update_including_nanosecond_mtime(tmp_path):
    import os

    agents, sessions, aliases = tmp_path / "agents", tmp_path / "sessions", tmp_path / "projects.json"
    agents.mkdir()
    sessions.mkdir()
    session_file = sessions / "1.json"
    session_file.write_text(json.dumps({"sessionId": "a", "name": "Ad 1"}))
    aliases.write_text(json.dumps({"chan_X1": "Proj A"}))
    wake = '<project id="chan_X1"><message trigger="true">ilk</message></project>'
    handle("claude", "UserPromptSubmit", {"session_id": "a", "prompt": "p1"}, agents, 100)
    handle("claude", "UserPromptSubmit", {"session_id": "b", "prompt": wake}, agents, 100)

    reader = AgentStatusReader(agents, sessions, aliases)
    by_id = {i["id"]: i["title"] for i in reader.read_items(101)}
    assert by_id == {"claude-a": "Ad 1", "claude-b": "Proj A"}

    # Same-size, same-second update differing only in nanoseconds (st_mtime_ns).
    st = os.stat(session_file)
    session_file.write_text(json.dumps({"sessionId": "a", "name": "Ad 2"}))
    os.utime(session_file, ns=(st.st_atime_ns, st.st_mtime_ns + 1))

    st_alias = os.stat(aliases)
    aliases.write_text(json.dumps({"chan_X1": "Proj B"}))
    os.utime(aliases, ns=(st_alias.st_atime_ns, st_alias.st_mtime_ns + 1))

    by_id = {i["id"]: i["title"] for i in reader.read_items(102)}
    assert by_id == {"claude-a": "Ad 2", "claude-b": "Proj B"}

    # Updating agent status file invalidates agent cache.
    handle("claude", "Stop", {"session_id": "a"}, agents, 103)
    states_by_id = {i["id"]: i["state"] for i in reader.read_items(104)}
    assert states_by_id["claude-a"] == "done"


def test_cached_records_preserve_done_countdown_and_antigravity_maybe_waiting(tmp_path, monkeypatch):
    import builtins

    agents = tmp_path / "agents"
    agents.mkdir()
    handle("claude", "Stop", {"session_id": "s1"}, agents, 100)
    ag_data = {"conversationId": "c1", "lastUserInput": "X konusu"}
    handle("antigravity", "PreInvocation", ag_data, agents, 100)
    handle("antigravity", "PreToolUse", {**ag_data, "toolCall": {"name": "run_command"}}, agents, 100)

    reader = AgentStatusReader(agents, tmp_path / "missing-sessions", tmp_path / "missing.json")
    initial = {i["id"]: i for i in reader.read_items(110)}
    assert initial["claude-s1"]["left"] == 290
    assert initial["antigravity-c1"]["state"] == "working"

    real_open = builtins.open
    opens = 0

    def spy_open(*args, **kwargs):
        nonlocal opens
        opens += 1
        return real_open(*args, **kwargs)

    monkeypatch.setattr(builtins, "open", spy_open)

    later = {i["id"]: i for i in reader.read_items(200)}
    assert later["claude-s1"]["left"] == 200
    assert later["antigravity-c1"]["state"] == "maybe_waiting"
    # After 5 minutes, done item expires without re-reading disk.
    after_done = {i["id"]: i for i in reader.read_items(401)}
    assert "claude-s1" not in after_done
    assert after_done["antigravity-c1"]["state"] == "maybe_waiting"
    assert opens == 0


def test_cache_eviction_and_bridges_cleanup_on_deletion_and_24h_unlink(tmp_path):
    agents, sessions, aliases = tmp_path / "agents", tmp_path / "sessions", tmp_path / "projects.json"
    agents.mkdir()
    sessions.mkdir()
    (sessions / "1.json").write_text(json.dumps({"sessionId": "a", "bridgeSessionId": "session_01Ab"}))
    (sessions / "2.json").write_text(json.dumps({"sessionId": "b", "bridgeSessionId": "session_02Cd"}))
    aliases.write_text(json.dumps({"repo": "Repo"}))
    handle("claude", "UserPromptSubmit", {"session_id": "a", "prompt": "iş a", "cwd": "/x/repo"}, agents, 100)
    handle("claude", "UserPromptSubmit", {"session_id": "b", "prompt": "iş b", "cwd": "/x/repo"}, agents, 100)

    reader = AgentStatusReader(agents, sessions, aliases)
    items = {i["id"]: i for i in reader.read_items(101)}
    assert items["claude-a"]["url"] == "https://claude.ai/code/session_01Ab"
    assert items["claude-b"]["url"] == "https://claude.ai/code/session_02Cd"
    assert set(reader._session_cache) == {"1.json", "2.json"}
    assert set(reader._agent_cache) == {"claude-a.json", "claude-b.json"}
    assert reader._projects_cache is not None

    # Deleting session file keeps bridge while agent file exists, but evicts session cache entry.
    (sessions / "1.json").unlink()
    (sessions / "2.json").unlink()
    items = {i["id"]: i for i in reader.read_items(102)}
    assert items["claude-a"]["url"] == "https://claude.ai/code/session_01Ab"
    assert reader._session_cache == {}
    assert set(reader._bridges) == {"a", "b"}

    # Deleting agent file a and projects.json cleans up their caches and removes bridge a.
    (agents / "claude-a.json").unlink()
    aliases.unlink()
    reader.read_items(103)
    assert "claude-a.json" not in reader._agent_cache
    assert reader._projects_cache is None
    assert set(reader._bridges) == {"b"}

    # After 24 hours, agent file b is unlinked and removed from both agent cache and bridges.
    assert reader.read_items(100 + 24 * 3600 + 1) == []
    assert not (agents / "claude-b.json").exists()
    assert reader._agent_cache == {}
    assert reader._bridges == {}


def test_missing_dirs_and_concurrent_file_vanish_are_safe(tmp_path, monkeypatch):
    import builtins

    reader = AgentStatusReader(tmp_path / "no-agents", tmp_path / "no-sessions", tmp_path / "no-projects.json")
    assert reader.read_items(100) == []

    agents, sessions = tmp_path / "agents", tmp_path / "sessions"
    agents.mkdir()
    sessions.mkdir()
    (sessions / "1.json").write_text(json.dumps({"sessionId": "a", "name": "A"}))
    handle("claude", "UserPromptSubmit", {"session_id": "a", "prompt": "iş"}, agents, 100)

    real_open = builtins.open

    def vanishing_open(path, *args, **kwargs):
        if str(path).endswith("claude-a.json"):
            raise FileNotFoundError(path)
        return real_open(path, *args, **kwargs)

    monkeypatch.setattr(builtins, "open", vanishing_open)
    reader2 = AgentStatusReader(agents, sessions, tmp_path / "no-projects.json")
    assert reader2.read_items(101) == []
    assert "claude-a.json" not in reader2._agent_cache


def test_251_unchanged_files_poll_speedup_and_zero_opens(tmp_path, monkeypatch):
    import builtins
    import statistics
    import time

    agents, sessions, projects = tmp_path / "agents", tmp_path / "sessions", tmp_path / "projects.json"
    agents.mkdir()
    sessions.mkdir()
    projects.write_text(json.dumps({f"proj_{i}": f"Project {i}" for i in range(20)}), encoding="utf-8")
    now = 10000.0
    for i in range(125):
        (sessions / f"{i}.json").write_text(
            json.dumps({"sessionId": f"s{i}", "name": f"Chat {i}", "bridgeSessionId": f"session_01Ab{i}"}),
            encoding="utf-8",
        )
        (agents / f"claude-s{i}.json").write_text(
            json.dumps({"app": "claude", "state": "working", "updated": now - (i % 60), "title": f"Task {i}"}),
            encoding="utf-8",
        )

    reader = AgentStatusReader(agents, sessions, projects)
    t_cold0 = time.perf_counter()
    first = reader.poll(now)
    cold_ms = (time.perf_counter() - t_cold0) * 1000.0
    assert first is not None and len(first["items"]) == 12

    opens = 0
    loads = 0
    real_open = builtins.open
    real_loads = json.loads

    def spy_open(*args, **kwargs):
        nonlocal opens
        opens += 1
        return real_open(*args, **kwargs)

    def spy_loads(*args, **kwargs):
        nonlocal loads
        loads += 1
        return real_loads(*args, **kwargs)

    monkeypatch.setattr(builtins, "open", spy_open)
    monkeypatch.setattr(json, "loads", spy_loads)

    warm_times = []
    for step in range(30):
        t0 = time.perf_counter()
        reader.poll(now + 1 + step * 0.1)
        warm_times.append((time.perf_counter() - t0) * 1000.0)

    warm_median_ms = statistics.median(warm_times)
    assert opens == 0
    assert loads == 0
    assert warm_median_ms < cold_ms
