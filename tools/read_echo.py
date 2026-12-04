"""Read Echo format 1 files as UTF-8 NDJSON using only the Python standard library."""

import argparse
import json
import mmap
import struct
import sys
import zlib
from pathlib import Path

MAGIC = bytes.fromhex("4543484f7fa01db3")
HEADER = struct.Struct(">8sIII")
MAX_FRAME = 8 * 1024 * 1024
MAX_INFLATED = 16 * 1024 * 1024
MAX_STRING = 1024 * 1024
DICTIONARY_NAME = "echo-v1-dictionary.txt"


def crc_table():
    result = []
    for byte in range(256):
        value = byte
        for _ in range(8):
            value = (value >> 1) ^ (0x82F63B78 if value & 1 else 0)
        result.append(value)
    return result


CRC_TABLE = crc_table()


def crc32c(data):
    crc = 0xFFFFFFFF
    for byte in data:
        crc = (crc >> 8) ^ CRC_TABLE[(crc ^ byte) & 255]
    return crc ^ 0xFFFFFFFF


class Frame:
    def __init__(self, data):
        self.data = data
        self.cursor = 0

    def number(self, code):
        value, = struct.unpack_from(">" + code, self.data, self.cursor)
        self.cursor += struct.calcsize(code)
        return value

    def string(self, required=False):
        length = self.number("i")
        if length == -1 and not required:
            return None
        end = self.cursor + length
        if length < 0 or length > MAX_STRING or end > len(self.data):
            raise ValueError("invalid UTF-8 field length")
        start, self.cursor = self.cursor, end
        return self.data[start:end].decode("utf-8", errors="replace")

    def event(self):
        event = {
            "schema": 1,
            "utcMs": self.number("q"),
            "monotonicNs": self.number("q"),
            "zone": self.string(required=True),
            "offsetSeconds": self.number("i"),
            "session": self.string(required=True),
            "sequence": self.number("q"),
            "type": self.string(required=True),
            "source": self.string(required=True),
        }
        event["id"] = f"{event['session']}:{event['sequence']}"
        for key in ("play", "resource", "related", "importBatch"):
            event[key] = self.string()
        event["intervalStartUtcMs"] = self.number("q") if self.number("B") else None
        count = self.number("i")
        if not 0 <= count <= 128:
            raise ValueError("invalid event field count")
        data = {}
        for _ in range(count):
            key, value = self.string(required=True), self.string(required=True)
            if key in data:
                raise ValueError("duplicate event field")
            data[key] = value
        event["data"] = data
        return event


def decode(compressed, dictionary):
    inflater = zlib.decompressobj(wbits=-15, zdict=dictionary)
    inflated = inflater.decompress(compressed, MAX_INFLATED + 1)
    if len(inflated) > MAX_INFLATED or not inflater.eof:
        raise ValueError("oversized or incomplete DEFLATE frame")
    frame = Frame(inflated)
    count = frame.number("i")
    if not 1 <= count <= 128:
        raise ValueError("invalid record count")
    events = [frame.event() for _ in range(count)]
    if frame.cursor != len(inflated):
        raise ValueError("unexpected record data")
    return events


def read_file(path, dictionary, write_event, damage):
    with path.open("rb") as source:
        if not path.stat().st_size:
            return
        with mmap.mmap(source.fileno(), 0, access=mmap.ACCESS_READ) as binary:
            start = 0
            while 0 <= start < len(binary):
                try:
                    magic, version, length, checksum = HEADER.unpack_from(binary, start)
                    if magic != MAGIC:
                        raise ValueError("unrecognized header")
                    if version != 1:
                        damage(path, start, f"unsupported frame version {version}")
                        return
                    body = start + HEADER.size
                    end = body + length
                    if not 1 <= length <= MAX_FRAME or end > len(binary):
                        raise ValueError("invalid or incomplete frame length")
                    compressed = binary[body:end]
                    if crc32c(compressed) != checksum:
                        raise ValueError("CRC32C mismatch")
                    events = decode(compressed, dictionary)
                except (ValueError, struct.error, zlib.error) as failure:
                    damage(path, start, str(failure))
                    start = binary.find(MAGIC, start + 1)
                    continue
                for event in events:
                    write_event(event)
                start = end


def main():
    script = Path(__file__).resolve()
    packaged_dictionary = script.with_name(DICTIONARY_NAME)
    repository_dictionary = script.parents[1] / "src/main/resources/dev/gaboron/echo" / DICTIONARY_NAME
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", nargs="+", type=Path)
    parser.add_argument("--dictionary", type=Path,
                        default=packaged_dictionary if packaged_dictionary.exists() else repository_dictionary)
    args = parser.parse_args()
    dictionary = args.dictionary.read_bytes().replace(b"\r\n", b"\n").replace(b" ", b"\0").replace(b"\n", b"\0")
    failed = False

    def damage(path, offset, reason):
        nonlocal failed
        failed = True
        print(f"{path} @{offset} {reason}", file=sys.stderr)

    def write_event(event):
        print(json.dumps(event, ensure_ascii=True, separators=(",", ":")))

    for path in args.file:
        try:
            read_file(path, dictionary, write_event, damage)
        except OSError as failure:
            damage(path, 0, str(failure))
    return int(failed)


if __name__ == "__main__":
    raise SystemExit(main())
