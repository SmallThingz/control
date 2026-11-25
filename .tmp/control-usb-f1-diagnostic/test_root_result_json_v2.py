"""Offline JSON boundary controls; never run the reader's actual validate/main."""
import argparse
import importlib.util
from pathlib import Path
import socket
import subprocess
import sys
import unittest

sys.dont_write_bytecode = True


def forbidden(*args, **kwargs):
    raise AssertionError('network/process execution forbidden')


socket.socket = forbidden
socket.create_connection = forbidden
subprocess.Popen = forbidden


class JsonBoundary(unittest.TestCase):
    def read(self, name, text):
        path = fixtures / name
        with path.open('x') as stream:
            stream.write(text)
        return reader.load(path)

    def test_finite_nested_numbers(self):
        self.assertEqual(self.read('finite.json', '{"a":[1.25,-2.5,1e2],"n":7}'),
                         {'a': [1.25, -2.5, 100.0], 'n': 7})

    def test_positive_overflow_in_nested_array(self):
        with self.assertRaisesRegex(ValueError, '^nonfinite_json$'):
            self.read('positive-overflow.json', '{"a":[{"n":1e999}]}')

    def test_negative_overflow_in_nested_object(self):
        with self.assertRaisesRegex(ValueError, '^nonfinite_json$'):
            self.read('negative-overflow.json', '{"a":{"n":-1e999}}')

    def test_nonfinite_constants_still_rejected(self):
        for i, token in enumerate(('NaN', 'Infinity', '-Infinity')):
            with self.subTest(token=token), self.assertRaisesRegex(ValueError, '^nonfinite_json$'):
                self.read(f'constant-{i}.json', '{"n":' + token + '}')

    def test_duplicate_nested_keys_still_rejected(self):
        with self.assertRaisesRegex(ValueError, '^duplicate_json_key$'):
            self.read('duplicate.json', '{"a":{"n":1,"n":2}}')

    def test_object_requirement_unchanged(self):
        with self.assertRaisesRegex(ValueError, '^json_object_required$'):
            self.read('array.json', '[1.25]')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--reader', type=Path, required=True)
    parser.add_argument('--fixtures', type=Path, required=True)
    args = parser.parse_args()
    fixtures = args.fixtures.resolve()
    fixtures.mkdir(exist_ok=False)
    spec = importlib.util.spec_from_file_location('reader_under_test', args.reader)
    reader = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(reader)
    unittest.main(argv=[sys.argv[0], '-v'])
