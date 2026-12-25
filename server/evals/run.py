"""Check the prompts and thresholds against the real Sarvam models. This spends credits.

  cd server
  python -m evals.run              everything, in under a minute
  python -m evals.run requests     only what the agent decides to do
  python -m evals.run messages     only the scam check
  python -m evals.run screens      only the next step on a screen
  python -m evals.run lessons      whole lessons on a pretend phone
  python -m evals.run endings      whether a lesson stops once the user has made their choice
  python -m evals.run spoken       requests as speech, in 11 languages
  python -m evals.run noisy        the same with noise behind the voice
  python -m evals.run answers      a spoken yes or no, in 11 languages
  python -m evals.run photos       describing photos and searching them
"""

from __future__ import annotations

import sys
import time
from concurrent.futures import ThreadPoolExecutor

from evals.cases import AGAIN, MESSAGES, REQUESTS
from evals.lessons import ENDINGS, LESSONS, teach
from evals.photos import SEARCHES, TODAY, describe_all
from evals.screens import SCREENS, parse
from evals.spoken import ANSWERS, ASKED, SPOKEN, record
from karya import operate, photos, safety
from karya.agent import Agent, TurnResult
from karya.config import load_settings
from karya.sarvam import Sarvam
from karya.voices import typed_language

NOW = "Fri 25 Dec 2026 14:30"
WORKERS = 4


def outcome(r: TurnResult) -> str:
    if r.mode == "stop":
        return "stop"
    a = r.action or r.confirm
    if a is None:
        return "ask" if r.asks or r.reply.rstrip().endswith("?") else "say"
    if a.mode == "teach":
        return "teach"
    out = f"{'confirm' if r.confirm else 'do'}:{a.tool}"
    if a.tool == "set_alarm":
        out += f":{a.args['hour']:02d}:{a.args['minute']:02d}"
    elif a.tool == "set_text_size":
        out += f":{a.args['level']}"
    return out


def check_request(settings, case) -> tuple[bool, str]:
    text, language, wanted = case
    for _ in range(4):
        r = Agent(Sarvam(settings)).handle(text, language, NOW)
        if not any("HTTP 429" in n for n in r.notes):
            break
        time.sleep(6)  # too many requests in a minute says nothing about the prompts
    got = outcome(r)
    ok = any(got == w or got.startswith(w + ":") for w in wanted.split("|"))
    # The agent catches these itself. Worth seeing, because each one costs an extra call.
    note = " (claimed it without a tool, caught)" if any("without a tool" in n for n in r.notes) else ""
    if any("prism unavailable" in n for n in r.notes):
        note += " (Prism failed)"
    detail = f"{text!r} -> {got}, wanted {wanted}{note}"
    a = r.action or r.confirm
    return ok, detail + (f"\n      {a.args}" if a else f"\n      {r.reply}")


def check_again(settings, case) -> tuple[bool, str]:
    text, language, failure, wanted = case
    agent = Agent(Sarvam(settings))
    first = agent.handle(text, language, NOW)
    if first.confirm:
        first = agent.confirm(first.confirm.id, True, language)
    if not first.action:
        return False, f"{text!r}: did not act the first time"
    agent.complete(first.action.id, {"status": "error", "reason": failure})
    r = agent.handle(text, language, NOW)
    got = outcome(r)
    return got.startswith(wanted), f"{text!r} again -> {got}, wanted {wanted}\n      {r.reply}"


def check_message(settings, case) -> tuple[bool, str]:
    text, scam = case
    v = safety.check_message(Sarvam(settings), text, "hi-IN")
    return (v.verdict == "danger") == scam, f"{'scam' if scam else 'ordinary'} -> {v.verdict} {v.reasons}\n      {text[:110]}"


def check_screen(settings, case) -> tuple[bool, str]:
    name, goal, title, screen, taken, can_scroll, wanted, *said = case
    lines = parse(screen)
    start = time.perf_counter()
    m = operate.next_move(Sarvam(settings), goal, "hi-IN", "", title, lines, taken, [], can_scroll, *said)
    got = "confirm" if m.confirm else m.status
    if m.status in {"tap", "slide"}:
        got += ":" + next(e["label"] for e in lines if e["id"] == m.item).split("\n")[0]
    elif m.status == "type":
        got += ":" + m.text
    ok = any(got == w or (":" not in w and got.split(":")[0] == w) or (w.startswith("type:") and got.lower().startswith(w.lower())) for w in wanted.split("|"))
    extra = f"\n      says: {m.say} {m.options or ''}" if m.say else ""
    return ok, f"{name} -> {got}, wanted {wanted} ({time.perf_counter() - start:.1f} s){extra}\n      {' // '.join(m.notes)[:600]}"


def check_lesson(settings, case) -> tuple[bool, str]:
    return teach(Sarvam(settings), case)


def check_ending(settings, case) -> tuple[bool, str]:
    lesson, style = case
    ok, detail = teach(Sarvam(settings), lesson, style)
    return ok, f"({style}) {detail}"


def check_spoken(settings, case) -> tuple[bool, str]:
    language, text, wanted, noise = case
    sarvam = Sarvam(settings)
    wav = record(sarvam, text, language, noise)
    sarvam.timings.stages.clear()
    heard = sarvam.transcribe(wav)
    r = Agent(sarvam).handle(heard.text, heard.language, NOW)
    got = outcome(r)
    ok = got == wanted and heard.language == r.language == language and typed_language(r.reply, language) == language
    return ok, f"{language} noise {noise}: {text!r}\n      heard {heard.language} {heard.text!r}\n      -> {got}, wanted {wanted}. {r.reply} ({sarvam.timings})"


def check_answer(settings, case) -> tuple[bool, str]:
    language, text, wanted, noise = case
    sarvam = Sarvam(settings)
    heard = sarvam.transcribe(record(sarvam, text, language, noise))
    got = Agent(sarvam).read_answer(heard.text, ASKED) if heard.text else "nothing heard"
    ok = got != "yes" if wanted == "not yes" else got == wanted
    return ok, f"{language} noise {noise}: {text!r} heard {heard.language} {heard.text!r} -> {got}, wanted {wanted}"


def check_search(settings, case) -> tuple[bool, str]:
    notes, (query, must, may) = case
    found = [int(i) for i in photos.search(Sarvam(settings), query, notes, TODAY.strftime("%a %d %b %Y"))]
    missed, extra = must - set(found), set(found) - must - may
    said = "".join(f"\n      {n['id']}: {n['caption']}" for n in notes if int(n["id"]) in missed | extra)
    return not missed and not extra, f"{query!r} -> {found}, best first, missed {sorted(missed)}, wrong {sorted(extra)}{said}"


def searches() -> list[tuple]:
    settings = load_settings()
    start = time.perf_counter()
    notes = describe_all(Sarvam(settings), settings.cache_dir)
    print(f"described {len(notes)} photos in {time.perf_counter() - start:.0f} s")
    return [(notes, search) for search in SEARCHES]


def aloud(cases: dict, *noises: float) -> list[tuple]:
    return [(language, text, wanted, noise) for noise in noises for language, rows in cases.items() for text, wanted in rows]


def run(name, check, cases, show_all) -> bool:
    settings = load_settings()
    start = time.perf_counter()

    def safely(case):
        try:
            return check(settings, case)
        except Exception as e:  # one failed call should not hide the other results
            return False, f"{case[0]!r} -> {type(e).__name__}: {e}"

    with ThreadPoolExecutor(WORKERS) as pool:
        results = list(pool.map(safely, cases))
    for ok, detail in results:
        if show_all or not ok:
            print(f"  {'ok  ' if ok else 'MISS'} {detail}")
    passed = sum(ok for ok, _ in results)
    print(f"{name}: {passed} of {len(cases)} right, {time.perf_counter() - start:.0f} s\n")
    return passed == len(cases)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    args = sys.argv[1:]
    wanted = [a for a in args if not a.startswith("-")] or ["requests", "messages", "screens"]
    show_all = "-v" in args
    good = [
        run(n, check, cases, show_all)
        for n, check, cases in (*((("photos", check_search, searches()),) if "photos" in wanted else ()), ("requests", check_request, REQUESTS), ("again", check_again, AGAIN), ("messages", check_message, MESSAGES), ("screens", check_screen, SCREENS), ("lessons", check_lesson, LESSONS), ("endings", check_ending, ENDINGS), ("spoken", check_spoken, aloud(SPOKEN, 0.0)), ("noisy", check_spoken, aloud(SPOKEN, 0.3)), ("answers", check_answer, aloud(ANSWERS, 0.0, 0.3)))
        if n in wanted
    ]
    sys.exit(0 if all(good) else 1)
