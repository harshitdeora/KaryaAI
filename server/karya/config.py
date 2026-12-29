"""Settings, read from the environment and the git-ignored .env file at the repo root."""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path

from dotenv import load_dotenv

REPO_ROOT = Path(__file__).resolve().parents[2]
load_dotenv(REPO_ROOT / ".env")


@dataclass(frozen=True)
class Settings:
    api_key: str
    chat_model: str
    operate_model: str
    reasoning_effort: str | None
    stt_model: str
    stt_mode: str
    tts_model: str
    decision_model: str
    app_token: str | None
    cache_dir: Path
    # An address or web page where Wikipedia can reach whoever runs this server.
    wikipedia_contact: str = ""
    # Records of tasks and what was said, to find mistakes. Off on a server that other people use.
    keep_logs: bool = True
    # The most requests a day, from everyone together. One address may use a quarter of it.
    requests_per_day: int = 4000


def load_settings() -> Settings:
    key = os.getenv("SARVAM_API_KEY", "").strip()
    if not key:
        raise SystemExit(
            "SARVAM_API_KEY is missing. Copy .env.example to .env at the repo root and add your key."
        )
    effort = os.getenv("CHAT_REASONING_EFFORT", "low").strip() or None
    return Settings(
        api_key=key,
        chat_model=os.getenv("CHAT_MODEL", "sarvam-105b-conversations"),
        operate_model=os.getenv("OPERATE_MODEL", "sarvam-105b"),
        reasoning_effort=None if effort == "none" else effort,
        stt_model=os.getenv("STT_MODEL", "saaras:v4"),
        stt_mode=os.getenv("STT_MODE", "codemix"),
        tts_model=os.getenv("TTS_MODEL", "bulbul:v4-flash"),
        decision_model=os.getenv("DECISION_MODEL", "sarvam-prism"),
        app_token=os.getenv("APP_TOKEN", "").strip() or None,
        cache_dir=Path(os.getenv("CACHE_DIR", REPO_ROOT / ".cache")),
        wikipedia_contact=os.getenv("WIKIPEDIA_CONTACT", "").strip(),
        keep_logs=os.getenv("KEEP_LOGS", "yes").strip().lower() not in {"no", "off", "false", "0"},
        requests_per_day=int(os.getenv("REQUESTS_PER_DAY", "4000")),
    )
