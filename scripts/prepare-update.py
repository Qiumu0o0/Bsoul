"""Generate the update.json asset after building a release APK, from the project root."""

import json
import re
from pathlib import Path


def main():
    root = Path(__file__).resolve().parents[1]
    apk_dir = root / "app/build/outputs/apk/release"
    metadata = json.loads((apk_dir / "output-metadata.json").read_text(encoding="utf-8"))
    element = metadata["elements"][0]
    version = element["versionName"]
    apk = apk_dir / element["outputFile"]
    if metadata["applicationId"] != "com.smartledger" or not apk.is_file():
        raise ValueError("Build the Bsoul release APK first")
    notes = (root / "RELEASE.md").read_text(encoding="utf-8")
    section = re.search(rf"(?ms)^## v{re.escape(version)}[^\S\n]*\n(.*?)(?=^## |\Z)", notes)
    if section is None:
        raise ValueError(f"Missing v{version} notes in RELEASE.md")
    manifest = {
        "versionName": version,
        "releaseNotes": section.group(1).strip(),
        "apkUrl": f"https://github.com/Qiumu0o0/Bsoul/releases/download/v{version}/{apk.name}",
    }
    output = root / "build/release/update.json"
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Generated update.json for v{version}; upload it alongside {apk.name}.")


if __name__ == "__main__":
    main()
