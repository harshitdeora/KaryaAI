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
    heard = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert heard["heard"] == "text bada karo" and heard["confirm"]["tool"] == "confirm_transcript"
    r = api.post("/v1/confirm", json={"session": SID, "action_id": heard["confirm"]["id"], "yes": True}).json()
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


def test_screen_metadata_is_accepted_on_both_endpoints(api):
    element = {"id": 3, "label": "Display", "kind": "item", "view_id_resource_name": "app:id/row", "class_name": "android.view.View", "is_clickable": True, "bounds": {"left": 0, "top": 1, "right": 100, "bottom": 40}}
    assert api.post("/v1/guide", json={"session": SID, "goal": "Change display", "elements": [element]}).status_code == 200
    assert api.post("/v1/act", json={"session": SID, "goal": "Change display", "lines": [element]}).status_code == 200


def test_declining_spoken_transcript_does_not_start_a_task(api, monkeypatch):
    monkeypatch.setattr(KeywordSarvam, "transcribe", ScriptedSarvam.transcribe)
    response = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    action = response["confirm"]
    declined = api.post("/v1/confirm", json={"session": SID, "action_id": action["id"], "yes": False}).json()
    assert declined["action"] is None and declined["confirm"] is None
    assert api.post("/v1/confirm", json={"session": SID, "action_id": action["id"], "yes": True}).json()["action"] is None


def test_app_names_are_received_for_voice_keyterms(api, monkeypatch):
    seen = []
    def transcribe(self, wav, language=None, app_terms=None):
        seen.append(app_terms)
        return SimpleNamespace(text="hello", language="en-IN")
    monkeypatch.setattr(KeywordSarvam, "transcribe", transcribe)
    response = api.post("/v1/turn", data={"session": SID, "app_label": ["WhatsApp", "Camera"]}, files={"audio": ("s.wav", silence(), "audio/wav")})
    assert response.status_code == 200 and seen == [["WhatsApp", "Camera"]]


def test_spoken_yes_confirms_transcript_without_skipping_action_confirmation(api, monkeypatch):
    heard = iter(["Rahul ko photo bhejo", "yes"])
    def transcribe(self, wav, language=None, app_terms=None):
        return SimpleNamespace(text=next(heard), language="hi-IN")
    monkeypatch.setattr(KeywordSarvam, "transcribe", transcribe)
    first = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert first["confirm"]["tool"] == "confirm_transcript"
    second = api.post("/v1/turn", data={"session": SID}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert second["action"] is None and second["confirm"]["tool"] == "send_whatsapp_photo"


def test_numeric_routed_voice_has_one_confirmation(api, monkeypatch):
    def transcribe(self, wav, language=None, app_terms=None):
        return SimpleNamespace(text="set an alarm for 7am", language="en-IN")
    monkeypatch.setattr(KeywordSarvam, "transcribe", transcribe)
    first = api.post("/v1/turn", data={"session": SID, "language": "en-IN"}, files={"audio": ("s.wav", silence(), "audio/wav")}).json()
    assert first["confirm"]["tool"] == "set_alarm" and first["action"] is None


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
