"""The agent's safety rules, tested without a network or credits."""

import json

import pytest

from karya.agent import Agent
from karya.sarvam import SarvamError
from karya.tools import TOOLS
from karya.voices import pick_voice
from tests.fakes import ScriptedSarvam, prism, text_msg, tool_call

SEND = tool_call("send_whatsapp_photo", {"contact_name": "Rahul", "photo": "latest"})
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
    agent = make([BIGGER, text_msg("Text bada kar diya.")], [prism("do")])
    r = agent.handle("text bada karo", "hi-IN")
    assert (r.action.tool, r.action.args, r.action.mode) == ("set_text_size", {"level": "larger"}, "do")
    assert r.reply == ""
    done = agent.complete(r.action.id, {"status": "done"})
    assert done.reply == "Text bada kar diya." and done.language == "hi-IN" and agent.pending is None


def test_reply_is_based_on_what_the_phone_reported():
    agent = make([BIGGER, text_msg("...")], [prism("do")])
    r = agent.handle("text bada karo", "hi-IN")
    agent.complete(r.action.id, {"status": "error", "reason": "no permission"})
    last = agent.sarvam.chat_calls[-1][0][-1]
    assert last["role"] == "tool" and json.loads(last["content"])["reason"] == "no permission"


def test_teach_becomes_a_guide():
    r = make([BIGGER], [prism("teach")]).handle("mujhe sikhao", "hi-IN")
    assert r.action.tool == "guide" and r.action.mode == "teach" and r.action.args["app"] == "Settings"


def test_teach_without_screen_access_explains_in_words():
    agent = make([BIGGER, text_msg("Settings kholiye...")], [prism("teach")])
    r = agent.handle("mujhe sikhao", "hi-IN", can_guide=False)
    assert r.action is None and r.reply == "Settings kholiye..."


def test_show_me_how_never_acts_for_the_user():
    call = tool_call("show_me_how", {"goal": "Turn on Wi-Fi", "app": "Settings"})
    r = make([call], [prism("do", risky=0.9)]).handle("wifi on karo", "hi-IN")
    assert r.action.tool == "guide" and r.action.mode == "teach"


def test_stop_refuses_and_gives_the_phone_nothing():
    agent = make([tool_call("open_app", {"app_name": "PhonePe"}), text_msg("...")], [prism("stop")])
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
    agent = make([tool_call("open_app", {"app_name": "Settings"}), text_msg("Kar doon?")], [prism("do", risky=0.8)])
    r = agent.handle("settings kholo", "hi-IN")
    assert r.confirm and r.action is None


def test_own_screens_skip_prism():
    r = make([tool_call("practice_upi", {})]).handle("UPI sikhna hai", "hi-IN")
    assert r.action.tool == "practice_upi" and r.action.mode == "do"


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
    r = make([call, text_msg("Ye nahi kar sakti.")]).handle("kuch karo", "hi-IN")
    assert r.action is None and r.confirm is None


def test_never_calls_a_link_safe():
    r = make([text_msg("हाँ, यह लिंक सुरक्षित है।")]).handle("ye link safe hai?", "hi-IN")
    assert "कन्फ़र्म नहीं" in r.reply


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
    sample = {"hour": 6, "minute": 30, "level": "larger"}
    for tool in TOOLS.values():
        if tool.lesson:
            goal, _ = tool.lesson(tool.validate({k: sample.get(k, "x") for k in tool.properties}))
            assert goal


def test_voices():
    assert pick_voice("hi-IN", "bulbul:v4-flash") == ("bulbul:v4-flash", "ishita_enhi_customer")
    assert pick_voice("od-IN", "bulbul:v4-flash") == ("bulbul:v3", "ishita")
    assert pick_voice("xx-YY", "bulbul:v4-flash")[1] == "ishita_enhi_customer"
