"""Package a cover preview or a complete report for an edition."""
import argparse
from datetime import datetime
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import json
from sign_index import default_signing_key, sign_catalog
import re
from zipfile import BadZipFile, ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parent
HEADER = "echo-reports-v1"


def require_provider(path, service_type):
    service = "META-INF/services/dev.gaboron.echo.reportapi." + service_type
    try:
        with ZipFile(path) as jar:
            providers = [line.partition("#")[0].strip() for line in jar.read(service).decode("utf-8").splitlines()]
    except (OSError, BadZipFile, KeyError, UnicodeError):
        parser.error(f"{path.name} must register one {service_type}")
    if sum(bool(provider) for provider in providers) != 1:
        parser.error(f"{path.name} must register one {service_type}")


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("period")
parser.add_argument("version")
parser.add_argument("release", nargs="?", help="Optional local ISO date-time")
parser.add_argument("--cover", action="store_true", help="Publish only the pre-release cover")
parser.add_argument("--output", type=Path, help="Stage a ZIP at this path")
parser.add_argument("--program-jar", type=Path, help="Use the compiled program from Studio")
parser.add_argument("--cover-jar", type=Path, help="Use the compiled cover from Studio")
parser.add_argument("--register", type=Path, help="Register this existing ZIP after Studio approval")
parser.add_argument("--approval", type=Path, help="Studio approval for the exact candidate bytes")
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
    source = ROOT / "editions" / kind / args.period
    if not all((source / file).is_file() for file in ("edition.properties", "cover.webp")):
        parser.error("source requires edition.properties and cover.webp")

    manifest = (source / "edition.properties").read_text(encoding="utf-8")
    artwork = ["cover.webp"]
    has_sheet = re.search(r"^[ \t]*motion\.frames[ \t]*[:=]", manifest, re.MULTILINE) is not None
    cover_program = args.cover_jar or source / "cover.jar"
    if (ROOT / "programs" / args.period / "src" / "cover").is_dir() and not cover_program.is_file():
        parser.error("build cover.jar from the edition's cover sources and place it in the edition directory")
    if cover_program.is_file():
        if has_sheet:
            parser.error("use one motion source, cover.jar or motion.frames")
        require_provider(cover_program, "ReportCoverMotion")
        artwork.append(cover_program.name)
    if has_sheet:
        if not (source / "motion.webp").is_file():
            parser.error("motion.frames requires motion.webp")
        artwork.append("motion.webp")

    if args.cover:
        fields = re.compile(r"^\s*(schema|cover\.title|motion\.(frames|columns|frameMillis))\s*[:=]")
        manifest = "\n".join(line for line in manifest.splitlines() if fields.match(line)) + "\n"
    else:
        require_provider(args.program_jar or source / "program.jar", "ReportProgram")
        artwork.append("program.jar")
        artwork.extend(file.relative_to(source).as_posix() for file in sorted((source / "pages").glob("*.webp")) if file.is_file())

    data = BytesIO()
    with ZipFile(data, "w") as package:
        for name in sorted(["edition.properties", *artwork]):
            artifact = {"program.jar": args.program_jar, "cover.jar": args.cover_jar}.get(name)
            contents = manifest.encode("utf-8") if name == "edition.properties" else (artifact or source / name).read_bytes()
            package.writestr(ZipInfo(name), contents, ZIP_DEFLATED)
    bundle = data.getvalue()
    if len(bundle) > 32 * 1024 * 1024:
        parser.error("package exceeds the 32 MiB limit")
    return bundle


if args.register is None:
    bundle = build_package()
    destination = args.output or ROOT / "build" / "studio-workspace" / "staged" / args.period / (
        args.version + ("-cover" if args.cover else "-report") + ".zip")
    destination.parent.mkdir(parents=True, exist_ok=True)
    if not destination.exists():
        with destination.open("xb") as output:
            output.write(bundle)
    elif destination.read_bytes() != bundle:
        parser.error("candidate already exists with different bytes, use another version or destination")
    print(destination)
    raise SystemExit(0)

if args.approval is None:
    parser.error("--register requires the Studio approval file")
bundle = args.register.read_bytes()
approval = json.loads(args.approval.read_text(encoding="utf-8"))
identity = {"period": args.period, "version": args.version, "cover": args.cover,
            "sha256": sha256(bundle).hexdigest(), "approved": True}
if not all(approval.get(key) == value for key, value in identity.items()):
    parser.error("approval does not match the exact ZIP, edition, kind and version")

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
