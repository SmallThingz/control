from pathlib import Path
import json, hashlib
SOURCE='fa370c215c4c441ea05ada59a601b2ed08c8e484'
LIBRARY='a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'
OBSERVER='9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
BASELINE='eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79'
APK='e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53'
SOURCE_HASHES='946355929c6b9159a56bbc9262791f2cb52d7ec0360090e93ab8a8ba2936cf67'
EVIDENCE=Path('/mnt/downloads/dev/ai/control/.worktree/f1-icon-density-qa-rd/.tmp/qa-build-f1-icon-density-20261124/packet')
assert hashlib.sha256((EVIDENCE/'source-hashes.json').read_bytes()).hexdigest()==SOURCE_HASHES
