import os
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
os.environ.setdefault("JARVIS_DB_PATH", os.path.join(tempfile.mkdtemp(), "test.db"))

import pytest


@pytest.fixture
def anyio_backend():
    return "asyncio"
