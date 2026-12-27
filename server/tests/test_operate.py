"""Doing a task on the screen: the rules that hold whatever the model says."""

from types import SimpleNamespace as NS

import pytest

from karya import names, operate
from karya.sarvam import SarvamError
from karya.voices import in_language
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
    # Who it is for is compared at the same time, so that answer is there as well. It does not save the step.
    m, _ = move([tool_call("tap", {"item": 1}), SAME, tool_call("go_back", {})], [ok(commits=0.9), {"wanted": noul(0.1)}])
    assert m.status == "back" and "the user did not ask for that" in " ".join(m.notes)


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


def test_doubtful_step_is_never_executed_after_retries():
    tap = tool_call("tap", {"item": 3})
    m, _ = move([tap] * operate.MAX_TRIES, [ok(fits=0.1)] * operate.MAX_TRIES)
    # It says how far it got. "What should I do next?" helped nobody.
    assert m.status == "stop" and m.item is None and "Chat" in m.detail
    m, _ = move([tap, *[text_msg("hmm")] * 3], [ok(fits=0.1)])
    assert m.status == "stop" and m.item is None
    send = tool_call("tap", {"item": 1})
    m, _ = move([send] * operate.MAX_TRIES, [ok(fits=0.1, commits=0.9)] * operate.MAX_TRIES)
    assert m.status == "stop" and m.item is None and not m.confirm


def test_its_own_work_is_not_called_already_done():
    def detail(taken, result):
        s = ScriptedSarvam([tool_call("finish", {"result": result})], [{"finished": noul(0.9)}])
        return operate.next_move(s, "Dark mode on", "en-IN", "app", "Display", LINES, taken, [], (False, False)).detail

    assert detail(["tapped Dark theme, which turned it on"], "Dark mode was already on") == "You did this just now: tapped Dark theme, which turned it on"
    assert detail(["tapped Display"], "Dark mode was already on") == "Dark mode was already on"
    deleted = 'tapped Delete, which the user agreed to: "6:00 AM अलार्म को हटा दूँ?"'
    assert detail(["tapped Pin in the menu of Notes"], "Notes is pinned") == "Notes is pinned (You did this just now: tapped Pin in the menu of Notes)"
    assert detail([deleted], "6 बजे वाला अलार्म पहले ही हटाया जा चुका है") == f"You did this just now: {deleted}"
    assert "already" in detail([deleted + ", but nothing on the screen changed"], "It was already deleted")


def test_the_model_sees_the_users_own_words():
    s = ScriptedSarvam([tool_call("type_text", {"item": 4, "text": "hi"})], [ok()])
    operate.next_move(s, "Send Mummy: hello", "en-IN", "app", "Chat", LINES, [], [], (False, False), said="Mummy ko hi bhejo")
    assert "what counts): Mummy ko hi bhejo" in s.chat_calls[0][0][1]["content"]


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


def test_describe_leaves_out_technical_details():
    lines = [{"id": 12, "label": "Send", "kind": "button", "view_id_resource_name": "app:id/send", "class_name": "android.widget.Button", "is_clickable": True, "bounds": {"left": 10, "top": 20, "right": 50, "bottom": 70}}]
    shown = operate.describe("app", "Chat", lines, [], (False, False))
    assert "[12] button: Send\n" in shown
    assert "android.widget" not in shown and "bounds" not in shown


def test_the_model_sees_what_was_done_and_answered():
    steps = [{"step": 1, "screen_sig": "-1687707943", "action": "ask", "node_id": None, "outcome": "changed"}]
    s = ScriptedSarvam([tool_call("go_back", {})])
    before = ["tapped Alarms", 'asked the user "Which one?", they answered "6:00"']
    operate.next_move(s, "delete the alarm", "en-IN", "app", "Alarms", LINES, before, [], (False, False), structured=steps, screen_sig="abc")
    prompt = str(s.chat_calls[-1][0])
    assert "tapped Alarms" in prompt and "6:00" in prompt and "-1687707943" not in prompt


def test_a_scroll_needs_a_direction():
    assert operate._to_move("scroll", {"direction": ["down"]}, {}, (True, True), "")[0] is None


def test_form_answer_never_goes_into_browser_address_bar():
    controls = {3: {"id": 3, "label": "Search or type web address", "kind": "field"}}
    move, reason = operate._to_move("type_text", {"item": 3, "text": "Bob"}, controls, (True, False), "Enter Bob in the last name field on this form")
    assert move is None
    assert "address bar" in reason
    move, _ = operate._to_move("type_text", {"item": 3, "text": "example.com"}, controls, (False, False), "Open example.com")
    assert move is not None


def test_form_entry_uses_requested_value_and_does_not_submit():
    lines = [
        {"id": -1, "label": "Last name", "kind": "text"},
        {"id": 4, "label": "Last name\nempty", "kind": "field"},
        {"id": -1, "label": "First name", "kind": "text"},
        {"id": 5, "label": "First name\nempty", "kind": "field"},
        {"id": 6, "label": "Submit", "kind": "button"},
    ]
    s = ScriptedSarvam([tool_call("type_text", {"item": 4, "text": "Bob", "enter": True})], [ok()])
    move = operate.next_move(s, "Write Bob in the Last name field on this form", "en-IN", "browser", "Form", lines, [], [], (True, False))
    assert (move.status, move.item, move.text, move.enter) == ("type", 4, "Bob", False)


def test_verified_single_form_entry_finishes_without_more_navigation():
    goal = "In the form that is currently open, write Bob as the last name."
    taken = ["using the page already open", "typed 'Bob' into Last name Required question — This is a required question"]
    verified = [{"action": "type", "outcome": "changed"}]
    assert operate._completed_single_form_entry(goal, taken, verified) == "Entered Bob in last name."
    assert operate._completed_single_form_entry("Change the last name to Bob.", taken, verified) == "Entered Bob in last name."
    assert not operate._completed_single_form_entry(goal, taken, [{"action": "type", "outcome": "failed"}])
    assert not operate._completed_single_form_entry(goal, ["typed 'Bob' into First name"], verified)
    assert not operate._completed_single_form_entry(goal + " Then submit it.", taken, verified)
    assert not operate._completed_single_form_entry(goal.replace("Bob", "Alice"), taken, verified)


def test_visible_form_question_with_inaccessible_answer_requests_focus_once():
    lines = [
        {"id": -1, "label": "Last name Required question", "kind": "text"},
        {"id": -1, "label": "First name Required question", "kind": "text"},
        {"id": 0, "label": "First name Required question — This is a required question\nempty", "kind": "field"},
        {"id": 3, "label": "Search Google or type URL", "kind": "field"},
    ]
    goal = "Change the last name to Bob."
    first = operate.next_move(ScriptedSarvam([]), goal, "en-IN", "browser", "Form", lines, [], [], (True, True))
    assert first.status == "ask" and "last name" in first.say
    taken = [f'asked the user "{first.say}", they answered "done"']
    retry = operate.next_move(ScriptedSarvam([]), goal, "en-IN", "browser", "Form", lines, taken, [], (True, True))
    assert retry.status == "stop"
    lines.append({"id": 4, "label": "Last name Required question — This is a required question\nempty", "kind": "field"})
    assert operate._visible_inaccessible_form_field(goal, lines) == ""


def test_fuzzy_resolver_requires_a_close_unique_safe_target():
    controls = {
        1: {"id": 1, "label": "Brightness", "kind": "item", "is_clickable": True},
        2: {"id": 2, "label": "Search", "kind": "field", "is_clickable": False},
        3: {"id": 3, "label": "Send", "kind": "button", "is_clickable": True},
    }
    assert operate.fuzzy_resolve("tap", "Brightnes", "adjust display", controls) == 1
    assert operate.fuzzy_resolve("tap", "Brigh", "adjust display", controls) is None
    assert operate.fuzzy_resolve("tap", "Send", "write a message", controls) is None
    assert operate.fuzzy_resolve("tap", "Brightnes", "send a message", controls) is None
    assert operate.fuzzy_resolve("type_text", "Search", "look up weather", controls) == 2
    assert operate.fuzzy_resolve("tap", "Search", "look up weather", controls) is None
    assert operate.fuzzy_resolve("tap", "Brightness", "adjust display", {1: controls[1], 4: controls[1]}) is None


def test_fuzzy_match_requires_user_confirmation_and_bad_ids_are_rejected():
    controls = [{"id": 1, "label": "Brightness", "kind": "item", "is_clickable": True}]
    s = ScriptedSarvam([tool_call("tap", {"item": 99, "target_hint": "Brightnes"})], [ok()])
    result = operate.next_move(s, "adjust display", "en-IN", "app", "Display", controls, [], [], (False, False))
    assert result.status == "tap" and result.item == 1 and result.confirm
    assert operate._to_move("tap", {"item": True}, {1: controls[0]}, (False, False), "display")[0] is None


def test_failed_structured_step_is_not_repeated():
    failed = [{"step": 1, "screen_sig": "abc", "action": "tap", "node_id": 3, "outcome": "failed"}]
    s = ScriptedSarvam([tool_call("tap", {"item": 3}), tool_call("go_back", {})])
    result = operate.next_move(s, "turn on dark mode", "en-IN", "app", "Display", LINES, [], [], (False, False), structured=failed, screen_sig="abc")
    assert result.status == "back"
    prompt = str(s.chat_calls[-1][0])
    assert "already failed" in prompt


def test_fuzzy_threshold_is_inclusive():
    control = {1: {"id": 1, "label": "a" * 25, "kind": "item", "is_clickable": True}}
    assert operate.fuzzy_resolve("tap", "a" * 22 + "bbb", "adjust display", control) == 1
    assert operate.fuzzy_resolve("tap", "a" * 21 + "bbbb", "adjust display", control) is None


def test_fuzzy_does_not_execute_when_safety_check_requires_confirmation(monkeypatch):
    controls = [{"id": 1, "label": "Brightness", "kind": "item", "is_clickable": True}]
    call = tool_call("tap", {"item": 99, "target_hint": "Brightnes"})
    def needs_confirmation(sarvam, move, *args):
        move.confirm = True
        return ""
    monkeypatch.setattr(operate, "_check", needs_confirmation)
    model = ScriptedSarvam([call] * operate.MAX_TRIES)
    result = operate.next_move(model, "adjust display", "en-IN", "app", "Display", controls, [], [], (False, False))
    assert result.status == "stop" and result.item is None


def test_an_earlier_failed_structured_step_is_not_repeated():
    history = [
        {"step": 1, "screen_sig": "abc", "action": "tap", "node_id": 3, "outcome": "failed"},
        {"step": 2, "screen_sig": "xyz", "action": "back", "node_id": None, "outcome": "changed"},
    ]
    sarvam = ScriptedSarvam([tool_call("tap", {"item": 3}), tool_call("go_back", {})], [{"enough": NS(probabilities={"movement": 0.0})}])
    result = operate.next_move(sarvam, "turn on dark mode", "en-IN", "app", "Display", LINES, [], [], (False, False), structured=history, screen_sig="abc")
    assert result.status == "back" and any("already failed" in note for note in result.notes)


def test_thinking_that_was_cut_off_is_handed_back():
    from types import SimpleNamespace
    cut = SimpleNamespace(tool_calls=None, content="", reasoning_content="Bluetooth is off, so tap it.")
    s = ScriptedSarvam([cut, tool_call("go_back", {})])
    assert operate.next_move(s, "x", "en-IN", "app", "Display", LINES, [], [], (False, False)).status == "back"
    assert "Bluetooth is off, so tap it." in str(s.chat_calls[-1][0])


def test_an_open_item_is_marked_as_open():
    lines = [{"id": 0, "label": "Collapse 6:00 AM alarm", "kind": "button", "on": None}, {"id": 1, "label": "Collapse", "kind": "button", "on": None}]
    shown = operate.describe("clock", "Alarm", lines, [], (False, False)).split("\n")
    assert "open now" in shown[1] and "open now" not in shown[2]


def test_pressing_what_is_selected_already_is_questioned_once():
    lines = [{"id": 0, "label": "6 o'clock", "kind": "item", "on": True}, {"id": 1, "label": "Cancel", "kind": "button", "on": None}]

    def run(*chats):
        return operate.next_move(ScriptedSarvam(chats, [ok()]), "Delete the 6 am alarm", "en-IN", "clock", "", lines, ["opened Clock"], [], (False, False))

    assert run(tool_call("tap", {"item": 0}), tool_call("tap", {"item": 1})).item == 1
    assert run(tool_call("tap", {"item": 0}), tool_call("tap", {"item": 0})).item == 0


def test_without_a_good_step_it_stops_and_says_how_far_it_got():
    # Going back by itself undid pages that were right, and then the whole way was done again.
    chats = [tool_call("tap", {"item": 99})] * operate.MAX_TRIES
    m = operate.next_move(ScriptedSarvam(chats, []), "Delete the 6 am alarm", "en-IN", "clock", "Alarm", LINES, ["opened Clock", "tapped 6:00 AM"], [], (False, False))
    assert m.status == "stop" and "Alarm" in m.detail and "tapped 6:00 AM" in m.detail


def test_a_question_is_in_the_users_language_and_without_our_numbers():
    ask = tool_call("ask_user", {"question": "क्या मैं YouTube (आइटम 3) को Google फ़ोल्डर (item 2) में डालूँ?"})
    sarvam = ScriptedSarvam([ask, text_msg("YouTube-ஐ Google ஃபோல்டரில் வைக்கட்டுமா?")], [{"strange": noul(0.0)}])
    move = operate.next_move(sarvam, "Put YouTube into the Google folder", "ta-IN", "Launcher", "Home", [], [], [], (False, False))
    assert move.status == "ask" and move.say == "YouTube-ஐ Google ஃபோல்டரில் வைக்கட்டுமா?"
    assert sarvam.chat_calls[-1][0][1]["content"] == "क्या मैं YouTube को Google फ़ोल्डर में डालूँ?"


@pytest.mark.parametrize(("text", "language", "calls"), [
    ("Send it to राहुल शर्मा?", "en-IN", 0),
    ("क्या राहुल को भेजूँ?", "en-IN", 1),
    ("SIM (1) or SIM (2)?", "en-IN", 0),
    ("राहुल-க்கு அனுப்பவா? சரியா?", "ta-IN", 0),
    ("Messages icon Google folder-ukkul maatrappattullathu.", "ta-IN", 1),
    ("Google Pay", "ta-IN", 0),
])
def test_only_a_sentence_in_the_wrong_language_is_translated(text, language, calls):
    sarvam = ScriptedSarvam([text_msg("ok")] * calls)
    assert in_language(sarvam, text, language) == ("ok" if calls else text)


@pytest.mark.parametrize(("listed", "told"), [("Folder: Google, 3 items", True), ("YouTube", False)])
def test_a_drop_that_worked_is_told_to_the_model(listed, told):
    sarvam = ScriptedSarvam([tool_call("finish", {"result": "It is in the folder."})], [{"finished": noul(0.9)}])
    operate.next_move(sarvam, "Put YouTube into Google", "en-IN", "", "Home", [{"id": 0, "label": listed, "kind": "item", "on": None}],
                      ["dragged YouTube onto Folder: Google, 2 items"], [], (False, False))
    assert ("and it worked" in str(sarvam.chat_calls)) == told


# -- "Click on X": one press, by name ----------------------------------------

CHATS = [
    {"id": 0, "label": "Back", "kind": "button", "on": None},
    {"id": 1, "label": "Archived", "kind": "button", "on": None},
    {"id": 2, "label": "Aaj Kya Banega (You)\n14:55", "kind": "item", "on": None},
    {"id": 3, "label": "Aaj Kya Banega picture", "kind": "item", "on": None},
    {"id": 4, "label": "Zubin Mehra\nok", "kind": "item", "on": None},
    {"id": 5, "label": "Zubin Khanna\nhi", "kind": "item", "on": None},
]
STARTED = ["started on the screen the user has open"]


def press(said, taken=STARTED, chats=(), decisions=None, history=(), title="Chats"):
    s = ScriptedSarvam(chats, [ok(fits=0.2, guesses=0.9, other=0.9)] if decisions is None else decisions)
    return operate.next_move(s, "Press it", "hi-IN", "app", title, CHATS, taken, [], (True, False), said=said, structured=list(history)), s


def test_two_of_the_same_name_are_not_guessed():
    question = tool_call("ask_user", {"question": "Which Zubin?", "options": [4, 5]})
    m, _ = press("Zubin पर click करो", chats=[question], decisions=[{"strange": noul(0.0)}])
    assert (m.status, m.options) == ("ask", ["Zubin Mehra · ok", "Zubin Khanna · hi"])


@pytest.mark.parametrize("last, outcome", [("tapped Archived: it did not work", "failed"), ("tapped More options", "changed")])
def test_a_press_that_failed_or_was_another_one_is_not_the_end(last, outcome):
    m, _ = press("archive पर click करो", [*STARTED, last], [tool_call("go_back", {})], history=[{"action": "tap", "outcome": outcome}])
    assert m.status == "back"


def test_typing_into_a_search_button_opens_it_first():
    items = {1: {"id": 1, "label": "Search YouTube", "kind": "button"}, 2: {"id": 2, "label": "Send", "kind": "button"}}
    assert operate._to_move("type_text", {"item": 1, "text": "x"}, items, (False, False), "")[0].status == "tap"
    assert operate._to_move("type_text", {"item": 2, "text": "x"}, items, (False, False), "")[0] is None


def test_a_statement_with_one_choice_becomes_a_yes_or_no_question():
    tap, says = tool_call("tap", {"item": 4}), tool_call("ask_user", {"question": "Zubin wali chat par click karna hai.", "options": [4]})
    m, _ = press("kuch karo", chats=[tap, says], decisions=[ok(guesses=0.9)])
    assert (m.status, m.item, m.confirm) == ("tap", 4, True) and m.say.endswith("?")


def test_a_statement_is_not_put_to_the_user_as_a_question():
    calls = [tool_call("ask_user", {"question": "Which chat."}), tool_call("ask_user", {"question": "Which chat?"})]
    m, _ = press("kuch karo", chats=calls, decisions=[{"strange": noul(0.0)}])
    assert (m.status, m.say) == ("ask", "Which chat?")


def test_a_name_the_user_said_is_not_a_guess():
    s = ScriptedSarvam([tool_call("tap", {"item": 2})], [ok(guesses=0.9)])
    m = operate.next_move(s, "Mute the chat", "hi-IN", "app", "Chats", CHATS, STARTED, [], (True, False), said="आज क्या बनेगा को mute कर दो")
    assert (m.status, m.item) == ("tap", 2)


def test_a_movement_is_made_once_unless_more_is_needed():
    def step(enough, taken=(*STARTED, "scrolled down"), last="scroll_down"):
        s = ScriptedSarvam([tool_call("scroll", {"direction": "down"})], [{"enough": NS(probabilities={"movement": enough})}])
        return operate.next_move(s, "Do it", "hi-IN", "app", "Chats", CHATS, list(taken), [], (True, True), said="neeche scroll karo", structured=[{"action": last, "outcome": "changed"}])
    m = step(0.95)
    assert m.status == "done" and "scrolled down" in m.detail
    assert step(0.1).status == "scroll_down"  # looking for something
    assert step(0.95, [*STARTED, "went back"], "back").status == "scroll_down"  # another movement than the last one


def test_a_tab_named_calls_needs_no_yes_but_a_call_does():
    def asked(label, commits):
        lines = [{"id": 1, "label": label, "kind": "item", "on": None}]
        s = ScriptedSarvam([tool_call("tap", {"item": 1}), SAME], [ok(commits=commits), {"wanted": noul(0.9)}])
        return operate.next_move(s, "Press it", "hi-IN", "app", "Chats", lines, STARTED, [], (False, False), said=f"{label} dabao").confirm
    assert not asked("Calls", 0.8)
    assert asked("Voice call", 0.8) and asked("Call Zubin", 0.95)


def test_a_shaky_tap_is_not_tried():
    m, _ = move([tool_call("tap", {"item": 3}), tool_call("scroll", {"direction": "down"})], [ok(fits=0.5, guesses=0.53)])
    assert m.status == "scroll_down"


@pytest.mark.parametrize("name, label, same", [
    ("देवांशु", "Devanshu", True), ("সীতা", "सीता", True), ("சீதா", "Sita", True), ("Rohan", "रोहन", True), ("प्रिया", "Priya Office", True),
    ("Rahul Sharma", "Rahul Verma", False), ("Papa", "Papu", False), ("रीना", "Rani", False), ("Zubin", "Family with Zubin", False), ("", "Back", False),
])
def test_names_agree_across_scripts(name, label, same):
    assert bool(names.agreement(name, label)) == same


@pytest.mark.parametrize("said", ["Ravi ko message karo", "खोलो", "what is this"])
def test_other_requests_are_not_a_press(said):
    assert names.pressed(said) == []


# -- is it done already? --------------------------------------------------

TIMEOUT = [
    {"id": 0, "label": "Auto screen off\n5 minutes", "kind": "item", "on": None},
    {"id": 1, "label": "Brightness\nat 10%", "kind": "slider", "on": None},
]


def after(taken, decisions, action="tap", outcome="changed", chats=(), goal="Set the screen timeout to 5 minutes", lines=TIMEOUT, app="com.android.settings"):
    s = ScriptedSarvam(chats, decisions)
    last = {"step": 1, "action": action, "outcome": outcome, "screen_sig": "1", "after_sig": "2"}
    return operate.next_move(s, goal, "en-IN", app, "Display", lines, taken, [], (False, False), structured=[last], screen_sig="2"), s


def test_it_stops_at_the_step_that_did_it():
    m, s = after(["opened Settings: display", "tapped 5 minutes"], [{"done": noul(0.95), "tell": noul(0.05)}])
    assert m.status == "done" and "You did this just now: tapped 5 minutes" in m.detail
    assert not s.chat_calls  # nobody was asked for one more step


def test_it_knows_that_the_tab_it_tapped_is_open_now():
    tab = [{"id": -1, "label": "Stopwatch", "kind": "text", "on": None}, {"id": 1, "label": "Start", "kind": "item", "on": None}]
    m, s = after(["opened Clock", "tapped Stopwatch"], [{"done": noul(0.9), "tell": noul(0.0)}], lines=tab, goal="Open the stopwatch")
    assert m.status == "done" and "open now" in s.decide_calls[0][0]["steps_so_far"][-1] and "open now" not in m.detail
    _, s = after(["opened Clock", "tapped Start"], [{"done": noul(0.9), "tell": noul(0.0)}], lines=tab, goal="Start the stopwatch")
    assert "open now" not in s.decide_calls[0][0]["steps_so_far"][-1]


def test_no_next_step_can_mean_that_it_is_done():
    bad = [tool_call("tap", {"item": 99})] * operate.MAX_TRIES
    judged = {"done": noul(0.7), "tell": noul(0.0)}
    m, _ = after(["opened Settings: display", "tapped 5 minutes"], [judged, {"finished": noul(0.95)}], chats=bad)
    assert m.status == "done" and "tapped 5 minutes" in m.detail
    m, _ = after(["opened Settings: display", "tapped 5 minutes"], [judged, {"finished": noul(0.6)}], chats=bad)
    assert m.status == "stop"


def test_a_slider_is_moved_once():
    m, _ = after(["opened Settings: display", "set Brightness to 10%"], [{"done": noul(0.9), "tell": noul(0.1)}], action="slide", goal="Turn the brightness down")
    assert m.status == "done"


def test_it_goes_on_when_something_is_left_or_an_answer_is_wanted():
    scroll = tool_call("tap", {"item": 0})
    for answer in ({"done": noul(0.4), "tell": noul(0.0)}, {"done": noul(0.95), "tell": noul(0.9)}, SarvamError("down", 503)):
        m, _ = after(["opened Settings: display", "tapped Display"], [answer, ok()], chats=[scroll])
        assert m.status == "tap"


def test_looking_around_or_a_failed_step_is_never_the_end():
    for action, outcome in (("scroll_down", "changed"), ("back", "changed"), ("tap", "unchanged"), ("tap", "failed")):
        m, s = after(["opened Settings: display", "x"], [ok()], action=action, outcome=outcome, chats=[tool_call("tap", {"item": 0})])
        assert m.status == "tap" and all("done" not in q for _, q in s.decide_calls)


def test_its_own_work_is_not_called_already_so():
    finish = tool_call("finish", {"result": "The screen timeout is already 5 minutes, nothing was changed"})
    taken = ["opened Settings: display", "tapped 5 minutes", "scrolled down"]
    m, _ = after(taken[:2], [{"done": noul(0.1), "tell": noul(0.0)}, {"finished": noul(0.9), "own_work": noul(0.9)}], chats=[finish])
    assert "already" not in m.detail and "tapped 5 minutes" in m.detail
    m, _ = after(taken[:2], [{"done": noul(0.1), "tell": noul(0.0)}, {"finished": noul(0.9), "own_work": noul(0.1)}], chats=[finish])
    assert "already" in m.detail  # it really was


def test_an_ordinary_setting_needs_no_yes_but_a_lasting_one_does():
    lines = [{"id": 0, "label": "5 minutes", "kind": "item", "on": None}, {"id": 1, "label": "Erase all data", "kind": "item", "on": None}]
    taken = ["opened Settings: display"]
    m, _ = after(taken, [ok(fits=0.97, commits=0.7)], action="open", chats=[tool_call("tap", {"item": 0})], lines=lines)
    assert m.status == "tap" and not m.confirm
    erase = [tool_call("tap", {"item": 1}), tool_call("compare", {"named": "", "on_screen": "", "same": "unknown"})]
    m, _ = after(taken, [ok(fits=0.97, commits=0.7), {"wanted": noul(0.9)}], action="open", chats=erase, lines=lines)
    assert m.confirm


DEVELOPER = [
    {"id": -1, "label": "Debugging", "kind": "text", "on": None},
    {"id": 0, "label": "Allow mock modem", "kind": "switch", "on": False},
    {"id": -1, "label": operate.HIDDEN + " from you, often a switch.)", "kind": "text", "on": None},
    {"id": 1, "label": "Revoke USB debugging authorisations", "kind": "item", "on": None},
]


def developer(chats, decisions, lines=DEVELOPER, goal="Turn on USB debugging"):
    s = ScriptedSarvam(chats, decisions)
    return operate.next_move(s, goal, "en-IN", "com.android.settings", "Developer Options", lines, ["opened Settings: developer options"], [], (True, True)), s


def leave(name):
    return tool_call("leave_to_user", {"name": name})


def test_a_row_that_android_hides_is_left_to_the_user():
    m, _ = developer([leave("USB debugging")], [{"there": noul(0.95), "needed": noul(0.95)}])
    assert m.status == "shown" and "'USB debugging' is on this screen, and that only they can see and press it" in m.detail and "do not know whether" in m.detail and "nothing was changed" in m.detail


def test_only_the_needed_row_is_left_to_the_user():
    tap = tool_call("tap", {"item": 0})
    for there, needed in ((0.1, 0.9), (0.9, 0.1)):
        m, _ = developer([leave("USB debugging"), tap], [{"there": noul(there), "needed": noul(needed)}, ok()])
        assert m.status == "tap"
    m, _ = developer([leave("USB debugging"), tap], [SarvamError("down", 503), ok()])
    assert m.status == "tap"  # unchecked, so nobody is told to press something


def test_it_hears_about_a_hidden_row_before_it_moves_on():
    scroll = tool_call("scroll", {"direction": "down"})
    m, s = developer([scroll, leave("USB debugging")], [{"row2": noul(0.9)}, {"there": noul(0.95), "needed": noul(0.95)}])
    assert m.status == "shown" and "Allow mock modem" in s.chat_calls[1][0][-1]["content"]
    m, _ = developer([scroll], [{"row2": noul(0.1)}])
    assert m.status == "scroll_down"
    m, _ = developer([scroll, scroll], [{"row2": noul(0.9)}])
    assert m.status == "scroll_down"  # the model has the last word


def test_what_can_be_read_is_not_left_to_the_user():
    m, s = developer([leave("Allow mock modem"), tool_call("tap", {"item": 0})], [ok()], goal="Turn on the mock modem")
    assert m.status == "tap" and len(s.decide_calls) == 1
    m, _ = developer([leave("Debugging"), leave("USB debugging")], [{"there": noul(0.95), "needed": noul(0.95)}])
    assert "that 'USB debugging' is" in m.detail  # the first was only the heading


def test_leaving_it_to_the_user_is_offered_only_where_a_row_is_hidden():
    offered = []
    for lines in (DEVELOPER, [e for e in DEVELOPER if not e["label"].startswith(operate.HIDDEN)]):
        s = ScriptedSarvam([], [ok()])
        s.operate = lambda messages, tools, think=True: offered.append(operate.LEAVE_TO_USER in tools) or tool_call("tap", {"item": 0})
        operate.next_move(s, "Turn on the mock modem", "en-IN", "com.android.settings", "Developer Options", lines, ["opened Settings"], [], (True, True))
    assert offered[0] is True and offered[-1] is False
