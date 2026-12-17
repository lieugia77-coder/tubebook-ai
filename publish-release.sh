#!/usr/bin/env bash
set -euo pipefail

# One-command GitHub Release publisher for TubeBook AI (lieugia77-coder/tubebook-ai)
# Usage:
#   GITHUB_TOKEN="ghp_xxx" bash publish-release.sh "Ghi chú phiên bản mới"

REPO="${GITHUB_REPO:-lieugia77-coder/tubebook-ai}"
NOTES="${1:-Cập nhật mới của TubeBook AI}"

if [ -z "${GITHUB_TOKEN:-}" ]; then
    echo "ERROR: Hãy đặt biến môi trường GITHUB_TOKEN trước khi chạy."
    echo "Ví dụ: GITHUB_TOKEN=\"ghp_...\" bash publish-release.sh \"Mô tả cập nhật\""
    exit 1
fi

bash build.sh

VERSION="$(grep -oE 'versionName="[^"]+"' AndroidManifest.xml | head -n1 | cut -d'"' -f2)"
TAG="v${VERSION}"
APK_PATH="build/TubeBookAI.apk"

if [ ! -f "$APK_PATH" ]; then
    echo "ERROR: Không tìm thấy $APK_PATH"
    exit 1
fi

echo "==> Đang tạo GitHub Release ${TAG} trên ${REPO}..."
python3 - "$REPO" "$TAG" "$NOTES" "$APK_PATH" <<'PYEOF'
import os, sys, json, urllib.request, urllib.error

repo, tag, notes, apk_path = sys.argv[1:5]
token = os.environ["GITHUB_TOKEN"]
headers = {
    "Authorization": f"Bearer {token}",
    "Accept": "application/vnd.github+json",
    "User-Agent": "TubeBookAI-Publisher"
}

# Create or fetch existing release for tag
create_url = f"https://api.github.com/repos/{repo}/releases"
payload = json.dumps({
    "tag_name": tag,
    "name": f"TubeBook AI {tag}",
    "body": notes,
    "draft": False,
    "prerelease": False
}).encode("utf-8")

release = None
try:
    req = urllib.request.Request(create_url, data=payload, headers={**headers, "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=20) as r:
        release = json.loads(r.read().decode("utf-8"))
except urllib.error.HTTPError as e:
    if e.code == 422:
        req = urllib.request.Request(f"https://api.github.com/repos/{repo}/releases/tags/{tag}", headers=headers)
        with urllib.request.urlopen(req, timeout=20) as r:
            release = json.loads(r.read().decode("utf-8"))
    else:
        raise

# Delete existing TubeBookAI.apk asset if re-uploading
for asset in release.get("assets", []):
    if asset.get("name") == "TubeBookAI.apk":
        del_req = urllib.request.Request(asset["url"], method="DELETE", headers=headers)
        urllib.request.urlopen(del_req, timeout=20).read()

upload_url = release["upload_url"].split("{")[0] + "?name=TubeBookAI.apk"
with open(apk_path, "rb") as f:
    apk_bytes = f.read()

up_req = urllib.request.Request(
    upload_url,
    data=apk_bytes,
    headers={**headers, "Content-Type": "application/vnd.android.package-archive"}
)
with urllib.request.urlopen(up_req, timeout=60) as r:
    res = json.loads(r.read().decode("utf-8"))
print(f"Published {tag}: {res.get('browser_download_url')}")
PYEOF
