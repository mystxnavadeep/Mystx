"""Read Android upgrade baselines from the public stable and prerelease feeds."""
import argparse
import json
import re
import subprocess

REPO = "mystxnavadeep/Mystx-Releases"
MAX_CODE = 2_100_000_000


def gh_bytes(*args):
    return subprocess.check_output(["gh", "api", *args])


def releases():
    pages = json.loads(gh_bytes("--paginate", "--slurp", f"repos/{REPO}/releases?per_page=100"))
    return [release for page in pages for release in page]


def read_code(release):
    assets = [a for a in release["assets"] if a["name"] == "versionCode.txt"]
    if len(assets) != 1 or not 0 < assets[0]["size"] <= 64:
        raise SystemExit("Missing or invalid versionCode.txt for " + release["tag_name"])
    value = gh_bytes(
        f"repos/{REPO}/releases/assets/{int(assets[0]['id'])}",
        "-H", "Accept: application/octet-stream"
    ).decode("ascii").strip()
    if not re.fullmatch(r"[0-9]+", value) or not 0 < int(value) < MAX_CODE:
        raise SystemExit("Unsupported Android version code for " + release["tag_name"])
    return int(value)


def published_code(items):
    # Each channel is monotonic independently. The most recent publication
    # across channels can still have a lower code than another channel's APK.
    heads = {}
    for item in items:
        if item["draft"] or not item["published_at"]:
            continue
        channel = "stable"
        if item["prerelease"]:
            channel = "ocr" if item["tag_name"].startswith("ocr-v16-") else "beta"
        if channel not in heads or item["published_at"] > heads[channel]["published_at"]:
            heads[channel] = item
    if "stable" not in heads:
        raise SystemExit("No published stable baseline available.")
    return max((read_code(item), item["tag_name"]) for item in heads.values())


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", type=int)
    args = parser.parse_args()
    floor, tag = published_code(releases())
    if args.check is not None:
        if not floor < args.check <= MAX_CODE:
            raise SystemExit(f"Candidate must exceed published version code {floor} ({tag}).")
        print(f"Upgrade check passed: {args.check} > {floor} ({tag})")
    else:
        count = int(subprocess.check_output(["git", "rev-list", "--count", "HEAD"]))
        code = max(count, floor + 1)
        if code > MAX_CODE:
            raise SystemExit("Android version code exhausted.")
        print(code)
