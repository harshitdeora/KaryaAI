"""Photo search on real photos, with the same model as the Android app. It runs on this computer and spends no credits.

It needs the model, which the first build of the app downloads to android/photo-model, and:
  pip install onnxruntime pillow "tokenizers<1"

The photos are freely licensed (CC BY, CC0) and come from Openverse. They are downloaded once into the git-ignored
cache and are not part of this repo.
"""

from __future__ import annotations

import re
from concurrent.futures import ThreadPoolExecutor
from io import BytesIO
from pathlib import Path

import httpx
import numpy as np
from PIL import Image

# The same as in PhotoFinder.kt.
MATCH = 0.05
NEAR_BEST = 0.6

# Number: Openverse ID.
PHOTOS = {
    0: "12ec9457-6a16-4d12-bee6-f14450c987eb",
    1: "091695df-e0e6-4e88-955d-b8719d38d971",
    2: "a7a0dc1a-a514-4adb-861e-7bc15af86f27",
    3: "6d1ff4b4-cb90-48b3-a7af-eece92fdb03c",
    4: "48f46808-f135-43b2-9455-9aea041e1a2a",
    5: "f1e81e24-910c-468f-9833-b28e9723e3d6",
    6: "132ff4de-2af6-4ee2-808a-07809f86d12b",
    7: "601177c5-9b6e-4797-bc02-f334d6e9c773",
    8: "daaa279c-40fd-4572-8530-60069c8e0710",
    9: "fb5150fc-69e2-4fd8-b252-e8ca46df98e5",
    10: "868421ca-ad49-4e3c-9381-631f9f50abb8",
    11: "424bcac8-0edc-4722-9c0f-bb98728b7884",
    13: "e5a3cec9-9231-4e2d-936f-a35affee37ed",
    14: "d24597c5-f7c9-4377-aadf-96d3e936beed",
    15: "5d7e9315-fab5-4928-bed6-573789f5d309",
    16: "c31836d3-3e8b-4dc6-952d-59d27c068868",
    17: "0b020281-ae7e-4b11-a631-1b6ea8296f3d",
    18: "a9e725ec-da65-42a0-88a7-19d733e28c98",
    19: "84a7ca66-fd5e-401d-820d-595235210bdc",
    20: "f726ff33-d368-4bc9-8995-b0d88c249771",
    21: "f147e3ce-4c18-4d3f-a11c-44005a250f87",
    22: "5cb0c7b7-296b-4d26-b320-257d0f869e1d",
    23: "999b1778-37d1-4daf-989a-373afbc5164a",
    24: "2f350840-9414-4f32-96cd-14641fbf0ded",
    25: "830ebd4a-c547-440c-b4b9-dd6a0b7808dc",
    26: "3694d8bd-7d53-4c76-b2d6-aaaad54cb30f",
    27: "a8b93e6b-3877-4765-b5c3-d582e3c8b539",
    28: "c533ee38-19be-43cb-b9df-dfff56294453",
    29: "10666201-8661-4bec-a45b-1d4e1596e2d8",
    30: "32e15b9e-a907-4688-a71b-1c2e526dbb5d",
    31: "e3783cce-7df0-4c27-bdb6-19682d59ee80",
    32: "8c8ae4c4-63bb-4283-9a52-09eecafa1570",
    34: "16713a52-b24d-4da2-8787-239426155a0d",
    35: "6b5456af-5270-4fa3-8238-acf638e2d092",
    36: "f082e089-cad6-4b01-9fe3-d3c27efc079c",
    37: "7cf7b0d8-ad53-44e8-820b-267b5424bab4",
    38: "9641b848-7089-4cc0-9b01-801ac1af9315",
    39: "b24ff30a-ffd8-4cb9-a361-9f1377f1ac0e",
}

# What to look for, the photos that must be found, and those that may also be: near misses, or a matter of opinion.
SEARCHES: list[tuple[str, set[int], set[int]]] = [
    ("a temple", {0, 1, 2}, {3}),
    ("colourful temple tower", {2}, {3}),
    ("birthday cake with candles", {5, 6}, {4, 7}),
    ("sunset at the beach", {8, 9, 10, 11}, set()),
    ("restaurant bill", {15}, {13}),
    ("train ticket", {17, 19}, {16}),
    ("a dog sleeping", {20, 21, 22, 23}, set()),
    ("baby sleeping with a dog", {23}, set()),
    ("auto rickshaw", {24, 25, 26, 27}, set()),
    ("pink auto rickshaw", {25}, set()),
    ("food served on a banana leaf", {28, 29, 30, 31}, set()),
    ("a bride", {32, 35}, {34}),
    ("group photo at a wedding", {35}, set()),
    ("strip of medicine tablets", {38, 39}, set()),
    ("cupcakes", {36, 37}, set()),
    ("an elephant", set(), set()),
    ("Aadhaar card", set(), set()),
    ("children playing cricket", set(), set()),
    # Not used to choose the two numbers above.
    ("a car", {3}, {24, 25, 26, 27}),
    ("food", {28, 29, 30, 31}, {5, 6, 7, 36, 37}),
    ("candles", {4, 5, 6}, {7}),
    ("the sea", {8, 9, 10, 11}, set()),
    ("railway station", {16}, {18}),
    ("airport", {18}, {16}),
    ("dog on a treadmill", {22}, set()),
    ("rice and curry", {28, 29, 30, 31}, set()),
    ("yellow auto", {26, 27}, {3, 24, 25}),
    ("a doctor", {37}, {36}),
    ("cake", {5, 6}, {36, 37}),
    ("wedding", {35}, {32, 34}),
    ("woman in a saree", {32}, {34, 35}),
    ("a photographer taking a picture", {34}, set()),
    ("family", {35}, {23}),
    ("a receipt", {15}, {17, 19}),
    ("medicine", {38, 39}, {36, 37}),
    ("a baby", {23}, set()),
    ("a cat", set(), set()),
    ("mountains with snow", set(), set()),
    ("a motorcycle", set(), {24, 25, 26, 27}),
    ("electricity bill", set(), {15, 17, 19}),
    ("passport", set(), {14}),
    ("a bicycle", set(), {25}),
    ("school classroom", set(), set()),
    ("a parrot", set(), set()),
    ("PAN card", set(), {14}),
    ("whiteboard with notes", set(), set()),
    ("flowers", set(), {25, 35}),
    ("a selfie", set(), {35}),
]


def load(cache: Path) -> dict[int, bytes]:
    folder = cache / "photos"
    folder.mkdir(parents=True, exist_ok=True)

    def one(n: int) -> bytes:
        path = folder / f"{PHOTOS[n]}.jpg"
        if not path.exists():
            r = httpx.get(f"https://api.openverse.org/v1/images/{PHOTOS[n]}/thumb/", timeout=30, follow_redirects=True)
            path.write_bytes(r.raise_for_status().content)
        return path.read_bytes()

    with ThreadPoolExecutor(4) as pool:
        return dict(zip(PHOTOS, pool.map(one, PHOTOS)))


class Model:
    """The model in the Android app, run the same way as in PhotoModel.kt."""

    def __init__(self, folder: Path) -> None:
        import onnxruntime
        from tokenizers import Tokenizer

        self.eyes, self.words = (
            onnxruntime.InferenceSession(str(folder / f"{n}_model_int8.onnx"), providers=["CPUExecutionProvider"]) for n in ("vision", "text")
        )
        self.tokenizer = Tokenizer.from_file(str(folder / "tokenizer.json"))

    def look(self, jpeg: bytes) -> np.ndarray:
        image = Image.open(BytesIO(jpeg)).convert("RGB")
        for side in (448, 224):
            image = image.resize((side, side), Image.BILINEAR)
        pixels = np.asarray(image, np.float32) / 127.5 - 1
        return self._unit(self.eyes.run(["pooler_output"], {"pixel_values": pixels.transpose(2, 0, 1)[None]}))

    def read(self, description: str) -> np.ndarray:
        ids = self.tokenizer.encode(re.sub(r"[^\w\s]", "", f"a photo of {description}").lower()).ids
        return self._unit(self.words.run(["pooler_output"], {"input_ids": np.array([(ids + [1] * 64)[:64]], np.int64)}))

    @staticmethod
    def _unit(output: list) -> np.ndarray:
        return output[0][0] / np.linalg.norm(output[0][0])


def search(model: Model, seen: dict[int, np.ndarray], query: str) -> list[int]:
    wanted = model.read(query)
    scores = {n: float(v @ wanted) for n, v in seen.items()}
    least = max(MATCH, NEAR_BEST * max(scores.values()))
    return sorted((n for n, s in scores.items() if s >= least), key=lambda n: -scores[n])[:12]
