import pytest

from karya.agent import Agent
from karya.router import route
from tests.fakes import ScriptedSarvam


@pytest.mark.parametrize("text, tool, args", [
    ("Open WhatsApp", "open_app", {"app_name": "WhatsApp"}),
    ("open the YouTube app", "open_app", {"app_name": "YouTube"}),
    ("set an alarm for 7am", "set_alarm", {"hour": 7, "minute": 0, "label": "KaryaAI"}),
    ("set alarm at 12:30 PM", "set_alarm", {"hour": 12, "minute": 30, "label": "KaryaAI"}),
    ("set alarm for 12am", "set_alarm", {"hour": 0, "minute": 0, "label": "KaryaAI"}),
    ("set a timer for 5 minutes", "set_timer", {"seconds": 300}),
    ("set timer for 30 seconds", "set_timer", {"seconds": 30}),
    ("turn on wifi", "open_system_setting", {"setting": "wifi", "direction": "on"}),
    ("turn Wi-Fi off", "open_system_setting", {"setting": "wifi", "direction": "off"}),
    ("turn on bluetooth", "open_system_setting", {"setting": "bluetooth", "direction": "on"}),
    ("turn bluetooth off", "open_system_setting", {"setting": "bluetooth", "direction": "off"}),
    ("turn on dark mode", "open_system_setting", {"setting": "dark mode", "direction": "on"}),
    ("turn dark mode off", "open_system_setting", {"setting": "dark mode", "direction": "off"}),
    ("set brightness to 70%", "set_brightness", {"percent": 70}),
])
def test_exact_patterns_require_confirmation_without_model(text, tool, args):
    sarvam = ScriptedSarvam()
    agent = Agent(sarvam)
    result = agent.handle(text, "en-IN", requested_mode="do")
    assert result.confirm and result.action is None
    assert (result.confirm.tool, result.confirm.args) == (tool, args)
    assert not sarvam.chat_calls
    accepted = agent.confirm(result.confirm.id, True, "en-IN")
    assert accepted.action and accepted.action.id == result.confirm.id


@pytest.mark.parametrize("text", [
    "open WhatsApp and send a message", "open Paytm", "set alarm for 7", "set alarm for 13pm",
    "set alarm for 7:99am", "teach me to set an alarm for 7am", "delete WhatsApp", "set a timer for 0 seconds",
    "set a timer for 25 hours", "set brightness to 101%", "turn off wifi and delete photos",
])
def test_ambiguous_or_consequential_requests_do_not_route(text):
    assert route(text) is None
