"""Teach mode, the message check and photo search."""

import pytest

from karya import guide, photos, safety
from karya.phrases import PHRASES
from karya.sarvam import SarvamError
from karya.voices import SUPPORTED_LANGUAGES
from tests.fakes import ScriptedSarvam, choice, noul, text_msg, tool_call

SCREEN = [
    {"id": 0, "label": "Navigate up", "kind": "button"},
    {"id": 4, "label": "Display", "kind": "item"},
    {"id": 9, "label": "Font size", "kind": "slider"},
]
OK = {"fits": noul(0.9), "secret": noul(0.0)}


def lesson(*calls, checks=(), screen=SCREEN, scroll=(True, False), known=None, language="hi-IN", title="Settings", taken=("opened Settings",)):
    s = ScriptedSarvam(calls, checks)
    known = known or guide.Lesson("Make the text bigger", "text bada kaise kare")
    return guide.next_step(s, known, language, "com.android.settings", screen, list(taken), scroll, title), s


def show(item, **more):
    return tool_call("show_item", {"item": item, **more})


def test_guide_points_at_a_real_element():
    r, _ = lesson(show(4), checks=[OK])
    assert (r.status, r.element, r.say) == ("step", 4, "अब Display दबाइए।")
    assert lesson(show(9), checks=[OK])[0].say == PHRASES["slide"]["hi-IN"]


def test_guide_never_marks_something_that_is_not_there():
    r, s = lesson(show(77), show(4), checks=[OK])
    assert r.element == 4 and "no item with that number" in s.chat_calls[1][0][-1]["content"]


def test_guide_does_not_guess():
    unsure = {"next": choice("e4", 0.3)}
    assert lesson(show(77), show(77), show(77), checks=[unsure])[0].status == "lost"
    sure = {"next": choice("e4", 0.9)}
    assert lesson(show(77), show(77), show(77), checks=[sure, OK])[0].element == 4


def test_guide_when_stuck_scrolls_back_to_something_it_saw_before():
    known = guide.Lesson("Bring the back button back")
    lesson(tool_call("scroll", {"direction": "down"}), known=known)
    below = [{"id": 1, "label": "About device", "kind": "item"}]
    r, s = lesson(show(77), show(77), show(77), checks=[{"next": choice("a1", 0.9)}], known=known, screen=below, scroll=(False, True))
    assert r.status == "scroll_up" and s.decide_calls[0][1]["next"]["criteria"]["a1"] == "Display (scrolled away)"


def test_guide_gives_up_only_when_both_models_fail_to_see_a_way():
    r, _ = lesson(show(77), show(77), show(77), checks=[SarvamError("down", 503)])
    assert r.status == "lost" and r.say == PHRASES["lost"]["hi-IN"]


def test_guide_thinks_again_about_a_doubtful_step():
    doubt = {"fits": noul(0.05), "secret": noul(0.0)}
    assert lesson(show(9), show(4), checks=[doubt, OK])[0].element == 4
    assert lesson(show(9), show(9), checks=[doubt, doubt])[0].element == 9, "opening the wrong page can be undone"


def test_guide_never_leads_to_a_payment_or_a_secret():
    pay = [{"id": 1, "label": "Pay now", "kind": "button"}]
    r, _ = lesson(show(1), screen=pay)
    assert (r.status, r.element, r.say) == ("stop", None, "") and r.detail
    r, _ = lesson(show(4), checks=[{"fits": noul(0.9), "secret": noul(0.9)}])
    assert (r.status, r.element) == ("stop", None)


def test_guide_scrolls_both_ways_but_not_past_the_end():
    down, up = (tool_call("scroll", {"direction": d}) for d in ("down", "up"))
    r, _ = lesson(down)
    assert (r.status, r.say) == ("scroll", ""), "the phone scrolls, so there is nothing to tell the user"
    assert lesson(down, up, scroll=(False, True))[0].status == "scroll_up"


def test_guide_stops_scrolling_when_nothing_new_appears():
    known, down = guide.Lesson("Keep the screen on"), tool_call("scroll", {"direction": "down"})
    assert lesson(down, known=known)[0].status == "scroll"
    r, s = lesson(down, show(4), checks=[OK], known=known)
    assert r.element == 4 and "More below: no" in s.chat_calls[0][0][1]["content"]


def test_guide_can_send_them_back_and_marks_the_arrow():
    r, _ = lesson(tool_call("go_back", {}))
    assert (r.status, r.element, r.say) == ("back", 0, PHRASES["back"]["hi-IN"])
    assert lesson(tool_call("go_back", {}), screen=SCREEN[1:])[0].element is None


def test_guide_does_not_open_the_same_wrong_page_twice():
    known = guide.Lesson("Show the battery percentage")
    assert lesson(show(4), checks=[OK], known=known)[0].element == 4
    inside = [{"id": 0, "label": "Back", "kind": "button"}, {"id": 1, "label": "Brightness", "kind": "slider"}]
    assert lesson(tool_call("go_back", {}), known=known, screen=inside, title="Display")[0].status == "back"
    r, s = lesson(show(4), show(9), checks=[OK], known=known)
    assert r.element == 9
    first = s.chat_calls[0][0][1]["content"]
    assert "Display: Back, Brightness" in first and "NOT IN THERE: Display" in first


def test_guide_does_not_send_them_around_for_ever():
    r, s = lesson(known=guide.Lesson("Charging light", dead=[("Settings", f"Page {i}") for i in range(guide.TOO_MANY_DEAD_ENDS)]))
    assert r.status == "stop" and "Page 1" in r.detail and not s.chat_calls


def test_guide_leaves_the_choice_to_the_user():
    tones = [{"id": i, "label": n, "kind": "item"} for i, n in enumerate(("Marimba", "Flute", "Drip"))]
    every, two = (tool_call("let_them_choose", {"items": ids}) for ids in ([0, 1, 2], [0, 1]))
    r, _ = lesson(every, checks=[{"any": noul(0.9)}], screen=tones, language="en-IN")
    assert (r.status, r.element, r.say) == ("either", None, "Tap the one you want.")
    r, _ = lesson(two, checks=[{"any": noul(0.9)}], screen=tones, language="en-IN")
    assert r.say == "Tap Marimba or Flute, whichever you want."
    menus = tool_call("let_them_choose", {"items": [4, 9]})
    r, _ = lesson(menus, show(4), checks=[{"any": noul(0.1)}, OK])
    assert r.element == 4, "a choice of menus is not a choice of settings"


def test_guide_says_when_the_phone_does_not_offer_exactly_that():
    times = [{"id": 1, "label": "30 minutes", "kind": "item"}]
    r, _ = lesson(show(1, note="There is no Never here."), checks=[OK], screen=times, language="en-IN")
    assert r.say == "There is no Never here. Now tap 30 minutes."
    assert lesson(show(1, note="This phone"), checks=[OK], screen=times, language="en-IN")[0].say == "Now tap 30 minutes."
    r, _ = lesson(tool_call("not_possible", {"reason": "There is no such setting."}))
    assert (r.status, r.detail) == ("stop", "There is no such setting.")


def test_guide_says_what_to_type_in_a_search_box():
    box = [{"id": 1, "label": "Search settings", "kind": "field"}]
    assert lesson(show(1, words="font size"), checks=[OK], screen=box, language="en-IN")[0].say == "Now type here: “font size”"


def test_guide_finishes_only_when_it_is_really_so():
    finished = tool_call("finished", {"result": "The text is bigger."})
    r, _ = lesson(finished, checks=[{"finished": noul(0.9)}])
    assert r.status == "done" and r.say == PHRASES["done"]["hi-IN"] and "did it themselves" in r.detail
    assert lesson(finished, show(4), checks=[{"finished": noul(0.1)}, OK])[0].status == "step"
    already = tool_call("finished", {"result": "Eye comfort is off.", "already": True})
    r, _ = lesson(already, checks=[{"finished": noul(0.9)}])
    assert r.say == PHRASES["already"]["hi-IN"] and "nothing had to be changed" in r.detail


def options(chosen, *more):
    return [{"id": i, "label": n, "kind": "option", "on": n == chosen} for i, n in enumerate(("1 minute", "30 minutes"))] + list(more)


def test_guide_ends_as_soon_as_the_option_is_chosen():
    known = guide.Lesson("Keep the screen on")
    lesson(show(1, note="There is no Never."), checks=[OK], known=known, screen=options("1 minute"), language="en-IN")
    r, s = lesson(known=known, screen=options("30 minutes"), taken=["tapped 30 minutes"], language="en-IN")
    assert r.status == "done" and "30 minutes is selected now" in r.detail and r.say == "Well done! That's finished. There is no Never."
    assert not s.chat_calls


def plain(*names):
    """A phone that does not say which option is selected."""
    return [{"id": i, "label": n, "kind": "item"} for i, n in enumerate(names)]


def test_guide_ends_after_a_choice_on_a_phone_that_does_not_report_it():
    for after, title in ((plain("1 minute", "30 minutes"), "Auto screen off"), (plain("Auto screen off", "Brightness"), "Display")):
        known = guide.Lesson("Keep the screen on")
        lesson(show(0), checks=[OK], known=known, screen=plain("Auto screen off", "Brightness"), title="Display")
        lesson(show(1), checks=[OK], known=known, screen=plain("1 minute", "30 minutes"), title="Auto screen off", taken=["tapped Auto screen off"])
        r, s = lesson(checks=[{"tap": choice("value", 0.9)}], known=known, screen=after, title=title, taken=["tapped 30 minutes"])
        assert r.status == "done" and "they tapped 30 minutes" in r.detail and not s.chat_calls


def test_guide_never_asks_for_the_same_tap_twice():
    known, page = guide.Lesson("Bring the back button back"), plain("Gestures", "Buttons")
    lesson(show(1), checks=[OK], known=known, screen=page)
    finished = tool_call("finished", {"result": "Buttons are chosen."})
    r, s = lesson(show(1), finished, checks=[{"tap": choice("menu", 0.9)}], known=known, screen=page, taken=["tapped Buttons"])
    assert r.status == "done" and "opened no new page" in s.chat_calls[0][0][1]["content"]


def test_guide_goes_on_when_the_tap_opened_a_page():
    known = guide.Lesson("Keep the screen on")
    lesson(show(0), checks=[OK], known=known, screen=plain("Display"))
    assert lesson(show(1), checks=[OK], known=known, screen=plain("Brightness", "Screen timeout"), title="Display", taken=["tapped Display"])[0].element == 1


def test_guide_ends_when_they_picked_one_themselves():
    known, pick = guide.Lesson("Keep the screen on"), tool_call("let_them_choose", {"items": [0, 1]})
    lesson(pick, checks=[{"any": noul(0.9)}], known=known, screen=options("30 minutes"))
    assert lesson(known=known, screen=options("1 minute"), taken=["tapped 1 minute"])[0].status == "done"


def test_guide_does_not_forget_the_save_button():
    known, save = guide.Lesson("Keep the screen on"), {"id": 7, "label": "Save", "kind": "button"}
    lesson(show(1), checks=[OK], known=known, screen=options("1 minute", save))
    assert lesson(show(7), checks=[OK], known=known, screen=options("30 minutes", save), taken=["tapped 30 minutes"])[0].element == 7


def test_guide_never_marks_an_option_that_is_already_chosen():
    finished = tool_call("finished", {"result": "It is 30 minutes.", "already": True})
    r, s = lesson(show(1), finished, checks=[{"finished": noul(0.9)}], screen=options("30 minutes"))
    assert r.status == "done" and "[1] option: 30 minutes (selected now)" in s.chat_calls[0][0][1]["content"]


def test_guide_never_has_them_undo_what_they_just_did():
    def switch(on):
        return [{"id": 1, "label": "Touch sounds", "kind": "switch", "on": on}]

    known, finished = guide.Lesson("Stop the touch sounds"), tool_call("finished", {"result": "They are off.", "already": True})
    lesson(show(1), checks=[OK], known=known, screen=switch(True))
    r, s = lesson(show(1), finished, checks=[{"finished": noul(0.2)}], known=known, screen=switch(False), taken=["tapped Touch sounds"])
    assert r.status == "done" and "did it themselves" in r.detail
    assert "do not have them change it back" in s.chat_calls[1][0][-1]["content"]


def test_guide_ends_when_the_switch_did_what_they_wanted():
    known, touch = guide.Lesson("Stop the touch sounds"), {"id": 1, "label": "Touch sounds", "kind": "switch"}
    lesson(show(1), checks=[OK], known=known, screen=[{**touch, "on": True}])
    r, s = lesson(checks=[{"finished": noul(0.9)}], known=known, screen=[{**touch, "on": False}], taken=["tapped Touch sounds"])
    assert r.status == "done" and "Touch sounds is off now" in r.detail and not s.chat_calls


def test_guide_still_works_without_prism():
    assert lesson(show(4), checks=[SarvamError("down", 503)])[0].element == 4


def test_guide_decides_from_its_own_thoughts_when_it_runs_out_of_room():
    empty = text_msg("")
    empty.reasoning_content = "The text size is under Display."
    r, s = lesson(empty, show(4), checks=[OK])
    assert r.element == 4 and "under Display" in s.chat_calls[1][0][-1]["content"]


def test_guide_works_out_what_they_mean_first():
    s = ScriptedSarvam([tool_call("report", {"wants": "Keep the screen on longer", "places": ["Display > Screen timeout"]})])
    known = guide.start(s, "screen timer off", "screen timer kaise off kare")
    assert known.wants == "Keep the screen on longer"
    _, s = lesson(show(4), checks=[OK], known=known)
    asked = s.chat_calls[0][0][1]["content"]
    assert "screen timer kaise off kare" in asked and "Keep the screen on longer" in asked and "this phone may differ" in asked
    assert guide.start(ScriptedSarvam([SarvamError("down", 503)]), "x").places == []


def test_guide_tells_a_slider_icon_from_the_row_with_the_same_name():
    screen = [{"id": 1, "label": "Ringtone", "kind": "slider icon"}, {"id": 2, "label": "Ringtone\nMarimba", "kind": "item"}]
    r, s = lesson(show(2), checks=[OK], screen=screen, title="Sound")
    asked = s.chat_calls[0][0][1]["content"]
    assert r.element == 2 and "[1] mute button of the volume slider: Ringtone" in asked and "Screen title: Sound" in asked


def test_every_phrase_covers_every_language():
    assert all(set(row) == SUPPORTED_LANGUAGES for row in PHRASES.values())


def check(text, scam=0.0, **signals):
    answers = {k: noul(signals.get(k, 0.0)) for k in safety.SIGNALS} | {"scam": noul(scam)}
    return safety.check_message(ScriptedSarvam(decisions=[answers]), text, "hi-IN")


def test_scam_is_danger_with_reasons():
    v = check("Your account will be blocked, share OTP", scam=0.97, asks_secret=0.95, threat=0.9)
    assert v.verdict == "danger" and v.reasons == ["asks_secret", "threat"] and v.say.startswith("ख़तरा है")


def test_a_doubtful_message_is_danger_only_with_a_reason():
    assert check("Your order was delivered", scam=0.8).verdict == "unconfirmed"
    assert check("Send 500 now", scam=0.8, asks_money=0.9).verdict == "danger"
    assert check("something odd", scam=0.95).verdict == "danger"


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
