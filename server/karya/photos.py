"""Find a photo by describing it.

A vision model captions each photo once, and the phone keeps the captions.
A search then only compares words, so it costs almost nothing.
"""

from __future__ import annotations

import base64
import json
import logging
import re

from .sarvam import Sarvam, SarvamError

log = logging.getLogger(__name__)

MAX_PER_REQUEST = 8
MAX_SEARCH = 200
MATCH_THRESHOLD = 0.5
MAX_RESULTS = 12

CAPTION_PROMPT = """\
Describe each photo so its owner can find it later. For every photo, in order, write one English sentence of at \
most 30 words: the place, the people (how many, clothing, activity), objects, colours, and any readable text or \
document type. Do not guess who anyone is, and never copy out PINs, passwords, card or ID numbers.
Answer with only a JSON array of {count} strings."""


def describe(sarvam: Sarvam, images: list[bytes]) -> list[str]:
    content: list[dict] = [{"type": "text", "text": CAPTION_PROMPT.format(count=len(images))}]
    for image in images:
        url = "data:image/jpeg;base64," + base64.b64encode(image).decode()
        content.append({"type": "image_url", "image_url": {"url": url}})
    reply = sarvam.look([{"role": "user", "content": content}])
    match = re.search(r"\[.*\]", reply or "", re.DOTALL)
    try:
        captions = json.loads(match.group(0)) if match else None
    except ValueError:
        captions = None
    if not isinstance(captions, list) or len(captions) != len(images):
        # Without one caption per photo we cannot tell which is which.
        raise SarvamError("photo descriptions did not match the photos")
    return [str(c).strip()[:300] for c in captions]


def search(sarvam: Sarvam, query: str, photos: list[dict], today: str) -> list[str]:
    """IDs of the matching photos, best first."""
    photos = photos[:MAX_SEARCH]
    if not photos:
        return []
    answers = sarvam.decide(
        {"looking_for": query, "today": today},
        {
            f"p{i}": {
                "type": "noul",
                "instructions": f"Is this the kind of photo they are looking for? Taken {p['taken']}: {p['caption']}",
            }
            for i, p in enumerate(photos)
        },
    )
    scored = [(answers[f"p{i}"].noul, p["id"]) for i, p in enumerate(photos)]
    scored.sort(key=lambda s: -s[0])
    return [pid for score, pid in scored if score >= MATCH_THRESHOLD][:MAX_RESULTS]
