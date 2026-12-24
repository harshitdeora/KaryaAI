"""Talk to KaryaAI from the laptop, with a simulated phone.

  python server/voice_loop.py --text            type instead of speaking (no speech credits)
  python server/voice_loop.py --text --speak    type, but hear the replies
  python server/voice_loop.py                   speak: press Enter to start and stop recording

Each turn prints how long every Sarvam call took.
"""

from __future__ import annotations

import argparse
import io
import logging
import sys
import time
import wave

from karya.agent import Agent, TurnResult
from karya.config import load_settings
from karya.sarvam import Sarvam, SarvamError
from karya.voices import normalize_language


def pretend_phone(agent: Agent, result: TurnResult) -> TurnResult:
    """Stand in for the Android app: print the action and report that it worked."""
    a = result.action
    print(f"   [phone] {'TEACH' if a.mode == 'teach' else 'DO'}: {a.tool} {a.args}")
    return agent.complete(a.id, {"status": "done"})


SAMPLE_RATE = 16_000  # what Saaras works best with
MAX_SECONDS = 30  # Saaras REST limit per request


def record_wav() -> bytes:
    import numpy as np
    import sounddevice as sd

    input("\n🎤 Press Enter and speak; press Enter again when done (max 30 s)...")
    chunks: list = []
    stream = sd.InputStream(samplerate=SAMPLE_RATE, channels=1, dtype="int16", callback=lambda d, *_: chunks.append(d.copy()))
    with stream:
        input("   recording... press Enter to stop")
    audio = np.concatenate(chunks) if chunks else np.zeros((0, 1), dtype="int16")
    audio = audio[: SAMPLE_RATE * MAX_SECONDS]
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SAMPLE_RATE)
        w.writeframes(audio.tobytes())
    return buf.getvalue()


def play_wav(data: bytes) -> None:
    import numpy as np
    import sounddevice as sd

    with wave.open(io.BytesIO(data)) as w:
        frames = w.readframes(w.getnframes())
        dtype = {1: "uint8", 2: "int16", 4: "int32"}[w.getsampwidth()]
        audio = np.frombuffer(frames, dtype=dtype).reshape(-1, w.getnchannels())
        sd.play(audio, w.getframerate())
        sd.wait()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--text", action="store_true", help="type instead of speaking")
    parser.add_argument("--speak", action="store_true", help="in --text mode, also speak the replies")
    parser.add_argument("--lang", default="hi-IN", help="language for typed input (default hi-IN)")
    parser.add_argument("-v", "--verbose", action="store_true")
    args = parser.parse_args()

    logging.basicConfig(level=logging.INFO if args.verbose else logging.WARNING, format="%(levelname)s %(name)s: %(message)s")
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")

    sarvam = Sarvam(load_settings())
    agent = Agent(sarvam)
    speak = args.speak or not args.text
    print("KaryaAI laptop loop. Ctrl+C to quit.")

    while True:
        try:
            sarvam.timings.stages.clear()
            if args.text:
                text = input("\nyou> ")
                language = normalize_language(args.lang)
            else:
                heard = sarvam.transcribe(record_wav())
                text, language = heard.text, heard.language
                print(f"you ({language})> {text}")
            if not text.strip():
                print("   (didn't catch anything)")
                continue

            result = agent.handle(text, language, now=time.strftime("%a %d %b %Y %H:%M"))
            for note in result.notes:
                print(f"   · {note}")
            if result.action:
                result = pretend_phone(agent, result)
            tag = f" [{result.tool} / {result.mode}]" if result.tool else ""
            print(f"karya{tag}> {result.reply}")
            if result.confirm:
                print("   (waiting for Haan / Nahi)")

            if speak and result.reply:
                play_wav(sarvam.speak(result.reply, result.language, codec="wav"))
            print(f"   ⏱ {sarvam.timings}")
        except SarvamError as e:
            print(f"   ✗ {e}")
        except (KeyboardInterrupt, EOFError):
            print("\nbye")
            return


if __name__ == "__main__":
    main()
