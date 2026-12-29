"""The server the phone talks to. One request per step.

  .venv\\Scripts\\python -m uvicorn karya.api:app --app-dir server --port 8000

Replies come back as text at once. The audio is made in the background and
fetched separately from /v1/speech/{id}, so the screen never waits for it.
"""

from __future__ import annotations

import hmac
import hashlib
import json
import logging
import re
import sqlite3
import threading
import time
import uuid
from collections import Counter, OrderedDict, defaultdict, deque
from concurrent.futures import Future, ThreadPoolExecutor
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Annotated, Any, Callable, Literal

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Request, Response, UploadFile
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from . import forms, operate, pages, runlog, safety
from .agent import Agent, TurnResult, failure_reply, interruption, overheard, no_safe_claim
from .config import Settings, load_settings
from .phrases import phrase
from .logging_utils import protect_handlers
from .sarvam import Sarvam, SarvamError
from .voices import LANGUAGE_NAMES, DEFAULT_LANGUAGE, as_man, normalize_language, typed_language

log = logging.getLogger("karya")

MAX_AUDIO_BYTES = 1_200_000  # 30 s of 16 kHz mono WAV, with room to spare
SESSION_TTL = 30 * 60
MAX_SESSIONS = 500
MAX_CLIPS = 300
REQUESTS_PER_MINUTE = 60
LOGS = Path(__file__).resolve().parents[1] / "logs"


@dataclass
class Session:
    agent: Agent
    sarvam: Sarvam
    language: str = DEFAULT_LANGUAGE
    # Someone who types reads the replies, so no speech is made for them.
    voice: bool = True
    # They have said something, so `language` is theirs and not only the default.
    started: bool = False
    app_terms: list[str] = field(default_factory=list)
    last_used: float = field(default_factory=time.monotonic)
    lock: threading.Lock = field(default_factory=threading.Lock)


class Store:
    """Everything the server remembers. It is all in memory and forgotten after half an hour."""

    def __init__(self, make_sarvam: Callable[[], Sarvam], requests_per_day: int = 4000):
        self._make = make_sarvam
        self._per_day = requests_per_day
        self._day = 0
        self._today: Counter[str] = Counter()
        self._sessions: OrderedDict[str, Session] = OrderedDict()
        self._clips: OrderedDict[str, Future[bytes]] = OrderedDict()
        self._hits: defaultdict[str, deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()
        self._pool = ThreadPoolExecutor(max_workers=4, thread_name_prefix="speech")

    def session(self, sid: str) -> Session:
        now = time.monotonic()
        with self._lock:
            while self._sessions:
                oldest = next(iter(self._sessions.values()))
                if now - oldest.last_used < SESSION_TTL and len(self._sessions) <= MAX_SESSIONS:
                    break
                self._sessions.popitem(last=False)
            s = self._sessions.get(sid)
            if s is None:
                sarvam = self._make()
                s = self._sessions[sid] = Session(Agent(sarvam), sarvam)
            s.last_used = now
            self._sessions.move_to_end(sid)
            return s

    def say(self, sarvam: Sarvam, text: str, language: str) -> str | None:
        """Start making the audio and return the ID to fetch it with."""
        if not text:
            return None
        clip = uuid.uuid4().hex
        future = self._pool.submit(sarvam.speak, text, language, man=as_man.get())
        with self._lock:
            self._clips[clip] = future
            while len(self._clips) > MAX_CLIPS:
                self._clips.popitem(last=False)
        return clip

    def clip(self, clip: str) -> Future[bytes] | None:
        with self._lock:
            return self._clips.get(clip)

    def allow(self, who: str) -> bool:
        now = time.monotonic()
        with self._lock:
            hits = self._hits[who]
            while hits and now - hits[0] > 60:
                hits.popleft()
            if len(hits) >= REQUESTS_PER_MINUTE:
                return False
            # The password is inside every app, so this is what keeps a stranger from using up the credits.
            day = int(time.time() // 86400)
            if day != self._day:
                self._day = day
                self._today.clear()
            if self._today.total() >= self._per_day or self._today[who] >= self._per_day // 4:
                return False
            self._today[who] += 1
            hits.append(now)
            if len(self._hits) > 5000:
                stale = [k for k, q in self._hits.items() if not q or now - q[-1] > 60]
                for k in stale:
                    del self._hits[k]
                if len(self._hits) > 5000:
                    for k in list(self._hits)[: len(self._hits) // 2]:
                        if k != who:
                            del self._hits[k]
            return True


# -- what goes over the wire ----------------------------------------------

SessionId = Annotated[str, Field(min_length=8, max_length=64, pattern=r"^[A-Za-z0-9-]+$")]


class ActionOut(BaseModel):
    id: str
    tool: str
    args: dict[str, Any]
    mode: str


class TurnOut(BaseModel):
    heard: str = ""
    reply: str = ""
    language: str
    speech: str | None = None
    action: ActionOut | None = None
    confirm: ActionOut | None = None
    asks: bool = False
    # They said that this was all, so the microphone can go off.
    ended: bool = False


class ResultIn(BaseModel):
    session: SessionId
    action_id: str = Field(max_length=64)
    status: Literal["done", "shown", "told", "opened_site", "unsure", "cancelled", "stopped", "error"]
    reason: str = Field("", max_length=200)
    detail: str = Field("", max_length=1000)


class ConfirmIn(BaseModel):
    session: SessionId
    action_id: str = Field(max_length=64)
    yes: bool


class ScreenBounds(BaseModel):
    left: int
    top: int
    right: int
    bottom: int


class Line(BaseModel):
    """One line of the screen: something to act on, or plain text (kind "text")."""

    id: int
    label: str = Field(min_length=1, max_length=400)
    kind: Literal["text", "button", "item", "switch", "slider", "slider icon", "field", "tab", "words", "option"] = "item"
    on: bool | None = None
    view_id_resource_name: str = Field("", max_length=200)
    class_name: str = Field("", max_length=200)
    is_clickable: bool | None = None
    bounds: ScreenBounds | None = None


class TaskStep(BaseModel):
    step: int = Field(ge=1)
    screen_sig: str = Field("", max_length=80)
    action: str = Field(max_length=40)
    node_id: int | None = None
    outcome: str = Field(max_length=40)
    after_sig: str = Field("", max_length=80)


class FormProgress(BaseModel):
    filled: list[Annotated[str, Field(max_length=400)]] = Field([], max_length=30)
    skipped: list[Annotated[str, Field(max_length=400)]] = Field([], max_length=30)
    field: str = Field("", max_length=400)
    answer: str = Field("", max_length=1000)


class ActIn(BaseModel):
    session: SessionId
    goal: str = Field(min_length=1, max_length=900)
    screen: str = Field("", max_length=100)
    title: str = Field("", max_length=100)
    lines: list[Line] = Field(max_length=300)
    taken: list[Annotated[str, Field(max_length=400)]] = Field([], max_length=40)
    seen: list[Annotated[str, Field(max_length=400)]] = Field([], max_length=100)
    history: list[TaskStep] = Field([], max_length=5)
    form: FormProgress | None = None
    screen_sig: str = Field("", max_length=80)
    can_scroll_down: bool = False
    can_scroll_up: bool = False


class ActOut(BaseModel):
    status: str
    form_field: str = ""
    say: str
    item: int | None
    onto: int | None = None
    text: str
    percent: int
    enter: bool
    options: list[str]
    confirm: bool
    detail: str
    language: str
    speech: str | None = None


class InterruptOut(BaseModel):
    heard: str = ""
    # "new", "then", "stop" or "go_on"
    wants: str = "go_on"


class AnswerOut(BaseModel):
    heard: str
    # For a yes/no question: "yes", "no" or "other". Only a clear yes is "yes". "new", for any question: they ask for something else instead.
    answer: str = "other"


class CheckIn(BaseModel):
    session: SessionId
    text: str = Field(min_length=1, max_length=20_000)
    language: str = DEFAULT_LANGUAGE


class CheckOut(BaseModel):
    verdict: str
    reasons: list[str]
    say: str
    speech: str | None = None


class PageIn(BaseModel):
    session: SessionId
    # Lines of the screen, or of a page the phone has read off a photo.
    lines: list[Annotated[str, Field(max_length=4000)]] = Field(min_length=1, max_length=400)
    how: Literal["aloud", "explain"] = "aloud"
    # A screen has menus and buttons around the text. A page does not.
    screen: bool = False
    # Without one, the language of the conversation.
    language: str | None = None


class PartOut(BaseModel):
    text: str
    language: str


class PageOut(BaseModel):
    parts: list[PartOut]
    language: str


class StudyIn(BaseModel):
    session: SessionId
    text: str = Field(min_length=20, max_length=20_000)
    language: str = DEFAULT_LANGUAGE


class AskOut(BaseModel):
    heard: str
    say: str = ""
    language: str


class SpeakIn(BaseModel):
    session: SessionId
    text: str = Field(min_length=1, max_length=1000)
    language: str = DEFAULT_LANGUAGE


# -- the app ----------------------------------------------------------------


def create_app(settings: Settings, make_sarvam: Callable[[], Sarvam] | None = None) -> FastAPI:
    store = Store(make_sarvam or (lambda: Sarvam(settings)), getattr(settings, "requests_per_day", 4000))
    keep_logs = getattr(settings, "keep_logs", True)

    def guard(request: Request) -> None:
        """Only our app may spend our credits."""
        if settings.app_token:
            sent = request.headers.get("x-karya-token", "")
            if not hmac.compare_digest(sent.encode(), settings.app_token.encode()):
                raise HTTPException(401, "wrong or missing X-Karya-Token")
        elif _came_from_outside(request):
            raise HTTPException(403, "set APP_TOKEN in .env before sharing this server")
        who = request.headers.get("cf-connecting-ip") or (request.client.host if request.client else "?")
        if not store.allow(who):
            raise HTTPException(429, "too many requests")

    app = FastAPI(title="KaryaAI", docs_url=None, redoc_url=None, openapi_url=None)
    async def who_speaks(x_voice: Annotated[str, Header()] = "") -> None:
        as_man.set(x_voice == "man")  # async, so that the endpoint sees it too

    secured = [Depends(guard), Depends(who_speaks)]

    @app.exception_handler(SarvamError)
    def sarvam_failed(_: Request, e: SarvamError) -> JSONResponse:
        log.error("%s", e)
        return JSONResponse({"detail": "out of credits" if e.out_of_credits else "sarvam failed"}, 503)

    def say(s: Session, text: str, language: str) -> str | None:
        return store.say(s.sarvam, text, language) if s.voice else None

    def turn_out(s: Session, r: TurnResult, heard: str = "") -> TurnOut:
        language = r.language or s.language
        log.info("%s/%s %s | %s", r.tool or "-", r.mode or "-", s.sarvam.timings, "; ".join(r.notes) if keep_logs else "")  # notes can quote what was said
        return TurnOut(
            heard=heard,
            reply=r.reply,
            language=language,
            speech=say(s, r.reply, language),
            action=ActionOut(**asdict(r.action)) if r.action else None,
            confirm=ActionOut(**asdict(r.confirm)) if r.confirm else None,
            asks=r.asks,
        )

    @app.api_route("/health", methods=["GET", "HEAD"])  # some uptime checks only send HEAD
    def health() -> dict[str, bool]:
        return {"ok": True}

    @app.post("/v1/turn", dependencies=secured)
    def turn(
        session: Annotated[SessionId, Form()],
        audio: Annotated[UploadFile | None, File()] = None,
        text: Annotated[str, Form(max_length=1000)] = "",
        language: Annotated[str, Form(max_length=10)] = DEFAULT_LANGUAGE,
        now: Annotated[str, Form(max_length=40)] = "",
        by_itself: Annotated[bool, Form()] = False,
        follow_up: Annotated[bool, Form()] = False,
        app_label: Annotated[list[str], Form()] = [],
        voice: Annotated[bool, Form()] = True,
        earlier: Annotated[str, Form(max_length=12_000)] = "",
        front: Annotated[str, Form(max_length=200)] = "",
    ) -> TurnOut:
        s = store.session(session)
        with s.lock:
            if earlier:
                s.agent.recall(_earlier(earlier))
            s.voice = voice
            s.sarvam.timings.clear()
            if audio is not None:
                wav = audio.file.read(MAX_AUDIO_BYTES + 1)
                if len(wav) > MAX_AUDIO_BYTES:
                    raise HTTPException(413, "recording is too long")
                s.app_terms = [term.strip()[:64] for term in app_label[:41] if term.strip()]
                try:
                    heard = s.sarvam.transcribe(wav, app_terms=s.app_terms) if s.app_terms else s.sarvam.transcribe(wav)
                except SarvamError as e:
                    if follow_up:  # it may only have been noise
                        log.warning("follow-up not heard: %s", e)
                        return turn_out(s, TurnResult(reply="", language=s.language))
                    lang = s.language if s.started else normalize_language(language)
                    return turn_out(s, TurnResult(reply=failure_reply(e, lang), language=lang, notes=[str(e)]))
                text, language = heard.text, heard.language
                if follow_up and text.strip():
                    # Nobody tapped the mic: it stayed on after the last task.
                    what = s.agent.follow_up(text)
                    if what != "more":
                        out = turn_out(s, TurnResult(reply="", language=s.language, notes=[f"follow-up: {what}"]), heard=text if what == "done" else "")
                        return out.model_copy(update={"ended": what == "done"})
                elif by_itself and text.strip() and s.agent.overheard(text):
                    return turn_out(s, TurnResult(reply="", language=s.language, notes=["background talk"]))  # the question still stands
            else:
                language = typed_language(text, language)
            # One word says little about the language: a Malayalam no was heard as English, and "ok" is typed in every language.
            one_word = len(text.split()) == 1 and (audio is not None or text.isascii())
            if text.strip() and not (s.started and one_word):
                s.language = normalize_language(language)
                s.started = True
            # Only a name, in one line: an app can call itself anything.
            s.agent.front = " ".join(re.sub(r"[^\w\s.&+'-]", " ", front).split())[:40]
            r = s.agent.handle(text, s.language, now)
            s.language = r.language
            return turn_out(s, r, heard=text)

    @app.post("/v1/confirm", dependencies=secured)
    def confirm(body: ConfirmIn) -> TurnOut:
        s = store.session(body.session)
        with s.lock:
            s.sarvam.timings.clear()
            return turn_out(s, s.agent.confirm(body.action_id, body.yes, s.language))

    @app.post("/v1/result", dependencies=secured)
    def result(body: ResultIn) -> TurnOut:
        s = store.session(body.session)
        with s.lock:
            s.sarvam.timings.clear()
            facts = body.model_dump(include={"status", "reason", "detail"}, exclude_defaults=True)
            return turn_out(s, s.agent.complete(body.action_id, facts))

    @app.post("/v1/act", dependencies=secured)
    def act(body: ActIn) -> ActOut:
        """The next single step of a task that KaryaAI does on the screen itself."""
        s = store.session(body.session)
        with s.lock:
            s.sarvam.timings.clear()
            s.sarvam.audit = []
            started = time.perf_counter()
            move = None
            lines = [e.model_dump() for e in body.lines]
            private_form = body.form is not None or forms.is_form(body.goal, lines)
            try:
                move = operate.next_move(
                    s.sarvam, body.goal, s.language, body.screen, body.title, lines,
                    body.taken, body.seen, (body.can_scroll_down, body.can_scroll_up), said=s.agent.task_said,
                    structured=[h.model_dump() for h in body.history], screen_sig=body.screen_sig,
                    form=body.form.model_dump() if body.form else None,
                )
            except SarvamError as e:
                move = operate.Move("stop", detail="the service had a problem, so the task was left unfinished", notes=[str(e)])
            finally:
                audit = s.sarvam.audit or []
                s.sarvam.audit = None
                previous = body.history[-1].model_dump() if body.history else {}
                signature = body.screen_sig or hashlib.sha256(json.dumps([e.model_dump() for e in body.lines], sort_keys=True).encode()).hexdigest()
                record = {
                    "ts": datetime.now(timezone.utc).isoformat(), "session": body.session, "screen_sig": signature,
                    "prompt": [entry["prompt"] for entry in audit], "raw_response": [entry["raw_response"] for entry in audit],
                    "parsed_action": asdict(move) if move else None, "outcome": previous.get("outcome"),
                    "sig_before": previous.get("screen_sig"), "sig_after": previous.get("after_sig"),
                    "latency_ms": round((time.perf_counter() - started) * 1000),
                }
                if private_form:
                    record.update(prompt=[], raw_response=[], parsed_action={
                        "status": move.status, "item": move.item, "confirm": move.confirm,
                    } if move else None)
                try:
                    secrets = (getattr(settings, "api_key", ""), settings.app_token or "")
                    if keep_logs:
                        runlog.append_run(LOGS, body.session, record, secrets)
                        runlog.save_candidate(LOGS, runlog.redact(previous, secrets))
                except (OSError, sqlite3.Error) as e:
                    log.warning("could not write local task diagnostics: %s", e)
            # Labels and typed text can be private, so the log only says what kind of step it was.
            log.info("act %s confirm=%s %s", move.status, move.confirm, s.sarvam.timings)
            if not private_form:
                log.debug("act notes: %s", move.notes)
            # Someone who cannot read well needs to hear the choices too, but not every detail of them.
            names = ", ".join(dict.fromkeys(o.split(" · ")[0] for o in move.options))
            spoken = move.say if move.form_field else f"{move.say} {names}".strip()
            out = {k: v for k, v in asdict(move).items() if k != "notes"}
            return ActOut(**out, language=s.language, speech=say(s, spoken, s.language))

    @app.post("/v1/interrupt", dependencies=secured)
    def interrupt(
        session: Annotated[SessionId, Form()],
        task: Annotated[str, Form(max_length=400)] = "",
        audio: Annotated[UploadFile | None, File()] = None,
        text: Annotated[str, Form(max_length=1000)] = "",
        by_itself: Annotated[bool, Form()] = False,
    ) -> InterruptOut:
        """Something was said while a task runs. Do they want something, or was it only noise? Without the lock, because the task goes on meanwhile."""
        s = store.session(session)
        wav = audio.file.read(MAX_AUDIO_BYTES + 1) if audio is not None else None
        if wav is not None and len(wav) > MAX_AUDIO_BYTES:
            raise HTTPException(413, "recording is too long")
        if wav is not None:
            try:
                text = (s.sarvam.transcribe(wav, app_terms=s.app_terms) if s.app_terms else s.sarvam.transcribe(wav)).text
            except SarvamError as e:
                log.warning("interruption not heard: %s", e)
                return InterruptOut()
        text = text.strip()
        return InterruptOut(heard=text, wants=interruption(s.sarvam, task, text, by_itself)) if text else InterruptOut()

    @app.post("/v1/answer", dependencies=secured)
    def answer(
        session: Annotated[SessionId, Form()],
        question: Annotated[str, Form(max_length=400)],
        form_answer: Annotated[bool, Form()] = False,
        audio: Annotated[UploadFile | None, File()] = None,
        text: Annotated[str, Form(max_length=1000)] = "",
    ) -> AnswerOut:
        """What the user said or typed when a task stopped to ask them something."""
        s = store.session(session)
        wav = audio.file.read(MAX_AUDIO_BYTES + 1) if audio is not None else None
        if wav is not None and len(wav) > MAX_AUDIO_BYTES:
            raise HTTPException(413, "recording is too long")
        with s.lock:
            heard = text.strip()[:300]
            if wav is not None:
                s.voice = True  # They are talking now, so talk back.
                try:
                    heard = (s.sarvam.transcribe(wav, app_terms=s.app_terms) if s.app_terms else s.sarvam.transcribe(wav)).text.strip()[:300]
                except SarvamError as e:
                    log.warning("answer not heard: %s", e)
                    return AnswerOut(heard="")
                if heard and overheard(s.sarvam, question, heard):
                    return AnswerOut(heard="")
            if not heard:
                return AnswerOut(heard="")
            if form_answer:
                if wav is not None and heard.endswith((".", "।")) and not heard.endswith(".."):
                    heard = heard[:-1].strip()
                return AnswerOut(heard=heard, answer="other")
            answer = s.agent.read_answer(heard, question)
            if answer != "yes" and s.agent.wants_something_else(heard, question):
                answer = "new"
            return AnswerOut(heard=heard, answer=answer)

    @app.post("/v1/check", dependencies=secured)
    def check(body: CheckIn) -> CheckOut:
        s = store.session(body.session)
        language = normalize_language(body.language)
        with s.lock:
            v = safety.check_message(s.sarvam, body.text, language)
            return CheckOut(**asdict(v), speech=store.say(s.sarvam, v.say, language))

    @app.post("/v1/page", dependencies=secured)
    def page(body: PageIn) -> PageOut:
        """A screen or a page, to be read aloud in its own words or explained in the user's language."""
        s = store.session(body.session)
        with s.lock:
            text = "\n".join(body.lines)
            language = normalize_language(body.language) if body.language else s.language
            if body.how == "explain":
                said = pages.explain(s.sarvam, text, language, LANGUAGE_NAMES[language])
                return PageOut(parts=[PartOut(text=said, language=language)], language=language)
            text = pages.main_text(s.sarvam, body.lines) if body.screen else text
            return PageOut(parts=[PartOut(**asdict(p)) for p in pages.split(text, language)], language=language)

    @app.post("/v1/ask", dependencies=secured)
    def ask(
        session: Annotated[SessionId, Form()],
        page: Annotated[str, Form(min_length=1, max_length=20_000)],
        language: Annotated[str, Form(max_length=10)] = DEFAULT_LANGUAGE,
        text: Annotated[str, Form(max_length=1000)] = "",
        audio: Annotated[UploadFile | None, File()] = None,
        earlier: Annotated[str, Form(max_length=12_000)] = "",
    ) -> AskOut:
        """A question about a picture or a file. The phone has read the words off it, and only they come here."""
        s = store.session(session)
        with s.lock:
            if earlier:
                s.agent.recall(_earlier(earlier))
            if audio is not None:
                wav = audio.file.read(MAX_AUDIO_BYTES + 1)
                if len(wav) > MAX_AUDIO_BYTES:
                    raise HTTPException(413, "recording is too long")
                spoken = s.sarvam.transcribe(wav)
                heard, language = spoken.text.strip(), normalize_language(spoken.language)
            else:
                heard, language = text.strip(), typed_language(text, language)
            if not heard:
                return AskOut(heard="", language=normalize_language(language))
            s.language, s.started = language, True
            said = no_safe_claim(pages.answer(s.sarvam, page, heard, language, LANGUAGE_NAMES[language]), heard, language)
            s.agent.recall_page(heard, page, said)
            return AskOut(heard=heard, say=said, language=language)

    @app.post("/v1/study", dependencies=secured)
    def study(body: StudyIn) -> dict[str, Any]:
        """The test is in the language of the page: someone with a Hindi book has to answer in Hindi at school."""
        s = store.session(body.session)
        language = typed_language(body.text, body.language)
        with s.lock:
            return {"questions": pages.questions(s.sarvam, body.text, LANGUAGE_NAMES[language]), "language": language}

    @app.post("/v1/study/answer", dependencies=secured)
    def study_answer(
        session: Annotated[SessionId, Form()],
        question: Annotated[str, Form(max_length=400)],
        right_answer: Annotated[str, Form(max_length=400)],
        language: Annotated[str, Form(max_length=10)] = DEFAULT_LANGUAGE,
        text: Annotated[str, Form(max_length=1000)] = "",
        audio: Annotated[UploadFile | None, File()] = None,
    ) -> dict[str, str]:
        s = store.session(session)
        wav = audio.file.read(MAX_AUDIO_BYTES + 1) if audio is not None else None
        if wav is not None and len(wav) > MAX_AUDIO_BYTES:
            raise HTTPException(413, "recording is too long")
        language = normalize_language(language)
        with s.lock:
            heard = (s.sarvam.transcribe(wav).text if wav is not None else text).strip()
            if not heard:
                return {"heard": "", "verdict": "", "say": ""}
            try:
                verdict = pages.judge(s.sarvam, question, right_answer, heard)
            except (KeyError, AttributeError, TypeError) as e:
                raise SarvamError("the answer could not be judged") from e
            say = phrase(f"study_{verdict}", language, x=right_answer.replace("{", "").replace("}", ""))
            return {"heard": heard, "verdict": verdict, "say": say}

    @app.post("/v1/speak", dependencies=secured)
    def speak(body: SpeakIn) -> dict[str, str | None]:
        s = store.session(body.session)
        return {"speech": store.say(s.sarvam, body.text, normalize_language(body.language))}

    @app.get("/v1/speech/{clip}", dependencies=secured)
    def speech(clip: str) -> Response:
        future = store.clip(clip)
        if future is None:
            raise HTTPException(404, "no such clip")
        try:
            return Response(future.result(timeout=40), media_type="audio/mpeg")
        except TimeoutError:
            raise HTTPException(504, "speech timed out")

    return app


def _earlier(sent: str) -> list[tuple[str, str]]:
    """The last messages from the chat on the phone, as (what they said, what we answered)."""
    try:
        pairs = json.loads(sent)
        return [(str(p[0])[:500], str(p[1])[:500]) for p in pairs if isinstance(p, list) and len(p) == 2 and p[0] and p[1]]
    except (ValueError, TypeError):
        return []


def _came_from_outside(request: Request) -> bool:
    """True unless the request is from this computer (or a phone on `adb reverse`).

    A tunnel also connects from localhost, but it adds forwarding headers.
    """
    if any(h in request.headers for h in ("cf-connecting-ip", "x-forwarded-for", "forwarded")):
        return True
    return request.client is None or request.client.host not in {"127.0.0.1", "::1", "testclient"}


def __getattr__(name: str) -> Any:
    # `uvicorn karya.api:app` builds the app here, so importing this module needs no key.
    if name == "app":
        logging.basicConfig(level=logging.INFO, format="%(asctime)s %(name)s: %(message)s")
        settings = load_settings()
        protect_handlers(settings.api_key)
        return create_app(settings)
    raise AttributeError(name)
