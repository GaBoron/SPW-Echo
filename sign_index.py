import argparse
import os
from pathlib import Path
import subprocess


def default_signing_key():
    local_data = os.environ.get("LOCALAPPDATA")
    return Path(local_data, "SPW Echo Publisher", "report-index-ed25519.pem") if local_data else None


def sign_catalog(index, key):
    if key is None or not key.is_file():
        raise ValueError("publisher key unavailable, supply its path with --key")
    catalog = index.read_bytes()
    if len(catalog) > 128 * 1024 or not catalog.startswith((b"echo-reports-v1\n", b"echo-reports-v1\r\n")):
        raise ValueError("invalid Echo catalog")
    signer = subprocess.run(
        ["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", str(key), "-in", str(index)],
        check=True, stdout=subprocess.PIPE,
    )
    if len(signer.stdout) != 64 or catalog != index.read_bytes():
        raise ValueError("unexpected signature or the catalog changed while signing")
    return signer.stdout + catalog


def main():
    parser = argparse.ArgumentParser(description="Create the signed Echo catalog for CDN delivery.")
    parser.add_argument("--key", type=Path, default=default_signing_key(), help="Path to the publisher Ed25519 private key")
    args = parser.parse_args()
    index = Path(__file__).resolve().with_name("index.tsv")
    destination = index.with_name("index.signed")
    staged = destination.with_suffix(".pending-signed")
    try:
        data = sign_catalog(index, args.key)
    except (ValueError, OSError, subprocess.SubprocessError) as failure:
        parser.error(str(failure))
    staged.write_bytes(data)
    staged.replace(destination)


if __name__ == "__main__":
    main()
