#!/usr/bin/env python3
"""Fail when a direct dependency or model has no approved licence on record.

Covers direct Gradle and Cargo dependencies, not transitive ones.
"""
import json
import re
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ALLOWED = {"Apache-2.0", "MIT", "MIT OR Apache-2.0", "BSD-3-Clause", "EPL-1.0", "JSON"}


def main():
    record = json.loads((ROOT / "tools" / "licenses.json").read_text())
    catalog = tomllib.loads((ROOT / "gradle" / "libs.versions.toml").read_text())
    needed = {lib["module"].split(":")[0] for lib in catalog["libraries"].values()}
    for manifest in (ROOT / "engine-rs" / "rust").glob("*/Cargo.toml"):
        deps = tomllib.loads(manifest.read_text()).get("dependencies", {})
        needed |= {f"crate:{n}" for n, v in deps.items()
                   if not (isinstance(v, dict) and "path" in v)}
    errors = [f"no licence recorded for {n}" for n in sorted(needed - record.keys())]
    errors += [f"{n}: licence {record[n]!r} is not approved"
               for n in sorted(needed & record.keys()) if record[n] not in ALLOWED]
    for line in (ROOT / "tools" / "models.tsv").read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        name, digest, licence, url = line.split("\t")
        if not re.fullmatch(r"[0-9a-f]{64}", digest):
            errors.append(f"{name}: bad SHA-256")
        if licence not in ALLOWED:
            errors.append(f"{name}: licence {licence!r} is not approved")
        if not url.startswith("https://") or "/latest/" in url:
            errors.append(f"{name}: URL must be HTTPS and versioned")
    if errors:
        sys.exit("\n".join(errors))
    print(f"Licences recorded for {len(needed)} direct dependencies and all models")


if __name__ == "__main__":
    main()
