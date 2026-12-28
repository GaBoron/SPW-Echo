"""Measure a generated 30-minute stereo FLAC in bounded memory and cache-hit verification cost."""

import hashlib
import json
import os
import sqlite3
import tempfile
import time
from pathlib import Path

os.environ["OPENBLAS_NUM_THREADS"] = "1"
import analyze_echo as app
import numpy as np
import soundfile as sf
from audio.features import measure

rate = 48000
tone = 0.1 * np.sin(2 * np.pi * 1000 * np.arange(rate) / rate)
block = np.column_stack([tone, tone])
with tempfile.TemporaryFile() as stream:
    with sf.SoundFile(stream, "w", rate, 2, format="FLAC") as audio:
        for _ in range(1800):
            audio.write(block)
    stream.seek(0)
    start, cpu = time.monotonic(), time.process_time()
    result = measure(stream, lambda: None)
    print(result)
    print(f"wall={time.monotonic() - start:.2f}s cpu={time.process_time() - cpu:.2f}s")
    try:
        import resource

        print("ru_maxrss", resource.getrusage(resource.RUSAGE_SELF).ru_maxrss)
    except ImportError:
        pass
    assert result["durationSeconds"] == 1800
    assert abs(result["integratedLUFS"] + 20) < 0.05

# Benchmark fast-path cache-hit verification on 50 x 10 MiB files (500 MiB).
chunk = os.urandom(1024 * 1024)
with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp).resolve()
    db = sqlite3.connect(root / "analysis.sqlite3")
    app.init_db(db)
    paths = []
    for i in range(50):
        path = root / f"track_{i:03d}.flac"
        tag = f"{i:08d}".encode()
        with path.open("wb") as fp:
            fp.write(tag + chunk[len(tag) :])
            for _ in range(9):
                fp.write(chunk)
        resolved = path.resolve(strict=True)
        path_hash = hashlib.sha256(str(resolved).encode("utf-8")).hexdigest()
        fake_full = hashlib.sha256(f"full:{i}".encode()).hexdigest()
        with path.open("rb") as fp:
            st = os.fstat(fp.fileno())
            qkey = app.quick_digest(fp, st.st_size, lambda: None)
        db.execute(
            "INSERT INTO cache VALUES(?,?,?)",
            (fake_full, app.SOURCE, json.dumps({"status": "ok", "source": app.SOURCE, "sha256": fake_full})),
        )
        db.execute(
            "INSERT INTO files VALUES(?,?,?,?,?)",
            (path_hash, app.SOURCE, ":".join(map(str, app.stamp(st))), qkey, fake_full),
        )
        paths.append(path)
    db.commit()
    pacer = app.IoPacer()
    start, cpu = time.monotonic(), time.process_time()
    for path in paths:
        assert app.lookup(db, root, path, lambda: None, export=True, pacer=pacer)["status"] == "ok"
    print(
        f"cache_verify(50x10MiB): read={50 * 3 * app.SAMPLE_BYTES / (1024**2):.2f}MiB "
        f"wall={time.monotonic() - start:.3f}s cpu={time.process_time() - cpu:.3f}s"
    )
    db.close()
