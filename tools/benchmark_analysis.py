"""Measure a generated 30-minute stereo FLAC in bounded memory."""

import os
import tempfile
import time

os.environ["OPENBLAS_NUM_THREADS"] = "1"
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
