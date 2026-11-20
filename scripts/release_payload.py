"""Read APK metadata to reject the former credential bootstrap assets."""

import zipfile


CREDENTIAL_ASSETS = frozenset({"assets/control-mcp", "assets/control-chatgpt-tunnel"})


def require_credential_free_apk(apk):
    with zipfile.ZipFile(apk) as archive:
        if CREDENTIAL_ASSETS.intersection(archive.namelist()):
            raise ValueError("APK contains a bundled credential asset and cannot be distributed")
