"""Prepare APK parts locally. Never sends a Telegram message or installs an APK."""
import argparse
import base64
import hashlib
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile


def prepare(apk, channel, sdk_tools, signer, output, critical):
    if output.exists():
        raise ValueError("Select a new output directory")
    with zipfile.ZipFile(apk) as archive:
        abis = {name.split("/")[1] for name in archive.namelist() if name.startswith("lib/") and name.endswith(".so")}
    if not {"x86", "x86_64", "armeabi-v7a", "arm64-v8a"} <= abis:
        raise ValueError("Use the universal APK for this channel")
    subprocess.run([str(sdk_tools / "apksigner.bat"), "verify", str(apk)], check=True)
    metadata = subprocess.check_output([str(sdk_tools / "aapt.exe"), "dump", "badging", str(apk)], encoding="utf-8")
    info = re.search(r"^package: name='com\.skryon\.shield' versionCode='(\d+)' versionName='(\d+\.\d+\.\d+)'", metadata)
    if not info or "application-debuggable" in metadata:
        raise ValueError("Expected the signed, non-debuggable Skryon release package")
    code, version = info.groups()
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").digest()
    url = f"https://updates.skryon.ru/v1/{channel}/download/{digest.hex()}"
    prefix = "m" if channel == "android" else "t"
    chunk_size = 18 * 1024**2
    length = apk.stat().st_size
    if not 0 < length <= 512 * 1024**2:
        raise ValueError("Unsupported APK size")
    n = (length + chunk_size - 1) // chunk_size
    encoded = base64.b32encode(digest).decode().lower().rstrip("=")
    cmd = ["dotnet", "run", "--project", str(signer), "-c", "Release", "--"]
    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        folder = Path(tmp) / "telegram"
        folder.mkdir()
        manifest = folder / f"{prefix}{code}.json"
        subprocess.run(cmd + ["sign", str(apk), code, version, url, str(manifest)] +
                       (["--allow-critical"] if critical else []), check=True)
        subprocess.run(cmd + ["verify", str(apk), str(manifest)], check=True)
        with apk.open("rb") as stream:
            for index in range(1, n + 1):
                (folder / f"{prefix}000{index:03}{n:03}{encoded}.skpart").write_bytes(stream.read(chunk_size))
        folder.rename(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("channel", choices=["android", "android-tv"])
    parser.add_argument("--sdk-tools", type=Path, required=True)
    parser.add_argument("--signer", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--allow-critical", action="store_true")
    args = parser.parse_args()
    prepare(args.apk, args.channel, args.sdk_tools, args.signer, args.output, args.allow_critical)
