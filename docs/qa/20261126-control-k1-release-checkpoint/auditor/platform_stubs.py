"""Declaration-only recognition of minimal R8 API stubs; no runtime claim."""
import json
import re

SYNTHESIZED = '{"id":"com.android.tools.r8.synthesized"}'


def mapping_stubs(text):
    """Only identity-mapped classes with synthetic class + sole synthetic clinit.

    R8 can emit richer stubs. Those deliberately remain unrecognized here.
    A synthesized marker alone never permits a platform duplicate.
    """
    rows = {}
    current = None
    for line in text.splitlines():
        match = re.fullmatch(r'(\S+) -> (\S+):', line)
        if match:
            current = match.group(2)
            if current in rows:
                raise ValueError('Duplicate output class in mapping')
            rows[current] = [match.group(1), []]
        elif current is not None:
            rows[current][1].append(line.strip())
    expected = ['# ' + SYNTHESIZED, 'void <clinit>() -> <clinit>', '# ' + SYNTHESIZED]
    return {'L' + name.replace('.', '/') + ';' for name, (original, lines) in rows.items()
            if original == name and lines == expected}


def verify_mapping_identity(text, markers):
    ids = re.findall(r'^# pg_map_id: ([0-9a-f]{64})$', text, re.M)
    versions = re.findall(r'^# compiler_version: (\S+)$', text, re.M)
    if len(ids) != 1 or len(versions) != 1 or not markers:
        raise ValueError('Missing or ambiguous R8 mapping identity')
    for marker in markers:
        if (marker.get('pg-map-id') != ids[0] or marker.get('version') != versions[0]
                or marker.get('backend') != 'dex' or marker.get('compilation-mode') != 'release'):
            raise ValueError('DEX/mapping identity mismatch')
    return ids[0]


def classify_overlaps(app, platform, candidates):
    accepted, rejected = [], []
    for name in sorted(app.keys() & platform.keys()):
        a, p = app[name], platform[name]
        reasons = []
        if not name.startswith('Landroid/'):
            reasons.append('not_android_namespace')
        if name not in candidates:
            reasons.append('not_minimal_identity_mapped_synthetic')
        if a.access_flags not in (0x1001, 0x1601):
            reasons.append('unexpected_stub_flags')
        if not p.access_flags & 1:
            reasons.append('platform_not_public')
        if (a.access_flags & 0x200) != (p.access_flags & 0x200):
            reasons.append('class_interface_mismatch')
        if a.parents != p.parents:
            reasons.append('parent_mismatch')
        if a.fields or a.methods != {('<clinit>', '()V')}:
            reasons.append('not_clinit_only')
        row = {'class': name, 'app_flags': a.access_flags, 'platform_flags': p.access_flags,
               'app_parents': list(a.parents), 'platform_parents': list(p.parents), 'reasons': reasons}
        (rejected if reasons else accepted).append(row)
    return accepted, rejected
