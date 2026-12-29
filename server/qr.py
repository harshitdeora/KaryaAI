"""Shows a code in the terminal that connects the KaryaAI app to this server. Used by share.ps1.

For a server that is hosted somewhere: python server/qr.py https://its-address
The password comes from APP_TOKEN in the environment or .env, so that it is not in the list of running programs.
"""

import os
import sys
from pathlib import Path

import segno
from dotenv import load_dotenv


def drawn(address: str, token: str) -> str:
    """Two rows of the code in each line of text, in fixed black and white, so that it can be scanned in any theme."""
    rows = [list(row) for row in segno.make(f"karyaai\n{address}\n{token}", error="l", micro=False).matrix_iter(border=3)]
    if len(rows) % 2:
        rows.append([0] * len(rows[0]))
    colour = {0: (97, 107), 1: (30, 40)}
    return "\n".join(
        "".join(f"\x1b[{colour[int(bool(a))][0]};{colour[int(bool(b))][1]}m\u2580" for a, b in zip(top, bottom)) + "\x1b[0m"
        for top, bottom in zip(rows[::2], rows[1::2])
    )


if __name__ == "__main__":
    os.system("")  # switches on colours in older Windows terminals
    sys.stdout.reconfigure(encoding="utf-8")
    load_dotenv(Path(__file__).resolve().parents[1] / ".env")  # what share.ps1 has set stays
    print(drawn(sys.argv[1].rstrip("/"), os.environ["APP_TOKEN"]))
