"""Revalidate real packet bytes on every import; no deferred value can pass."""
from pathlib import Path
from prepare import SOURCE, LIBRARY, OBSERVER, BASELINE, read, validate_packet
HERE = Path(__file__).resolve().parent
ACTUAL = validate_packet(read(HERE / 'packet.json'))
APK = ACTUAL['signed_apk']['sha256']
SOURCE_HASHES = ACTUAL['files']['source-hashes.json']['sha256']
EVIDENCE = Path(ACTUAL['evidence_directory'])
