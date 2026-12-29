"""Exercise an entire form session including the Android wire format."""

import json

import pytest

from karya import forms, operate, router
from karya.agent import Agent, _form_goal
from tests.fakes import KeywordSarvam, ScriptedSarvam, noul, prism, text_msg
from tests.test_api import SID, client, say
from tests.test_operate import ok


def box(number, label, state="empty"):
    return {"id": number, "kind": "field", "label": f"{label}\n{state}"}


FIRST = box(1, "First name * — Your answer")
LAST = box(2, "Last name Required question — This is a required question")
SUBMIT = {"id": 7, "kind": "button", "label": "Submit"}
ADDRESS = {**box(0, "Web page"), "view_id_resource_name": "com.android.chrome:id/url_bar"}


def step(lines, *, field="", answer="", filled=(), skipped=(), down=False, history=None, model=None, details="none", said=""):
    return operate.next_move(
        model or KeywordSarvam(), _form_goal(details), "en-IN", "browser", "Form", lines, [], [], (down, False),
        said=said, structured=history, form=dict(field=field, answer=answer, filled=filled, skipped=skipped),
    )


def test_form_session_over_http(monkeypatch):
    records = []
    monkeypatch.setattr("karya.api.runlog.append_run", lambda path, sid, record, secrets: records.append(record))
    api = client()
    action = say(api, "Fill this form", language="en-IN", voice="false")["action"]
    assert action["args"]["form"] and action["args"]["app"] == "@here"

    def act(lines, form, down=True):
        r = api.post("/v1/act", json={"session": SID, "goal": action["args"]["goal"], "lines": [ADDRESS, *lines],
                                     "form": form, "can_scroll_down": down})
        assert r.status_code == 200, r.text
        data = r.json()
        assert not data["enter"] and data["item"] != 0
        return data

    ask = act([FIRST, LAST], {})
    assert ask["form_field"] == "First name" and ask["options"] == ["Explain", "Skip"]
    assert ask["say"] == "What should I enter for First name?"
    answer = api.post("/v1/answer", data={"session": SID, "question": ask["say"], "text": "Asha", "form_answer": True}).json()
    assert answer == {"heard": "Asha", "answer": "other"}
    typed = act([LAST, box(12, "First name *")], {"field": ask["form_field"], "answer": answer["heard"]})
    assert (typed["status"], typed["text"], typed["item"]) == ("type", "Asha", 12)
    after = [box(1, "First name *", "has text"), LAST, box(3, "Nickname (optional)")]
    progress = {"filled": ["First name"]}
    ask = act(after, progress)
    assert ask["form_field"] == "Last name"
    typed = act(after, {**progress, "field": ask["form_field"], "answer": "B O B Bob"})
    assert (typed["text"], typed["item"]) == ("Bob", 2)
    progress["filled"].append("Last name")
    assert act([box(3, "Nickname (optional)")], progress)["status"] == "scroll_down"
    end = [box(1, "City *"), SUBMIT]
    assert act(end, progress)["form_field"] == "City"
    assert act(end, {**progress, "field": "City", "answer": "Skip"})["status"] == "skip"
    review = act(end, {**progress, "skipped": ["City"]}, down=False)
    assert review["status"] == "review" and "Filled 2, skipped 1" in review["detail"]
    result = api.post("/v1/result", json={"session": SID, "action_id": action["id"], "status": "done", "detail": review["detail"]}).json()
    assert result["reply"] == review["detail"]
    assert records and not any(value in json.dumps(records) for value in ("Asha", "Bob", "First name"))


def test_only_reuse_answers_actually_provided():
    details = "First name: Asha, Last name: Bob"
    assert step([FIRST], details=details, said="Fill this form, my first name is Asha.").text == "Asha"
    assert step([LAST], details=details, said="Fill this form, my first name is Asha.").status == "ask"
    assert step([box(4, "Last name")], details=details, said="Last name Bob").text == "Bob"
    assert step([box(4, "Last name")]).status == "stop"
    assert step([LAST], field="Last name", answer="My last name is Bob").text == "Bob"


def test_explanation_returns_to_the_same_question_and_does_not_type():
    model = ScriptedSarvam([text_msg("It means your family name.")], [{"strange": noul(0.0)}])
    move = step([LAST], field="Last name", answer="What does this mean?", model=model)
    assert move.status == "ask" and move.form_field == "Last name" and move.text == ""
    assert move.say == "It means your family name. What should I enter for Last name?"


def test_foreign_script_in_an_explanation_is_corrected_before_asking_again():
    model = ScriptedSarvam([text_msg("இது உங்கள் முதல் பெயரைக் குறிக்கிறது."), text_msg("यह आपका पहला नाम है।")])
    assert forms._explain(model, "hi-IN", "First name", "समझाएँ") == "यह आपका पहला नाम है।"


def test_correcting_a_previous_answer_needs_confirmation():
    move = step([box(3, "First name *", "has text"), LAST], filled=["First name"], field="Last name", answer="Change first name to Asha")
    assert (move.status, move.item, move.text, move.confirm) == ("type", 3, "Asha", True)
    assert "Asha" in move.say and "First name" in move.say


@pytest.mark.parametrize("lines,kwargs", [
    ([LAST, box(3, "Last name *")], {}),
    ([FIRST, box(1, "City *")], {}),
    ([LAST], {"field": "First name", "answer": "Asha"}),
    ([box(1, "Last name *", "has text")], {"field": "Last name", "answer": "Bob"}),
    ([LAST], {"filled": ["Last name"]}),
    ([LAST], {"field": "Last name", "answer": "Stop."}),
    ([LAST], {"field": "Last name", "answer": "Open WhatsApp"}),
    ([LAST], {"field": "Last name", "answer": "WhatsApp kholo"}),
    ([LAST], {"field": "Last name", "answer": "Submit"}),
    ([box(3, "Password *")], {}),
    ([box(3, "OTP *")], {}),
    ([ADDRESS, SUBMIT], {}),
    ([LAST], {"history": [{"action": "type", "outcome": "failed"}]}),
    ([LAST], {"history": [{"action": "scroll_down", "outcome": "unchanged"}]}),
])
def test_unsafe_or_stale_steps_stop(lines, kwargs):
    assert step(lines, **kwargs).status == "stop"


def test_prism_still_blocks_question_and_edit():
    assert step([LAST], model=ScriptedSarvam([], [{"strange": noul(1)}])).status == "stop"
    assert step([LAST], field="Last name", answer="Bob", model=ScriptedSarvam([], [ok(guesses=1)])).status == "stop"
    refusal = Agent(ScriptedSarvam([text_msg("No.")], [prism("stop"), prism("stop")])).handle("Fill this form", "en-IN")
    assert refusal.action is None


@pytest.mark.parametrize("goal", [
    "Write Bob as the last name.", "Write B O B Bob in the Last name field on this form. Do not submit.",
    "Last name में B O B Bob लिखिए", "last name me Bob likho",
])
def test_exact_target_ignores_headings_other_fields_and_address_bar(goal):
    lines = [ADDRESS, {"kind": "text", "id": -1, "label": "Last name"}, FIRST, LAST, SUBMIT]
    model = ScriptedSarvam([], [ok()])
    move = operate.next_move(model, goal, "en-IN", "browser", "Form", lines, [], [], (False, False), said=goal)
    assert (move.status, move.text, move.item, move.enter) == ("type", "Bob", 2, False)
    assert not model.chat_calls


def test_quick_actions_are_narrow():
    assert router.shortcut("WhatsApp kholo") == ("open_app", {"app_name": "WhatsApp"})
    assert router.shortcut("कैमरा खोलो।") == ("open_app", {"app_name": "Camera"})
    assert router.shortcut("5 मिनट का टाइमर लगाओ") == ("set_timer", {"seconds": 300})
    assert router.shortcut("5 minute ka timer lagao") == ("set_timer", {"seconds": 300})
    for task in ("How do I fill this form?", "WhatsApp kaise kholo", "फॉर्म भरें और भेजें", "0 minute ka timer lagao"):
        assert router.shortcut(task) is None


def test_every_floating_shortcut_has_a_matching_route():
    from xml.etree import ElementTree
    from karya.config import REPO_ROOT

    for path in (REPO_ROOT / "android/app/src/main/res").glob("values*/strings.xml"):
        for item in ElementTree.parse(path).iter("string"):
            name = item.get("name")
            if name in {"quick_fill", "quick_explain"}:
                expected = "fill_form" if name == "quick_fill" else "read_screen"
                assert router.shortcut(item.text)[0] == expected, path


def test_single_field_shortcut_keeps_the_exact_user_request_and_does_not_chat_again():
    api = client()
    request = "Last name की जगह पर B O B Bob लिखिए"
    action = say(api, request, voice="false")["action"]
    assert action["args"] == {"goal": request, "app": "@here"}
    move = api.post("/v1/act", json={"session": SID, "goal": request, "lines": [ADDRESS, FIRST, LAST]}).json()
    assert (move["item"], move["text"], move["enter"]) == (2, "Bob", False)
    result = api.post("/v1/result", json={"session": SID, "action_id": action["id"], "status": "done", "detail": "Entered Bob in Last name."}).json()
    assert result["reply"] == "Last name भर दिया।"
    assert not forms.direct_entry("Teach me how to write Bob in Last name")
    assert not forms.direct_entry("Don't write Bob in the Last name field")
    assert not forms.direct_entry("Write Bob in Last name and submit")


def test_unverified_single_edit_cannot_be_repeated_or_change_fields():
    goal = "Write Bob in Last name"
    assert forms.single(goal, goal, [LAST], [{"action": "type", "outcome": "failed"}], True).status == "stop"
    assert forms.single(goal, "Write Bob in First name", [LAST], [], False).status == "stop"
    assert forms.single(goal, goal, [FIRST], [], True).status == "scroll_down"
    assert forms.single(goal, goal, [FIRST], [], False).status == "stop"


def test_label_joined_with_the_grey_hint_is_still_a_required_box():
    """Chrome writes the label and the placeholder of a box in one line."""
    found = forms.boxes([box(1, "First name * Your answer"), box(2, "Notes Your answer")])
    assert [(b.name, b.required) for b in found] == [("First name", True), ("Notes Your answer", False)]
    assert step([box(1, "First name * Your answer"), SUBMIT]).form_field == "First name"


@pytest.mark.parametrize("words", ["Help me fill this form.", "Can you help me fill in the form?", "Please fill out this form",
                                   "यह फ़ॉर्म भरने में मदद करो", "ये फॉर्म भरने में मेरी मदद कीजिए।"])
def test_asking_for_help_with_a_form_opens_it(words):
    assert router.shortcut(words) == ("fill_form", {"details": "none"})


@pytest.mark.parametrize("words", ["How do I fill this form?", "Help me fill this form and submit it", "Don't fill this form"])
def test_other_words_about_a_form_go_to_the_model(words):
    assert router.shortcut(words) is None


def test_asking_for_help_with_a_form_is_not_taken_as_a_question():
    """Prism read "मदद करो" as a wish for an explanation."""
    agent = Agent(ScriptedSarvam([], [prism("teach"), prism("teach")]))
    result = agent.handle("यह फ़ॉर्म भरने में मदद करो", "hi-IN")
    assert (result.mode, result.action.tool, result.action.args["form"]) == ("do", "use_phone", True)
