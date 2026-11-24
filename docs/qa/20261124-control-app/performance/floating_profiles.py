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


def require_usb_observer(profile, *receipts):
    # Canonical JSON equality also rejects bool/float coercion in the tuple.
    require(isinstance(profile, dict)
            and json.dumps(profile, sort_keys=True, allow_nan=False)
            == json.dumps(USB_OBSERVER_PROFILE, sort_keys=True, allow_nan=False),
            "missing/unsupported exact USB observer profile")
    for receipt in receipts:
        require(receipt.get("verified_test_sha256") == USB_OBSERVER_PROFILE["observer_sha256"],
                "USB observer artifact/profile mismatch")
