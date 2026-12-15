"""Audit a currently published Android update over HTTPS without installing it."""

import base64
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from urllib.request import HTTPRedirectHandler, Request, build_opener


HOST = "https://updates.skryon.ru/v1"
PACKAGE = "com.skryon.shield"
MAX_APK_SIZE = 512 * 1024 * 1024


class RejectRedirects(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request(url):
    return build_opener(RejectRedirects()).open(
        Request(url, headers={"Accept-Encoding": "identity"}), timeout=20
    )


def verify_signature(directory, message, signature):
    (directory / "signed").write_bytes(message.encode("utf-8"))
    (directory / "signature").write_bytes(base64.b64decode(signature, validate=True))
    subprocess.run(
        ["openssl", "dgst", "-sha256", "-keyform", "DER",
         "-verify", "update-key.der", "-signature", "signature", "signed"],
        cwd=directory, check=True, capture_output=True,
    )


def verify_channel(channel, build_tools, directory):
    with request(f"{HOST}/{channel}/latest") as response:
        raw = response.read(12289)
        if response.status == 204 and not raw:
            raise ValueError(f"{channel}: HTTP 204, no signed offer available for the package audit")
        if response.status != 200 or len(raw) > 12288:
            raise ValueError(f"{channel}: unexpected update manifest response, HTTP {response.status}")
    offer = json.loads(raw)
    code, version, digest, url = (
        offer[key] for key in ("versionCode", "version", "sha256", "downloadUrl")
    )
    if (type(code) is not int or not 0 < code <= 2147483647
            or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version)
            or not re.fullmatch(r"[0-9a-f]{64}", digest)
            or url != f"{HOST}/{channel}/download/{digest}"):
        raise ValueError("invalid manifest version or download identity")
    canonical = (f"skryon-{channel}-update-v1\nversion_code={code}\nversion={version}"
                 f"\ndownload_url={url}\nsha256={digest}")
    verify_signature(directory, canonical, offer["signature"])
    if "updateType" in offer or "policySignature" in offer:
        if offer.get("updateType") != "critical":
            raise ValueError("invalid update policy")
        verify_signature(directory, canonical + "\nupdate_type=critical", offer["policySignature"])
    print(f"{channel}: valid production manifest signature, version {version} ({code})", flush=True)

    apk = directory / "published.apk"
    hashed = hashlib.sha256()
    written = 0
    with request(url) as response, apk.open("wb") as stream:
        size = int(response.headers["Content-Length"])
        if response.status != 200 or not 0 < size <= MAX_APK_SIZE:
            raise ValueError("invalid package response length")
        while chunk := response.read(65536):
            written += len(chunk)
            if written > size:
                raise ValueError("package exceeded declared length")
            hashed.update(chunk)
            stream.write(chunk)
    if written != size or hashed.hexdigest() != digest:
        raise ValueError("package size or digest differed from signed manifest")
    signer = subprocess.check_output(
        [build_tools / "apksigner", "verify", "--print-certs", apk], text=True
    )
    signer_digest = re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", signer)
    metadata = subprocess.check_output([build_tools / "aapt", "dump", "badging", apk], text=True)
    expected = f"package: name='{PACKAGE}' versionCode='{code}' versionName='{version}'"
    if not metadata.startswith(expected + " ") or not signer_digest:
        raise ValueError("certificate or APK package metadata did not match")
    print(f"{channel}: APK verified, {size} bytes, SHA-256 {digest}, signer SHA-256 {','.join(signer_digest)}")


if __name__ == "__main__":
    channel, tools = sys.argv[1:]
    if channel not in {"android", "android-tv"}:
        raise ValueError("unsupported channel")
    source = Path("app/src/main/java/com/v2ray/ang/update/AndroidUpdates.kt").read_text()
    key = re.search(r'private const val KEY = "([A-Za-z0-9+/=]+)"', source).group(1)
    with tempfile.TemporaryDirectory(prefix="skryon-published-update-") as name:
        directory = Path(name)
        (directory / "update-key.der").write_bytes(base64.b64decode(key, validate=True))
        verify_channel(channel, Path(tools), directory)
