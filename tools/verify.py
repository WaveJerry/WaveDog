"""Verify the checked-in native policy or a WaveDog PvP release ZIP."""

import argparse
from hashlib import sha256
import json
from pathlib import Path, PurePosixPath
import zipfile


ROOT = Path(__file__).resolve().parents[1]


def expect(path, expected, files):
    actual = sha256(files(path)).hexdigest()
    if actual != expected:
        raise ValueError(f"SHA-256 mismatch: {path}")


def verify_source():
    root = ROOT / "work/wavedog-native"
    manifest = json.loads((root / "policy-manifest.json").read_bytes())

    def read(name):
        return (root / name).read_bytes()

    expect("policy-bootstrap.js", manifest["bootstrapSha256"], read)
    for path, digest in manifest["files"].items():
        expect(f"policy/{path}", digest, read)
    print(f"Verified native policy bootstrap and {len(manifest['files'])} source files")
    provenance = json.loads((ROOT / "docs/source-provenance.json").read_bytes())
    sources = provenance["mainServerUpdate"]["included"]
    extensions = provenance.get("practiceRevision", {})
    for path, digest in (sources | extensions).items():
        expect(path, digest, lambda name: (ROOT / name).read_bytes())
    print(f"Verified {len(sources.keys() - extensions.keys())} unchanged main-server files and {len(extensions)} practice revision files")


def verify_zip(path):
    with zipfile.ZipFile(path) as archive:
        names = [item.filename for item in archive.infolist() if not item.is_dir()]
        if len(names) != len(set(names)):
            raise ValueError("Duplicate files in ZIP")
        for name in names:
            p = PurePosixPath(name)
            if p.is_absolute() or ".." in p.parts or "\\" in name or ":" in name:
                raise ValueError(f"Unsafe path in ZIP: {name}")
        manifest = json.loads(archive.read("manifest.json"))
        expected = manifest["files"]
        if set(expected) != set(names) - {"manifest.json"}:
            raise ValueError("ZIP entries differ from the manifest")
        for name, digest in expected.items():
            expect(name, digest, archive.read)
        print(f"Verified {manifest['project']} ({len(expected)} files)")
        print("Actors: " + ", ".join(manifest["actors"]))


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("archive", type=Path, nargs="?")
    args = cli.parse_args()
    try:
        verify_zip(args.archive) if args.archive else verify_source()
    except (OSError, KeyError, ValueError, zipfile.BadZipFile) as error:
        cli.exit(1, f"Verification failed: {error}\n")


if __name__ == "__main__":
    main()
