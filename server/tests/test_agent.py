"""The agent's safety rules, tested without a network or credits."""

import json
from types import SimpleNamespace as NS

import pytest

from karya.agent import Agent
from karya.sarvam import SarvamError
from karya.tools import TOOLS
from karya.voices import pick_voice, typed_language
from tests.fakes import noul, ScriptedSarvam, prism, reply_check, text_msg, tool_call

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


def test_teach_becomes_a_guide():
    r = make([BIGGER], [prism("teach")]).handle("mujhe sikhao", "hi-IN")
    assert r.action.tool == "guide" and r.action.mode == "teach" and r.action.args["app"] == "Settings"


@pytest.mark.parametrize("first, second, mode", [(0.4, 0.9, "teach"), (0.7, 0.4, "do")])
def test_a_close_call_is_judged_again_on_the_users_words_alone(first, second, mode):
    def answer(teach):
        return NS(choice="teach" if teach > 0.5 else "do", probabilities={"teach": teach, "do": 1 - teach})

    s = ScriptedSarvam([tool_call("set_alarm", {"hour": 6, "minute": 0, "label": "KaryaAI"})], [{"mode": answer(first), "risky": noul(0.0)}, {"mode": answer(second)}])
    assert Agent(s).handle("6 baje ka alarm", "hi-IN").mode == mode


def test_a_fair_chance_of_a_payment_is_enough_to_stop():
    close = prism("do")
    close["mode"].probabilities["stop"] = 0.3
    r = make([tool_call("use_phone", {"goal": "Recharge", "app": "Paytm"}), text_msg("No.")], [close]).handle("recharge kar do", "hi-IN")
    assert r.action is None


def test_teach_without_screen_access_explains_in_words():
    meaning = tool_call("report", {"wants": "Make the text bigger", "places": ["Display > Font size"]})
    agent = make([BIGGER, meaning, text_msg("Settings kholiye...")], [prism("teach")])
    r = agent.handle("mujhe sikhao", "hi-IN", can_guide=False)
    assert r.action is None and r.reply == "Settings kholiye..."
    assert "Display > Font size" in str(agent.sarvam.chat_calls[-1][0])


def test_a_finished_lesson_is_not_described_by_the_model():
    agent = make([tool_call("show_me_how", {"goal": "Keep the screen on", "app": "Settings"})], [prism("teach")])
    r = agent.handle("how to off my screen timer", "en-IN")
    agent.lesson_end = "Well done!"
    assert agent.complete(r.action.id, {"status": "done"}).reply == "Well done!"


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


def test_menus_described_in_words_become_a_lesson_on_the_screen():
    lesson = tool_call("show_me_how", {"goal": "Turn off eye comfort", "app": "Settings"})
    said = text_msg("Settings में जाकर Display खोलिए।")
    r = make([said, lesson], [reply_check(steps=0.9), prism("teach")]).handle("eye comfort kaise band kare", "hi-IN")
    assert r.action.tool == "guide" and r.mode == "teach"
    # Without screen access there is nothing to show, so the words have to do. The same if the model still finds no lesson.
    assert make([said], [reply_check(steps=0.9)]).handle("eye comfort kaise band kare", "hi-IN", can_guide=False).reply == said.content
    assert make([said, text_msg("")], [reply_check(steps=0.9)]).handle("eye comfort kaise band kare", "hi-IN").reply == said.content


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
    assert make([call], [prism("teach")]).handle("sikhao", "hi-IN").action.tool == "guide"
    assert make([call, text_msg("no")], [prism("stop")]).handle("pay", "hi-IN").action is None


def test_open_and_do_something_is_a_whole_task():
    a = make([tool_call("open_app", {"app_name": "Camera"})], [{"more": noul(0.9)}, prism("do")])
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


def test_show_me_how_never_acts_for_the_user():
    call = tool_call("show_me_how", {"goal": "Turn on Wi-Fi", "app": "Settings"})
    r = make([call], [prism("do", risky=0.9)]).handle("wifi on karo", "hi-IN")
    assert r.action.tool == "guide" and r.action.mode == "teach"


def test_stop_refuses_and_gives_the_phone_nothing():
    agent = make([tool_call("open_app", {"app_name": "PhonePe"})], [{"more": noul(0.0)}, prism("stop")])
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


def test_prism_down_falls_back_to_teaching():
    r = make([BIGGER], [SarvamError("down", 503)]).handle("text bada karo", "hi-IN")
    assert r.mode == "teach" and r.action.tool == "guide"


def test_risky_action_needs_a_yes_even_if_it_is_not_a_send():
    agent = make([tool_call("open_app", {"app_name": "Settings"}), text_msg("Kar doon?")], [{"more": noul(0.0)}, prism("do", risky=0.8)])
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
    assert all("tool_calls" not in m for t in agent.turns for m in t)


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
    assert all("tool_calls" not in m for t in agent.turns for m in t)


def test_history_is_trimmed():
    agent = make([text_msg(f"reply {i}") for i in range(10)])
    for i in range(10):
        agent.handle(f"msg {i}", "hi-IN")
    assert len(agent.turns) == 6


def test_every_lesson_can_be_built_from_valid_arguments():
    sample = {"hour": 6, "minute": 30, "level": "larger", "seconds": 300, "setting": "wifi", "direction": "on", "topic": "aadhaar"}
    for tool in TOOLS.values():
        if tool.lesson:
            goal, _ = tool.lesson(tool.validate({k: sample.get(k, "x") for k in tool.properties}))
            assert goal


def test_voices():
    assert pick_voice("hi-IN", "bulbul:v4-flash") == ("bulbul:v4-flash", "ishita_enhi_customer")
    assert pick_voice("od-IN", "bulbul:v4-flash") == ("bulbul:v3", "ishita")
    assert pick_voice("xx-YY", "bulbul:v4-flash")[1] == "ishita_enhi_customer"


def test_explicit_mode_overrides_model_mode_but_not_safety():
    call = tool_call("use_phone", {"goal": "Turn on dark mode", "app": "Settings"})
    assert make([call], [prism("do")]).handle("dark mode", "en-IN", requested_mode="teach").action.tool == "guide"
    assert make([call], [prism("teach")]).handle("dark mode", "en-IN", requested_mode="do").action.tool == "use_phone"
    blocked = make([call, text_msg("No.")], [prism("stop")]).handle("pay", "en-IN", requested_mode="do")
    assert blocked.action is None


def test_explicit_do_cannot_override_failed_safety_check():
    call = tool_call("use_phone", {"goal": "Turn on dark mode", "app": "Settings"})
    result = make([call], [SarvamError("unavailable")]).handle("dark mode", "en-IN", requested_mode="do")
    assert result.action.tool == "guide"


def test_show_me_how_tool_can_be_used_in_explicit_do_mode():
    call = tool_call("show_me_how", {"goal": "Change notification sound", "app": "Settings"})
    result = make([call], [prism("teach")]).handle("change notification sound", "en-IN", requested_mode="do")
    assert result.action.tool == "use_phone"
