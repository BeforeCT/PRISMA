"""Terbitkan dist/*.apk sebagai rilis GitHub dan unggah ke Gofile.

    GH_TOKEN=<token> python tools/rilis.py 0.12.0 "catatan rilis"

Token hanya dibaca dari lingkungan. Menolak jalan bila APK di dist/ bukan versi yang diminta.
"""
import json
import os
import subprocess
import sys
import urllib.request

REPO = "BeforeCT/PRISMA"
HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIST = os.path.join(HERE, "dist")


def call(url, data=None, method=None, kind="application/json", token=True):
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "prisma-rilis"}
    if token:
        headers["Authorization"] = "Bearer " + os.environ["GH_TOKEN"]
    if data is not None:
        headers["Content-Type"] = kind
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    with urllib.request.urlopen(req, timeout=300) as r:
        return json.loads(r.read() or b"{}")


def gofile(path, name):
    out = subprocess.run(["curl", "-sS", "-F", f"file=@{path};filename={name}", "https://upload.gofile.io/uploadfile"],
                         capture_output=True, text=True, timeout=600).stdout
    return json.loads(out)["data"]["downloadPage"]


def branch():
    """Cabang folder ini: PRISMA_BRANCH, atau isi berkas CABANG, atau main."""
    named = os.environ.get("PRISMA_BRANCH")
    if named:
        return named
    path = os.path.join(HERE, "CABANG")
    return open(path).read().strip() if os.path.exists(path) else "main"


def main():
    version, notes = sys.argv[1], sys.argv[2]
    br = branch()
    apks = sorted(f for f in os.listdir(DIST) if f.endswith(".apk"))
    aapt = os.path.join(os.environ["ANDROID_HOME"], "build-tools", "35.0.0", "aapt2")
    for f in apks:
        badge = subprocess.run([aapt, "dump", "badging", os.path.join(DIST, f)], capture_output=True, text=True).stdout
        if f"versionName='{version}'" not in badge:
            sys.exit(f"{f} bukan versi {version}")
    head = call(f"https://api.github.com/repos/{REPO}/commits/{br}")["sha"]
    rel = call(f"https://api.github.com/repos/{REPO}/releases", method="POST", data=json.dumps(
        {"tag_name": "v" + version, "target_commitish": head, "name": "Prisma " + version + ("" if br == "main" else " (eksperimen)"),
         "body": notes, "prerelease": br != "main"}).encode())
    print("rilis:", rel["html_url"], "pada", head[:7], "cabang", br)
    for f in apks:
        name = f.replace("app-", "prisma-" + version + "-").replace("-release", "")
        blob = open(os.path.join(DIST, f), "rb").read()
        up = call(f"https://uploads.github.com/repos/{REPO}/releases/{rel['id']}/assets?name={name}", data=blob,
                  method="POST", kind="application/vnd.android.package-archive")
        print("aset:", up["name"], up["size"])
    for arch in ("arm64-v8a", "universal"):
        print("gofile", arch + ":", gofile(os.path.join(DIST, f"app-{arch}-release.apk"), f"prisma-{version}-{arch}.apk"))


if __name__ == "__main__":
    main()
