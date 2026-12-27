"""The message check, and the fixed lines."""

import pytest

from karya import safety
from karya.phrases import PHRASES
from karya.sarvam import SarvamError
from karya.voices import SUPPORTED_LANGUAGES
from tests.fakes import ScriptedSarvam, noul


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


@pytest.mark.parametrize("host", ["onlinesbi.com", "retail.onlinesbi.sbi", "yonobusiness.sbi", "sbicard.com", "axisbank.com", "praxiscare.in", "maxisnet.com"])
def test_a_real_address_is_not_called_a_copy(host):
    assert not safety._is_lookalike(host)


def test_ordinary_message_is_unconfirmed_never_safe():
    v = check("kal milte hain")
    assert v.verdict == "unconfirmed" and "सुरक्षित" not in v.say


@pytest.mark.parametrize(
    "text, reason",
    [
        ("KYC: http://sbi-kyc-update.xyz/login", "link_lookalike"),
        ("Update now: sbikyc.in/verify", "link_lookalike"),
        ("Alert: hdfcupdate.click/login", "link_lookalike"),
        ("Verify: axislogin.xyz", "link_lookalike"),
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
