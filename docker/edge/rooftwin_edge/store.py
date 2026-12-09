"""Parquet files of raw messages: the recorder writes them, the replay simulator reads them.

The payload is stored verbatim as a string. Flattening it into columns would tie old recordings to
today's model; keeping the message lets a future parser decide.
"""

from __future__ import annotations

from datetime import date
from pathlib import Path
from typing import Iterable

import pyarrow as pa
import pyarrow.parquet as pq

SCHEMA = pa.schema(
    [
        ("ts", pa.timestamp("ms", tz="UTC")),  # when the message was observed
        ("topic", pa.string()),
        ("serial", pa.string()),
        ("seq", pa.int64()),
        ("source", pa.string()),
        ("payload", pa.string()),
    ]
)


def write(path: Path, rows: Iterable[dict]) -> None:
    """Writes atomically, so a reader never sees half a file."""
    path.parent.mkdir(parents=True, exist_ok=True)
    temp = path.with_name(path.name + ".tmp")
    pq.write_table(pa.Table.from_pylist(list(rows), schema=SCHEMA), temp, compression="zstd")
    temp.replace(path)


def read(paths: Iterable[Path]) -> list[dict]:
    rows: list[dict] = []
    for path in paths:
        rows.extend(pq.read_table(path, schema=SCHEMA).to_pylist())
    return sorted(rows, key=lambda r: r["ts"])


def compact(root: Path, day: date) -> Path | None:
    """Merges a finished day's part files into <root>/<day>.parquet."""
    folder = root / day.isoformat()
    parts = sorted(folder.glob("part-*.parquet"))
    if not parts:
        return None
    target = root / f"{day.isoformat()}.parquet"
    existing = [target] if target.exists() else []
    write(target, read(existing + parts))
    for part in parts:
        part.unlink()
    if not any(folder.iterdir()):
        folder.rmdir()
    return target
