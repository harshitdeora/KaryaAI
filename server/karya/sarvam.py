"""Thin wrapper around the Sarvam products KaryaAI uses.

Saaras (speech to text), Sarvam 105B (tool calling), Prism (decisions), Bulbul
(text to speech) and a Token Factory vision model for photos. Everything that
talks to Sarvam goes through here, so retries, timing and error handling live
in one place.
"""

from __future__ import annotations

import base64
import hashlib
import logging
import os
import tempfile
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, TypeVar

import httpx
from sarvamai import SarvamAI
from sarvamai.core.api_error import ApiError

from .config import Settings
from .voices import normalize_language, pick_voice

log = logging.getLogger(__name__)
T = TypeVar("T")

RETRYABLE = {429, 500, 502, 503, 504}
STT_KEYTERMS = ["dark mode", "alarm", "timer", "wifi", "bluetooth", "brightness", "volume", "ringtone", "wallpaper"]

ACTION_SCHEMA = {
    "type": "object",
    "properties": {
        "action": {"type": "string", "enum": ["click", "long_click", "scroll", "set_text", "back", "open_app", "done", "ask_user"]},
        "node_id": {"type": ["integer", "null"]},
        "text": {"type": ["string", "null"]},
        "reason": {"type": "string"},
        "confidence": {"type": "number", "minimum": 0, "maximum": 1},
    },
    "required": ["action", "node_id", "text", "reason", "confidence"],
    "additionalProperties": False,
}
EMIT_ACTION = {"type": "function", "function": {"name": "emit_action", "description": "Return the proposed action in the required schema.", "parameters": ACTION_SCHEMA}}



class SarvamError(RuntimeError):
    """A Sarvam call failed in a way the agent should tell the user about."""

    def __init__(self, message: str, status: int | None = None):
        super().__init__(message)
        self.status = status

    @property
    def out_of_credits(self) -> bool:
        return self.status == 402


@dataclass
class Transcript:
    text: str
    language: str


@dataclass
class Timings:
    """Milliseconds spent in each Sarvam call during one turn."""

    stages: dict[str, int] = field(default_factory=dict)

    def add(self, name: str, ms: int) -> None:
        self.stages[name] = self.stages.get(name, 0) + ms

    def __str__(self) -> str:
        total = sum(self.stages.values())
        parts = ", ".join(f"{k} {v} ms" for k, v in self.stages.items())
        return f"{parts} (total {total} ms)"


class Sarvam:
    def __init__(self, settings: Settings, client: SarvamAI | None = None):
        self.settings = settings
        self.client = client or SarvamAI(api_subscription_key=settings.api_key, timeout=30)
        self.timings = Timings()
        self.audit: list[dict[str, Any]] | None = None

    # -- plumbing ---------------------------------------------------------

    def _call(self, stage: str, fn: Callable[[], T], attempts: int = 3) -> T:
        delay = 0.5
        for attempt in range(1, attempts + 1):
            start = time.perf_counter()
            try:
                return fn()
            except ApiError as e:
                status = e.status_code
                if status in RETRYABLE and attempt < attempts:
                    retry_after = _retry_after(e.headers)
                    wait = retry_after if retry_after is not None else delay
                    log.warning("%s: HTTP %s, retrying in %.1fs", stage, status, wait)
                    time.sleep(wait)
                    delay *= 2
                    continue
                # Provider error bodies can echo request data; never include the configured key.
                body = str(e.body)
                key = getattr(self.settings, "api_key", "")
                if key:
                    body = body.replace(key, "[redacted]")
                raise SarvamError(f"{stage} failed: HTTP {status}: {body}", status) from e
            except httpx.TransportError as e:
                if attempt < attempts and not isinstance(e, httpx.ReadTimeout):
                    time.sleep(delay)
                    delay *= 2
                    continue
                raise SarvamError(f"{stage} failed: {type(e).__name__}") from e
            finally:
                self.timings.add(stage, int((time.perf_counter() - start) * 1000))
        raise AssertionError("unreachable")

    # -- Saaras: speech to text ------------------------------------------

    def transcribe(self, wav: bytes, language: str | None = None, app_terms: list[str] | None = None) -> Transcript:
        s = self.settings

        def run():
            kwargs = {
                "file": ("speech.wav", wav, "audio/wav"),
                "model": s.stt_model,
                "mode": s.stt_mode,
                "language_code": language or "unknown",
            }
            if s.stt_model == "saaras:v4":
                terms = list(STT_KEYTERMS)
                known = {term.casefold() for term in terms}
                for term in app_terms or []:
                    term = term.strip()[:64]
                    if term and term.casefold() not in known:
                        known.add(term.casefold())
                        terms.append(term)
                    if len(terms) >= 50:
                        break
                kwargs["keyterms"] = terms[:50]
            return self.client.speech_to_text.transcribe(**kwargs)

        r = self._call("stt", run)
        return Transcript(text=(r.transcript or "").strip(), language=normalize_language(r.language_code))

    # -- Sarvam 105B: tool calling ----------------------------------------

    def chat(
        self,
        messages: list[dict[str, Any]],
        tools: list[dict[str, Any]] | None = None,
        tool_choice: str = "auto",
        think: bool = True,
    ):
        s = self.settings
        kwargs: dict[str, Any] = {
            "model": s.chat_model,
            "messages": messages,
            "max_tokens": 1024,
            "temperature": 0.2,
        }
        if tools:
            kwargs["tools"] = tools
            kwargs["tool_choice"] = tool_choice
        if s.chat_model == "sarvam-105b":
            # None is sent as null, which turns reasoning off. Leaving it out would turn it on.
            kwargs["reasoning_effort"] = s.reasoning_effort if think else None
        r = self._call("llm", lambda: self.client.chat.completions(**kwargs))
        if r.choices[0].finish_reason == "length":
            log.warning("llm: the reply hit the token limit, so it is cut off or empty")
        return r.choices[0].message

    def operate(self, messages: list[dict[str, Any]], tools: list[dict[str, Any]], think: bool = True, room: int = 2048):
        """Choose one step on the phone's screen. The model thinks first here: a wrong tap costs more than two seconds.

        tool_choice stays on "auto", because "required" makes the model skip its thinking.
        """
        s = self.settings
        if not think:
            quick = {"model": s.chat_model, "messages": messages, "tools": tools, "tool_choice": "required", "max_tokens": 600, "temperature": 0.1}
            if s.chat_model == "sarvam-105b":
                quick["reasoning_effort"] = None
            return self._operate_call(messages, quick)
        kwargs: dict[str, Any] = {
            "model": s.operate_model, "messages": messages, "tools": tools, "tool_choice": "auto", "max_tokens": room, "temperature": 0.1,
        }
        if s.operate_model == "sarvam-105b":
            kwargs["reasoning_effort"] = s.reasoning_effort
        return self._operate_call(messages, kwargs)

    def _operate_call(self, messages: list[dict[str, Any]], kwargs: dict[str, Any]):
        response = None
        try:
            response = self._call("operate", lambda: self.client.chat.completions(**kwargs))
            return response.choices[0].message
        finally:
            if self.audit is not None:
                try:
                    raw = response.model_dump(mode="json") if response is not None and hasattr(response, "model_dump") else str(response) if response is not None else None
                except (TypeError, ValueError):
                    raw = "[response could not be serialized]"
                self.audit.append({"prompt": messages.copy(), "raw_response": raw})

    def emit_action(self, draft: dict[str, Any]) -> str:
        """Force a schema-only final call; its input contains no screen labels or message text."""
        import json
        messages = [
            {"role": "system", "content": "Return the given action unchanged using emit_action. Add a short reason and confidence. Do not invent target ids or text."},
            {"role": "user", "content": json.dumps(draft)},
        ]
        base = {"model": self.settings.chat_model, "messages": messages, "max_tokens": 600, "temperature": 0.1}
        if self.settings.chat_model == "sarvam-105b":
            base["reasoning_effort"] = None
        try:
            msg = self._operate_call(messages, {**base, "tools": [EMIT_ACTION], "tool_choice": {"type": "function", "function": {"name": "emit_action"}}})
            calls = msg.tool_calls or []
            return calls[0].function.arguments if len(calls) == 1 and calls[0].function.name == "emit_action" else ""
        except SarvamError:
            schema = {"type": "json_schema", "json_schema": {"name": "emit_action", "schema": ACTION_SCHEMA, "strict": True}}
            msg = self._operate_call(messages, {**base, "response_format": schema})
            return msg.content or ""

    # -- Token Factory: looking at photos ----------------------------------

    def look(self, messages: list[dict[str, Any]]) -> str:
        r = self._call(
            "vision",
            lambda: self.client.chat.completions_v2(
                model=self.settings.vision_model, messages=messages, max_tokens=1500, temperature=0.2
            ),
        )
        return r.choices[0].message.content or ""

    # -- Prism: decisions -------------------------------------------------

    def decide(self, state: Any, questions: dict[str, dict[str, Any]]) -> dict[str, Any]:
        r = self._call(
            "prism",
            lambda: self.client.decisions.create(
                model=self.settings.decision_model, state=state, questions=questions
            ),
        )
        return dict(r.answers)

    # -- Bulbul: text to speech -------------------------------------------

    def speak(self, text: str, language: str, codec: str = "mp3") -> bytes:
        """Return audio bytes. Identical replies are served from a disk cache."""
        model, speaker = pick_voice(language, self.settings.tts_model)
        language = normalize_language(language)
        key = hashlib.sha256(f"{model}|{speaker}|{language}|{codec}|{text}".encode()).hexdigest()[:32]
        path = self.settings.cache_dir / "tts" / f"{key}.{codec}"
        if path.exists():
            return path.read_bytes()

        def run():
            return self.client.text_to_speech.convert(
                text=text,
                language_code=language,
                model=model,
                speaker=speaker,
                output_audio_codec=codec,
            )

        r = self._call("tts", run)
        if not r.audios:
            raise SarvamError("tts returned no audio")
        if len(r.audios) > 1:
            log.warning("tts returned %d clips; replies should be short enough for one", len(r.audios))
        audio = base64.b64decode(r.audios[0])
        _write_whole(path, audio)
        return audio


def _write_whole(path: Path, data: bytes) -> None:
    """Write via a temporary file, so a crash never leaves half a clip in the cache."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=path.parent)
    with os.fdopen(fd, "wb") as f:
        f.write(data)
    os.replace(tmp, path)


def _retry_after(headers: dict[str, str] | None) -> float | None:
    if not headers:
        return None
    value = {k.lower(): v for k, v in headers.items()}.get("retry-after")
    try:
        return min(float(value), 10.0) if value else None
    except ValueError:
        return None
