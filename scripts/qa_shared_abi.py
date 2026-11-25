#!/usr/bin/env python3
"""Generate the uiQa external ABI with TraceReferences; check APK DEX linkage.

Offline only. Reads existing lint dependency models, classfiles and APKs; never
invokes Gradle, a compiler, a device or a network client. The DEX check proves
type/member-descriptor presence and direct parent-class package access, not
member access, invocation behavior, class-loader identity or reflection.
"""
import argparse
from dataclasses import dataclass, field
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile


@dataclass
class Definition:
    parents: tuple = ()
    methods: set = field(default_factory=set)
    fields: set = field(default_factory=set)
    annotation: bool = False
    access_flags: int = 0x1


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def descriptor_types(value):
    return set(re.findall(r'L[^;<>]+;', value))


def classfile(data):
    """Read declarations and symbolic type references, including annotations."""
    if data[:4] != b'\xca\xfe\xba\xbe':
        raise ValueError('Not a classfile')
    pos = 8

    def read(fmt):
        nonlocal pos
        result = struct.unpack_from('>' + fmt, data, pos)
        pos += struct.calcsize('>' + fmt)
        return result

    count, = read('H')
    cp = [None] * count
    i = 1
    while i < count:
        tag, = read('B')
        if tag == 1:
            length, = read('H')
            cp[i] = data[pos:pos + length].decode('utf-8', errors='replace')
            pos += length
        elif tag in (7, 8, 16, 19, 20):
            cp[i] = (tag, *read('H'))
        elif tag in (9, 10, 11, 12, 17, 18):
            cp[i] = (tag, *read('HH'))
        elif tag in (3, 4):
            read('I')
        elif tag in (5, 6):
            read('Q')
            i += 1
        elif tag == 15:
            read('BH')
        else:
            raise ValueError(f'Unknown classfile constant tag {tag}')
        i += 1

    def name(index):
        value = cp[cp[index][1]]
        return value if value.startswith('[') else 'L' + value + ';'

    flags, this, parent = read('HHH')
    parents = [name(parent)] if parent else []
    count, = read('H')
    parents.extend(name(read('H')[0]) for _ in range(count))

    def attributes():
        nonlocal pos
        count, = read('H')
        for _ in range(count):
            _, size = read('HI')
            pos += size

    def members():
        count, = read('H')
        result = set()
        for _ in range(count):
            _, member, descriptor = read('HHH')
            result.add((cp[member], cp[descriptor]))
            attributes()
        return result

    fields, methods = members(), members()
    refs = set()
    for index, value in enumerate(cp):
        if isinstance(value, str):
            refs.update(descriptor_types(value))
        elif isinstance(value, tuple) and value[0] == 7:
            refs.update(descriptor_types(name(index)))
    return name(this), Definition(tuple(parents), methods, fields, bool(flags & 0x2000), flags), refs


def jar_definitions(paths):
    definitions, refs = {}, set()
    for path in paths:
        with zipfile.ZipFile(path) as archive:
            for entry in archive.namelist():
                if not entry.endswith('.class') or entry.startswith('META-INF/'):
                    continue
                name, definition, types = classfile(archive.read(entry))
                if name in definitions and definitions[name] != definition:
                    raise ValueError('Conflicting class definitions: ' + name)
                definitions[name] = definition
                refs.update(types)
    return definitions, refs


def dex(data):
    """DEX 035-040 tables/declarations, across all APK dex files; no text dumps."""
    if data[:8] not in [f'dex\n{v:03d}\0'.encode() for v in range(35, 41)]:
        raise ValueError('Unsupported DEX version')
    if struct.unpack_from('<I', data, 40)[0] != 0x12345678:
        raise ValueError('Unsupported DEX byte order')

    def uleb(pos):
        value = 0
        for shift in range(0, 35, 7):
            byte = data[pos]
            pos += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value, pos
        raise ValueError('Invalid ULEB128')

    def table(header, fmt):
        count, offset = struct.unpack_from('<II', data, header)
        size = struct.calcsize('<' + fmt)
        return [struct.unpack_from('<' + fmt, data, offset + i * size) for i in range(count)]

    strings = []
    for offset, in table(56, 'I'):
        _, start = uleb(offset)
        strings.append(data[start:data.index(b'\0', start)].decode('utf-8', errors='replace'))
    types = [strings[index] for index, in table(64, 'I')]

    def type_list(offset):
        if not offset:
            return ()
        count, = struct.unpack_from('<I', data, offset)
        return tuple(types[struct.unpack_from('<H', data, offset + 4 + 2 * i)[0]] for i in range(count))

    prototypes = ['(' + ''.join(type_list(args)) + ')' + types[result]
                  for _, result, args in table(72, 'III')]
    fields = [(types[owner], strings[name], types[kind]) for owner, kind, name in table(80, 'HHI')]
    methods = [(types[owner], strings[name], prototypes[proto]) for owner, proto, name in table(88, 'HHI')]
    definitions = {}
    for owner, flags, parent, interfaces, _, _, class_data, _ in table(96, 'IIIIIIII'):
        parents = (() if parent == 0xffffffff else (types[parent],)) + type_list(interfaces)
        definition = Definition(parents, annotation=bool(flags & 0x2000), access_flags=flags)
        if class_data:
            sizes, pos = [], class_data
            for _ in range(4):
                count, pos = uleb(pos)
                sizes.append(count)
            for group, count in enumerate(sizes):
                index = 0
                for _ in range(count):
                    delta, pos = uleb(pos)
                    index += delta
                    _, pos = uleb(pos)  # access flags
                    if group >= 2:
                        _, pos = uleb(pos)  # code offset
                        definition.methods.add(methods[index][1:])
                    else:
                        definition.fields.add(fields[index][1:])
        definitions[types[owner]] = definition
    return definitions, set(types), set(methods), set(fields)


def apk(path):
    definitions, types, methods, fields = {}, set(), set(), set()
    with zipfile.ZipFile(path) as archive:
        entries = [n for n in archive.namelist() if re.fullmatch(r'classes(?:[2-9]|[1-9][0-9]+)?\.dex', n)]
        if not entries:
            raise ValueError('APK has no DEX definitions')
        for entry in sorted(entries):
            ds, ts, ms, fs = dex(archive.read(entry))
            if definitions.keys() & ds.keys():
                raise ValueError('Duplicate DEX class definition')
            definitions.update(ds)
            types.update(ts)
            methods.update(ms)
            fields.update(fs)
    return definitions, types, methods, fields


def resolves(definitions, owner, member, kind, visited=None):
    visited = set() if visited is None else visited
    if owner in visited or owner not in definitions:
        return False
    visited.add(owner)
    definition = definitions[owner]
    if member in getattr(definition, kind):
        return True
    if kind == 'methods' and member[0] in ('<init>', '<clinit>'):
        return False
    return any(resolves(definitions, p, member, kind, visited) for p in definition.parents)


def inheritance_access_errors(program, definitions):
    """Check actual superclass/interface edges in both app and test DEX.

    A public child cannot make a package-private parent accessible across
    packages. Symbol presence alone missed this when R8 relocated a Kotlin
    collection implementation while retaining its non-public ABI ancestor.
    Matching package names do not prove runtime class-loader identity.
    """
    errors = []
    for child, definition in sorted(program.items()):
        for parent in definition.parents:
            target = definitions.get(parent)
            if (target is not None and not target.access_flags & 0x1
                    and child.rpartition('/')[0] != parent.rpartition('/')[0]):
                errors.append(dict(child=child, parent=parent,
                                   child_access_flags=definition.access_flags,
                                   parent_access_flags=target.access_flags))
    return errors


def package_access_pins(definitions, kept):
    """Preserve names along non-public ABI inheritance edges, not members.

    R8 may merge intermediate implementations before repackaging descendants.
    Derive the entire affected same-package chain from original classfiles,
    rather than guessing the surviving optimized class from a crash mapping.
    A public class is the boundary: its descendants can move independently.
    """
    children = {}
    for child, definition in definitions.items():
        for parent in definition.parents:
            children.setdefault(parent, set()).add(child)
    pending = [name for name in kept if name in definitions
               and not definitions[name].access_flags & 0x1]
    visited, pins = set(), set()
    while pending:
        parent = pending.pop()
        if parent in visited:
            continue
        visited.add(parent)
        for child in children.get(parent, ()):
            if child.rpartition('/')[0] != parent.rpartition('/')[0]:
                raise ValueError('Original target has inaccessible parent: ' + child + ' -> ' + parent)
            if child not in kept:
                pins.add(child)
            if not definitions[child].access_flags & 0x1:
                pending.append(child)
    return sorted(pins)


# These five AndroidX delegation overloads are inherited hidden framework APIs,
# absent from android.jar. They are reported separately, never called by this
# checker, and never treated as evidence of device support.
HIDDEN_OWNER = 'Landroidx/test/internal/runner/hidden/ExposedInstrumentationApi;'
HIDDEN_ARGUMENTS = (
    'Landroid/app/Activity;Landroid/content/Intent;I',
    'Landroid/app/Activity;Landroid/content/Intent;ILandroid/os/Bundle;',
    'Landroid/app/Activity;Landroid/content/Intent;ILandroid/os/Bundle;Landroid/os/UserHandle;',
    'Landroid/app/Fragment;Landroid/content/Intent;ILandroid/os/Bundle;',
    'Ljava/lang/String;Landroid/content/Intent;ILandroid/os/Bundle;',
)
HIDDEN_METHODS = {(HIDDEN_OWNER, 'execStartActivity',
                   '(Landroid/content/Context;Landroid/os/IBinder;Landroid/os/IBinder;' + args +
                   ')Landroid/app/Instrumentation$ActivityResult;') for args in HIDDEN_ARGUMENTS}

# VM-defined DEX metadata annotations are not runtime dependency classes and
# are absent from the public SDK stubs. Enumerate them; do not exempt dalvik.*.
VM_METADATA = {'Ldalvik/annotation/' + name + ';' for name in (
    'AnnotationDefault', 'EnclosingClass', 'EnclosingMethod', 'InnerClass',
    'MemberClasses', 'MethodParameters', 'Signature', 'SourceDebugExtension', 'Throws',
)}


def check(args):
    platform, _ = jar_definitions(platform_jars(args.android_jar))
    app, _, _, _ = apk(args.app_apk)
    tests, types, methods, fields = apk(args.test_apk)
    if app.keys() & tests.keys():
        raise ValueError('App/test DEX define duplicate classes')
    definitions = {**platform, **app, **tests}
    inaccessible_parents = inheritance_access_errors({**app, **tests}, definitions)
    missing_types = sorted({t for value in types for t in descriptor_types(value)
                            if t not in definitions and t not in VM_METADATA})
    missing_methods = sorted(m for m in methods if m not in HIDDEN_METHODS and
                             not (m[0].startswith('[') and m[1:] == ('clone', '()Ljava/lang/Object;')) and
                             not resolves(definitions, m[0], m[1:], 'methods'))
    missing_fields = sorted(f for f in fields if not resolves(definitions, f[0], f[1:], 'fields'))
    report = dict(app_sha256=sha(args.app_apk), test_sha256=sha(args.test_apk),
                  missing_types=missing_types, missing_methods=missing_methods, missing_fields=missing_fields,
                  inaccessible_parents=inaccessible_parents,
                  sdk_hidden_methods_unverified=sorted(methods & HIDDEN_METHODS),
                  vm_metadata_types=sorted(types & VM_METADATA),
                  platform_jars={str(p): sha(p) for p in platform_jars(args.android_jar)},
                  app_classes=len(app), test_classes=len(tests),
                  scope='DEX symbolic type/member presence with superclass/interface lookup and direct parent package access; not member access, class-loader identity, invocation kind, reflection or execution')
    report['passed'] = not (missing_types or missing_methods or missing_fields or inaccessible_parents)
    Path(args.output).write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({k: len(report[k]) for k in ('missing_types', 'missing_methods', 'missing_fields', 'inaccessible_parents')}, sort_keys=True))
    return 0 if report['passed'] else 1


def platform_jars(android):
    root = Path(android).parent
    return [Path(android), root / 'optional/android.test.base.jar', root / 'optional/android.test.runner.jar']


def runtime_model(directory):
    directory = Path(directory)
    libraries = ET.parse(directory / 'uiQa-artifact-libraries.xml').getroot()
    jars = {x.attrib['name']: x.attrib.get('jars', '').split(os.pathsep) for x in libraries}
    package = ET.parse(directory / 'uiQa-artifact-dependencies.xml').getroot().find('package')
    # Use resolved runtime roots, not every library in the compile model (which
    # also records superseded versions and test-visible main dependencies).
    return {n: jars[n] for n in package.attrib['roots'].split(',') if jars[n] != ['']}


def allowed_diagnostic(message):
    if message in {
        'Missing class com.google.errorprone.annotations.' + name
        for name in ('CanIgnoreReturnValue', 'MustBeClosed', 'InlineMe')
    }:
        return True  # compile-only annotations already documented by AndroidX
    if message in (
        'Missing class java.lang.invoke.StringConcatFactory',
        'Missing method java.lang.invoke.CallSite java.lang.invoke.StringConcatFactory.makeConcatWithConstants(java.lang.invoke.MethodHandles$Lookup, java.lang.String, java.lang.invoke.MethodType, java.lang.String, java.lang.Object[])',
    ):
        return True  # javac concat bootstrap, lowered by D8; absent from APK refs
    prefix = ('Missing method android.app.Instrumentation$ActivityResult '
              'androidx.test.internal.runner.hidden.ExposedInstrumentationApi.execStartActivity('
              'android.content.Context, android.os.IBinder, android.os.IBinder, ')
    return message in {prefix + ending + ')' for ending in (
        'android.app.Activity, android.content.Intent, int',
        'android.app.Activity, android.content.Intent, int, android.os.Bundle',
        'android.app.Activity, android.content.Intent, int, android.os.Bundle, android.os.UserHandle',
        'android.app.Fragment, android.content.Intent, int, android.os.Bundle',
        'java.lang.String, android.content.Intent, int, android.os.Bundle',
    )}


HEADER = '''# Generated by scripts/qa_shared_abi.py generate. Attach ONLY to uiQa.
# Exact shared dependency boundary referenced by the compiled test harness and
# its retained AndroidX/JUnit support classes; no app-wide or package-wide keep.
# TraceReferences resolves inherited members; descriptor/annotation types are
# supplemented from source classfiles. Exact class-only, allowshrinking pins
# preserve package access beneath non-public ABI ancestors; no member wildcard.
# Regenerate after test/dependency changes; audit both resulting APKs with check.
'''


def generate(args):
    app, tests = runtime_model(args.app_model), runtime_model(args.test_model)
    sources = sorted({p for n, paths in tests.items() if n not in app for p in paths})
    # Project dependencies and the tested app's own classes may have no jars
    # attribute in AGP's runtime model. Bind their actual task outputs explicitly;
    # do not fabricate model membership or weaken missing-definition diagnostics.
    explicit_targets = [str(Path(p).resolve(strict=True)) for p in args.target_jar]
    if any(not Path(p).is_file() or not zipfile.is_zipfile(p) for p in explicit_targets):
        raise ValueError('Explicit target must be an existing class JAR')
    targets = sorted({p for paths in app.values() for p in paths} | set(explicit_targets))
    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=True)
    classes = sorted(Path(args.test_classes).rglob('*.class'))
    if not classes:
        raise ValueError('No compiled test classfiles; compile them in the root build first')
    scratch = Path(__file__).resolve().parents[1] / '.tmp'
    scratch.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='control-qa-abi-', dir=scratch) as temp:
        source_jar = Path(temp) / 'test-classes.jar'
        with zipfile.ZipFile(source_jar, 'w') as archive:
            for path in classes:
                info = zipfile.ZipInfo(path.relative_to(args.test_classes).as_posix())
                archive.writestr(info, path.read_bytes())
        source_defs, source_types = jar_definitions([source_jar, *sources])
        target_defs, _ = jar_definitions(targets)
        if source_defs.keys() & target_defs.keys():
            raise ValueError('Overlapping test-only and main dependency classes; review dependency model')
        command = [args.java, '-Xmx1g', '-cp', args.trace_jar,
                   'com.android.tools.r8.tracereferences.TraceReferences', '--keep-rules',
                   '--map-diagnostics:MissingDefinitionsDiagnostic', 'error', 'warning']
        for path in platform_jars(args.android_jar):
            command += ['--lib', str(path)]
        for path in [source_jar, *sources]:
            command += ['--source', str(path)]
        for path in targets:
            command += ['--target', str(path)]
        command += ['--output', str(output / 'trace.pro')]
        result = subprocess.run(command, capture_output=True, text=True)
        diagnostic = result.stdout + result.stderr
        (output / 'trace.log').write_text(diagnostic)
        messages = re.findall(r'^(?:Warning: )?(Missing (?:class|method|field) .+?) \(referenced from:', diagnostic, re.M)
        if result.returncode or any(not allowed_diagnostic(m) for m in messages):
            raise ValueError('Unresolved TraceReferences diagnostics; inspect trace.log')
        if diagnostic.strip() and (not messages or any(
                not (line.startswith(('Warning: Missing ', 'Missing ')) or not line.strip())
                for line in diagnostic.splitlines())):
            raise ValueError('Unexpected TraceReferences output; inspect trace.log')
        rules = (output / 'trace.pro').read_text()
        kept = {'L' + n.replace('.', '/') + ';' for n in re.findall(r'^-keep (?:class|interface|enum|@interface) ([^ {]+)', rules, re.M)}
        supplemental = sorted((source_types & target_defs.keys()) - kept)
        for name in supplemental:
            kind = '@interface' if target_defs[name].annotation else 'class'
            rules += '-keep ' + kind + ' ' + name[1:-1].replace('/', '.') + ' {\n}\n'
        access_pins = package_access_pins(target_defs, kept | set(supplemental))
        if access_pins:
            rules += '# Same-package descendants of non-public ABI ancestors; no members retained.\n'
        for name in access_pins:
            definition = target_defs[name]
            kind = '@interface' if definition.annotation else ('interface' if definition.access_flags & 0x200 else 'class')
            rules += '-keep,allowshrinking ' + kind + ' ' + name[1:-1].replace('/', '.') + ' {\n}\n'
        (output / 'rules.pro').write_text(HEADER + rules)
        report = dict(tool_sha256=sha(args.trace_jar), script_sha256=sha(__file__),
                      source_classfiles=len(classes),
                      compiled_test_classes={p.relative_to(args.test_classes).as_posix(): sha(p) for p in classes},
                      platform_jars={str(p): sha(p) for p in platform_jars(args.android_jar)},
                      models={str(Path(d) / f): sha(Path(d) / f)
                              for d in (args.app_model, args.test_model)
                              for f in ('uiQa-artifact-libraries.xml', 'uiQa-artifact-dependencies.xml')},
                      sources={p: sha(p) for p in sources}, targets={p: sha(p) for p in targets},
                      explicit_target_jars={p: sha(p) for p in explicit_targets},
                      test_classes_sha256=sha(source_jar),
                      source_dependencies=sorted(set(tests) - set(app)),
                      kept_types=len(kept) + len(supplemental) + len(access_pins),
                      referenced_abi_types=len(kept) + len(supplemental),
                      supplemental_types=supplemental, package_access_pins=access_pins,
                      accepted_non_runtime_diagnostics=messages,
                      rules_sha256=sha(output / 'rules.pro'))
        (output / 'inputs.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({'kept_types': report['kept_types'], 'supplemental_types': supplemental}))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest='mode', required=True)
    gen = modes.add_parser('generate')
    for name in ('app-model', 'test-model', 'test-classes', 'trace-jar', 'java'):
        gen.add_argument('--' + name, required=True)
    gen.add_argument('--target-jar', action='append', default=[],
                     help='Actual tested app/project class JAR absent from runtime model jars; repeatable')
    audit = modes.add_parser('check')
    for name in ('app-apk', 'test-apk'):
        audit.add_argument('--' + name, required=True)
    for mode in (gen, audit):
        mode.add_argument('--android-jar', required=True)
        mode.add_argument('--output', required=True)
    args = parser.parse_args()
    return generate(args) if args.mode == 'generate' else check(args)


if __name__ == '__main__':
    raise SystemExit(main())
