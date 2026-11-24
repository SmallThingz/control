#!/usr/bin/env python3
"""Small adversarial controls for resolved-model provenance binding."""
import copy
import gzip
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import assemble_acceptance as a


class DependencyControls(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='acceptance-control-', dir=Path(__file__).parent)
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)
        self.jar = self.directory / 'original.jar'
        self.jar.write_bytes(b'SYNTHETIC SHA binding fixture; no class parsing is performed in this layer')
        mapping = self.directory / 'mapping.gz'
        with gzip.open(mapping, 'wb') as stream:
            stream.write(b'SYNTHETIC MAPPING CONTROL')
        capture = self.directory / 'capture.json'
        capture.write_text('{"synthetic_control":true}')
        names = ('uiQa-artifact-libraries.xml', 'uiQa-artifact-dependencies.xml')
        (self.directory / names[0]).write_text('<libraries><library name="kept" jars="/rd/kept.jar"/><library name="other" jars="/rd/other.jar"/></libraries>')
        (self.directory / names[1]).write_text('<dependencies><package roots="kept"/></dependencies>')
        worktree = '/mnt/downloads/dev/ai/control/.worktree/onboarding-final-rd'
        self.spec = dict(capture_receipt=a.pin(capture), source_commit=a.SOURCE, source_worktree=worktree,
                         source_hashes_sha256=a.SOURCE_HASHES, mapping_sha256=hashlib.sha256(b'SYNTHETIC MAPPING CONTROL').hexdigest(),
                         models={n: dict(**a.pin(self.directory / n), rd_path=worktree + '/app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel/' + n) for n in names},
                         runtime_jars={'/rd/kept.jar': a.review.sha(self.jar)})
        self.base = dict(artifacts={'candidate.mapping': a.pin(mapping), 'helper': a.pin('/workspace/control/scripts/qa_shared_abi.py')},
                         shared_jars=[dict(baseline_path=str(self.jar), sha256=a.review.sha(self.jar), provided_review_types=['Lsample/Kept;'])])

    def test_resolved_root_matches(self):
        self.assertTrue(a.dependency_evidence(self.spec, self.base)['verified'])

    def test_stale_source_rejected(self):
        self.spec['source_commit'] = '1ac4a807c2f8713865abb00ea3dfb2fcac234016'
        with self.assertRaisesRegex(ValueError, 'source'):
            a.dependency_evidence(self.spec, self.base)

    def test_stale_mapping_rejected(self):
        self.spec['mapping_sha256'] = '0' * 64
        with self.assertRaisesRegex(ValueError, 'mapping'):
            a.dependency_evidence(self.spec, self.base)

    def test_compile_only_jar_rejected(self):
        self.spec['runtime_jars'] = {'/rd/other.jar': a.review.sha(self.jar)}
        with self.assertRaisesRegex(ValueError, 'runtime lacks'):
            a.dependency_evidence(self.spec, self.base)

    def test_changed_jar_rejected(self):
        self.spec['runtime_jars']['/rd/kept.jar'] = '0' * 64
        with self.assertRaisesRegex(ValueError, 'runtime lacks'):
            a.dependency_evidence(self.spec, self.base)

    def test_changed_model_rejected(self):
        (self.directory / 'uiQa-artifact-dependencies.xml').write_text('<dependencies><package roots="other"/></dependencies>')
        with self.assertRaisesRegex(ValueError, 'Changed bound'):
            a.dependency_evidence(self.spec, self.base)

    def test_wrong_checkout_rejected(self):
        self.spec['models']['uiQa-artifact-libraries.xml']['rd_path'] = '/old/uiQa-artifact-libraries.xml'
        with self.assertRaisesRegex(ValueError, 'final app resolved model'):
            a.dependency_evidence(self.spec, self.base)


if __name__ == '__main__':
    unittest.main()
