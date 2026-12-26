from types import SimpleNamespace

from karya.sarvam import Sarvam, STT_KEYTERMS


def test_saaras_v4_receives_settings_keyterms():
    calls = []
    def transcribe(**kwargs):
        calls.append(kwargs)
        return SimpleNamespace(transcript="open settings", language_code="en-IN")
    client = SimpleNamespace(speech_to_text=SimpleNamespace(transcribe=transcribe))
    settings = SimpleNamespace(stt_model="saaras:v4", stt_mode="codemix")
    assert Sarvam(settings, client).transcribe(b"wav").text == "open settings"
    assert calls[0]["keyterms"] == STT_KEYTERMS


def test_legacy_stt_omits_keyterms():
    calls = []
    def transcribe(**kwargs):
        calls.append(kwargs)
        return SimpleNamespace(transcript="hello", language_code="en-IN")
    client = SimpleNamespace(speech_to_text=SimpleNamespace(transcribe=transcribe))
    settings = SimpleNamespace(stt_model="saaras:v3", stt_mode="transcribe")
    Sarvam(settings, client).transcribe(b"wav")
    assert "keyterms" not in calls[0]


def test_provider_error_does_not_expose_the_api_key():
    import pytest
    from sarvamai.core.api_error import ApiError
    from karya.sarvam import SarvamError

    secret = "example-secret-key"
    settings = SimpleNamespace(api_key=secret)
    client = SimpleNamespace()
    sarvam = Sarvam(settings, client)
    def fail():
        raise ApiError(status_code=400, body={"error": f"bad key {secret}"})
    with pytest.raises(SarvamError) as caught:
        sarvam._call("test", fail)
    assert secret not in str(caught.value)
    assert "[redacted]" in str(caught.value)


def test_app_terms_are_deduplicated_and_limited():
    calls = []
    def transcribe(**kwargs):
        calls.append(kwargs)
        return SimpleNamespace(transcript="hello", language_code="en-IN")
    client = SimpleNamespace(speech_to_text=SimpleNamespace(transcribe=transcribe))
    settings = SimpleNamespace(stt_model="saaras:v4", stt_mode="codemix")
    Sarvam(settings, client).transcribe(b"wav", app_terms=["ALARM", " WhatsApp "] + [f"App {n}" for n in range(100)])
    terms = calls[0]["keyterms"]
    assert len(terms) == 50 and terms.count("alarm") == 1 and "WhatsApp" in terms
