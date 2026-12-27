"""Local, credential-redacted task diagnostics. No replay is performed."""

from __future__ import annotations

from contextlib import closing
import hashlib
import json
import re
import shutil
import sqlite3
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

KEEP_DAYS = 3
MAX_CANDIDATES = 5000
_DAY = re.compile(r"\d{4}-\d\d-\d\d")


def redact(value: Any, secrets: tuple[str, ...]) -> Any:
    if isinstance(value, str):
        for secret in secrets:
            if secret:
                value = value.replace(secret, "[redacted]")
        return value
    if isinstance(value, dict):
        return {redact(str(k), secrets): redact(v, secrets) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [redact(v, secrets) for v in value]
    if value is None or isinstance(value, (bool, int, float)):
        return value
    return redact(str(value), secrets)


def forget_old(root: Path) -> None:
    """These records hold words from people's screens, so they do not stay."""
    oldest = (datetime.now(timezone.utc) - timedelta(days=KEEP_DAYS)).strftime("%Y-%m-%d")
    for day in root.iterdir():
        if day.is_dir() and _DAY.fullmatch(day.name) and day.name < oldest:
            shutil.rmtree(day, ignore_errors=True)
    db_path = root / "action_candidates.sqlite"
    if db_path.exists():
        try:
            with closing(sqlite3.connect(db_path, timeout=2)) as db, db:
                db.execute("DELETE FROM candidates WHERE rowid NOT IN (SELECT rowid FROM candidates ORDER BY rowid DESC LIMIT ?)", (MAX_CANDIDATES,))
        except sqlite3.Error:
            pass


def append_run(root: Path, session: str, record: dict[str, Any], secrets: tuple[str, ...] = ()) -> Path:
    """Append one request record to its session's UTC daily file."""
    day = datetime.now(timezone.utc).strftime("%Y-%m-%d")
    directory = root / day
    if not directory.exists():
        directory.mkdir(parents=True, exist_ok=True)
        forget_old(root)
    session_name = hashlib.sha256(session.encode("utf-8")).hexdigest()[:24]
    path = directory / f"{session_name}.jsonl"
    line = json.dumps(redact(record, secrets), ensure_ascii=False, separators=(",", ":"))
    with path.open("a", encoding="utf-8") as output:
        output.write(line + "\n")
    return path


def save_candidate(root: Path, previous: dict[str, Any]) -> None:
    """Scaffold observed actions for later verification; entries are never replayed."""
    if previous.get("outcome") != "changed" or not previous.get("screen_sig"):
        return
    root.mkdir(parents=True, exist_ok=True)
    with closing(sqlite3.connect(root / "action_candidates.sqlite", timeout=2)) as db, db:
        db.execute("CREATE TABLE IF NOT EXISTS candidates (screen_sig TEXT NOT NULL, action TEXT NOT NULL, node_id INTEGER, after_sig TEXT, verified INTEGER NOT NULL DEFAULT 0)")
        db.execute("INSERT INTO candidates (screen_sig, action, node_id, after_sig) VALUES (?, ?, ?, ?)",
                   (previous["screen_sig"], previous.get("action", ""), previous.get("node_id"), previous.get("after_sig", "")))
        db.execute("DELETE FROM candidates WHERE rowid NOT IN (SELECT rowid FROM candidates ORDER BY rowid DESC LIMIT ?)", (MAX_CANDIDATES,))
