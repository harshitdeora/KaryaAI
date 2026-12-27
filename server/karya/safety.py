"""Check a message or link someone received.

There are only two answers: "danger" and "unconfirmed". We never say something
is safe, because no check can prove that. Links are inspected as text and are
never opened.
"""

from __future__ import annotations

import ipaddress
import logging
import re
from dataclasses import dataclass
from urllib.parse import urlsplit

from .phrases import phrase
from .sarvam import Sarvam, SarvamError

log = logging.getLogger(__name__)

MAX_CHARS = 4000
SIGNAL_THRESHOLD = 0.7
SCAM_THRESHOLD = 0.5
# Without a single reason to show, only a near-certain answer counts. Ordinary order and booking notices land in between.
SCAM_THRESHOLD_NO_REASON = 0.9

# Each signal is also a reason the app shows, in the user's language.
SIGNALS = {
    "asks_secret": "Does it ask the reader to share or enter an OTP, PIN, password, CVV, or bank or KYC details?",
    "asks_money": "Does it ask the reader to pay, transfer or deposit money, or to approve a payment request?",
    "threat": "Does it use fear or a deadline, such as an account being blocked, power being cut or an arrest?",
    "too_good": "Does it promise a prize, refund, loan, easy job or unusually high returns?",
    "pretends": "Does it claim to be from a bank, police, court, courier, government or known company in a doubtful way?",
    "install": "Does it ask the reader to install an app, open an APK file or share their screen?",
}

SHORTENERS = {
    "bit.ly", "tinyurl.com", "t.co", "goo.gl", "is.gd", "cutt.ly", "rb.gy", "ow.ly", "shorturl.at", "tiny.cc", "t.ly", "s.id",
}
# Names that scammers imitate, with the domains that really belong to them.
BRANDS = {
    "sbi": ("sbi.co.in", "sbi", "onlinesbi.com", "sbicard.com", "sbi.bank.in"),
    "hdfc": ("hdfcbank.com", "hdfc.bank.in", "hdfclife.com"),
    "icici": ("icicibank.com", "icici.bank.in"),
    "axis": ("axisbank.com", "axisbank.co.in", "axis.bank.in"),
    "paytm": ("paytm.com", "paytm.in"),
    "phonepe": ("phonepe.com",),
    "aadhaar": ("uidai.gov.in",),
    "uidai": ("uidai.gov.in",),
    "whatsapp": ("whatsapp.com", "whatsapp.net"),
    "amazon": ("amazon.in", "amazon.com"),
    "flipkart": ("flipkart.com",),
    "indiapost": ("indiapost.gov.in",),
    "irctc": ("irctc.co.in", "irctc.com"),
}
URL = re.compile(
    r"(?:https?://|www\.)[^\s<>\"']+|\b(?:[a-z0-9-]+\.)+(?:com|in|co|net|org|info|xyz|top|online|site|shop|club|live|link|ly|cc|me|io|app|apk|vip|click|buzz|icu|work)\b(?:/[^\s<>\"']*)?",
    re.IGNORECASE,
)
# Common lure words joined onto short bank names (e.g. sbikyc.in, hdfcupdate.com, axislogin.xyz).
_BRAND_LURES = ("kyc", "bank", "online", "login", "verify", "update", "card", "pay", "secure", "account", "reward", "net", "yono", "mobile", "care", "help", "support", "refund")


@dataclass
class Verdict:
    verdict: str  # "danger" or "unconfirmed"
    reasons: list[str]
    say: str


def link_reasons(text: str) -> list[str]:
    """Facts about the links in a message, from the text of the link alone."""
    found: list[str] = []
    for raw in URL.findall(text):
        raw = raw.rstrip(".,;:!?)।")
        try:
            parts = urlsplit(raw if "://" in raw else f"http://{raw}")
            host = (parts.hostname or "").lower().removeprefix("www.")
        except ValueError:
            found.append("link_disguised")
            continue
        if _is_ip(host) or "xn--" in host or "@" in parts.netloc or not host.isascii():
            found.append("link_disguised")
        if parts.path.lower().endswith(".apk") or host.endswith(".apk"):
            found.append("link_apk")
        if host in SHORTENERS:
            found.append("link_hidden")
        if _is_lookalike(host):
            found.append("link_lookalike")
    return list(dict.fromkeys(found))


def _is_ip(host: str) -> bool:
    try:
        ipaddress.ip_address(host)
        return True
    except ValueError:
        return False


def _is_lookalike(host: str) -> bool:
    words = re.split(r"[.-]", host)
    for brand, real in BRANDS.items():
        if any(host == d or host.endswith("." + d) for d in real):
            return False
        # Short names match as whole words or when joined with a banking/phishing lure (e.g. sbikyc, hdfcupdate, axislogin).
        if brand in words or (len(brand) > 4 and brand in host):
            return True
        if any((w.startswith(brand) or w.endswith(brand)) and len(w) > len(brand) and any(k in w for k in _BRAND_LURES) for w in words):
            return True
    return False


# A shortened link hides its address, which is worth saying but proves nothing by itself.
STRONG_LINK_REASONS = {"link_disguised", "link_apk", "link_lookalike"}


def check_message(sarvam: Sarvam, text: str, language: str) -> Verdict:
    text = text.strip()[:MAX_CHARS]
    reasons = link_reasons(text)
    danger = bool(STRONG_LINK_REASONS & set(reasons))

    questions = {k: {"type": "noul", "instructions": q} for k, q in SIGNALS.items()}
    questions["scam"] = {
        "type": "noul",
        "instructions": "Is this message trying to cheat the reader out of money, secrets, or access to their phone or account?",
        "criteria": {
            "true": (
                "It pushes the reader towards handing over money, a secret code or control, using a lie, fear or a false "
                "promise. Unasked offers of easy jobs, prizes, free gifts or sure profits from strangers count too"
            ),
            "false": (
                "It is ordinary: a personal message, a shop's advert, or a routine notice about an order, delivery, "
                "feedback, bill, booking, login code or bank transaction. Telling the reader not to share a code, or "
                "giving a helpline, is ordinary"
            ),
        },
    }
    try:
        answers = sarvam.decide({"received_message": text}, questions)
        signals = [k for k in SIGNALS if answers[k].noul >= SIGNAL_THRESHOLD]
        reasons = signals + reasons
        danger = danger or answers["scam"].noul >= (SCAM_THRESHOLD if reasons else SCAM_THRESHOLD_NO_REASON)
    except (SarvamError, KeyError, AttributeError, TypeError) as e:
        if isinstance(e, SarvamError) and not danger:
            raise
        log.warning("prism unavailable for the message check: %s", e)

    verdict = "danger" if danger else "unconfirmed"
    return Verdict(verdict, reasons, phrase(verdict, language))
