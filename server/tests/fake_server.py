"""The real server with a pretend Sarvam: for building the app without a key or credits.

  .venv\\Scripts\\python server\\tests\\fake_server.py
"""

import logging
import sys
from pathlib import Path

import uvicorn

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from karya.api import create_app  # noqa: E402
from tests.fakes import KeywordSarvam  # noqa: E402
from types import SimpleNamespace  # noqa: E402

if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(name)s: %(message)s")
    uvicorn.run(create_app(SimpleNamespace(app_token=None), KeywordSarvam), host="127.0.0.1", port=8000, log_level="warning")
