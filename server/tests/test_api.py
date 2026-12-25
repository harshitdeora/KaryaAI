"""The server, over HTTP, with a pretend Sarvam."""

from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

from karya.api import create_app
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
    r = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert r["heard"] == "text bada karo" and r["action"]["tool"] == "set_text_size"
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


def test_guide(api):
    body = {"session": SID, "goal": "Turn Wi-Fi on or off", "elements": [{"id": 3, "label": "Network & internet"}]}
    r = api.post("/v1/guide", json=body).json()
    assert r["status"] == "step" and r["element"] == 3 and r["speech"]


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


def test_check(api):
    r = api.post("/v1/check", json={"session": SID, "text": "Account blocked! Share OTP"}).json()
    assert r["verdict"] == "danger"


def test_photos(api):
    r = api.post("/v1/photos/describe", data={"session": SID}, files=[("images", ("a.jpg", b"x")), ("images", ("b.jpg", b"y"))])
    captions = r.json()["captions"]
    items = [{"id": str(i), "caption": c, "taken": ""} for i, c in enumerate(captions)]
    assert api.post("/v1/photos/search", json={"session": SID, "query": "temple", "photos": items}).json()["ids"] == ["0"]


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


def test_mode_and_lesson_question_keep_lesson_active(api, monkeypatch):
    turn = say(api, "text bada karo", requested_mode="teach")
    assert turn["action"]["tool"] == "guide"
    assert api.post("/v1/guide/question", data={"session": SID, "goal": "x", "instruction": "tap", "text": "why?"}).status_code == 409
    body = {"session": SID, "goal": "Turn Wi-Fi on or off", "elements": [{"id": 3, "label": "Network & internet"}]}
    assert api.post("/v1/guide", json=body).status_code == 200
    monkeypatch.setattr(KeywordSarvam, "chat", lambda self, messages, **kwargs: SimpleNamespace(content="This opens network settings."))
    answer = api.post("/v1/guide/question", data={"session": SID, "goal": body["goal"], "instruction": "Tap Network", "text": "Why?"})
    assert answer.json() == {"heard": "Why?", "reply": "This opens network settings."}
    assert api.post("/v1/guide/question", data={"session": SID, "goal": body["goal"], "instruction": "Tap Network", "text": "What is this?"}).status_code == 200
