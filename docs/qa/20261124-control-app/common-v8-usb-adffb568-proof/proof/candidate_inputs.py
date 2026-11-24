"""Retain validated e4 candidate provenance; bind the new USB observer separately."""
from pathlib import Path
import sys
OLD = Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof/attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e')
sys.path.append(str(OLD))
import prepare as original_prepare
SOURCE = original_prepare.SOURCE
LIBRARY = original_prepare.LIBRARY
BASELINE = original_prepare.BASELINE
OBSERVER = '9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
ACTUAL = original_prepare.validate_packet(original_prepare.read(OLD / 'packet.json'))
APK = ACTUAL['signed_apk']['sha256']
SOURCE_HASHES = ACTUAL['files']['source-hashes.json']['sha256']
EVIDENCE = Path(ACTUAL['evidence_directory'])
assert APK == 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
