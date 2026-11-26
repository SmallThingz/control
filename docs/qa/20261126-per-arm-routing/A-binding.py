"""Exact pending perf-wide pair. Never adds a tuple to legacy PROFILES.

PROFILE_SHA256 pins canonical JSON bytes (indent=2, sort_keys=True, trailing LF).
It remains None until the new signed pair, source freeze and ABI provenance join.
"""
import hashlib
import json
import re
from pathlib import Path
from analyze import require, strict_json

VERSION = 'external-floating-perf-wide-short-v1'
GEOMETRY = (1000, 782, 421, 0, 0)
SELECTION = 'dev.aicore.app.phone.qa.ControlPhysicalPerfTest'
CONTRACT = 'control-physical-perf-v2'
MODES = ('perf-active', 'perf-record')
CERT = '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
PROFILE_SHA256 = '3a91c6965b091e34038606171e55980776137718188f447e12eab1ee5947896f'
SOURCE = '76d0d7f771733a52bbcd2f5a058f7606fb26ac22'
APP_SOURCE = '76d0d7f771733a52bbcd2f5a058f7606fb26ac22'
TEST_SOURCE = '76d0d7f771733a52bbcd2f5a058f7606fb26ac22'
LIBRARY = '6ef55ae2dd4b34fad92ff48ea5eff8d8f712e409'
FIELDS = {'schema','window_contract','geometry','app_sha256','test_sha256','app_bytes','test_bytes',
          'app_source_revision','test_source_revision','operator_source_revision','library_revision','certificate_sha256','pair_handoff','signed_pair_abi',
          'checker_provenance','producer_source_freeze','production_equivalence','unchanged_workload_sha256','unchanged_metrics_sha256'}


def canonical(profile):
    return (json.dumps(profile, indent=2, sort_keys=True, allow_nan=False)+'\n').encode()


def hexvalue(value, size):
    return type(value) is str and re.fullmatch('[0-9a-f]{'+str(size)+'}', value) is not None


def require_profile(profile):
    require(PROFILE_SHA256 is not None and SOURCE is not None and LIBRARY is not None and APP_SOURCE is not None and TEST_SOURCE is not None, 'perf-wide pair/source unbound')
    require(type(profile) is dict and set(profile) == FIELDS, 'perf-wide profile fields')
    require(hashlib.sha256(canonical(profile)).hexdigest() == PROFILE_SHA256, 'perf-wide profile pin')
    require(profile['schema'] == 'control-perf-wide-exact-pair-v1' and profile['window_contract'] == VERSION,
            'perf-wide profile schema/version')
    require(type(profile['geometry']) is list and all(type(x) is int for x in profile['geometry'])
            and tuple(profile['geometry']) == GEOMETRY, 'perf-wide geometry')
    require(profile['operator_source_revision'] == SOURCE and hexvalue(SOURCE,40)
            and profile['app_source_revision'] == APP_SOURCE and hexvalue(APP_SOURCE,40)
            and profile['test_source_revision'] == TEST_SOURCE and hexvalue(TEST_SOURCE,40)
            and profile['library_revision'] == LIBRARY and hexvalue(LIBRARY,40), 'perf-wide source')
    require(profile['certificate_sha256'] == CERT, 'perf-wide certificate')
    for name in ('app_sha256','test_sha256','unchanged_workload_sha256','unchanged_metrics_sha256'):
        require(hexvalue(profile[name],64), 'perf-wide hash '+name)
    require(profile['app_sha256'] != profile['test_sha256'], 'perf-wide distinct APKs')
    for name in ('app_bytes','test_bytes'):
        require(type(profile[name]) is int and profile[name] > 0, 'perf-wide size')
    for name in ('pair_handoff','signed_pair_abi','checker_provenance','producer_source_freeze','production_equivalence'):
        d=profile[name]
        require(type(d) is dict and set(d)=={'path','sha256','bytes'} and type(d['path']) is str and d['path']
                and hexvalue(d['sha256'],64) and type(d['bytes']) is int and d['bytes']>0, 'perf-wide evidence '+name)
    return profile


def load_profile(path):
    raw=Path(path).read_bytes(); profile=strict_json(raw)
    require(raw==canonical(profile), 'canonical perf-wide profile required')
    return require_profile(profile)


def require_receipts(profile, *receipts):
    require_profile(profile)
    require(bool(receipts), 'perf-wide identity receipts missing')
    first_mode=receipts[0].get('qa_mode')
    expected={'qa_contract':CONTRACT,'qa_selection':SELECTION,'qa_mode':first_mode,
              'physical_window_contract':VERSION,'qa_target_package':'app.smallthingz.control.uiqa.cloud',
              'verified_app_sha256':profile['app_sha256'],'verified_test_sha256':profile['test_sha256'],
              'verified_certificate_sha256':CERT,'operator_source_revision':SOURCE,'operator_library_revision':LIBRARY}
    require(first_mode in MODES,'perf-wide mode')
    for receipt in receipts:
        require(type(receipt) is dict and all(receipt.get(k)==v for k,v in expected.items()),'perf-wide identity mismatch')


def require_tuple(version, selected, profile, *receipts):
    require(version==VERSION and all(type(x) is int for x in selected) and tuple(selected)==GEOMETRY,
            'perf-wide exact version/tuple')
    require_receipts(profile,*receipts)
