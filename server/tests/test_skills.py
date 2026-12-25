"""Teach mode, the message check and photo search."""

import pytest

from karya import guide, photos, safety
from karya.phrases import PHRASES
from karya.sarvam import SarvamError
from karya.voices import SUPPORTED_LANGUAGES
from tests.fakes import ScriptedSarvam, choice, noul, text_msg

SCREEN = [{"id": 4, "label": "Display", "kind": "item"}, {"id": 9, "label": "Font size", "kind": "slider"}]


def step(pick, p=0.9, done=0.0, taken=("Settings",), can_scroll=True):
    s = ScriptedSarvam(decisions=[{"next": choice(pick, p), "done": noul(done)}])
    return guide.next_step(s, "bigger text", "", "hi-IN", "Settings", SCREEN, list(taken), can_scroll)


def test_guide_points_at_a_real_element():
    r = step("e4")
    assert (r.status, r.element, r.say) == ("step", 4, "अब Display दबाइए।")
    assert step("e9").say == PHRASES["slide"]["hi-IN"]


def test_guide_does_not_guess():
    assert step("e4", p=0.3).status == "lost"
    assert step("none").status == "lost"
    assert step("e77").status == "lost"


def test_guide_scrolls_and_finishes():
    assert step("scroll").status == "scroll"
    assert step("e4", done=0.95).status == "done"
    assert step("e4", done=0.95, taken=()).status == "step", "cannot be done before the first step"


def test_guide_tells_a_slider_icon_from_the_row_with_the_same_name():
    s = ScriptedSarvam(decisions=[{"next": choice("e2"), "done": noul(0.0)}])
    screen = [{"id": 1, "label": "Ringtone", "kind": "slider icon"}, {"id": 2, "label": "Ringtone\nMarimba", "kind": "item"}]
    assert guide.next_step(s, "Change the ringtone", "", "hi-IN", "Settings", screen, [], True, "Sound").element == 2
    assert s.decide_calls[0][0]["current_screen_title"] == "Sound"
    options = s.decide_calls[0][1]["next"]["criteria"]
    assert options["e1"] == "mute button of the Ringtone volume slider" and options["e2"].startswith("item: Ringtone")


def test_guide_works_without_a_plan():
    assert guide.make_plan(ScriptedSarvam([SarvamError("down", 503)]), "x", "Settings") == ""


def test_every_phrase_covers_every_language():
    assert all(set(row) == SUPPORTED_LANGUAGES for row in PHRASES.values())


def check(text, scam=0.0, **signals):
    answers = {k: noul(signals.get(k, 0.0)) for k in safety.SIGNALS} | {"scam": noul(scam)}
    return safety.check_message(ScriptedSarvam(decisions=[answers]), text, "hi-IN")


def test_scam_is_danger_with_reasons():
    v = check("Your account will be blocked, share OTP", scam=0.97, asks_secret=0.95, threat=0.9)
    assert v.verdict == "danger" and v.reasons == ["asks_secret", "threat"] and v.say.startswith("ख़तरा है")


def test_ordinary_message_is_unconfirmed_never_safe():
    v = check("kal milte hain")
    assert v.verdict == "unconfirmed" and "सुरक्षित" not in v.say


@pytest.mark.parametrize(
    "text, reason",
    [
        ("KYC: http://sbi-kyc-update.xyz/login", "link_lookalike"),
        ("open http://192.168.4.7/pay", "link_disguised"),
        ("http://sbi.co.in@evil.top/x", "link_disguised"),
        ("install https://files.example.com/bank.apk", "link_apk"),
        ("see bit.ly/3xYz", "link_hidden"),
    ],
)
def test_link_facts(text, reason):
    assert reason in safety.link_reasons(text)


@pytest.mark.parametrize("text", ["https://www.onlinesbi.sbi/", "https://netbanking.hdfcbank.com/a", "https://paytm.com/x", "milte hain 5.30 baje"])
def test_real_sites_are_not_called_lookalikes(text):
    assert safety.link_reasons(text) == []


def test_bad_link_is_danger_even_when_prism_is_down():
    s = ScriptedSarvam(decisions=[SarvamError("down", 503)])
    assert safety.check_message(s, "http://sbi-kyc.xyz", "hi-IN").verdict == "danger"
    with pytest.raises(SarvamError):
        safety.check_message(ScriptedSarvam(decisions=[SarvamError("down", 503)]), "hello", "hi-IN")


def test_photo_captions_must_match_one_to_one():
    assert photos.describe(ScriptedSarvam(['```json\n["a", "b"]\n```']), [b"1", b"2"]) == ["a", "b"]
    for bad in ('["only one"]', "sorry", '["a", "b"'):
        with pytest.raises(SarvamError):
            photos.describe(ScriptedSarvam([bad]), [b"1", b"2"])


def test_photo_search_ranks_and_filters():
    s = ScriptedSarvam(decisions=[{"p0": noul(0.6), "p1": noul(0.1), "p2": noul(0.9)}])
    items = [{"id": i, "caption": i, "taken": ""} for i in "abc"]
    assert photos.search(s, "temple", items, "") == ["c", "a"]
    assert photos.search(s, "temple", [], "") == []
