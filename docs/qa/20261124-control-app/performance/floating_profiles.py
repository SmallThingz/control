"""Approved floating tuples and the separate exact USB observer identity.

These bindings identify retained producer/proof receipts; they do not replay the
proof or authorize device use. Target-app identity keeps its existing meaning.
"""
import json

from analyze import require

USB_V4 = "external-floating-fresh-v4"
PROFILES = {
    "external-floating-fresh-v2": ((1220, 1952, 464, 0, 0), (1220, 1830, 464, 3, 0)),
    "external-floating-fresh-v3": ((1220, 1952, 464, 0, 0), (1220, 1830, 464, 1, 0), (1220, 1830, 464, 3, 0)),
    USB_V4: ((1000, 1600, 421, 0, 0),),
}
USB_OBSERVER_PROFILE = {
    "schema": "control-floating-observer-profile-v1",
    "window_contract": USB_V4,
    "geometry": [1000, 1600, 421, 0, 0],
    "observer_source_commit": "dd3080a48a7a317eb1b7935ba13021ab46a8fe1a",
    "observer_sha256": "a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6",
    "observer_library_commit": "e17bec64e38a2d4f1758f993dc1199a57b321a1a",
    "observer_build_target_source_commit": "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9",
    "observer_build_target_sha256": "f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e",
    "signed_audit_sha256": "2a981122915728486a4f47af7acddca74e0e27da72b24efcbeca556b63d2d389",
    "two_app_identity_proof_sha256": "3746256d50f577dc9795a09156e069e4bdf29d43517a3b11998604ea6b786ce8",
}
USB_LOOKUP_OBSERVER_PROFILE = {
    "schema": "control-floating-observer-profile-v1",
    "window_contract": USB_V4,
    "geometry": [1000, 1600, 421, 0, 0],
    "observer_source_commit": "adffb568dc02518e9e5538bf7fd04a9063756d4e",
    "observer_sha256": "9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f",
    "observer_library_commit": "e17bec64e38a2d4f1758f993dc1199a57b321a1a",
    "observer_build_target_source_commit": "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9",
    "observer_build_target_sha256": "f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e",
    "signed_audit_sha256": "3a8e694093670b1ef0f23102c8ef05e16bd375aa095b62c3c625147792ed2838",
    "two_app_identity_proof_sha256": "ab0bd91252b8a5c144d38a38edd130a5fa537ba162247aba030e6cc475044fb3",
}
USB_F1_OBSERVER_PROFILE = {
    "schema": "control-floating-observer-profile-v1",
    "window_contract": USB_V4,
    "geometry": [1000, 1600, 421, 0, 0],
    "observer_source_commit": "adffb568dc02518e9e5538bf7fd04a9063756d4e",
    "observer_sha256": "9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f",
    "observer_library_commit": "e17bec64e38a2d4f1758f993dc1199a57b321a1a",
    "observer_build_target_source_commit": "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9",
    "observer_build_target_sha256": "f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e",
    "signed_audit_sha256": "3a8e694093670b1ef0f23102c8ef05e16bd375aa095b62c3c625147792ed2838",
    "two_app_identity_proof_sha256": "9c378e6b6122a814995687f59ab493d4062d1774a7fc1a19376b6bba6b3f2b52",
}


def require_usb_observer(profile, *receipts):
    # Canonical JSON equality also rejects bool/float coercion in the tuple.
    require(isinstance(profile, dict)
            and any(json.dumps(profile, sort_keys=True, allow_nan=False)
                    == json.dumps(approved, sort_keys=True, allow_nan=False)
                    for approved in (USB_OBSERVER_PROFILE, USB_LOOKUP_OBSERVER_PROFILE, USB_F1_OBSERVER_PROFILE)),
            "missing/unsupported exact USB observer profile")
    for receipt in receipts:
        require(receipt.get("verified_test_sha256") == profile["observer_sha256"],
                "USB observer artifact/profile mismatch")
