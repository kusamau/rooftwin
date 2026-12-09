"""Healthy only if every configured device has published within the last 30 seconds."""

import json
import sys
import time

from .bridge import HEARTBEAT

MAX_AGE_S = 30


def main() -> int:
    try:
        state = json.loads(HEARTBEAT.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        print("no heartbeat yet")
        return 1
    stale = [serial for serial, seen in state.items() if time.time() - seen > MAX_AGE_S]
    if stale or not state:
        print("silent devices:", ", ".join(stale) or "all")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
