import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import pytest


@pytest.fixture(autouse=True)
def logs_elsewhere(tmp_path, monkeypatch):
    """Tests must not write among the logs of real tasks."""
    from karya import api
    monkeypatch.setattr(api, "LOGS", tmp_path / "logs")
