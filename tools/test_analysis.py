"""Generated signals and format-1 histories only. Run via unittest discovery."""

import hashlib
import io
import json
import os
import sqlite3
import struct
import subprocess
import sys
import tempfile
import time
import unittest
import zlib
from pathlib import Path
from unittest.mock import patch

import analyze_echo as app
import numpy as np
import soundfile as sf
from audio.features import measure

RATE = 48000


def signal(*frequencies, seconds=10):
    t = np.arange(RATE * seconds) / RATE
    return sum((0.1 * np.sin(2 * np.pi * f * t) for f in frequencies), np.zeros_like(t))


def analyze(samples, fmt="WAV"):
    stream = io.BytesIO()
    sf.write(stream, samples, RATE, format=fmt)
    stream.seek(0)
    return measure(stream, lambda: None)


class Features(unittest.TestCase):
    def test_levels(self):
        tone = signal(1000)
        for fmt in ["WAV", "FLAC", "OGG", "MP3"]:
            with self.subTest(fmt=fmt):
                result = analyze(tone, fmt)
                print(fmt, result["integratedLUFS"], "LUFS", result["samplePeakDbFS"], "dBFS")
                self.assertAlmostEqual(result["integratedLUFS"], -23, delta=0.5)
                self.assertAlmostEqual(result["samplePeakDbFS"], -20, delta=0.6)
                self.assertIsNone(result["musicalKey"])
                self.assertIsNone(result["bpm"])
        self.assertAlmostEqual(analyze(tone)["crestFactorDb"], 3.01, places=2)
        self.assertAlmostEqual(
            analyze(np.column_stack([tone, -tone]))["integratedLUFS"], -20, delta=0.05
        )
        gated = analyze(np.r_[tone, tone * 0.01])
        self.assertAlmostEqual(gated["integratedLUFS"], -23, delta=0.15)

    def test_unknown(self):
        quiet = analyze(signal())
        self.assertEqual(quiet["status"], "silence")
        for key in ["samplePeakDbFS", "integratedLUFS", "bpm", "musicalKey", "crestFactorDb"]:
            self.assertIsNone(quiet[key])
        short = analyze(signal(440)[:1000])
        self.assertEqual(short["status"], "ok")
        self.assertIsNone(short["integratedLUFS"])
        self.assertEqual(analyze(np.zeros((RATE, 3)))["status"], "unsupported")

    def test_music(self):
        for notes, key in [((261.63, 329.63, 392), "C major"), ((220, 261.63, 329.63), "A minor")]:
            chord = analyze(signal(*notes))
            print(chord["musicalKey"], chord["keyCorrelation"])
            self.assertEqual(chord["musicalKey"], key)
            self.assertGreater(chord["keyCorrelation"], 0.7)
            self.assertIsNone(chord["bpm"])
        for tempo, fmt in [(120, "WAV"), (120, "MP3"), (90, "FLAC"), (150, "OGG")]:
            clicks = signal()
            clicks[:: round(RATE * 60 / tempo)] = 0.6
            result = analyze(clicks, fmt)
            print(fmt, tempo, "->", result["bpm"], "BPM", result["periodicity"])
            self.assertAlmostEqual(result["bpm"], tempo, delta=1)
            self.assertGreater(result["periodicity"], 0.5)
            self.assertAlmostEqual(result["onsetsPerSecond"], tempo / 60, delta=0.2)


def frame(events):
    def field(value):
        if value is None:
            return struct.pack(">i", -1)
        raw = value.encode()
        return struct.pack(">i", len(raw)) + raw

    raw = struct.pack(">i", len(events))
    for i, (kind, resource, fields) in enumerate(events):
        raw += struct.pack(">qq", i, i) + field("UTC") + bytes(4) + field("session")
        raw += struct.pack(">q", i) + field(kind) + field("echo")
        raw += field(None) + field(resource) + field(None) * 2 + struct.pack(">Bi", 0, len(fields))
        for name, value in fields.items():
            raw += field(name) + field(value)
    compressed = zlib.compress(raw, wbits=-15)
    reader = app.read_echo
    return reader.HEADER.pack(reader.MAGIC, 1, len(compressed), reader.crc32c(compressed)) + compressed


def location(path):
    return hashlib.sha256(str(path).encode()).hexdigest()


class Worker(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        base = Path(temp.name).resolve()
        self.data, self.music = base / "echo", base / "music"
        self.music.mkdir()
        history = self.data / "history"
        history.mkdir(parents=True)
        self.path = self.music / "测试.wav"
        sf.write(self.path, signal(1000), RATE)
        copy = self.music / "copy.wav"
        copy.write_bytes(self.path.read_bytes())
        bad = self.music / "bad.flac"
        bad.write_bytes(b"corrupt")
        other = self.music / "other.wav"
        sf.write(other, signal(440), RATE)
        self.week = history / "2026-11-30.echo"
        self.week.write_bytes(
            frame(
                [
                    ("track.snapshot", "spw:a", {"locationFingerprint": location(self.path)}),
                    ("track.audio_file", "spw:a", {"bpmTag": "123"}),
                    ("play.interval", "spw:a", {"elapsedMs": "10"}),
                    ("play.interval", "spw:a", {"elapsedMs": "20"}),
                    ("listen.host_backfill", "local:" + location(copy), {"elapsedMs": "20"}),
                    ("listen.host", "local:" + location(bad), {"elapsedMs": "20"}),
                    ("play.interval", "local:" + location(other), {"elapsedMs": "0"}),
                ]
            )
        )
        self.command = [
            sys.executable,
            "-B",
            app.__file__,
            "--data",
            str(self.data),
            "--music",
            str(self.music),
        ]
        self.db = sqlite3.connect(self.data / "analysis.sqlite3")
        self.addCleanup(self.db.close)

    def run_cli(self, action):
        return subprocess.check_output([*self.command, action], timeout=20).splitlines()

    def export(self):
        return {row["resource"]: row["measured"] for row in map(json.loads, self.run_cli("export"))}

    def test_roundtrip(self):
        before = self.week.read_bytes(), self.path.read_bytes()
        self.run_cli("once")
        self.run_cli("once")
        self.assertEqual(before, (self.week.read_bytes(), self.path.read_bytes()))
        self.assertEqual(self.db.execute("SELECT count(*) FROM cache").fetchone(), (2,))
        rows = self.export()
        snapshot = self.data / "analysis.ndjson"
        def published():
            return {r["resource"]: r["measured"] for r in map(json.loads, snapshot.read_text().splitlines())}

        self.assertEqual(rows, published())
        self.assertEqual(sorted(v["status"] for v in rows.values()), ["decode_error", "ok", "ok"])
        self.assertIsNone(rows["spw:a"]["bpm"])
        stamp = self.path.stat()
        sf.write(self.path, signal(), RATE)
        os.utime(self.path, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))
        self.assertNotIn("spw:a", self.export())
        self.run_cli("once")
        self.assertEqual(self.export()["spw:a"]["status"], "silence")
        self.week.unlink()
        self.assertFalse(self.export())
        self.run_cli("once")
        self.assertEqual({}, published())

    def test_interrupted_file_and_deduplication(self):
        app.init_db(self.db)

        def interrupt(stream, checkpoint):
            raise app.Cancelled

        def lookup(export=False):
            return app.lookup(self.db, self.music, self.path, lambda: None, export)

        with patch("audio.features.measure", interrupt), self.assertRaises(app.Cancelled):
            lookup()
        self.assertEqual(self.db.execute("SELECT count(*) FROM cache").fetchone(), (0,))
        with patch("audio.features.measure", wraps=measure) as decoder:
            first = lookup()
            with patch.object(app, "digest", wraps=app.digest) as full_hash:
                self.assertEqual(first, lookup())
                self.assertEqual(first, lookup(export=True))
                self.assertEqual(full_hash.call_count, 0)
            self.assertEqual(decoder.call_count, 1)

        # mtime-only change falls back to full digest, reuses cache without re-decoding, and refreshes index.
        stat = self.path.stat()
        os.utime(self.path, ns=(stat.st_atime_ns, stat.st_mtime_ns + 1_000_000_000))
        with (
            patch("audio.features.measure", wraps=measure) as decoder,
            patch.object(app, "digest", wraps=app.digest) as full_hash,
        ):
            self.assertEqual(first, lookup())
            self.assertEqual(decoder.call_count, 0)
            self.assertEqual(full_hash.call_count, 1)
        with patch.object(app, "digest", wraps=app.digest) as full_hash:
            self.assertEqual(first, lookup(export=True))
            self.assertEqual(full_hash.call_count, 0)

        # Even if stat metadata appears identical (e.g. FAT32/exFAT or restored timestamps),
        # sampled quick_digest catches same-size content changes without returning stale results.
        self.assertGreater(self.path.stat().st_size, 3 * app.SAMPLE_BYTES)
        with self.path.open("rb") as fp:
            same_stat = os.fstat(fp.fileno())
        self.db.execute(
            "UPDATE files SET stamp=?",
            (":".join(map(str, app.stamp(same_stat))),),
        )
        raw = bytearray(self.path.read_bytes())
        mid = len(raw) // 2
        raw[mid] ^= 0xFF
        self.path.write_bytes(raw)
        with patch.object(app, "stamp", return_value=app.stamp(same_stat)):
            self.assertIsNone(lookup(export=True))

        def replace(stream, checkpoint):
            result = measure(stream, checkpoint)
            sf.write(self.path, signal(220), RATE)
            return result

        sf.write(self.path, signal(330), RATE)
        with patch("audio.features.measure", replace):
            self.assertIsNone(lookup())
        self.assertEqual(self.db.execute("SELECT count(*) FROM cache").fetchone(), (1,))

    def test_cache_limit(self):
        self.run_cli("once")
        sf.write(self.path, signal(220), RATE)
        with patch.object(app, "LIMIT", 2):
            latest = app.lookup(self.db, self.music, self.path, lambda: None, False)
        keys = {r[0] for r in self.db.execute("SELECT digest FROM cache")}
        self.assertEqual(len(keys), 2)
        self.assertIn(latest["sha256"], keys)

    def test_outside_music(self):
        outside = self.music.parent / "outside.wav"
        self.path.rename(outside)
        try:
            self.path.symlink_to(outside)
        except OSError:
            self.skipTest("symlink unavailable")
        self.run_cli("once")
        self.assertNotIn("spw:a", self.export())

    def test_controls(self):
        self.run_cli("pause")
        with subprocess.Popen([*self.command, "run"]) as worker:
            try:
                time.sleep(2)
                self.assertIsNone(worker.poll())
                self.assertEqual(self.db.execute("SELECT count(*) FROM cache").fetchone(), (0,))
                self.run_cli("resume")
                for _ in range(100):
                    if self.db.execute("SELECT count(*) FROM cache").fetchone() == (2,):
                        break
                    time.sleep(0.1)
                else:
                    self.fail("worker did not resume")
            finally:
                worker.kill()
        with subprocess.Popen([*self.command, "run"]) as worker:
            try:
                time.sleep(2)
                self.run_cli("cancel")
                self.assertEqual(worker.wait(timeout=5), 0)
            finally:
                worker.kill()
        self.assertEqual(len(self.export()), 3)


if __name__ == "__main__":
    unittest.main()
