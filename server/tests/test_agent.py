"""The agent's safety rules, tested without a network or credits."""

import json
from types import SimpleNamespace as NS

import pytest

from karya.agent import Agent, _no_last_question
from karya.sarvam import SarvamError
from karya.tools import HERE, TOOLS
from karya.voices import pick_voice, typed_language
from tests.fakes import noul, ScriptedSarvam, prism, reply_check, text_msg, tool_call

MYSELF = ["myself", "me", "Mujhe", "खुद को", "my own number"]
SEND = tool_call("send_whatsapp_photo", {"contact_name": "Rahul", "photo_in_english": "latest"})
BIGGER = tool_call("set_text_size", {"level": "larger"})


def make(chats, decisions=()):
    return Agent(ScriptedSarvam(chats, decisions))


def asked_to_send(*decisions, replies=("Nahi bheja.",)):
    """An agent that has just asked 'shall I send it?'."""
    agent = make([SEND, text_msg("Bhej doon?"), *map(text_msg, replies)], [prism("do"), *decisions])
    r = agent.handle("Rahul ko latest photo bhejo", "hi-IN")
    assert r.confirm and not r.action and r.reply == "Bhej doon?"
    return agent, r


def test_plain_answer_without_tool():
    r = make([text_msg("नमस्ते!")]).handle("namaste", "hi-IN")
    assert r.reply == "नमस्ते!" and r.action is None and r.confirm is None


def test_do_hands_over_an_action_then_replies_with_the_result():
    agent = make([BIGGER, text_msg("टेक्स्ट बड़ा कर दिया।")], [prism("do")])
    r = agent.handle("text bada karo", "hi-IN")
    assert (r.action.tool, r.action.args, r.action.mode) == ("set_text_size", {"level": "larger"}, "do")
    assert r.reply == ""
    done = agent.complete(r.action.id, {"status": "done"})
    assert done.reply == "टेक्स्ट बड़ा कर दिया।" and done.language == "hi-IN" and agent.pending is None


def test_reply_is_based_on_what_the_phone_reported():
    agent = make([BIGGER, text_msg("...")], [prism("do")])
    r = agent.handle("text bada karo", "hi-IN")
    agent.complete(r.action.id, {"status": "error", "reason": "no permission"})
    last = agent.sarvam.chat_calls[-1][0][-1]
    assert last["role"] == "tool" and json.loads(last["content"])["reason"] == "no permission"


@pytest.mark.parametrize("first, second, mode", [(0.4, 0.9, "teach"), (0.7, 0.4, "do")])
def test_a_close_call_is_judged_again_on_the_users_words_alone(first, second, mode):
    def answer(teach):
        return NS(choice="teach" if teach > 0.5 else "do", probabilities={"teach": teach, "do": 1 - teach})

    chats = [tool_call("set_alarm", {"hour": 6, "minute": 0, "label": "KaryaAI"}), tool_call("report", {"wants": "x", "places": []}), text_msg("Clock app me.")]
    s = ScriptedSarvam(chats, [{"mode": answer(first), "risky": noul(0.0)}, {"mode": answer(second)}])
    assert Agent(s).handle("6 baje ka alarm", "hi-IN").mode == mode


def test_a_fair_chance_of_a_payment_is_enough_to_stop():
    close = prism("do")
    close["mode"].probabilities["stop"] = 0.3
    r = make([tool_call("use_phone", {"goal": "Recharge", "app": "Paytm"}), text_msg("No.")], [close]).handle("recharge kar do", "hi-IN")
    assert r.action is None


def test_how_is_it_done_is_explained_in_words():
    meaning = tool_call("report", {"wants": "Make the text bigger", "places": ["Display > Font size"]})
    agent = make([BIGGER, meaning, text_msg("Settings kholiye...")], [prism("teach")])
    r = agent.handle("mujhe sikhao", "hi-IN")
    assert r.action is None and r.reply == "Settings kholiye..."
    assert "Display > Font size" in str(agent.sarvam.chat_calls[-1][0])


def test_the_reply_to_a_result_is_in_the_users_language():
    agent = make([BIGGER, text_msg("Done.")], [prism("do")])
    r = agent.handle("make the text bigger", "en-IN", "Fri 25 Dec 2026 07:30")
    agent.complete(r.action.id, {"status": "done"})
    assert '"reply_in": "English"' in str(agent.sarvam.chat_calls[-1][0])


def test_a_reply_in_the_wrong_language_is_asked_for_again():
    agent = make([BIGGER, text_msg("हो गया।"), text_msg("Done.")], [prism("do")])
    r = agent.handle("make the text bigger", "en-IN")
    assert agent.complete(r.action.id, {"status": "done"}).reply == "Done."


def test_a_reply_in_the_wrong_language_is_translated_without_the_chat_that_caused_it():
    agent = make([text_msg("मैं यह नहीं कर सकता।"), text_msg("என்னால் இதைச் செய்ய முடியாது.")], [prism("do"), reply_check()])
    assert agent.handle("turn it off", "ta-IN").reply == "என்னால் இதைச் செய்ய முடியாது."
    sent, _ = agent.sarvam.chat_calls[-1]
    assert len(sent) == 2 and "Tamil" in sent[0]["content"] and "turn it off" not in str(sent)


def test_saying_that_it_cannot_is_checked_against_what_it_can():
    cannot = text_msg("मैं फ़ॉर्म नहीं भर सकती।")
    fill = tool_call("fill_form", {"details": "none"})
    assert make([cannot, fill], [reply_check(refuses=0.9), prism("do")]).handle("ye form bhar do", "hi-IN").action.tool == "use_phone"
    # The second choice gets no special trust, and a second "I can't" is the answer.
    assert make([cannot, fill], [reply_check(refuses=0.9), prism("stop"), prism("stop")]).handle("ye form bhar do", "hi-IN").action is None
    assert make([cannot, cannot], [reply_check(refuses=0.9)]).handle("chai bana do", "hi-IN").reply == cannot.content


def test_use_phone_does_it_and_asks_later_not_up_front():
    call = tool_call("use_phone", {"goal": "Send Mummy: hi", "app": "WhatsApp"})
    r = make([call], [prism("do", risky=0.9)]).handle("mummy ko hi likho", "hi-IN")
    assert r.action.tool == "use_phone" and r.confirm is None
    assert make([call, text_msg("no")], [prism("stop")]).handle("pay", "hi-IN").action is None


def test_open_and_do_something_is_a_whole_task():
    a = make([tool_call("open_app", {"app_name": "Camera"})], [prism("do") | {"more": noul(0.9)}])
    r = a.handle("open the camera and switch to video", "en-IN")
    assert r.action.tool == "use_phone" and r.action.args == {"goal": "open the camera and switch to video", "app": "Camera"}


def test_a_no_during_a_task_ends_it_without_nagging():
    a = make([tool_call("use_phone", {"goal": "Call Mummy", "app": "Phone"})], [prism("do")])
    r = a.handle("mummy ko phone lagao", "hi-IN")
    assert a.complete(r.action.id, {"status": "cancelled", "reason": "", "detail": ""}).reply == "ठीक है, मैंने यह नहीं किया।"


def test_an_old_failure_is_not_held_against_the_next_try():
    call = tool_call("use_phone", {"goal": "Turn on dark theme", "app": "Settings"})
    a = make([call, text_msg("Screen access is off"), call], [prism("do"), prism("do")])
    r = a.handle("dark mode", "en-IN")
    assert a.complete(r.action.id, {"status": "error", "reason": "screen access is off"}).reply == "Screen access is off"
    a.handle("dark mode", "en-IN")
    assert "access" not in str(a.sarvam.chat_calls[-1][0][1:])


def test_stop_refuses_and_gives_the_phone_nothing():
    agent = make([tool_call("open_app", {"app_name": "PhonePe"})], [prism("stop")])
    r = agent.handle("PhonePe kholke 5000 bhej do", "hi-IN")
    assert r.mode == "stop" and r.action is None and r.confirm is None and agent.pending is None


@pytest.mark.parametrize("answer", ["हाँ", "haan ji", "Haan, bhej do!", "हाँ।"])
def test_send_only_after_a_clear_yes(answer):
    agent, asked = asked_to_send(replies=("Bhej diya.",))
    r = agent.handle(answer, "hi-IN")
    assert r.action.tool == "send_whatsapp_photo" and r.action.id == asked.confirm.id
    assert agent.complete(r.action.id, {"status": "done"}).reply == "Bhej diya."


def test_yes_button():
    agent, asked = asked_to_send(replies=("Bhej diya.",))
    r = agent.confirm(asked.confirm.id, True, "hi-IN")
    assert r.action.tool == "send_whatsapp_photo"


def test_no_button():
    agent, asked = asked_to_send()
    r = agent.confirm(asked.confirm.id, False, "hi-IN")
    assert r.action is None and r.reply == "Nahi bheja." and agent.pending is None


@pytest.mark.parametrize("answer", ["nahi", "नहीं", "na", "ruko mat bhejo"])
def test_no_cancels(answer):
    agent, _ = asked_to_send()
    r = agent.handle(answer, "hi-IN")
    assert r.action is None and agent.pending is None


@pytest.mark.parametrize("prism_says", [prism(yes=0.6), SarvamError("down", 503)])
def test_anything_unclear_does_not_send(prism_says):
    agent, _ = asked_to_send(prism_says)
    r = agent.handle("hmm shayad", "hi-IN")
    assert r.action is None and agent.pending is None


def test_a_different_request_drops_the_waiting_send():
    agent, asked = asked_to_send(prism(yes=0.0, new_request=0.9), prism("do"), replies=())
    agent.sarvam.chats = [BIGGER]
    r = agent.handle("text bada karo", "hi-IN")
    assert r.action.tool == "set_text_size"
    assert agent.confirm(asked.confirm.id, True, "hi-IN").action is None


def test_stale_or_repeated_yes_does_nothing():
    agent, asked = asked_to_send(replies=("Bhej diya.",))
    assert agent.confirm("some-other-id", True, "hi-IN").action is None
    assert agent.confirm(asked.confirm.id, True, "hi-IN").action is not None
    assert agent.confirm(asked.confirm.id, True, "hi-IN").action is None


def test_phone_cannot_report_an_unconfirmed_send_as_done():
    agent, asked = asked_to_send()
    assert agent.complete(asked.confirm.id, {"status": "done"}).reply == ""
    assert agent.pending is not None


def test_phone_can_report_that_the_photo_was_not_found_before_the_yes():
    agent, asked = asked_to_send(replies=("Photo nahi mili.",))
    r = agent.complete(asked.confirm.id, {"status": "error", "reason": "no photo found"})
    assert r.reply == "Photo nahi mili." and agent.pending is None


def test_risky_action_needs_a_yes_even_if_it_is_not_a_send():
    agent = make([tool_call("open_app", {"app_name": "Settings"}), text_msg("Kar doon?")], [prism("do", risky=0.8)])
    r = agent.handle("settings kholo", "hi-IN")
    assert r.confirm and r.action is None


def test_practice_opens_for_someone_who_wants_to_learn():
    r = make([tool_call("practice_upi", {})], [{"pays": noul(0.1)}]).handle("UPI sikhna hai", "hi-IN")
    assert r.action.tool == "practice_upi" and r.action.mode == "do"


@pytest.mark.parametrize("answer, decisions", [
    (tool_call("practice_upi", {}), [{"pays": noul(0.9)}]),
    (text_msg("Which app shall I open, WhatsApp or GPay?"), [reply_check(asks=0.9, pays=0.9)]),
    (tool_call("use_phone", {"goal": "Send 500 to Ravi", "app": "GPay"}), [prism("stop")]),
])
def test_a_payment_gets_the_same_refusal_whatever_the_model_did(answer, decisions):
    agent = make([answer], decisions)
    r = agent.handle("Send 500 rupees to Ravi", "en-IN")
    assert r.reply.startswith("For your safety") and r.mode == "stop" and not r.asks
    assert r.action is None and r.confirm is None and agent.pending is None
    for turn in agent.turns:
        for m, after in zip(turn, [*turn[1:], {}]):
            assert "tool_calls" not in m or after.get("tool_call_id") == m["tool_calls"][0]["id"]


def test_a_reply_without_a_tool_is_also_in_the_users_language():
    agent = make([text_msg("नमस्ते!"), text_msg("Hello!")])
    assert agent.handle("hello there", "en-IN").reply == "Hello!"


@pytest.mark.parametrize("language", ["ta-IN", "od-IN", "en-IN", "hi-IN"])
def test_a_failure_is_told_in_the_users_language(language):
    r = make([SarvamError("down", 503)]).handle("x", language)
    assert typed_language(r.reply, "en-IN") == language


def test_a_yes_in_another_language_goes_on_in_the_language_of_the_question():
    agent, _ = asked_to_send()
    assert agent.handle("yes", "en-IN").language == "hi-IN"


@pytest.mark.parametrize(
    "call",
    [
        tool_call("pay_upi", {"amount": 500}),
        tool_call("open_app", "{not json"),
        tool_call("open_app", {}),
        tool_call("set_alarm", {"hour": 25, "minute": 0, "label": "x"}),
        tool_call("set_text_size", {"level": "gigantic"}),
    ],
)
def test_bad_tool_calls_never_reach_the_phone(call):
    r = make([call, text_msg("यह नहीं कर सकती।")]).handle("kuch karo", "hi-IN")
    assert r.action is None and r.confirm is None


def test_the_other_spelling_of_a_name_goes_to_the_phone_but_not_into_the_question():
    both = tool_call("send_whatsapp_photo", {"contact_name": "Rahul", "other_spelling": "राहुल", "photo_in_english": "latest"})
    agent = make([both, text_msg("Bhej doon?")], [prism("do")])
    assert agent.handle("Rahul ko photo bhejo", "hi-IN").confirm.args["other_spelling"] == "राहुल"
    assert "other_spelling" not in str(agent.sarvam.chat_calls[-1][0][-1]["content"])
    # Leaving it out is no reason to fail.
    assert "other_spelling" not in asked_to_send()[1].confirm.args


def test_dates_of_a_photo_go_to_the_phone_and_can_be_left_out():
    dates = {"taken_from": "2026-12-24", "taken_to": "2026-12-24"}
    call = tool_call("send_whatsapp_photo", {"contact_name": "Rahul", "photo_in_english": "any", **dates})
    agent = make([call, text_msg("कल वाली फ़ोटो भेज दूँ?")], [prism("do")])
    assert dates.items() <= agent.handle("Rahul ko kal wali photo bhejo", "hi-IN").confirm.args.items()
    asked = str(agent.sarvam.chat_calls[-1][0][-1]["content"])
    assert "2026-12-24" in asked and '"any"' not in asked
    r = make([tool_call("find_photo", {"photo_in_english": "temple"})], [prism("do")]).handle("mandir ki photo dikhao", "hi-IN")
    assert r.action.args == {"photo_in_english": "temple"}


def test_language_and_time_are_not_read_aloud():
    agent = make([text_msg("[en-IN, Fri 25 Dec 2026 18:59] I am *fine*.")])
    assert agent.handle("how are you", "en-IN").reply == "I am fine."


def test_an_old_failure_is_forgotten_also_after_a_yes():
    agent, asked = asked_to_send(replies=("Anumati chahiye.",))
    agent.confirm(asked.confirm.id, True, "hi-IN")
    agent.complete(asked.confirm.id, {"status": "error", "reason": "photos are not allowed yet"})
    assert "photos are not allowed yet" not in str(agent.turns)


def test_the_day_of_an_earlier_search_is_not_kept_for_a_new_photo():
    day = {"taken_from": "2026-12-23", "taken_to": "2026-12-23"}
    find = lambda what: tool_call("find_photo", {"photo_in_english": what, **day})
    for again, kept in ((0.1, {}), (0.9, day)):
        agent = make([find("any"), text_msg("Yeh lijiye."), find("temple")], [prism("do"), {"when": noul(0.1), "again": noul(again)}, prism("do")])
        first = agent.handle("parso ki photo dikhao", "hi-IN")
        assert day.items() <= first.action.args.items()
        agent.complete(first.action.id, {"status": "shown", "detail": "5 matching photos"})
        assert agent.handle("mandir wali photo dikhao", "hi-IN").action.args == {"photo_in_english": "temple", **kept}


def test_never_calls_a_link_safe():
    r = make([text_msg("हाँ, यह लिंक सुरक्षित है।")]).handle("ye link safe hai?", "hi-IN")
    assert "कन्फ़र्म नहीं" in r.reply


def test_saying_it_is_done_without_a_tool_makes_it_use_the_tool():
    alarm = tool_call("set_alarm", {"hour": 8, "minute": 0, "label": "x"})
    agent = make([text_msg("अलार्म लगा दिया।"), alarm], [reply_check(claims=0.9), prism("do")])
    r = agent.handle("8 baje ka alarm", "hi-IN")
    assert r.action.tool == "set_alarm" and agent.sarvam.chat_calls[1][1] == "required"


def test_the_phone_is_told_to_listen_even_without_a_question_mark():
    ask = text_msg("कृपया बताइए कि कितने बजे लगाना है।")
    assert make([ask], [reply_check(asks=0.9)]).handle("alarm laga do", "hi-IN").asks
    assert not make([text_msg("नमस्ते!")]).handle("namaste", "hi-IN").asks


def test_a_false_claim_is_never_spoken():
    agent = make([text_msg("अलार्म लगा दिया।"), text_msg("अलार्म लगा दिया।")], [reply_check(claims=0.9)])
    r = agent.handle("8 baje ka alarm", "hi-IN")
    assert r.action is None and "लगा दिया" not in r.reply and agent.turns == []


def test_out_of_credits_gives_a_message():
    r = make([SarvamError("no credits", 402)]).handle("text bada karo", "hi-IN")
    assert "उपलब्ध नहीं" in r.reply


def test_new_request_replaces_an_unfinished_one():
    agent = make([BIGGER, text_msg("नमस्ते")], [prism("do")])
    first = agent.handle("text bada karo", "hi-IN")
    agent.handle("namaste", "hi-IN")
    assert agent.complete(first.action.id, {"status": "done"}).reply == ""
    # An unanswered tool call must not stay in the history: the API would reject it.
    for turn in agent.turns:
        for m, after in zip(turn, [*turn[1:], {}]):
            assert "tool_calls" not in m or after.get("tool_call_id") == m["tool_calls"][0]["id"]


def test_history_is_trimmed():
    agent = make([text_msg(f"reply {i}") for i in range(10)])
    for i in range(10):
        agent.handle(f"msg {i}", "hi-IN")
    assert len(agent.turns) == 6


def test_voices():
    assert pick_voice("hi-IN", "bulbul:v4-flash") == ("bulbul:v4-flash", "sanchita_enhi_companion")
    for language in ("od-IN", "pa-IN", "ta-IN"):  # v4 has no woman's voice for these
        assert pick_voice(language, "bulbul:v4-flash") == ("bulbul:v3", "ishita")
    assert pick_voice("xx-YY", "bulbul:v4-flash")[1] == "sanchita_enhi_companion"


@pytest.mark.parametrize("name, sent_to", [*((m, "myself") for m in MYSELF), ("Meera", "Meera"), ("Mehta", "Mehta")])
def test_a_photo_for_oneself_goes_to_ones_own_chat(name, sent_to):
    call = tool_call("send_whatsapp_photo", {"contact_name": name, "other_spelling": "मी", "photo_in_english": "latest"})
    own = [{"self": noul(0.9)}] if sent_to == "myself" else []
    agent = make([call, text_msg("Shall I send it?")], [*own, prism("do")])
    r = agent.handle("send my latest photo to myself", "en-IN")
    assert r.confirm.args["contact_name"] == sent_to
    assert ("other_spelling" in r.confirm.args) == (sent_to != "myself")
    # The question is for the user, so it must not say "to myself".
    assert ("own WhatsApp chat" in str(agent.sarvam.chat_calls[-1][0][-1])) == (sent_to == "myself")


def test_what_they_said_decides_not_the_tool_that_was_picked():
    call = tool_call("explain_how", {"goal": "Turn on Wi-Fi", "app": "Settings"})
    assert make([call], [prism("do")]).handle("wifi on karo", "hi-IN").action.tool == "use_phone"


def test_prism_down_only_explains():
    r = make([BIGGER, tool_call("report", {"wants": "x", "places": []}), text_msg("Display me hai.")], [SarvamError("down", 503)]).handle("text bada karo", "hi-IN")
    assert (r.mode, r.action, r.reply) == ("teach", None, "Display me hai.")


def test_every_goal_can_be_built_from_valid_arguments():
    sample = {"hour": 6, "minute": 30, "level": "larger", "seconds": 300, "setting": "wifi", "direction": "on", "topic": "aadhaar"}
    for tool in TOOLS.values():
        if tool.goal:
            assert tool.goal(tool.validate({k: sample.get(k, "x") for k in tool.properties}))


def test_a_task_that_was_interrupted_is_remembered():
    first, second = (tool_call("use_phone", {"goal": f"Message {who}: hi", "app": "WhatsApp"}) for who in ("Reena", "Meena"))
    agent = make([first, second], [prism("do"), prism("do")])
    agent.handle("Reena ko hi likho", "hi-IN")
    assert agent.handle("nahi, Meena ko", "hi-IN").action.args["goal"] == "Message Meena: hi"
    seen = str(agent.sarvam.chat_calls[-1][0])
    assert "Reena ko hi likho" in seen and "not done" in seen


def test_a_photo_for_nobody_in_particular_is_asked_about():
    call = tool_call("send_whatsapp_photo", {"contact_name": "myself", "photo_in_english": "latest"})
    r = make([call, text_msg("Who should I send it to?")], [{"self": noul(0.1)}]).handle("send my latest photo on WhatsApp", "en-IN")
    assert (r.confirm, r.action, r.reply) == (None, None, "Who should I send it to?")


def test_without_prism_the_yes_or_no_question_still_comes_first():
    call = tool_call("send_whatsapp_photo", {"contact_name": "myself", "photo_in_english": "latest"})
    r = make([call, text_msg("Shall I send it to you?")], [SarvamError("down"), prism("do")]).handle("send it to me", "en-IN")
    assert r.confirm.args["contact_name"] == "myself"


@pytest.mark.parametrize("said, kept", [
    ("Clock is open now. What do you need with it?", "Clock is open now."),
    ("घड़ी खुल गई है। अब क्या करना है?", "घड़ी खुल गई है।"),
    ("Ready?", "Ready?"),
    ("Done! Your alarm is set.", "Done! Your alarm is set."),
])
def test_it_does_not_ask_what_is_next_after_a_task(said, kept):
    assert _no_last_question(said) == kept


# -- what is on the screen when they ask -----------------------------------------

class Judge(ScriptedSarvam):
    """Answers by question, because two of them are asked at the same time. `sure` holds what is not the usual."""

    def __init__(self, chats, **sure):
        super().__init__(chats)
        self.sure = sure

    def decide(self, state, questions):
        self.decide_calls.append((state, questions))
        usual = prism("do") | {"here": noul(0.5), "covers": noul(0.9), "more": noul(0.0), "page": NS(choice="other", probabilities={})} | reply_check()
        return {k: v for k, v in (usual | self.sure).items() if k in questions}

    def asked(self):
        return {k for _, q in self.decide_calls for k in q}


def task(text, app, goal="Do it", front="", again=(), **sure):
    """What a request becomes while `front` is open."""
    agent = Agent(Judge([tool_call("use_phone", {"goal": goal, "app": app}), *again], **sure))
    agent.front = front
    return agent.handle(text, "hi-IN").action.args, agent.sarvam


def test_the_model_knows_what_is_open():
    _, s = task("isko aage badhao", "this screen", front="YouTube")
    assert "open on the phone now: YouTube" in s.chat_calls[0][0][-1]["content"]
    _, s = task("isko aage badhao", "this screen")  # an older app does not say what is open
    assert "open on the phone now" not in s.chat_calls[0][0][-1]["content"]


def test_a_request_about_the_open_app_stays_on_its_page():
    assert task("pehla video chalao", "YouTube", front="YouTube")[0]["app"] == HERE
    assert task("back jao", "Phone", front="WhatsApp", here=noul(0.95))[0]["app"] == HERE


def test_a_request_for_another_app_leaves_the_open_one():
    assert task("Mummy ko message karo", "WhatsApp", front="YouTube", here=noul(0.1))[0]["app"] == "WhatsApp"
    assert task("Mummy ko call karo", "Phone", front="WhatsApp", here=noul(0.7))[0]["app"] == "Phone"  # not sure enough to overrule the model


def test_what_is_not_on_the_open_screen_is_started_elsewhere():
    battery = tool_call("use_phone", {"goal": "Check the battery", "app": "Settings: battery"})
    args, s = task("battery kitni bachi hai", "this screen", front="WhatsApp", again=[battery], here=noul(0.03))
    assert args["app"] == "Settings: battery" and "WhatsApp" in s.chat_calls[1][0][-1]["content"]
    assert task("isko band karo", "this screen", front="WhatsApp", again=[SarvamError("down", 503)], here=noul(0.03))[0]["app"] == HERE  # nothing better


def test_a_page_of_settings_is_opened_directly_from_anywhere():
    assert task("battery kholo", "Settings: battery", front="Settings")[0]["app"] == "Settings: battery"
    assert task("battery kholo", "battery", front="WhatsApp")[0]["app"] == "Settings: battery"
    assert task("alarm ki awaaz badlo", "Settings: alarm")[0]["app"] == "Settings"  # there is no such page


def test_the_page_of_settings_is_judged_from_the_request():
    args, _ = task("screen 5 minute tak on rahe", "Settings", page=NS(choice="display", probabilities={}))
    assert args["app"] == "Settings: display"
    assert task("fingerprint add karo", "Settings")[0]["app"] == "Settings"


def test_prism_is_asked_about_the_open_app_only_when_it_matters():
    assert "here" not in task("Papa ko call karo", "Phone")[1].asked()
    assert "here" not in task("dark mode on karo", "Settings: dark mode", front="Chrome")[1].asked()
    assert "here" in task("Papa ko call karo", "Phone", front="Chrome")[1].asked()


def test_opening_a_part_of_the_open_app_is_a_press_there():
    def opened(here, front="WhatsApp"):
        agent = Agent(Judge([tool_call("open_app", {"app_name": "Phone"})], here=noul(here)))
        agent.front = front
        action = agent.handle("calls kholo", "hi-IN").action
        return action.tool, action.args.get("app")
    assert opened(0.95) == ("use_phone", HERE)
    assert opened(0.1) == opened(0.95, front="") == ("open_app", None)


def test_a_tool_that_does_something_else_is_chosen_again():
    # "Forget the Wi-Fi at home" only turned the Wi-Fi off.
    wifi = tool_call("open_system_setting", {"setting": "wifi", "direction": "off"})
    forget = tool_call("use_phone", {"goal": "Forget the home Wi-Fi", "app": "Settings: wifi"})
    action = Agent(Judge([wifi, forget], covers=noul(0.05))).handle("ghar ka wifi bhool jao", "hi-IN").action
    assert (action.tool, action.args["app"]) == ("use_phone", "Settings: wifi")
    assert Agent(Judge([wifi], covers=noul(0.5))).handle("internet band karo", "hi-IN").action.tool == "open_system_setting"


def test_a_new_command_is_not_an_answer():
    asked = "क्या मैं “Calls” दबाऊँ?"
    agent = make([], [{"new": noul(0.9)}, {"new": noul(0.1)}])
    assert agent.wants_something_else("neeche scroll karo", asked)
    assert not agent.wants_something_else("Devanshu wali", asked)
    assert not agent.wants_something_else("haan", asked)  # one word never is, so nobody is asked


def test_it_does_not_ask_whether_to_do_what_was_asked_for():
    look = tool_call("use_phone", {"goal": "Find the phone model", "app": "Settings: about phone"})
    r = Agent(Judge([text_msg("Shall I open the settings?"), look], stalls=noul(0.9))).handle("mere phone ka model kya hai", "hi-IN")
    assert r.action.args["app"] == "Settings: about phone"


def test_a_wrong_tool_is_chosen_again():
    # "Open the stopwatch" became a timer of 0 seconds, and then "I can't open the clock".
    s = ScriptedSarvam([tool_call("set_timer", {"seconds": 0}), tool_call("use_phone", {"goal": "Open the stopwatch", "app": "Clock"})], [prism("do")])
    r = Agent(s).handle("clock me stopwatch kholo", "hi-IN")
    assert r.action.tool == "use_phone" and r.action.args["app"] == "Clock"


def test_a_missing_detail_is_asked_for():
    s = ScriptedSarvam([tool_call("set_timer", {}), text_msg("How long should it run?")])
    r = Agent(s).handle("start a timer", "en-IN")
    assert r.action is None and r.asks and r.reply == "How long should it run?"


def test_empty_endings_are_dropped():
    assert _no_last_question("लीजिए, 5 मिनट हो गया। बताइए और क्या करना है।") == "लीजिए, 5 मिनट हो गया।"
    assert _no_last_question("Done, it's on. Let me know what else you need.") == "Done, it's on."
    assert _no_last_question("मुझे वह नहीं मिला। क्या नाम कुछ और है?", questions=False).endswith("?")
