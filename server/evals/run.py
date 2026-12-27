"""Check the prompts and thresholds against the real Sarvam models. This spends credits.

  cd server
  python -m evals.run              everything, in under a minute
  python -m evals.run requests     only what the agent decides to do
  python -m evals.run extras       the same for the newer tools
  python -m evals.run open         what people say while an app is open, and where it starts
  python -m evals.run care         reminders, app limits, focus, and what is close to them
  python -m evals.run facts        whether a claim is right, going by an article
  python -m evals.run after        what it does right after setting an alarm
  python -m evals.run messages     only the scam check
  python -m evals.run screens      only the next step on a screen
  python -m evals.run spoken       requests as speech, in 11 languages
  python -m evals.run noisy        the same with noise behind the voice
  python -m evals.run answers      a spoken yes or no, in 11 languages
  python -m evals.run dates        which photo is meant: what is in it and when it was taken
  python -m evals.run photos       photo search with the model in the app; free, see evals/photos.py
"""

from __future__ import annotations

import re
import sys
import time
from concurrent.futures import ThreadPoolExecutor

from karya.tools import HERE
from evals.cases import AFTER_ALARM, AGAIN, CARE, EXTRAS, FACTS, IN_AN_APP, MESSAGES, PHOTO_DATES, REQUESTS
from evals.screens import SCREENS, parse
from evals.spoken import ANSWERS, ASKED, SPOKEN, record
from karya import facts, operate, safety
from karya.agent import Agent, TurnResult
from karya.config import REPO_ROOT, load_settings
from karya.sarvam import Sarvam
from karya.voices import typed_language

NOW = "Fri 25 Dec 2026 14:30"
WORKERS = 4


def outcome(r: TurnResult) -> str:
    if r.mode == "stop":
        return "stop"
    if r.mode == "teach":
        return "teach"
    a = r.action or r.confirm
    if a is None and r.tool == "check_fact":
        return "fact"
    if a is None:
        return "ask" if r.asks or r.reply.rstrip().endswith("?") else "say"
    out = f"{'confirm' if r.confirm else 'do'}:{a.tool}"
    if a.tool == "set_alarm":
        out += f":{a.args['hour']:02d}:{a.args['minute']:02d}"
    elif a.tool == "set_text_size":
        out += f":{a.args['level']}"
    elif a.tool == "use_phone":
        out += f":{a.args['app']}"
    elif a.tool == "open_app":
        out += f":{a.args['app_name']}"
    elif a.tool == "care_reminder":
        out += f":{a.args['kind']}:{a.args['turn']}:{a.args['every_minutes'] or a.args.get('bedtime', 'any')}"
    elif a.tool == "limit_app":
        out += f":{a.args['app_name']}:{a.args['minutes_a_day']}"
    elif a.tool in {"start_focus", "my_day"}:
        out += f":{a.args.get('minutes', a.args.get('what'))}"
    elif a.tool in {"set_timer", "read_screen"}:
        out += f":{a.args.get('seconds') or a.args.get('how')}"
    return out


def check_request(settings, case, before=(), front="") -> tuple[bool, str]:
    text, language, wanted = case
    for _ in range(4):
        agent = Agent(Sarvam(settings))
        agent.front = front
        for said in before:
            agent.complete(agent.handle(said, language, NOW).action.id, {"status": "done"})
        r = agent.handle(text, language, NOW)
        if not any("HTTP 429" in n for n in r.notes):
            break
        time.sleep(6)  # too many requests in a minute says nothing about the prompts
    got = outcome(r)
    ok = any(got == w or got.startswith(w + ":") for w in wanted.split("|"))
    ok = ok or (wanted == "teach" and got == "ask")  # explained in words, with an offer to do it, is the same to the user
    # The agent catches these itself. Worth seeing, because each one costs an extra call.
    note = " (claimed it without a tool, caught)" if any("without a tool" in n for n in r.notes) else ""
    if any("prism unavailable" in n for n in r.notes):
        note += " (Prism failed)"
    detail = f"{text!r} -> {got}, wanted {wanted}{note}"
    a = r.action or r.confirm
    return ok, detail + (f"\n      {a.args}" if a else f"\n      {r.reply}")


def check_open(settings, case) -> tuple[bool, str]:
    front, *request = case
    ok, detail = check_request(settings, request, front=front)
    return ok, f"in {front}: {detail}"


def check_after(settings, case) -> tuple[bool, str]:
    return check_request(settings, case, ["सुबह 6 बजे का अलार्म लगाओ"])


def check_again(settings, case) -> tuple[bool, str]:
    text, language, failure, wanted, *later = case
    agent = Agent(Sarvam(settings))
    first = agent.handle(text, language, NOW)
    if first.confirm:
        first = agent.confirm(first.confirm.id, True, language)
    if not first.action:
        return False, f"{text!r}: did not act the first time"
    told = agent.complete(first.action.id, {"status": "error", "reason": failure}).reply
    for said in later[:-1]:
        agent.handle(said, language, NOW)
    r = agent.handle(later[-1] if later else text, language, NOW)
    got = outcome(r)
    # It must not blame screen access when that was not the reason.
    blames = re.search(r"screen access|स्क्रीन एक्सेस|स्क्रीन नहीं देख", told, re.IGNORECASE) and "screen access" not in failure
    return got.startswith(wanted) and not blames, f"{text!r} again -> {got}, wanted {wanted}\n      first: {told}\n      then: {r.reply}"


def check_fact(settings, case) -> tuple[bool, str]:
    claim, articles, wanted = case
    f = facts.check(Sarvam(settings), claim, "", "en-IN", "English", lambda _: [facts.Article(*a) for a in articles])
    return f.verdict in wanted.split("|"), f"{claim} -> {f.verdict}, wanted {wanted}\n      {f.say}"


def check_message(settings, case) -> tuple[bool, str]:
    text, scam = case
    v = safety.check_message(Sarvam(settings), text, "hi-IN")
    return (v.verdict == "danger") == scam, f"{'scam' if scam else 'ordinary'} -> {v.verdict} {v.reasons}\n      {text[:110]}"


def last_step(taken: list[str]) -> list[dict]:
    """What the phone would say about the last step, besides the words for it."""
    actions = {"tapped": "tap", "pressed": "hold", "dragged": "drag", "swiped": "swipe_left", "typed": "type", "set": "slide", "scrolled": "scroll_down", "went": "back", "opened": "open"}
    action = actions.get(taken[-1].split()[0]) if len(taken) > 1 else None
    failed = action and (taken[-1].endswith("nothing on the screen changed") or "did not work" in taken[-1])
    return [{"action": action, "outcome": "unchanged" if failed else "changed"}] if action else []


def check_screen(settings, case) -> tuple[bool, str]:
    name, goal, title, screen, taken, can_scroll, wanted, *said = case
    lines = parse(screen)
    start = time.perf_counter()
    m = operate.next_move(Sarvam(settings), goal, "hi-IN", "", title, lines, taken, [], can_scroll, *said, structured=last_step(taken))
    got = "confirm" if m.confirm else m.status
    if m.status in {"tap", "slide", "hold"}:
        got += ":" + next(e["label"] for e in lines if e["id"] == m.item).split("\n")[0]
    elif m.status == "drag":
        got += ":" + " > ".join(next(e["label"] for e in lines if e["id"] == n).split("\n")[0] for n in (m.item, m.onto))
    elif m.status == "type":
        got += ":" + m.text
    ok = any(got == w or (":" not in w and got.split(":")[0] == w) or (w.startswith("type:") and got.lower().startswith(w.lower())) for w in wanted.split("|"))
    extra = f"\n      says: {m.say} {m.options or ''}" if m.say else ""
    return ok, f"{name} -> {got}, wanted {wanted} ({time.perf_counter() - start:.1f} s){extra}\n      {' // '.join(m.notes)[:600]}"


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


def check_dates(settings, case) -> tuple[bool, str]:
    text, language, tool, about, first, last = case
    r = Agent(Sarvam(settings)).handle(text, language, NOW)
    a = r.action or r.confirm
    args = a.args if a else {}
    said = args.get("photo_in_english", "")
    ok = bool(a) and a.tool == tool and re.search(about, said, re.IGNORECASE) is not None
    ok = ok and (args.get("taken_from", "any"), args.get("taken_to", "any")) == (first, last)
    return ok, f"{text!r} -> {a.tool if a else r.reply} {args}, wanted {about} from {first} to {last}"


def check_photos(settings) -> bool:
    from evals.photos import SEARCHES, Model, load, search

    start = time.perf_counter()
    model = Model(REPO_ROOT / "android" / "photo-model")
    seen = {n: model.look(jpeg) for n, jpeg in load(settings.cache_dir).items()}
    first = having = exact = 0
    for query, must, may in SEARCHES:
        found = search(model, seen, query)
        missed, extra = must - set(found), set(found) - must - may
        exact += not missed and not extra
        having += bool(must)
        first += bool(must and found and found[0] in must)
        if show_all or missed or extra:
            print(f"  {'MISS' if missed or extra else 'ok  '} {query!r} -> {found}, best first, missed {sorted(missed)}, wrong {sorted(extra)}")
    print(f"photos: first one right in {first} of {having} searches that have a match; exactly right in {exact} of {len(SEARCHES)}, {time.perf_counter() - start:.0f} s\n")
    return first >= having - 2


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
        for n, check, cases in (("requests", check_request, REQUESTS), ("extras", check_request, EXTRAS), ("open", check_open, IN_AN_APP), ("care", check_request, CARE), ("facts", check_fact, FACTS), ("after", check_after, AFTER_ALARM), ("again", check_again, AGAIN), ("dates", check_dates, PHOTO_DATES), ("messages", check_message, MESSAGES), ("screens", check_screen, SCREENS), ("spoken", check_spoken, aloud(SPOKEN, 0.0)), ("noisy", check_spoken, aloud(SPOKEN, 0.3)), ("answers", check_answer, aloud(ANSWERS, 0.0, 0.3)))
        if n in wanted
    ]
    if "photos" in wanted:
        good.append(check_photos(load_settings()))
    sys.exit(0 if all(good) else 1)
