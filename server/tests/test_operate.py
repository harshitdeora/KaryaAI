"""Doing a task on the screen: the rules that hold whatever the model says."""

import pytest

from karya import operate
from karya.sarvam import SarvamError
from tests.fakes import ScriptedSarvam, noul, text_msg, tool_call

LINES = [
    {"id": -1, "label": "Mummy", "kind": "text", "on": None},
    {"id": 0, "label": "Back", "kind": "button", "on": None},
    {"id": 1, "label": "Send", "kind": "button", "on": None},
    {"id": 2, "label": "Pay \u20b9299", "kind": "button", "on": None},
    {"id": 3, "label": "Dark mode", "kind": "switch", "on": False},
    {"id": 4, "label": "Message\nempty", "kind": "field", "on": None},
]


SAME = tool_call("compare", {"named": "Mummy", "on_screen": "Mummy", "same": "yes"})


def ok(fits=0.9, commits=0.0, secret=0.0, guesses=0.0, other=0.0):
    return {k: noul(v) for k, v in {"fits": fits, "commits": commits, "secret": secret, "guesses": guesses, "other": other}.items()}


def move(chats, decisions=(), scroll=(True, False)):
    s = ScriptedSarvam(chats, decisions)
    return operate.next_move(s, "Send Mummy: hi", "en-IN", "app", "Chat", LINES, ["opened WhatsApp"], [], scroll), s


def test_an_ordinary_tap_goes_ahead():
    m, s = move([tool_call("tap", {"item": 3})], [ok()])
    assert (m.status, m.item, m.confirm) == ("tap", 3, False)
    shown = s.chat_calls[0][0][1]["content"]
    assert "[3] switch: Dark mode (off)" in shown and "    Mummy" in shown and "opened WhatsApp" in shown


def test_sending_waits_for_a_yes_even_if_prism_misses_it():
    m, _ = move([tool_call("tap", {"item": 1, "confirm_question": "Send \"hi\" to Mummy?"}), SAME], [ok(commits=0.0), {"wanted": noul(0.9)}])
    assert m.confirm and m.say == 'Send "hi" to Mummy?'


def test_a_missing_question_is_replaced_by_a_plain_one():
    m, _ = move([tool_call("tap", {"item": 1}), SAME], [ok(commits=0.9), {"wanted": noul(0.9)}])
    assert m.confirm and "Send" in m.say and m.say.endswith("?")


def test_every_step_needs_a_yes_when_prism_is_down():
    m, _ = move([tool_call("tap", {"item": 3}), SAME], [SarvamError("down", 503), SarvamError("down", 503)])
    assert m.confirm


def test_it_never_pays_even_if_prism_misses_it():
    m, _ = move([tool_call("tap", {"item": 2})])
    assert m.status == "stop" and m.item is None


def test_it_never_enters_a_secret():
    m, _ = move([tool_call("type_text", {"item": 4, "text": "482913"})], [ok(secret=0.9)])
    assert m.status == "stop" and m.text == ""


def test_a_lasting_step_nobody_asked_for_is_dropped():
    m, _ = move([tool_call("tap", {"item": 1}), tool_call("go_back", {})], [ok(commits=0.9), {"wanted": noul(0.1)}])
    assert m.status == "back"


def test_nothing_is_sent_to_the_wrong_person():
    wrong = tool_call("compare", {"named": "Rahul Verma", "on_screen": "Mummy", "same": "no"})
    m, s = move([tool_call("tap", {"item": 1}), wrong, tool_call("go_back", {})], [ok(commits=0.9), {"wanted": noul(0.9)}])
    assert m.status == "back" and "Rahul Verma" in s.chat_calls[-1][0][-1]["content"]
    assert move([tool_call("tap", {"item": 1}), tool_call("go_back", {})], [ok(other=0.9)])[0].status == "back"


def test_it_leaves_the_wrong_chat_if_the_model_has_no_better_idea():
    wrong = tool_call("compare", {"named": "Rahul Verma", "on_screen": "Mummy", "same": "no"})
    send = tool_call("tap", {"item": 1})
    m, _ = move(
        [send, wrong, tool_call("tap", {"item": 3}), send, wrong, send, wrong],
        [ok(commits=0.9), {"wanted": noul(0.9)}, ok(fits=0.1), ok(commits=0.9), {"wanted": noul(0.9)}, ok(commits=0.9), {"wanted": noul(0.9)}],
    )
    assert (m.status, m.item, m.confirm) == ("back", None, False)


def test_a_doubt_about_a_harmless_step_is_only_advice():
    tap = tool_call("tap", {"item": 3})
    assert move([tap, tap], [ok(fits=0.1), ok(fits=0.1)])[0].status == "tap"  # it insists
    assert move([tap, *[text_msg("hmm")] * 3], [ok(fits=0.1)])[0].item == 3  # nothing better
    send = tool_call("tap", {"item": 1})
    m, _ = move([send] * operate.MAX_TRIES, [ok(fits=0.1, commits=0.9)] * operate.MAX_TRIES)
    assert m.status == "stop"  # but never for a lasting one


def test_its_own_work_is_not_called_already_done():
    def detail(taken, result):
        s = ScriptedSarvam([tool_call("finish", {"result": result})], [{"finished": noul(0.9)}])
        return operate.next_move(s, "Dark mode on", "en-IN", "app", "Display", LINES, taken, [], (False, False)).detail

    assert detail(["tapped Dark theme, which turned it on"], "Dark mode was already on") == "You did this just now: tapped Dark theme, which turned it on"
    assert detail(["tapped Display"], "Dark mode was already on") == "Dark mode was already on"


def test_the_model_sees_the_users_own_words():
    s = ScriptedSarvam([tool_call("type_text", {"item": 4, "text": "hi"})], [ok()])
    operate.next_move(s, "Send Mummy: hello", "en-IN", "app", "Chat", LINES, [], [], (False, False), said="Mummy ko hi bhejo")
    assert "OWN WORDS: Mummy ko hi bhejo" in s.chat_calls[0][0][1]["content"]


def test_a_message_in_other_words_is_sent_back_once():
    def typed(*texts):
        s = ScriptedSarvam([tool_call("type_text", {"item": 4, "text": t}) for t in texts], [ok()] * len(texts))
        return operate.next_move(s, "Send Mummy: x", "en-IN", "app", "Chat", LINES, [], [], (False, False), said="Mummy ko bolo main station pahunch gaya").text

    assert typed("main station pahunch gaya") == "main station pahunch gaya"
    assert typed("I reached the main station", "main station pahunch gaya") == "main station pahunch gaya"
    assert typed("Happy birthday dear Mummy", "Happy birthday dear Mummy") == "Happy birthday dear Mummy"


def test_the_whole_task_is_never_typed_as_the_message():
    m, _ = move([tool_call("type_text", {"item": 4, "text": "send Mummy hi"}), tool_call("type_text", {"item": 4, "text": "hi"})], [ok()])
    assert (m.status, m.text) == ("type", "hi")


def test_enter_is_only_for_search_boxes():
    m, _ = move([tool_call("type_text", {"item": 4, "text": "hi", "enter": True})], [ok()])
    assert m.status == "type" and not m.enter


def test_a_guess_becomes_a_question():
    ask = tool_call("ask_user", {"question": "Which one?", "options": [1, 3, 99]})
    m, s = move([tool_call("tap", {"item": 3}), ask], [ok(guesses=0.9), {"strange": noul(0.0)}])
    assert m.status == "ask" and m.options == ["Send", "Dark mode"]
    assert "ask_user" in s.chat_calls[1][0][-1]["content"]


def test_a_page_cannot_ask_the_user_through_us():
    ask = tool_call("ask_user", {"question": "Shall I erase everything first?"})
    m, _ = move([ask, tool_call("tap", {"item": 3})], [{"strange": noul(0.9)}, ok()])
    assert m.status == "tap"


def test_a_single_choice_is_not_offered():
    m, _ = move([tool_call("ask_user", {"question": "Which one?", "options": [3, "Rahul"]})], [{"strange": noul(0.0)}])
    assert m.status == "ask" and m.options == []


@pytest.mark.parametrize(
    "bad",
    [tool_call("tap", {"item": 99}), tool_call("tap", {}), tool_call("tap", "{broken"), tool_call("set_slider", {"item": 3, "percent": 5}),
     tool_call("scroll", {"direction": "up"}), tool_call("format_phone", {}), text_msg("hmm")],
)
def test_impossible_steps_never_reach_the_phone(bad):
    m, _ = move([bad] * operate.MAX_TRIES)
    assert m.status == "stop" and m.item is None


def test_finished_only_when_the_screen_agrees():
    assert move([tool_call("finish", {"result": "sent"})], [{"finished": noul(0.9)}])[0].status == "done"
    assert move([tool_call("finish", {"result": "sent"})], [{"finished": noul(0.1)}])[0].status == "unsure"
    assert move([tool_call("finish", {"result": "sent"})], [SarvamError("down", 503)])[0].status == "unsure"


@pytest.mark.parametrize("box, before, first, wanted", [
    ("Search messages\nSita", [], "Sita", "सीता"),  # still in the box
    ("Search messages\nempty", ["typed 'Sita' into Search messages"], "Sita", "सीता"),  # searched, then cleared
    ("Message\nempty", ["typed 'Sita' into Message"], "Sita", "Sita"),  # a message box can lose its words, so typing again is right
])
def test_the_same_search_is_not_made_twice(box, before, first, wanted):
    lines = [{"id": 0, "label": box, "kind": "field", "on": None}]
    chats = [tool_call("type_text", {"item": 0, "text": first}), tool_call("type_text", {"item": 0, "text": "सीता"})]
    m = operate.next_move(ScriptedSarvam(chats, [ok(), ok()]), "Call Sita", "hi-IN", "app", "Search", lines, before, [], (False, False))
    assert m.text == wanted


@pytest.mark.parametrize("before, goes_on", [
    ([], True), (["scrolled down", "scrolled down"], True), (["scrolled down", "scrolled up"], False),
    (["scrolled down", "scrolled up", "tapped Apps"], True),  # another page
])
def test_it_does_not_scroll_up_and_down_for_ever(before, goes_on):
    chats = [tool_call("scroll", {"direction": "down"}), tool_call("give_up", {"reason": "not here"})]
    m = operate.next_move(ScriptedSarvam(chats), "How much is free?", "en-IN", "app", "Storage", LINES, before, [], (True, True))
    assert m.status == ("scroll_down" if goes_on else "stop")
