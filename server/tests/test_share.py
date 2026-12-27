import re

from qr import drawn


def test_the_code_is_square_and_leaves_room_around_it():
    lines = [re.sub(r"\x1b\[[0-9;]*m", "", line) for line in drawn("https://a-b-c-d.trycloudflare.com", "x" * 32).split("\n")]
    width = len(lines[0])
    assert {len(line) for line in lines} == {width} and len(lines) == (width + 1) // 2
    assert "\x1b[30" not in drawn("https://a.example.com", "x" * 32).split("\n")[0]  # the edge is white
