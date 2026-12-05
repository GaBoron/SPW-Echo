import argparse
import os
from pathlib import Path
import subprocess


def main():
    local_data = os.environ.get("LOCALAPPDATA")
    default_key = Path(local_data, "SPW Echo Publisher", "report-index-ed25519.pem") if local_data else None
    parser = argparse.ArgumentParser(description="Create the signed Echo catalog for CDN delivery.")
    parser.add_argument("--key", type=Path, default=default_key, help="Path to the publisher Ed25519 private key")
    args = parser.parse_args()
    if args.key is None or not args.key.is_file():
        parser.error("publisher key unavailable, supply its path with --key")

    index = Path(__file__).resolve().with_name("index.tsv")
    catalog = index.read_bytes()
    if len(catalog) > 128 * 1024 or not catalog.startswith((b"echo-reports-v1\n", b"echo-reports-v1\r\n")):
        parser.error("invalid Echo catalog")
    signer = subprocess.run(
        ["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", str(args.key), "-in", str(index)],
        check=True, stdout=subprocess.PIPE,
    )
    if len(signer.stdout) != 64 or catalog != index.read_bytes():
        parser.error("unexpected signature or the catalog changed while signing")
    destination = index.with_name("index.signed")
    staged = destination.with_suffix(".pending-signed")
    staged.write_bytes(signer.stdout + catalog)
    staged.replace(destination)


if __name__ == "__main__":
    main()
