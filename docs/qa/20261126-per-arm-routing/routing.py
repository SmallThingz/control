"""Offline, fixed A76/B26 routing. Never imports an operator or dispatches work.

Separate module objects/import namespaces, fixed before inspecting any input.
No sys.modules replacement, function replacement, or mutable identity selector.
"""
import argparse
import builtins
import hashlib
import json
from pathlib import Path
import sys
from types import MappingProxyType, ModuleType

LOCK_SHA256 = 'b5b38f292a90af4f82c9051544b168c9e60f41cdd44d57ba01bbe57c6076f937'
HERE = Path(__file__).resolve().parent
STDLIB = frozenset(('argparse', 'base64', 'gzip', 'hashlib', 'json', 'math',
                    'os', 'pathlib', 're', 'statistics', 'sys', 'tempfile'))


def pinned(spec):
    path = Path(spec['path'])
    if not path.is_absolute() or any(p.is_symlink() for p in (path, *path.parents)):
        raise ValueError('nonliteral or symlink code/evidence path')
    if path.stat().st_size != spec['bytes'] or spec['bytes'] > 131072:
        raise ValueError('pinned file size mismatch')
    raw = path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != spec['sha256']:
        raise ValueError('pinned file hash mismatch: ' + str(path))
    return raw


class FixedModule(ModuleType):
    def __setattr__(self, name, value):
        if self.__dict__.get('_sealed', False):
            raise TypeError('fixed module context')
        super().__setattr__(name, value)


class Context:
    """Private import cache per arm; builtins hook belongs only to new modules."""
    def __init__(self, role, specs):
        self.role = role
        self._specs = MappingProxyType(dict(specs))
        # Read/hash all code before executing any of it, including imports.
        self._sources = MappingProxyType({n: pinned(s) for n, s in specs.items()})
        self._modules = {}

    def _import(self, name, globals=None, locals=None, fromlist=(), level=0):
        if level:
            raise ImportError('relative import forbidden')
        if name in self._specs:
            return self.load(name)
        if name not in STDLIB:
            raise ImportError('unbound import: ' + name)
        return builtins.__import__(name, globals, locals, fromlist, level)

    def load(self, name):
        if name in self._modules:
            return self._modules[name]
        module = FixedModule('fixed_' + self.role + '.' + name)
        module.__file__ = self._specs[name]['path']
        module.__builtins__ = dict(vars(builtins), __import__=self._import)
        self._modules[name] = module
        exec(compile(self._sources[name], module.__file__, 'exec'), module.__dict__)
        module._sealed = True
        return module


class Router:
    def __init__(self):
        lock_path = HERE / 'LOCK.json'
        raw = lock_path.read_bytes()
        if hashlib.sha256(raw).hexdigest() != LOCK_SHA256:
            raise ValueError('routing lock mismatch')
        lock = json.loads(raw)
        contexts = {}
        for role in ('baseline', 'candidate'):
            arm = lock['arms'][role]
            specs = dict(lock['modules'], perf_wide_binding=arm['binding'])
            if role == 'candidate':
                specs['campaign'] = lock['campaign']
            context = Context(role, specs)
            records = context.load('analyze_recordings')
            profile_raw = pinned(arm['profile'])
            profile = records.strict_json(profile_raw)
            records.wide.require_profile(profile)
            if records.wide.canonical(profile) != profile_raw:
                raise ValueError('noncanonical arm profile')
            for name, spec in arm['evidence'].items():
                pinned(spec)
                if any(profile[name][k] != spec[k] for k in ('bytes', 'sha256')):
                    raise ValueError('profile/evidence identity mismatch')
            seal = records.strict_json(pinned(arm['receipt']))
            expected = arm['build']
            if (seal['signed_app']['sha256'] != expected['controlqa_app_sha256']
                    or seal['signed_test']['sha256'] != expected['controlqa_test_sha256']
                    or seal['app_source_commit'] != expected['controlqa_source_revision']
                    or seal['library_commit'] != expected['controlqa_library_revision']
                    or seal['test_source_commit'] != profile['test_source_revision']):
                raise ValueError('sealed arm identity mismatch')
            contexts[role] = context
        self._lock = lock
        self._contexts = MappingProxyType(contexts)
        self._candidate = contexts['candidate'].load('analyze_recordings')
        self._campaign = contexts['candidate'].load('campaign')

    def _exact_bound(self, root, supplied, expected):
        m = self._candidate
        m.require(isinstance(supplied, dict) and supplied.get('sha256') == expected['sha256'],
                  'wrong arm profile/receipt hash')
        path = m.bound_file(root, supplied, 131072)
        m.require(path.stat().st_size == expected['bytes'], 'wrong arm profile/receipt size')
        return path

    def validate_campaign(self, data, root):
        m = self._candidate
        m.require(data.get('per_arm_routing_sha256') == LOCK_SHA256, 'unbound per-arm routing')
        m.require('observer_profile' not in data, 'ambiguous legacy observer_profile')
        profiles = data.get('observer_profiles')
        m.require(type(profiles) is dict and set(profiles) == {'baseline', 'candidate'},
                  'exact two arm profiles required')
        m.require(data.get('floating_window_contract') == m.wide.VERSION,
                  'routing requires exact wide contract')
        m.require(data.get('intended_geometry') == '1000x782@0', 'routing geometry mismatch')
        for role in ('baseline', 'candidate'):
            arm = self._lock['arms'][role]
            self._exact_bound(root, profiles[role], arm['profile'])
            build = data['builds'][role]
            m.require(all(build.get(k) == v for k, v in arm['build'].items()), 'wrong sealed arm build')
            self._exact_bound(root, build['receipt'], arm['receipt'])
        m.require(self._lock['arms']['baseline']['build']['controlqa_test_sha256'] ==
                  self._lock['arms']['candidate']['build']['controlqa_test_sha256'],
                  'fixed arms require identical observer APK')

    def inspect_attempt(self, attempt, build, root, data_kind='android_capture',
                        intended_geometry=None, observer_profiles=None):
        m = self._candidate
        role = attempt['role']
        m.require(role in self._contexts, 'unknown arm role')
        arm = self._lock['arms'][role]
        m.require(all(build.get(k) == v for k, v in arm['build'].items()), 'wrong sealed arm build')
        spec = observer_profiles[role]
        profile_path = self._exact_bound(root, spec, arm['profile'])
        records = self._contexts[role].load('analyze_recordings')
        # Unmodified strict inspector always supplies failures/issues/internal blocks.
        out, internal = records.inspect_attempt(attempt, build, root, data_kind,
                                                intended_geometry, spec)
        out['per_arm_routing'] = dict(role=role, profile_sha256=arm['profile']['sha256'],
                                     routing_sha256=LOCK_SHA256, identity_receipts_valid=False)
        try:
            profile = records.wide.load_profile(profile_path)
            final = {}
            _, terminal, _, _, _ = records.read_transcript(
                records.bound_file(root, attempt['transcript']), final_results=final)
            records.wide.require_receipts(profile, terminal, final)
            records.require(terminal['qa_mode'] == attempt['mode'], 'arm attempt/receipt mode mismatch')
            records.require(terminal.get('perf_workload_version') == records.WORKLOAD_V3,
                            'per-arm route requires retained v3 workload')
            out['per_arm_routing']['identity_receipts_valid'] = True
        except (records.Invalid, ValueError, KeyError, TypeError, AttributeError, OSError) as error:
            out['issues'].append('per-arm identity receipts: ' + str(error))
        # An identity annotation is never a capture/metric result or acceptance.
        return out, internal

    def analyze(self, data, root):
        return self._campaign.analyze_campaign(data, root, self)


def main():
    from offline_guard import install
    install(HERE)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('campaign', type=Path)
    parser.add_argument('--evidence-root', required=True, type=Path)
    args = parser.parse_args()
    data = None
    try:
        router = Router()
        data = router._candidate.read_json(args.campaign)
        report = router.analyze(data, args.evidence_root.resolve(strict=True))
    except Exception as error:
        report = dict(status='invalid', campaign_issues=[str(error)],
                      physical_performance_acceptance=False, whole_app_acceptance=False,
                      failures=[{'id': a.get('id'), 'failures': a['failures']}
                                for a in data.get('attempts', []) if isinstance(a, dict) and a.get('failures')]
                      if isinstance(data, dict) else [])
    report['routing_sha256'] = LOCK_SHA256
    json.dump(report, sys.stdout, sort_keys=True, indent=2)
    print()
    return 1 if report['status'] == 'fail' else 0 if report['status'] == 'synthetic_test_only' else 2


if __name__ == '__main__':
    raise SystemExit(main())
