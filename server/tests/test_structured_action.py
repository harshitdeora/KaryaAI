import json
from types import SimpleNamespace

from sarvamai.core.api_error import ApiError

from karya import operate
from karya.sarvam import Sarvam, SarvamError
from tests.fakes import ScriptedSarvam, noul, tool_call


class StructuredFake(ScriptedSarvam):
    def __init__(self, chats, outputs, decisions=()):
        super().__init__(chats, decisions)
        self.outputs = list(outputs)
        self.drafts = []

    def emit_action(self, draft):
        self.drafts.append(draft.copy())
        result = self.outputs.pop(0)
        return json.dumps({**draft, "reason": "matches draft", "confidence": 0.9}) if result == "valid" else result


def test_final_action_uses_no_screen_or_message_text():
    sarvam = StructuredFake([tool_call("type_text", {"item": 4, "text": "private message"})], ["valid"])
    name, args = operate._propose(sarvam, [{"role": "user", "content": "private screen"}], True)
    assert name == "type_text" and args["text"] == "private message"
    assert sarvam.drafts == [{"action": "set_text", "node_id": 4, "text": "[local value]"}]


def test_invalid_json_enters_corrective_retry():
    check = {key: noul(value) for key, value in {"fits": 0.9, "commits": 0, "secret": 0, "guesses": 0, "other": 0}.items()}
    sarvam = StructuredFake([tool_call("tap", {"item": 1}), tool_call("tap", {"item": 1})], ["{bad", "valid"], [check])
    result = operate.next_move(sarvam, "open display", "en-IN", "app", "settings", [{"id": 1, "label": "Display", "kind": "item"}], [], [], (False, False))
    assert result.status == "tap" and any("schema validation" in note for note in result.notes)


def test_named_tool_failure_falls_back_to_json_schema():
    calls = []
    def completions(**kwargs):
        calls.append(kwargs)
        if len(calls) == 1:
            raise ApiError(status_code=400, body="unsupported tool choice")
        return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content="{}"))])
    client = SimpleNamespace(chat=SimpleNamespace(completions=completions))
    settings = SimpleNamespace(chat_model="sarvam-105b-conversations", api_key="", reasoning_effort=None)
    assert Sarvam(settings, client).emit_action({"action": "back", "node_id": None, "text": None}) == "{}"
    assert calls[0]["tool_choice"]["function"]["name"] == "emit_action"
    assert calls[1]["response_format"]["json_schema"]["strict"] is True


def test_named_tool_is_forced_and_receives_only_abstract_draft():
    calls = []
    def completions(**kwargs):
        calls.append(kwargs)
        call = SimpleNamespace(function=SimpleNamespace(name="emit_action", arguments="{}"))
        return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(tool_calls=[call]))])
    client = SimpleNamespace(chat=SimpleNamespace(completions=completions))
    settings = SimpleNamespace(chat_model="sarvam-105b-conversations", api_key="", reasoning_effort=None)
    result = Sarvam(settings, client).emit_action({"action": "click", "node_id": 4, "text": None})
    assert result == "{}"
    request = calls[0]
    assert request["temperature"] == 0.1
    assert request["tool_choice"] == {"type": "function", "function": {"name": "emit_action"}}
    assert request["tools"][0]["function"]["parameters"]["additionalProperties"] is False


def test_malformed_scroll_direction_enters_correction_without_emitting():
    sarvam = StructuredFake([tool_call("scroll", {"direction": ["down"]})], [])
    name, args = operate._propose(sarvam, [], True)
    assert name == "invalid_emit" and not sarvam.drafts
