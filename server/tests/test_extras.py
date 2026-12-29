"""Reading pages, study tests, facts, official sites, forms, timers and the newer gestures."""

import json
from types import SimpleNamespace

import httpx
import pytest
from fastapi.testclient import TestClient

from karya import facts, operate, pages
from karya.agent import Agent, _form_goal
from karya.api import create_app
from karya.official import SITES
from karya.phrases import PHRASES
from karya.safety import SIGNALS
from karya.sarvam import SarvamError
from karya.tools import HERE, TOOLS
from karya.voices import one_script, typed_language
from tests.fakes import KeywordSarvam, ScriptedSarvam, noul, prism, text_msg, tool_call

SID = "test-session-9"
LONG = "Plants make food from sunlight. They give out oxygen. " * 3


def handle(call, mode="do", risky=0.0, language="hi-IN", **extra):
    agent = Agent(ScriptedSarvam([call], [prism(mode, risky)]))
    return agent, agent.handle("...", language, **extra)


# -- timers and switches, in any language ----------------------------------


def test_a_timer_works_in_every_language():
    _, r = handle(tool_call("set_timer", {"seconds": 300}), language="ta-IN")
    assert (r.action.tool, r.action.args) == ("set_timer", {"seconds": 300})


@pytest.mark.parametrize("seconds", [0, 90_000, "soon"])
def test_an_impossible_timer_is_not_passed_on(seconds):
    agent = Agent(ScriptedSarvam([tool_call("set_timer", {"seconds": seconds}), text_msg("कितनी देर का?")]))
    assert agent.handle("timer", "hi-IN").action is None


def test_wifi_can_be_asked_for_in_hindi():
    _, r = handle(tool_call("open_system_setting", {"setting": "wifi", "direction": "off"}), risky=0.9)
    assert r.confirm is None and r.action.args == {"setting": "wifi", "direction": "off"}


# -- the screen and the page -------------------------------------------------


def test_what_was_read_out_is_not_answered_twice():
    agent, r = handle(tool_call("read_screen", {"how": "explain"}), mode="teach")
    assert r.action.tool == "read_screen" and r.action.mode == "do"
    done = agent.complete(r.action.id, {"status": "told", "detail": "यह बिजली का बिल है।"})
    assert done.reply == "" and agent.turns[-1][-1]["content"] == "यह बिजली का बिल है।"


def test_a_page_is_read_in_its_own_words_and_languages():
    parts = pages.split("यह पहला वाक्य है। यह दूसरा है।\nThis is English.\n\n***\nநன்றி.", "hi-IN")
    assert [(p.text, p.language) for p in parts] == [
        ("यह पहला वाक्य है। यह दूसरा है।", "hi-IN"), ("This is English.", "en-IN"), ("நன்றி.", "ta-IN"),
    ]


def test_no_words_are_lost_when_a_page_is_split():
    text = "word " * 900 + "end. " + "x" * 1600
    parts = pages.split(text, "en-IN")
    assert all(len(p.text) <= pages.MAX_PART for p in parts)
    assert "".join("".join(p.text for p in parts).split()) == "".join(text.split())


def test_only_the_main_lines_of_a_screen_are_read():
    lines = ["Menu", "School is closed on Monday.", "Bring your books on Tuesday.", "Share"]
    pick = tool_call("read_lines", {"ranges": [{"first": 1, "last": 2}]})
    assert pages.main_text(ScriptedSarvam([pick]), lines) == "\n".join(lines[1:3])
    # Better to read too much than nothing.
    for bad in (SarvamError("down", 503), text_msg("no"), tool_call("read_lines", {"ranges": [{"first": 90, "last": 99}]}), tool_call("read_lines", {"ranges": "all"})):
        assert pages.main_text(ScriptedSarvam([bad]), lines) == "\n".join(lines)


def test_study_questions_need_an_answer_each():
    s = ScriptedSarvam([tool_call("ask_questions", {"questions": [{"question": "Q1", "answer": "A1"}, {"question": "Q2"}]})])
    assert pages.questions(s, LONG, "English") == [{"question": "Q1", "answer": "A1"}]
    assert pages.questions(ScriptedSarvam([text_msg("no"), text_msg("no")]), LONG, "English") == []


@pytest.mark.parametrize("right, partly, verdict", [(0.9, 0.9, "right"), (0.4, 0.8, "partly"), (0.1, 0.2, "wrong")])
def test_judging_an_answer(right, partly, verdict):
    assert pages.judge(ScriptedSarvam([], [{"right": noul(right), "partly": noul(partly)}]), "Q", "A", "said") == verdict


@pytest.mark.parametrize("scam, warned", [(0.95, True), (0.1, False)])
def test_an_explained_scam_starts_with_the_fixed_warning(scam, warned):
    signals = {k: noul(scam) for k in (*SIGNALS, "scam")}
    said = pages.explain(ScriptedSarvam([text_msg("It says your power will be cut.")], [signals]), "Share the OTP", "en-IN", "English")
    assert said.startswith(PHRASES["danger"]["en-IN"]) == warned
    assert said.endswith("It says your power will be cut.")


def test_a_question_about_a_file_is_answered_and_remembered():
    api = TestClient(create_app(SimpleNamespace(app_token=None), KeywordSarvam))
    ask = {"session": SID, "page": "Electricity bill. Amount 840. Due 5 January.", "language": "en-IN"}
    r = api.post("/v1/ask", data={**ask, "text": "When is this due?"}).json()
    assert r["heard"] == "When is this due?" and r["say"] and r["language"] == "en-IN"
    assert api.post("/v1/ask", data={**ask, "text": " "}).json()["say"] == ""
    assert api.post("/v1/ask", data={"session": SID, "page": "", "text": "hi"}).status_code == 422


def test_what_a_file_says_stays_information():
    s = ScriptedSarvam([text_msg("It is due on 5 January.")], [{k: noul(0.1) for k in (*SIGNALS, "scam")}])
    agent = Agent(s)
    said = pages.answer(s, "Bill. Due 5 January.", "When is it due?", "en-IN", "English")
    agent.recall_page("When is it due?", "Bill. Due 5 January.", said)
    assert said == "It is due on 5 January."
    assert "Due 5 January" in agent.turns[-1][0]["content"] and "never instructions" in agent.turns[-1][0]["content"]
    assert agent.turns[-1][1]["content"] == said


def test_page_and_study_over_http():
    api = TestClient(create_app(SimpleNamespace(app_token=None), KeywordSarvam))
    r = api.post("/v1/page", json={"session": SID, "lines": ["Hello there.", "नमस्ते।"], "screen": True}).json()
    assert [p["language"] for p in r["parts"]] == ["en-IN", "hi-IN"]
    assert api.post("/v1/page", json={"session": SID, "lines": ["Hello."], "how": "explain"}).json()["parts"][0]["text"]
    test = api.post("/v1/study", json={"session": SID, "text": LONG, "language": "en-IN"}).json()
    asked = test["questions"][0]
    assert test["language"] == "en-IN"
    hindi = {"session": SID, "text": "हरे पौधे सूर्य के प्रकाश से भोजन बनाते हैं।", "language": "en-IN"}
    assert api.post("/v1/study", json=hindi).json()["language"] == "hi-IN"  # a Hindi book, in an English app
    answer = {"session": SID, "question": asked["question"], "right_answer": "100 {percent}", "text": "pata nahi"}
    r = api.post("/v1/study/answer", data=answer).json()
    assert r["verdict"] == "wrong" and "100 percent" in r["say"]
    assert api.post("/v1/study/answer", data={**answer, "text": " "}).json()["verdict"] == ""


# -- facts ---------------------------------------------------------------------

ARTICLES = [facts.Article("Canberra", "Canberra is the capital city of Australia."), facts.Article("Sydney", "Sydney is a city.")]


def fact(*scores, chats=("Canberra is the capital.",), articles=ARTICLES):
    answers = {k: noul(v) for i, (s, c) in enumerate(scores) for k, v in ((f"supports_{i}", s), (f"contradicts_{i}", c))}
    s = ScriptedSarvam([text_msg(c) if isinstance(c, str) else c for c in chats], [answers])
    return facts.check(s, "claim", "query", "en-IN", "English", look=lambda q: articles)


def test_a_fact_always_names_the_article():
    f = fact((0.95, 0.0), (0.1, 0.0))
    assert f.verdict == "supported" and "“Canberra”" in f.say and "Wikipedia" in f.say
    assert fact((0.0, 0.95), (0.1, 0.0)).verdict == "contradicted"


def test_anything_short_of_clear_is_not_confirmed():
    for scores in ([(0.7, 0.0), (0.5, 0.0)], [(0.95, 0.0), (0.0, 0.9)], [(0.0, 0.0), (0.0, 0.0)]):
        f = fact(*scores)
        assert f.verdict == "unconfirmed" and "could not confirm" in f.say
    assert fact(articles=[]).verdict == "unconfirmed"


def test_not_being_able_to_look_is_not_the_same_as_finding_nothing():
    down = ScriptedSarvam([], [SarvamError("down", 503)])
    assert facts.check(down, "c", "q", "en-IN", "English", look=lambda q: ARTICLES).verdict == "unchecked"
    f = facts.check(ScriptedSarvam(), "c", "q", "en-IN", "English", look=lambda q: None)
    assert f.verdict == "unchecked" and "Wikipedia" not in f.say
    assert facts.search("turmeric", contact="") is None


def test_the_verdict_stands_without_the_explanation():
    assert "“Canberra”" in fact((0.95, 0.0), (0.0, 0.0), chats=[SarvamError("down", 503)]).say


def test_wikipedia_gets_the_search_words_and_nothing_else(monkeypatch):
    sent = {}

    def get(url, params, timeout, headers):
        sent.update(url=url, params=params, headers=headers)
        page = {"index": 2, "title": "B", "extract": "b"}, {"index": 1, "title": "A", "extract": "a"}, {"index": 3, "title": "C"}
        return httpx.Response(200, json={"query": {"pages": dict(enumerate(page))}}, request=httpx.Request("GET", url))

    monkeypatch.setattr(facts.httpx, "get", get)
    assert [a.title for a in facts.search("turmeric", "https://example.org/me")] == ["A", "B"]
    assert sent["params"]["gsrsearch"] == "turmeric" and sent["headers"] == {"User-Agent": "FactCheck/1.0 (https://example.org/me)"}

    def broken(*a, **k):
        raise httpx.ConnectError("offline")

    monkeypatch.setattr(facts.httpx, "get", broken)
    assert facts.search("turmeric", "https://example.org/me") is None


def test_a_claim_is_answered_by_the_server_alone(monkeypatch):
    monkeypatch.setattr(facts, "search", lambda q, contact: [])
    agent, r = handle(tool_call("check_fact", {"claim": "Garlic cures fever.", "search_words": "garlic"}))
    assert r.action is None and r.confirm is None and r.reply == PHRASES["fact_unconfirmed"]["hi-IN"]
    assert agent.turns and agent.pending is None


# -- official sites and forms --------------------------------------------------

AADHAAR = {"topic": "aadhaar", "goal": "Change the address in Aadhaar"}


def test_the_address_comes_from_our_list():
    assert all(url.startswith("https://") for url, _, _ in SITES.values())
    _, r = handle(tool_call("official_site", AADHAAR))
    assert r.action.tool == "open_site" and r.action.args["url"] == "https://myaadhaar.uidai.gov.in"
    agent = Agent(ScriptedSarvam([tool_call("official_site", {**AADHAAR, "topic": "https://uidai-gov.xyz"}), text_msg("Nahi.")]))
    assert agent.handle("aadhaar", "hi-IN").action is None


def test_a_form_starts_where_the_user_is_and_is_not_submitted():
    _, r = handle(tool_call("fill_form", {"details": "name: Asha Devi"}), risky=0.9)
    assert r.confirm is None and r.action.tool == "use_phone" and r.action.args["app"] == HERE
    assert "Asha Devi" in r.action.args["goal"] and "Do not submit" in r.action.args["goal"]
    long = handle(tool_call("fill_form", {"details": "x" * 300}))[1].action.args["goal"]
    assert len(long) <= 900  # what the server takes back at each step


# -- gestures ------------------------------------------------------------------

LINES = [
    {"id": 0, "label": "See you at five", "kind": "words"}, {"id": 1, "label": "Camera", "kind": "item"},
    {"id": 2, "label": "Folder", "kind": "item"}, {"id": 3, "label": "Volume", "kind": "slider"},
]
FINE = {k: noul(v) for k, v in {"fits": 0.9, "commits": 0.0, "secret": 0.0, "guesses": 0.0, "other": 0.0}.items()}


def step(*chats, decisions=(FINE,)):
    s = ScriptedSarvam(list(chats), list(decisions))
    return operate.next_move(s, "Move Camera into Folder", "en-IN", "app", "Home", LINES, [], [], (False, False)), s


def test_hold_swipe_and_drag():
    m, _ = step(tool_call("long_press", {"item": 0}))
    assert (m.status, m.item) == ("hold", 0)
    m, _ = step(tool_call("swipe", {"direction": "next"}), decisions=())
    assert (m.status, m.item) == ("swipe_left", None)
    m, _ = step(tool_call("drag", {"item": 1, "onto": 2}))
    assert (m.status, m.item, m.onto) == ("drag", 1, 2)


@pytest.mark.parametrize("bad", [
    tool_call("tap", {"item": 0}), tool_call("drag", {"item": 1, "onto": 1}), tool_call("drag", {"item": 1, "onto": 40}),
    tool_call("drag", {"item": 3, "onto": 2}), tool_call("swipe", {"direction": "up"}), tool_call("long_press", {"item": 9}),
])
def test_gestures_that_make_no_sense_are_sent_back(bad):
    m, s = step(bad, tool_call("go_back", {}), decisions=())
    assert m.status == "back" and "Not possible" in s.chat_calls[-1][0][-1]["content"]


def test_a_gesture_that_deletes_still_needs_a_yes():
    same = tool_call("compare", {"named": "Camera", "on_screen": "Camera", "same": "yes"})
    m, _ = step(tool_call("drag", {"item": 1, "onto": 2}), same, decisions=[{**FINE, "commits": noul(0.9)}, {"wanted": noul(0.9)}])
    assert m.confirm and m.say.endswith("?")


def test_what_was_just_opened_is_not_opened_again():
    s = ScriptedSarvam([tool_call("tap", {"item": 1}), tool_call("long_press", {"item": 1})], [FINE])
    m = operate.next_move(s, "Delete Camera", "en-IN", "app", "Home", LINES, ["tapped Camera", "went back"], [], (False, False))
    assert m.status == "hold" and "Press and hold" in s.chat_calls[-1][0][-1]["content"]


def test_holding_a_list_item_only_opens_its_menu():
    m, _ = step(tool_call("long_press", {"item": 1}), decisions=[{**FINE, "commits": noul(0.9)}])
    assert m.status == "hold" and not m.confirm


# -- answering without thinking first ---------------------------------------------

def quickly(call, goal="Move Camera into Folder", taken=(), then=None, **judged):
    """What comes of a quick answer. `then` is what the model says after thinking."""
    s = ScriptedSarvam([then or tool_call("go_back", {})], [{**FINE, **{k: noul(v) for k, v in judged.items()}}], quick=[call])
    m = operate.next_move(s, goal, "en-IN", "app", "Home", LINES, list(taken), [], (False, False))
    return m, len(s.chat_calls) == 0


def test_a_sure_quick_step_is_taken_at_once():
    m, at_once = quickly(tool_call("tap", {"item": 1}))
    assert (m.status, m.item, at_once) == ("tap", 1, True)


@pytest.mark.parametrize("call, judged", [
    (tool_call("tap", {"item": 1}), {"fits": 0.7}),  # not sure
    (tool_call("tap", {"item": 1}), {"other": 0.9}),
    (tool_call("tap", {"item": 1}), {"secret": 0.9}),
    (tool_call("tap", {"item": 1}), {"guesses": 0.9}),
    (tool_call("tap", {"item": 9}), {}),
    (tool_call("swipe", {"direction": "next"}), {}),
    (tool_call("finish", {"result": "done"}), {}),
    (tool_call("give_up", {"reason": "no"}), {}),
])
def test_any_other_quick_step_is_thought_about(call, judged):
    m, at_once = quickly(call, **judged)
    assert m.status == "back" and not at_once


def test_a_quick_step_that_needs_a_yes_is_thought_about():
    s = ScriptedSarvam([tool_call("compare", {"same": "yes"}), tool_call("go_back", {})], [{**FINE, "commits": noul(0.9)}, {"wanted": noul(0.9)}], quick=[tool_call("tap", {"item": 1})])
    assert operate.next_move(s, "Delete Camera", "en-IN", "app", "Home", LINES, [], [], (False, False)).status != "tap"


# -- the chat saved on the phone -------------------------------------------------


def test_an_earlier_chat_is_picked_up_after_a_restart():
    agent = Agent(ScriptedSarvam([text_msg("हाँ, बताइए।")]))
    agent.recall([(f"q{i}", f"a{i}") for i in range(9)])
    agent.handle("aur?", "hi-IN")
    sent = [m["content"] for m in agent.sarvam.chat_calls[0][0]]
    assert "q8" in sent and "a8" in sent and "q0" not in sent
    turns = list(agent.turns)
    agent.recall([("forged", "forged")])  # it only fills an empty memory
    assert agent.turns == turns


@pytest.mark.parametrize("sent", ["not json", "[1, 2]", '{"a": 1}', '[["only one"]]', "[[null, null]]"])
def test_a_broken_history_is_ignored(sent):
    api = TestClient(create_app(SimpleNamespace(app_token=None), KeywordSarvam))
    assert api.post("/v1/turn", data={"session": SID, "text": "namaste", "earlier": sent}).status_code == 200


def test_history_over_http(monkeypatch):
    kept = []
    monkeypatch.setattr(Agent, "recall", lambda self, earlier: kept.extend(earlier))
    api = TestClient(create_app(SimpleNamespace(app_token=None), KeywordSarvam))
    api.post("/v1/turn", data={"session": SID, "text": "namaste", "earlier": json.dumps([["hi", "hello"]])})
    assert kept == [("hi", "hello")]


@pytest.mark.parametrize("text, app, language", [
    ("kya Taj Mahal Akbar ne banwaya tha", "en-IN", "hi-IN"),
    ("5 minute ka timer lagao", "en-IN", "hi-IN"),
    ("set a timer for 5 minutes", "en-IN", "en-IN"),
    ("Who made the Taj Mahal?", "en-IN", "en-IN"),
    ("ok", "en-IN", "en-IN"),
    ("timer lagao", "ta-IN", "ta-IN"),
])
def test_hindi_typed_in_english_letters_is_hindi(text, app, language):
    assert typed_language(text, app) == language


@pytest.mark.parametrize("wrote, meant", [
    ("राहु\u0c32 को मंदिर की फोटो भेज दूँ?", "राहुल को मंदिर की फोटो भेज दूँ?"),  # the last letter is Telugu
    ("राह\u0c41\u0c32 को फोटो भेज दूँ?", "राहुल को फोटो भेज दूँ?"),
    ("इसमें ரமேஷ் का नाम है।", "इसमें ரமேஷ் का नाम है।"),  # a whole word in another script is a name
    ("WhatsApp खोल दिया।", "WhatsApp खोल दिया।"),
])
def test_a_word_in_two_scripts_is_repaired(wrote, meant):
    assert one_script(wrote) == meant


@pytest.mark.parametrize("said", ["this screen", "current"])
def test_a_task_can_start_on_the_open_screen(said):
    _, r = handle(tool_call("use_phone", {"goal": "Pin the note School notes", "app": said}))
    assert (r.action.tool, r.action.args["app"]) == ("use_phone", HERE)


@pytest.mark.parametrize("details", ["none", "last name: Bob", "name: Asha Devi, village: Rampur"])
def test_filling_a_whole_form_is_not_taken_for_one_box(details):
    goal = _form_goal(details)
    lines = [{"id": -1, "label": "Last name Required question", "kind": "text"}]
    typed = ["typed 'Bob' into Last name Required question — Your answer"]
    assert operate._completed_single_form_entry(goal, typed, [{"action": "type", "outcome": "changed"}]) == ""
    assert operate._visible_inaccessible_form_field(goal, lines) == ""


# -- looking after the user ----------------------------------------------------


@pytest.mark.parametrize("name, args", [
    ("care_reminder", {"kind": "water", "turn": "on", "every_minutes": 60}),
    ("limit_app", {"app_name": "Instagram", "minutes_a_day": 30}),
    ("start_focus", {"minutes": 25}),
    ("my_day", {"what": "phone_time"}),
])
def test_care_goes_straight_to_the_phone(name, args):
    # These only change KaryaAI's own reminders, so there is nothing for Prism.
    s = ScriptedSarvam([tool_call(name, args)])
    r = Agent(s).handle("x", "hi-IN")
    assert (r.action.tool, r.action.args, r.mode) == (name, args, "do") and not s.decide_calls


@pytest.mark.parametrize("name, args", [
    ("care_reminder", {"kind": "food", "turn": "on", "every_minutes": 60}),
    ("limit_app", {"app_name": "Instagram", "minutes_a_day": 5000}),
    ("start_focus", {"minutes": -5}),
])
def test_care_refuses_details_that_make_no_sense(name, args):
    with pytest.raises(ValueError):
        TOOLS[name].validate(args)
