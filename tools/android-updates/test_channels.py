"""Run with PYTHONPATH pointing at the patched publisher modules. Uses only test keys."""
import base64
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
import latest_api
import release_core


class Channels(unittest.TestCase):
    def test_isolation_and_escalation(self):
        key = ec.generate_private_key(ec.SECP256R1())
        pub = base64.b64encode(key.public_key().public_bytes(serialization.Encoding.DER,
                              serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
        def sign(text):
            return base64.b64encode(key.sign(text.encode(), ec.ECDSA(hashes.SHA256()))).decode()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apk = root / "example.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("AndroidManifest.xml", b"fixture")
            sha = hashlib.sha256(apk.read_bytes()).hexdigest()
            for channel in ("android", "android-tv"):
                store = root / "private" / channel
                (store / "archive").mkdir(parents=True)
                url = f"https://updates.skryon.ru/v1/{channel}/download/{sha}"
                canonical = f"skryon-{channel}-update-v1\nversion_code=42\nversion=2.1.16\ndownload_url={url}\nsha256={sha}"
                manifest = dict(versionCode=42, version="2.1.16", sha256=sha, downloadUrl=url,
                                signature=sign(canonical), updateType="critical",
                                policySignature=sign(canonical+"\nupdate_type=critical"))
                data = json.dumps(manifest).encode()
                with self.assertRaises(ValueError):
                    latest_api.validate(data, pub, "windows")
                other = "android-tv" if channel == "android" else "android"
                with self.assertRaises(ValueError):
                    latest_api.validate(data, pub, other)
                manager = release_core.ReleaseStore(root / "stage" / channel, store, enabled=True, channel=channel)
                def publish(dest, src, blob, channel):
                    return latest_api.publish_locked(dest, src, blob, pub, channel)
                with patch.object(release_core, "PUBLISHER_PUBLIC_SPKI", pub), patch.object(release_core,"publish_locked",publish):
                    manager.stage_manifest(data, "SkryonRelease-42.json")
                    encoded = base64.b32encode(bytes.fromhex(sha)).decode().lower().rstrip("=")
                    part = root / "part"
                    part.write_bytes(apk.read_bytes())
                    manager.stage_chunk_file(f"s000001001{encoded}.skpart", part)
                    manager.publish(sha, "normal")
                    self.assertNotIn("updateType", latest_api.latest(store, pub, channel)[1])
                    manager.publish(sha, "critical")
                    self.assertEqual(latest_api.latest(store,pub,channel)[1]["updateType"],"critical")
                    with self.assertRaises(release_core.ReleaseError):
                        manager.publish(sha,"normal")
            self.assertFalse((root / "private" / "current.json").exists())


if __name__ == "__main__":
    unittest.main()
