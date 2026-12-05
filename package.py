"""Package a cover preview or a complete report for an edition."""
import argparse
from datetime import datetime
from hashlib import sha256
from io import BytesIO
from pathlib import Path
from sign_index import default_signing_key, sign_catalog
import re
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parent
HEADER = "echo-reports-v1"


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("period")
parser.add_argument("version")
parser.add_argument("release", nargs="?", help="Optional local ISO date-time")
parser.add_argument("--cover", action="store_true", help="Publish only the pre-release cover")
parser.add_argument("--output", type=Path, help="Stage a ZIP at this path")
parser.add_argument("--built", type=Path, help="Read a specific Studio build archive")
parser.add_argument("--register", type=Path, help="Register this existing verified ZIP")
parser.add_argument("--verified", type=Path, help="Receipt from echo-studio verify")
parser.add_argument("--key", type=Path, default=default_signing_key())
args = parser.parse_args()
if not re.fullmatch(r"[0-9]{4}(-(0[1-9]|1[0-2]))?", args.period):
    parser.error("invalid period")
if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,31}", args.version):
    parser.error("invalid version")
if args.cover and args.release:
    parser.error("cover previews do not have a report release date")
if args.release:
    try:
        release = datetime.fromisoformat(args.release)
    except ValueError:
        parser.error("release must be a local ISO date-time")
    year, _, month = args.period.partition("-")
    m = int(month) if month else 12
    end = datetime(int(year) + (m == 12), m % 12 + 1, 1)
    if release.tzinfo is not None or release < end:
        parser.error("release must be local and no earlier than the period end")

kind = "month" if len(args.period) > 4 else "year"
def build_package():
    built = args.built or ROOT / "build" / "report-preview" / "studio" / args.period / "preview.zip"
    if not built.is_file():
        parser.error("run echo-studio build for this edition first")
    data = BytesIO()
    with ZipFile(built) as source, ZipFile(data, "w") as package:
        names = set(source.namelist())
        artwork = {"cover.webp"} | (names & {"motion.webp", "cover.jar"})
        manifest = source.read("edition.properties").decode("utf-8")
        if args.cover:
            fields = re.compile(r"^\s*(schema|cover\.title|motion\.(frames|columns|frameMillis))\s*[:=]")
            manifest = "\n".join(line for line in manifest.splitlines() if fields.match(line)) + "\n"
        else:
            if "program.jar" not in names:
                parser.error("the build has no report program")
            artwork.add("program.jar")
            artwork.update(name for name in names if re.fullmatch(r"pages/[A-Za-z0-9_-]+\.webp", name))
        package.writestr(ZipInfo("edition.properties"), manifest.encode("utf-8"), ZIP_DEFLATED)
        for name in sorted(artwork):
            package.writestr(ZipInfo(name), source.read(name), ZIP_DEFLATED)
    bundle = data.getvalue()
    if len(bundle) > 32 * 1024 * 1024:
        parser.error("package exceeds the 32 MiB limit")
    return bundle


if args.register is None:
    if args.verified:
        parser.error("--verified is only used with --register")
    bundle = build_package()
    destination = args.output or ROOT / "build" / "studio-workspace" / "staged" / args.period / (
        args.version + ("-cover" if args.cover else "-report") + ".zip")
    if any(destination.resolve().is_relative_to(ROOT / folder) for folder in ("covers", "releases", "editions", "programs")):
        parser.error("stage the candidate outside the release and source directories")
    destination.parent.mkdir(parents=True, exist_ok=True)
    if not destination.exists():
        with destination.open("xb") as output:
            output.write(bundle)
    elif destination.read_bytes() != bundle:
        parser.error("candidate already exists with different bytes, use another version or destination")
    print(destination)
    raise SystemExit(0)

if args.verified is None:
    parser.error("--register requires the receipt from echo-studio verify")
bundle = args.register.read_bytes()
verification = dict(line.split("=", 1) for line in args.verified.read_text(encoding="utf-8").splitlines())
identity = {"period": args.period, "cover": str(args.cover).lower(), "sha256": sha256(bundle).hexdigest()}
if verification != identity:
    parser.error("verification does not match this ZIP and edition")

destination = ROOT / ("covers" if args.cover else "releases") / kind / args.period / (args.version + ".zip")
if destination.exists() and destination.read_bytes() != bundle:
    parser.error("version already published, choose a new version")

index = ROOT / "index.tsv"
rows = index.read_text(encoding="utf-8").splitlines()[1:] if index.exists() else []
entries = {}
comments = []
for row in rows:
    if row.startswith("#cover\t"):
        entries[(row.split("\t")[1], True)] = row
    elif row.startswith("#"):
        comments.append(row)
    elif row.strip():
        entries[(row.split("\t")[0], False)] = row
fields = [args.period, args.version, sha256(bundle).hexdigest()]
if args.release:
    fields.append(release.isoformat())
if args.cover:
    fields.insert(0, "#cover")
entries[(args.period, args.cover)] = "\t".join(fields)
catalog = ("\n".join([HEADER, *comments, *(entries[key] for key in sorted(entries))]) + "\n").encode("utf-8")
staged_index = index.with_suffix(".pending")
staged_signature = index.with_suffix(".pending-signed")
staged_index.write_bytes(catalog)
staged_signature.write_bytes(sign_catalog(staged_index, args.key))
destination.parent.mkdir(parents=True, exist_ok=True)
if not destination.exists():
    with destination.open("xb") as output:
        output.write(bundle)
staged_index.replace(index)
staged_signature.replace(index.with_suffix(".signed"))
print(destination.relative_to(ROOT))
