"""The server, over HTTP, with a pretend Sarvam."""

import re
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

from karya.api import create_app
from karya.config import REPO_ROOT
from karya.phrases import phrase
from karya.sarvam import SarvamError
from karya.voices import SUPPORTED_LANGUAGES, as_man, pick_voice
from tests.fakes import KeywordSarvam, ScriptedSarvam, silence

SID = "test-session-1"


def client(token=None):
    return TestClient(create_app(SimpleNamespace(app_token=token), KeywordSarvam))


@pytest.fixture
def api():
    return client()


def say(api, text, **extra):
    r = api.post("/v1/turn", data={"session": SID, "text": text, **extra})
    assert r.status_code == 200, r.text
    return r.json()


def test_a_task_from_speech_to_spoken_reply(api, monkeypatch):
    monkeypatch.setattr(KeywordSarvam, "transcribe", ScriptedSarvam.transcribe)
    heard = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    # It starts at once. The words are shown, and anything that sends or deletes still asks.
    assert heard["heard"] == "text bada karo" and heard["confirm"] is None
    r = heard
    assert r["action"]["tool"] == "set_text_size"
    done = api.post("/v1/result", json={"session": SID, "action_id": r["action"]["id"], "status": "done"}).json()
    assert done["reply"] == "हो गया।"
    clip = api.get(f"/v1/speech/{done['speech']}")
    assert clip.status_code == 200 and len(clip.content) > 1000


def test_send_needs_the_yes_button(api):
    r = say(api, "Rahul ko photo bhejo")
    assert r["action"] is None and r["confirm"]["tool"] == "send_whatsapp_photo"
    body = {"session": SID, "action_id": r["confirm"]["id"]}
    assert api.post("/v1/confirm", json={**body, "yes": True}).json()["action"]["id"] == body["action_id"]


def test_noise_does_not_answer_a_waiting_question(api):
    asked = say(api, "Rahul ko photo bhejo")["confirm"]["id"]
    noise = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert noise["heard"] == "" and noise["action"] is None
    assert api.post("/v1/confirm", json={"session": SID, "action_id": asked, "yes": True}).json()["action"]


def test_silence_is_not_a_request(api):
    r = say(api, "   ")
    assert r["reply"] == "" and r["action"] is None


def test_act_and_answer(api, monkeypatch):
    lines = [{"id": -1, "label": "Settings", "kind": "text"}, {"id": 3, "label": "Display\nDark theme"}]
    r = api.post("/v1/act", json={"session": SID, "goal": "Turn on dark theme", "lines": lines}).json()
    assert (r["status"], r["item"], r["confirm"]) == ("tap", 3, False)
    monkeypatch.setattr(KeywordSarvam, "transcribe", lambda self, wav, language=None: SimpleNamespace(text="हाँ", language="hi-IN"))
    a = api.post("/v1/answer", data={"session": SID, "question": "Send?"}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert a == {"heard": "हाँ", "answer": "yes"}


def test_typing_gets_text_without_speech(api):
    r = say(api, "text bada karo", voice="false")
    done = api.post("/v1/result", json={"session": SID, "action_id": r["action"]["id"], "status": "done"}).json()
    assert done["reply"] and done["speech"] is None
    # Speaking again brings the voice back.
    assert say(api, "namaste")["speech"]


def test_a_question_can_be_answered_by_typing(api):
    asked = {"session": SID, "question": "Send?"}
    say(api, "namaste", voice="false")
    assert api.post("/v1/answer", data={**asked, "text": "haan"}).json() == {"heard": "haan", "answer": "yes"}
    assert api.post("/v1/answer", data={**asked, "text": "nahi"}).json()["answer"] == "no"
    assert api.post("/v1/answer", data=asked).json() == {"heard": "", "answer": "other"}


@pytest.mark.parametrize("text, app, reply", [
    ("टेक्स्ट बड़ा करो", "en-IN", "hi-IN"), ("எழுத்தை பெரிதாக்கு", "hi-IN", "ta-IN"), ("ఓపెన్ YouTube", "en-IN", "te-IN"),
    ("text bada karo", "hi-IN", "hi-IN"), ("make the text bigger", "en-IN", "en-IN"), ("नमस्कार", "mr-IN", "mr-IN"),
])
def test_typed_replies_follow_the_script(api, text, app, reply):
    assert say(api, text, language=app)["language"] == reply


def test_one_word_does_not_change_the_language(api, monkeypatch):
    def speak(text, language):
        monkeypatch.setattr(KeywordSarvam, "transcribe", lambda self, wav, lang=None: SimpleNamespace(text=text, language=language))
        return api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()["language"]

    assert speak("വേണ്ട.", "ml-IN") == "ml-IN"  # nothing to go by yet, so take what was heard
    assert speak("Venda", "en-IN") == "ml-IN"
    assert say(api, "ok")["language"] == "ml-IN"
    assert speak("open the camera", "en-IN") == "en-IN"


def test_check(api):
    r = api.post("/v1/check", json={"session": SID, "text": "Account blocked! Share OTP"}).json()
    assert r["verdict"] == "danger"


def test_the_server_takes_no_photos(api):
    paths = str(api.get("/openapi.json").json()["paths"]) if api.get("/openapi.json").status_code == 200 else str([r.path for r in api.app.routes])
    assert "photo" not in paths and "image" not in paths


def test_token_is_required_when_set():
    api = client(token="secret")
    body = {"session": SID, "text": "hi"}
    assert api.post("/v1/turn", data=body).status_code == 401
    assert api.post("/v1/turn", data=body, headers={"X-Karya-Token": "secret"}).status_code == 200


def test_a_public_server_without_a_token_refuses(api):
    r = api.post("/v1/turn", data={"session": SID, "text": "hi"}, headers={"CF-Connecting-IP": "1.2.3.4"})
    assert r.status_code == 403


def test_oversized_audio_is_rejected(api):
    r = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", b"0" * 1_300_000)})
    assert r.status_code == 413


def test_rate_limit(api):
    codes = {api.post("/v1/check", json={"session": SID, "text": "hi"}).status_code for _ in range(61)}
    assert codes == {200, 429}


def test_daily_limit():
    api = TestClient(create_app(SimpleNamespace(app_token="secret", requests_per_day=8), KeywordSarvam))

    def ask(who, token="secret"):
        headers = {"X-Karya-Token": token, "CF-Connecting-IP": who}
        return api.post("/v1/check", json={"session": SID, "text": "hi"}, headers=headers).status_code

    assert [ask("1.1.1.1", "wrong") for _ in range(9)] == [401] * 9  # these use nothing up
    assert [ask("1.1.1.1") for _ in range(3)] == [200, 200, 429]  # one address gets a quarter
    assert [ask(f"2.2.2.{i}") for i in range(7)] == [200] * 6 + [429]  # everyone together


def test_screen_metadata_is_accepted(api):
    element = {"id": 3, "label": "Display", "kind": "item", "view_id_resource_name": "app:id/row", "class_name": "android.view.View", "is_clickable": True, "bounds": {"left": 0, "top": 1, "right": 100, "bottom": 40}}
    assert api.post("/v1/act", json={"session": SID, "goal": "Change display", "lines": [element]}).status_code == 200


def test_a_spoken_request_to_send_still_asks_once(api, monkeypatch):
    heard = iter(["Rahul ko photo bhejo", "yes"])
    def transcribe(self, wav, language=None, app_terms=None):
        return SimpleNamespace(text=next(heard), language="hi-IN")
    monkeypatch.setattr(KeywordSarvam, "transcribe", transcribe)
    first = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert first["action"] is None and first["confirm"]["tool"] == "send_whatsapp_photo"
    second = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert second["action"]["id"] == first["confirm"]["id"]


def test_app_names_are_received_for_voice_keyterms(api, monkeypatch):
    seen = []
    def transcribe(self, wav, language=None, app_terms=None):
        seen.append(app_terms)
        return SimpleNamespace(text="hello", language="en-IN")
    monkeypatch.setattr(KeywordSarvam, "transcribe", transcribe)
    response = api.post("/v1/turn", data={"session": SID, "app_label": ["WhatsApp", "Camera"]}, files={"audio": ("s.wav", silence(), "audio/wav")})
    assert response.status_code == 200 and seen == [["WhatsApp", "Camera"]]


def test_a_plain_spoken_command_just_runs(api, monkeypatch):
    def transcribe(self, wav, language=None, app_terms=None):
        return SimpleNamespace(text="set an alarm for 7am", language="en-IN")
    monkeypatch.setattr(KeywordSarvam, "transcribe", transcribe)
    first = api.post("/v1/turn", data={"session": SID, "language": "en-IN"}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert first["confirm"] is None and first["action"]["tool"] == "set_alarm"


def test_act_records_local_diagnostics(api, monkeypatch, tmp_path):
    import json
    from karya import runlog
    saved = []
    original = runlog.append_run
    def write(root, session, record, secrets=()):
        path = original(tmp_path, session, record, secrets)
        saved.append(path)
        return path
    monkeypatch.setattr(runlog, "append_run", write)
    monkeypatch.setattr(runlog, "save_candidate", lambda root, previous: None)
    response = api.post("/v1/act", json={"session": SID, "goal": "turn on dark theme", "screen_sig": "123", "lines": [{"id": 3, "label": "Dark mode", "kind": "switch", "on": False}]})
    assert response.status_code == 200 and len(saved) == 1
    entry = json.loads(saved[0].read_text(encoding="utf-8"))
    assert entry["screen_sig"] == "123" and entry["parsed_action"]["status"] == response.json()["status"]
    assert all(k in entry for k in ("prompt", "raw_response", "outcome", "sig_before", "sig_after", "latency_ms"))


@pytest.mark.parametrize("words, decided, wants", [("ruko", None, "stop"), ("no, to Meena", "new", "new"), ("the weather today", "go_on", "go_on")])
def test_an_interruption_changes_something_only_if_it_was_meant(api, monkeypatch, words, decided, wants):
    monkeypatch.setattr(KeywordSarvam, "decide", lambda self, state, questions: {"what": SimpleNamespace(choice=decided)})
    out = api.post("/v1/interrupt", data={"session": SID, "task": "Send a photo to Rahul", "text": words})
    assert out.json() == {"heard": words, "wants": wants}
    assert api.post("/v1/interrupt", data={"session": SID, "text": " "}).json() == {"heard": "", "wants": "go_on"}


@pytest.mark.parametrize("sure, wants", [(0.9, "new"), (0.4, "go_on")])
def test_words_nobody_tapped_the_mic_for_change_a_task_only_if_clear(api, monkeypatch, sure, wants):
    monkeypatch.setattr(KeywordSarvam, "decide", lambda self, state, questions: {"what": SimpleNamespace(choice="new", probabilities={"new": sure})})
    data = {"session": SID, "task": "Send a photo to Rahul", "text": "to Meena"}
    assert api.post("/v1/interrupt", data=data | {"by_itself": "true"}).json()["wants"] == wants
    assert api.post("/v1/interrupt", data=data).json()["wants"] == "new"


def test_without_prism_a_task_goes_on_unless_the_user_tapped(api, monkeypatch):
    def down(self, state, questions):
        raise SarvamError("down")
    monkeypatch.setattr(KeywordSarvam, "decide", down)
    data = {"session": SID, "task": "Send a photo to Rahul", "text": "to Meena"}
    assert api.post("/v1/interrupt", data=data | {"by_itself": "true"}).json()["wants"] == "go_on"
    assert api.post("/v1/interrupt", data=data).json()["wants"] == "new"


@pytest.mark.parametrize("what, heard, ended, acts", [("more", "Rahul ko photo bhejo", False, True), ("done", "Rahul ko photo bhejo", True, False), ("other", "", False, False)])
def test_the_mic_stays_on_after_a_task(api, monkeypatch, what, heard, ended, acts):
    monkeypatch.setattr(KeywordSarvam, "transcribe", lambda self, wav, language=None: SimpleNamespace(text="Rahul ko photo bhejo", language="hi-IN"))
    monkeypatch.setattr("karya.agent.follow_up", lambda sarvam, asked, done, text: what)
    out = api.post("/v1/turn", data={"session": SID, "follow_up": "true"}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert (out["heard"], out["ended"], bool(out["confirm"])) == (heard, ended, acts)
    assert acts or out["reply"] == ""


def test_background_talk_does_not_answer_a_question(api, monkeypatch):
    asked = say(api, "Rahul ko photo bhejo")
    assert asked["confirm"]
    monkeypatch.setattr(KeywordSarvam, "transcribe", lambda self, wav, language=None: SimpleNamespace(text="aur ab mausam ka haal", language="hi-IN"))
    with monkeypatch.context() as m:
        m.setattr("karya.agent.Agent.overheard", lambda self, text: True)
        noise = api.post("/v1/turn", data={"session": SID, "by_itself": "true"}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
        assert (noise["heard"], noise["reply"], noise["action"]) == ("", "", None)
    # The question still stands, so a real yes still counts.
    monkeypatch.setattr(KeywordSarvam, "transcribe", lambda self, wav, language=None: SimpleNamespace(text="हाँ", language="hi-IN"))
    assert api.post("/v1/turn", data={"session": SID, "by_itself": "true"}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()["action"]["tool"] == "send_whatsapp_photo"


def test_the_user_chooses_whether_a_man_or_a_woman_speaks(api, monkeypatch):
    heard = []
    monkeypatch.setattr(KeywordSarvam, "speak", lambda self, text, language, codec="mp3", man=None: heard.append(man) or b"x")
    seen = []
    chat = KeywordSarvam.chat
    monkeypatch.setattr(KeywordSarvam, "chat", lambda self, messages, **k: seen.append(messages[0]["content"]) or chat(self, messages, **k))
    for voice in ("man", "woman"):
        out = api.post("/v1/turn", data={"session": SID, "text": "Rahul ko photo bhejo", "language": "hi-IN"}, headers={"X-Voice": voice}).json()
        api.get(f"/v1/speech/{out['speech']}")
    assert heard == [True, False]
    assert "You are a man" in seen[0] and "You are a woman" not in seen[0] and "You are a woman" in seen[-1]


def test_a_man_says_the_fixed_sentences_as_a_man():
    token = as_man.set(True)
    try:
        assert "नहीं करता" in phrase("refused", "hi-IN") and "सकता हूँ" in phrase("refused", "hi-IN")
        assert "नहीं कर पाया" in phrase("fact_unchecked", "hi-IN")
        for language in SUPPORTED_LANGUAGES:
            assert pick_voice(language, "bulbul:v4-flash", True)[1] != pick_voice(language, "bulbul:v4-flash")[1]
    finally:
        as_man.reset(token)
    assert "नहीं करती" in phrase("refused", "hi-IN")


def test_every_kind_of_control_the_phone_names_is_accepted():
    from typing import get_args
    from karya.api import Line
    app = REPO_ROOT / "android/app/src/main/java/app/karyaai/screen"
    reader = (app / "ScreenReader.kt").read_text(encoding="utf-8")
    kinds = set(re.findall(r'-> "([a-z ]+)"', reader[reader.index("private fun kind("):reader.index("/** What a person would call this")]))
    kinds |= {"switch", "item", "option", "text"} | set(re.findall(r'const val HELD = "(\w+)"', reader))
    assert kinds <= set(get_args(Line.model_fields["kind"].annotation))


def test_a_hosted_server_writes_down_nothing_from_the_screen(monkeypatch, tmp_path, caplog):
    from karya import api as server
    from karya.agent import Agent, TurnResult
    monkeypatch.setattr(server, "LOGS", tmp_path / "none")
    monkeypatch.setattr(Agent, "handle", lambda self, text, language, now: TurnResult(reply="ok", language=language, notes=["my secret words"]))
    hosted = TestClient(create_app(SimpleNamespace(app_token=None, keep_logs=False), KeywordSarvam))
    with caplog.at_level("INFO"):
        assert hosted.post("/v1/act", json={"session": SID, "goal": "turn on dark theme", "lines": [{"id": 3, "label": "Dark mode", "kind": "switch", "on": False}]}).status_code == 200
        say(hosted, "hello")
    assert not (tmp_path / "none").exists() and "secret" not in caplog.text


def test_an_uptime_check_needs_no_password():
    locked = client(token="a-long-password-1234")
    assert locked.get("/health").json() == {"ok": True} and locked.head("/health").status_code == 200
