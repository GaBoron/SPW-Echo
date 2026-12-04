"""Package the current artwork for one immutable report release."""
import argparse
from datetime import datetime
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parent
HEADER = "echo-reports-v1"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("period")
parser.add_argument("version")
parser.add_argument("release", nargs="?", help="Optional local ISO date-time")
args = parser.parse_args()
if not re.fullmatch(r"[0-9]{4}(-(0[1-9]|1[0-2]))?", args.period):
    parser.error("invalid period")
if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,31}", args.version):
    parser.error("invalid version")
if args.release:
    release = datetime.fromisoformat(args.release)
    year, _, month = args.period.partition("-")
    m = int(month) if month else 12
    end = datetime(int(year) + (m == 12), m % 12 + 1, 1)
    if release.tzinfo is not None or release < end:
        parser.error("release must be local and no earlier than the period end")

kind = "month" if len(args.period) > 4 else "year"
source = ROOT / "editions" / kind / args.period
if not all((source / file).is_file() for file in ("edition.properties", "cover.webp")):
    parser.error("source requires edition.properties and cover.webp")
data = BytesIO()
with ZipFile(data, "w") as package:
    for file in sorted(source.rglob("*")):
        if file.is_file():
            entry = ZipInfo(file.relative_to(source).as_posix())
            package.writestr(entry, file.read_bytes(), ZIP_DEFLATED)
bundle = data.getvalue()
if len(bundle) > 32 * 1024 * 1024:
    parser.error("package exceeds the 32 MiB limit")
destination = ROOT / "releases" / kind / args.period / (args.version + ".zip")
if destination.exists() and destination.read_bytes() != bundle:
    parser.error("version already published, choose a new version")
destination.parent.mkdir(parents=True, exist_ok=True)
if not destination.exists():
    destination.write_bytes(bundle)

index = ROOT / "index.tsv"
rows = index.read_text(encoding="utf-8").splitlines()[1:] if index.exists() else []
entries = {row.split("\t", 1)[0]: row for row in rows if row and not row.startswith("#")}
fields = [args.period, args.version, sha256(bundle).hexdigest()]
if args.release:
    fields.append(args.release)
entries[args.period] = "\t".join(fields)
index.write_text(HEADER + "\n" + "\n".join(entries[key] for key in sorted(entries)) + "\n", encoding="utf-8")
print(destination.relative_to(ROOT))
