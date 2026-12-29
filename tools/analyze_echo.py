"""Opt-in offline analysis of listened files under one authorized music root."""

import argparse
import contextlib
import hashlib
import json
import os
import sqlite3
import sys
import tempfile
import time
from collections import OrderedDict, defaultdict
from pathlib import Path

import read_echo

for variable in ("OPENBLAS_NUM_THREADS", "OMP_NUM_THREADS", "MKL_NUM_THREADS"):
    os.environ[variable] = "1"


SOURCE = "echo-pcm-v1"
LIMIT = 10000
MAX_BYTES = 2**31
SAMPLE_BYTES = 16 * 1024
IO_RATE_BYTES = 32 * 1024 * 1024
IO_PACE_CHUNK = 1024 * 1024
DICTIONARY = (
    Path(__file__).resolve().parents[1]
    / "src/main/resources/dev/gaboron/echo"
    / read_echo.DICTIONARY_NAME
)


class Cancelled(Exception):
    pass


def candidates(data, checkpoint):
    """Join positive listening evidence with latest known locations, never titles."""
    listens, locations = OrderedDict(), OrderedDict()
    dictionary = (
        DICTIONARY.read_bytes().replace(b"\r\n", b"\n").replace(b" ", b"\0").replace(b"\n", b"\0")
    )

    def remember(index, resource, event, value):
        if resource not in index or index[resource][0] <= event["utcMs"]:
            index[resource] = event["utcMs"], value
            index.move_to_end(resource)
            if len(index) > LIMIT:
                index.popitem(last=False)

    def observe(event):
        checkpoint()
        resource = event["resource"]
        if not resource or len(resource) > 180:
            return
        fields = event["data"]
        if event["type"] == "track.snapshot":
            location = fields.get("locationFingerprint", "")
            remember(locations, resource, event, location if len(location) == 64 else "")
        if event["type"] in {"play.interval", "play.activity", "listen.host", "listen.host_backfill"}:
            elapsed = fields.get("elapsedMs", "")
            if len(elapsed) <= 19 and elapsed.isdecimal() and int(elapsed) > 0:
                remember(listens, resource, event, True)

    def damage(path, offset, reason):
        print(f"history frame @{offset}: {reason}", file=sys.stderr)

    for path in sorted((data / "history").glob("????-??-??.echo")):
        if path.is_symlink():
            continue
        try:
            read_echo.read_file(path, dictionary, observe, damage)
        except OSError:
            print("history unavailable", file=sys.stderr)
    matches = defaultdict(list)
    for resource in listens:
        location = resource[6:] if resource.startswith("local:") else locations.get(resource, (0, ""))[1]
        if location:
            matches[location].append(resource)
    return matches


def local(path):
    if os.name == "nt":
        import ctypes

        return not path.drive.startswith("\\\\") and ctypes.windll.kernel32.GetDriveTypeW(
            path.anchor
        ) in (2, 3)
    return True


def files(root, matches, checkpoint):
    for folder, dirs, names in os.walk(root):
        checkpoint()
        parent = Path(folder)
        dirs[:] = [d for d in dirs if not (parent / d).is_symlink() and not (parent / d).is_junction()]
        for name in names:
            checkpoint()
            path = parent / name
            if path.suffix.lower() not in {".wav", ".flac", ".aiff", ".aif", ".mp3", ".ogg"}:
                continue
            # SPW hashes the original UTF-8 path, including its case and separators.
            for spelling in {str(path), path.as_posix()}:
                location = hashlib.sha256(spelling.encode("utf-8", "surrogatepass")).hexdigest()
                if location in matches and not path.is_symlink() and path.is_file():
                    yield path, location, matches[location]


class IoPacer:
    """Cap sustained disk reads around 32 MiB/s without per-file timer overhead."""

    def __init__(self, rate=IO_RATE_BYTES, chunk=IO_PACE_CHUNK):
        self.rate = rate
        self.chunk = chunk
        self.pending = 0

    def consume(self, count):
        self.pending += count
        if self.pending >= self.chunk:
            time.sleep(self.pending / self.rate)
            self.pending = 0


def init_db(db):
    db.execute("CREATE TABLE IF NOT EXISTS control(id INTEGER PRIMARY KEY, state TEXT)")
    db.execute(
        "CREATE TABLE IF NOT EXISTS cache(digest TEXT, source TEXT, result TEXT, PRIMARY KEY(digest,source))"
    )
    db.execute(
        """
        CREATE TABLE IF NOT EXISTS files(
            path_hash TEXT,
            source TEXT,
            stamp TEXT,
            quick_digest TEXT,
            digest TEXT,
            PRIMARY KEY(path_hash, source)
        )
        """
    )


def digest(stream, checkpoint, pacer=None):
    h = hashlib.sha256()
    stream.seek(0)
    while block := stream.read(1024 * 1024):
        checkpoint()
        if stream.tell() > MAX_BYTES:
            raise OSError("file too large")
        h.update(block)
        if pacer:
            pacer.consume(len(block))
    stream.seek(0)
    return h.hexdigest()


def quick_digest(stream, size, checkpoint, pacer=None):
    """Hash tiny files in full, or 3 x 16 KiB windows (head, middle, tail) for larger files."""
    h = hashlib.sha256()
    if size <= 3 * SAMPLE_BYTES:
        h.update(f"full:{size}:".encode())
        stream.seek(0)
        data = stream.read(size + 1)
        checkpoint()
        if len(data) != size:
            stream.seek(0)
            return None
        h.update(data)
        if pacer:
            pacer.consume(len(data))
    else:
        h.update(f"sample:{size}:".encode())
        for offset in (0, (size - SAMPLE_BYTES) // 2, size - SAMPLE_BYTES):
            checkpoint()
            stream.seek(offset)
            chunk = stream.read(SAMPLE_BYTES)
            if len(chunk) != SAMPLE_BYTES:
                stream.seek(0)
                return None
            h.update(f"{offset}:".encode())
            h.update(chunk)
            if pacer:
                pacer.consume(len(chunk))
    stream.seek(0)
    return h.hexdigest()


def stamp(stat):
    return stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns


def unchanged(path, stream, before):
    # On Windows, os.fstat().st_ctime_ns is NTFS ChangeTime while path.stat().st_ctime_ns
    # is CreationTime; verify full fstat against before and identity/mtime against path.stat().
    if stamp(os.fstat(stream.fileno())) != stamp(before):
        return False
    after = path.stat()
    return (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns) == (
        before.st_dev,
        before.st_ino,
        before.st_size,
        before.st_mtime_ns,
    )


def lookup(db, root, path, checkpoint, export, pacer=None):
    resolved = path.resolve(strict=True)
    if not resolved.is_relative_to(root):
        return None
    path_hash = hashlib.sha256(str(resolved).encode("utf-8", "surrogatepass")).hexdigest()
    if pacer is None:
        pacer = IoPacer()
    with path.open("rb") as stream:
        before = os.fstat(stream.fileno())
        if before.st_size > MAX_BYTES:
            return {"status": "too_large", "source": SOURCE}
        before_stamp = ":".join(map(str, stamp(before)))
        indexed = db.execute(
            """
            SELECT f.stamp, f.quick_digest, c.result
            FROM files f
            JOIN cache c ON c.digest = f.digest AND c.source = f.source
            WHERE f.path_hash=? AND f.source=?
            """,
            (path_hash, SOURCE),
        ).fetchone()
        if indexed and indexed[0] == before_stamp:
            qkey = quick_digest(stream, before.st_size, checkpoint, pacer)
            if qkey is not None and qkey == indexed[1]:
                checkpoint()
                if not unchanged(path, stream, before):
                    return None
                return json.loads(indexed[2])
        key = digest(stream, checkpoint, pacer)
        row = db.execute(
            "SELECT result FROM cache WHERE digest=? AND source=?", (key, SOURCE)
        ).fetchone()
        if row:
            result = json.loads(row[0])
        elif export:
            return None
        else:
            import soundfile as sf
            from audio.features import measure

            try:
                result = measure(stream, checkpoint)
            except (sf.SoundFileError, ValueError, OverflowError):
                result = {"status": "decode_error"}
            if digest(stream, checkpoint, pacer) != key:
                return None
            result.update(source=SOURCE, sha256=key)
        qkey = None if export else quick_digest(stream, before.st_size, checkpoint, pacer)
        checkpoint()
        if (not export and qkey is None) or not unchanged(path, stream, before):
            return None
        if not export:
            with db:
                if not row:
                    db.execute(
                        "INSERT INTO cache VALUES(?,?,?)",
                        (key, SOURCE, json.dumps(result, allow_nan=False)),
                    )
                    db.execute(
                        "DELETE FROM cache WHERE rowid IN (SELECT rowid FROM cache ORDER BY rowid DESC LIMIT -1 OFFSET ?)",
                        (LIMIT,),
                    )
                db.execute(
                    """
                    INSERT OR REPLACE INTO files(path_hash, source, stamp, quick_digest, digest)
                    VALUES(?,?,?,?,?)
                    """,
                    (path_hash, SOURCE, before_stamp, qkey, key),
                )
                db.execute(
                    "DELETE FROM files WHERE NOT EXISTS (SELECT 1 FROM cache c WHERE c.digest = files.digest AND c.source = files.source)"
                )
                db.execute(
                    "DELETE FROM files WHERE rowid IN (SELECT rowid FROM files ORDER BY rowid DESC LIMIT -1 OFFSET ?)",
                    (LIMIT,),
                )
        return result


def scan(db, data, root, checkpoint, export=False):
    if export:
        write_measurements(db, data, root, checkpoint, sys.stdout, export=True)
        return
    # Publish only complete scans, including an empty snapshot after history removal.
    stream = tempfile.NamedTemporaryFile("w", encoding="utf-8", dir=data, prefix="analysis-", delete=False)
    pending = Path(stream.name)
    try:
        with stream as output:
            write_measurements(db, data, root, checkpoint, output, export=False)
            checkpoint()
        pending.replace(data / "analysis.ndjson")
    finally:
        pending.unlink(missing_ok=True)


def write_measurements(db, data, root, checkpoint, output, export):
    matches = candidates(data, checkpoint)
    if not matches:
        return
    pacer = IoPacer()
    for path, location, resources in files(root, matches, checkpoint):
        try:
            result = lookup(db, root, path, checkpoint, export, pacer=pacer)
        except OSError:
            print("skipped unavailable file", file=sys.stderr)
            continue
        if result:
            for resource in resources:
                print(
                    json.dumps(
                        {"resource": resource, "locationFingerprint": location, "measured": result}
                    ),
                    file=output,
                )


def control(db, state):
    with db:
        db.execute("INSERT OR REPLACE INTO control VALUES(1,?)", (state,))


def worker(db, data, root, once):
    # A separate SQLite lock is released by the OS even after an unclean exit.
    with contextlib.closing(sqlite3.connect(data / "analysis.lock", timeout=0)) as lock:
        try:
            lock.execute("BEGIN EXCLUSIVE")
        except sqlite3.OperationalError:
            raise SystemExit("worker already running or lock unavailable")
        if hasattr(os, "nice"):
            os.nice(10)
        elif os.name == "nt":
            import ctypes

            ctypes.windll.kernel32.SetPriorityClass(-1, 0x4000)
        if db.execute("SELECT state FROM control").fetchone() != ("paused",):
            control(db, "running")
        next_poll = 0
        cpu_start = time.process_time()
        wall_start = time.monotonic()

        def checkpoint():
            nonlocal next_poll, cpu_start, wall_start
            # Aim for at most half a core over sustained work.
            cpu = time.process_time() - cpu_start
            if cpu >= 0.05:
                delay = 2 * cpu - (time.monotonic() - wall_start)
                if delay > 0:
                    time.sleep(min(delay, 0.2))
                cpu_start, wall_start = time.process_time(), time.monotonic()
            if time.monotonic() < next_poll:
                return
            while True:
                (state,) = db.execute("SELECT state FROM control").fetchone()
                if state == "cancelled":
                    raise Cancelled
                if state == "running":
                    break
                time.sleep(0.25)
            next_poll = time.monotonic() + 0.2

        while True:
            checkpoint()
            started = time.monotonic()
            scan(db, data, root, checkpoint)
            if once:
                return
            # Leave large libraries idle for at least as long as their scan.
            rest = max(900, time.monotonic() - started)
            for _ in range(int(4 * rest)):
                time.sleep(0.25)
                checkpoint()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, required=True)
    parser.add_argument("action", choices=["run", "once", "pause", "resume", "cancel", "export"])
    parser.add_argument("--music", type=Path)
    args = parser.parse_args()
    data = args.data.absolute()
    if not local(data) or not (data / "history").is_dir():
        parser.error("expected local Echo data directory containing history")
    data = data.resolve()
    if not local(data) or (data / "history").resolve().parent != data:
        parser.error("expected local history under data")
    states = {"pause": "paused", "resume": "running", "cancel": "cancelled"}
    if args.action not in states:
        if not args.music or not local(args.music.absolute()) or not args.music.is_dir():
            parser.error("--music must be a local directory")
        root = args.music.resolve()
        if not local(root) or data.is_relative_to(root) or root.is_relative_to(data):
            parser.error("use separate local music and data directories")
    for name in ("analysis.sqlite3", "analysis.lock"):
        if (data / name).is_symlink():
            parser.error("analysis files must not be symbolic links")
    with contextlib.closing(sqlite3.connect(data / "analysis.sqlite3")) as db:
        init_db(db)
        if args.action in states:
            control(db, states[args.action])
        elif args.action == "export":
            scan(db, data, root, lambda: None, export=True)
        else:
            try:
                worker(db, data, root, args.action == "once")
            except (Cancelled, KeyboardInterrupt):
                pass


if __name__ == "__main__":
    main()
