import json
import sqlite3

from karya import runlog


def test_local_log_is_json_and_redacts_secrets(tmp_path):
    secret = "secret-test-key"
    path = runlog.append_run(tmp_path, "test-session", {"prompt": [f"key={secret}"], "raw_response": {"value": secret}}, (secret,))
    record = json.loads(path.read_text(encoding="utf-8"))
    assert secret not in str(record) and "[redacted]" in str(record)
    assert path.parent.parent == tmp_path and "test-session" not in path.name


def test_cache_only_records_observed_changes_without_marking_verified(tmp_path):
    runlog.save_candidate(tmp_path, {"screen_sig": "abc", "action": "tap", "node_id": 1, "after_sig": "def", "outcome": "failed"})
    assert not (tmp_path / "action_candidates.sqlite").exists()
    runlog.save_candidate(tmp_path, {"screen_sig": "abc", "action": "tap", "node_id": 1, "after_sig": "def", "outcome": "changed"})
    with sqlite3.connect(tmp_path / "action_candidates.sqlite") as db:
        assert db.execute("SELECT screen_sig, verified FROM candidates").fetchall() == [("abc", 0)]


def test_old_records_are_forgotten(tmp_path):
    from karya.runlog import append_run
    for name in ("2020-01-01", "notes"):
        (tmp_path / name).mkdir()
        (tmp_path / name / "a.jsonl").write_text("x")
    written = append_run(tmp_path, "s", {"a": 1})
    assert written.exists() and (tmp_path / "notes").exists() and not (tmp_path / "2020-01-01").exists()
