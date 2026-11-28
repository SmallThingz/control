#!/usr/bin/env node
/** Inspect already-built APKs; this does not build, install, or prove device behavior. */
import { openSync, readSync, closeSync, statSync, writeFileSync, realpathSync, existsSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { basename, dirname, join, resolve } from 'node:path';
import { homedir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { openArchive, requireCredentialFreeApk, inspectCurrentControlPayload } from './release-payload.mjs';

export function sha256(path) {
  const digest = createHash('sha256'), fd = openSync(path, 'r'), chunk = Buffer.alloc(1024 * 1024);
  try {
    let size;
    while ((size = readSync(fd, chunk, 0, chunk.length, null))) digest.update(chunk.subarray(0, size));
  } finally { closeSync(fd); }
  return digest.digest('hex');
}
export function certificateDigest(value) {
  const normalized = value.replace(/[:\s]/g, '').toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(normalized)) throw new Error('Expected certificate must be a SHA-256 digest');
  return normalized;
}
export function elfLoadSegments(data) {
  if (data.length < 64 || !data.subarray(0, 4).equals(Buffer.from([127, 69, 76, 70])) || ![1, 2].includes(data[5])) {
    throw new Error('Invalid native ELF header');
  }
  const endian = data[5] === 1 ? 'LE' : 'BE';
  const u16 = offset => data['readUInt16' + endian](offset);
  const u32 = offset => data['readUInt32' + endian](offset);
  const u64 = offset => data['readBigUInt64' + endian](offset);
  let offset, size, count, expectedSize, fields, read;
  if (data[4] === 2) {
    offset = u64(32); size = u16(54); count = u16(56); expectedSize = 56;
    fields = [8, 16, 48]; read = u64;
  } else if (data[4] === 1) {
    offset = BigInt(u32(28)); size = u16(42); count = u16(44); expectedSize = 32;
    fields = [4, 8, 28]; read = at => BigInt(u32(at));
  } else throw new Error('Unsupported native ELF class');
  if (size < expectedSize || count === 0 || offset + BigInt(size * count) > BigInt(data.length)) throw new Error('Invalid native ELF program headers');
  const segments = [];
  for (let index = 0; index < count; index++) {
    const start = Number(offset) + index * size;
    if (u32(start) !== 1) continue;
    const [fileOffset, address, alignment] = fields.map(field => read(start + field));
    if (alignment < 16384n || (alignment & (alignment - 1n)) !== 0n || fileOffset % 16384n !== address % 16384n) {
      throw new Error('Native PT_LOAD segment is not 16 KiB aligned');
    }
    // BigInts preserve ELF64 values exactly; normal APK offsets stay JSON numbers.
    const jsonInteger = value => value <= BigInt(Number.MAX_SAFE_INTEGER) ? Number(value) : JSON.rawJSON(value.toString());
    segments.push({ offset: jsonInteger(fileOffset), address: jsonInteger(address), alignment: jsonInteger(alignment) });
  }
  if (!segments.length) throw new Error('Native ELF has no loadable segments');
  return segments;
}
export function nativeInventory(apk) {
  const archive = openArchive(apk), names = archive.namelist(), libraries = [];
  if (names.length !== new Set(names).size) throw new Error('APK contains duplicate ZIP entries');
  for (const item of archive.infolist()) {
    if (!/^lib\/[^/]+\/[^/]+\.so$/.test(item.filename)) continue;
    if (item.file_size > 256 * 1024 * 1024) throw new Error('Native library exceeds audit memory bound');
    const dataOffset = archive.dataOffset(item);
    if (item.compress_type === 0 && dataOffset % 16384) throw new Error('Stored native library is not 16 KiB ZIP aligned');
    const data = archive.read(item), segments = elfLoadSegments(data), abi = item.filename.split('/')[1];
    const machine = data[data[5] === 1 ? 'readUInt16LE' : 'readUInt16BE'](18);
    const expected = { 'arm64-v8a': [2, 183], x86_64: [2, 62], 'armeabi-v7a': [1, 40], x86: [1, 3] }[abi];
    if (!expected || expected[0] !== data[4] || expected[1] !== machine) throw new Error('Native ELF architecture does not match its APK ABI directory');
    libraries.push({
      path: item.filename, bytes: item.file_size, compressed_bytes: item.compress_size,
      zip_method: item.compress_type, zip_data_offset: dataOffset, abi, elf_machine: machine, load_segments: segments,
    });
  }
  return libraries;
}
export function tool(command, runner = spawnSync) {
  const result = runner(command[0], command.slice(1), { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
  if (result.error) throw new Error(`${basename(command[0])} could not run (${result.error.code || 'execution error'})`);
  if (result.status !== 0) throw new Error(`${basename(command[0])} failed with exit ${result.status ?? result.signal}`);
  return result.stdout;
}
export function manifestBoolean(manifest, name) {
  const escaped = name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const pattern = new RegExp(`\\bandroid:${escaped}(?:\\(|=)`);
  const lines = manifest.split(/\r?\n/).filter(line => pattern.test(line));
  if (!lines.length) return false;
  if (lines.length !== 1) throw new Error(`Duplicate android:${name} manifest flag`);
  const value = lines[0].slice(lines[0].indexOf('=') + 1).trim();
  const match = /^\(type 0x(1[0-9a-f])\)0x([0-9a-f]+)$/i.exec(value);
  if (!match) throw new Error(`Unrecognized android:${name} manifest flag`);
  return BigInt('0x' + match[2]) !== 0n;
}
export function shellProfileable(manifest) {
  const lines = manifest.split(/\r?\n/), starts = [], parents = [];
  for (const [index, line] of lines.entries()) {
    const element = /^(\s*)E: ([^\s(]+)/.exec(line);
    if (!element) continue;
    const indent = element[1].length;
    while (parents.length && parents.at(-1)[0] >= indent) parents.pop();
    if (element[2] === 'profileable') {
      if (parents.map(([, name]) => name).join('/') !== 'manifest/application') throw new Error('profileable must be a direct application child');
      starts.push(index);
    }
    parents.push([indent, element[2]]);
  }
  if (!starts.length) return false;
  if (starts.length !== 1) throw new Error('Duplicate profileable manifest element');
  const start = starts[0], indent = /^\s*/.exec(lines[start])[0].length;
  let end = start + 1;
  while (end < lines.length && /^\s*/.exec(lines[end])[0].length > indent) end++;
  const block = lines.slice(start + 1, end).join('\n');
  if (/^\s*E:/m.test(block)) throw new Error('profileable cannot contain child elements');
  const enabled = !/\bandroid:enabled(?:\(|=)/.test(block) || manifestBoolean(block, 'enabled');
  return enabled && manifestBoolean(block, 'shell');
}
const CERTIFICATE_FIELDS = new Set(['certificate DN', 'certificate SHA-256 digest', 'certificate SHA-1 digest', 'certificate MD5 digest']);
const PROFILE_FIELDS = new Set([...CERTIFICATE_FIELDS, 'key algorithm', 'key size (bits)', 'public key SHA-256 digest', 'public key SHA-1 digest', 'public key MD5 digest']);
const LINEAGE_CAPABILITIES = new Set(['installed data', 'shared UID', 'permission', 'rollback', 'auth']);
const sameSet = (a, b) => a.size === b.size && [...a].every(value => b.has(value));
export function rotationIdentity(signatures, lineage, expected, previous) {
  if (expected == null || expected === previous) throw new Error('Rotation requires distinct expected current and previous certificates');
  const profiles = new Map(), schemes = new Map(), signerCounts = [];
  let verified = 0;
  for (const line of signatures.split(/\r?\n/)) {
    if (!line) continue;
    if (line === 'Verifies') { verified++; continue; }
    const scheme = /^Verified using (v[\d.]+) scheme \([^\n]+\): (true|false)$/.exec(line);
    if (scheme) {
      if (schemes.has(scheme[1])) throw new Error('Duplicate verified signature scheme');
      schemes.set(scheme[1], scheme[2] === 'true');
      continue;
    }
    if (line === 'Verified for SourceStamp: false') continue;
    const count = /^Number of signers: (\d+)$/.exec(line);
    if (count) { signerCounts.push(Number(count[1])); continue; }
    const record = /^(V3\.[01]) Signer: \(minSdkVersion=(\d+), maxSdkVersion=(\d+)\) (.+?): (.+)$/.exec(line);
    if (!record || !PROFILE_FIELDS.has(record[4])) throw new Error('Unexpected rotation signer profile or certificate output');
    const bounds = [record[1], Number(record[2]), Number(record[3])], key = bounds.join('/');
    if (!profiles.has(key)) profiles.set(key, { bounds, fields: new Map() });
    const { fields } = profiles.get(key);
    if (fields.has(record[4])) throw new Error('Duplicate rotation signer profile field');
    fields.set(record[4], record[5]);
  }
  const validSchemes = new Set([...schemes].filter(([, valid]) => valid).map(([key]) => key));
  if (verified !== 1 || signerCounts.length !== 1 || signerCounts[0] !== 1 || !sameSet(validSchemes, new Set(['v3', 'v3.1']))) {
    throw new Error('Rotation requires one verified signer and only v3/v3.1 schemes');
  }
  if (profiles.size !== 2) throw new Error('Rotation must have exactly two signer profiles');
  const current = profiles.get('V3.1/33/2147483647');
  const legacy = [...profiles.values()].filter(({ bounds: b }) => b[0] === 'V3.0' && b[1] >= 1 && b[1] <= 28 && b[2] === 32);
  if (!current || legacy.length !== 1) throw new Error('Rotation signer SDK bounds do not match API 28/33 policy');
  for (const [profile, digest] of [[current, expected], [legacy[0], previous]]) {
    if (!profile.fields.get('certificate DN') || (profile.fields.get('certificate SHA-256 digest') || '').toLowerCase() !== digest) {
      throw new Error('Rotation profile certificate does not match the expected digest');
    }
  }
  const signers = [];
  for (const line of lineage.split(/\r?\n/)) {
    if (!line) continue;
    const record = /^Signer #(\d+) in lineage (.+?): (.+)$/.exec(line);
    if (record) {
      const number = Number(record[1]);
      if (number !== signers.length) {
        if (number !== signers.length + 1 || number > 2) throw new Error('Unexpected embedded lineage signer order or count');
        signers.push({ fields: new Map(), capabilities: new Map() });
      }
      if (!signers.length || !CERTIFICATE_FIELDS.has(record[2]) || signers.at(-1).fields.has(record[2])) throw new Error('Unexpected or duplicate embedded lineage certificate field');
      signers.at(-1).fields.set(record[2], record[3]);
      continue;
    }
    const capability = /^Has (.+?) capability\s*: (true|false)$/.exec(line);
    if (!capability || !signers.length || !LINEAGE_CAPABILITIES.has(capability[1]) || signers.at(-1).capabilities.has(capability[1])) throw new Error('Unexpected or duplicate embedded lineage capability');
    signers.at(-1).capabilities.set(capability[1], capability[2] === 'true');
  }
  if (signers.length !== 2) throw new Error('Embedded lineage must have exactly two certificates');
  for (const [index, { fields, capabilities }] of signers.entries()) {
    if (!fields.get('certificate DN') || (fields.get('certificate SHA-256 digest') || '').toLowerCase() !== [previous, expected][index]) throw new Error('Embedded lineage certificate order does not match old-to-new rotation');
    if (!sameSet(new Set(capabilities.keys()), LINEAGE_CAPABILITIES) || !capabilities.get('installed data')) throw new Error('Embedded lineage requires installed data capability and complete capabilities');
  }
  return {
    previous_certificate_sha256: previous,
    lineage: signers.map(({ fields, capabilities }) => ({ certificate_sha256: fields.get('certificate SHA-256 digest').toLowerCase(), capabilities: Object.fromEntries(capabilities) })),
    profiles: [...profiles.values()].sort((a, b) => a.bounds[0].localeCompare(b.bounds[0]) || a.bounds[1] - b.bounds[1] || a.bounds[2] - b.bounds[2]).map(({ bounds, fields }) => ({
      scheme: bounds[0], min_sdk: bounds[1], max_sdk: bounds[2], certificate_sha256: fields.get('certificate SHA-256 digest').toLowerCase(),
    })),
  };
}
export function signingIdentity(apksigner, apk, expected, previous = null, runTool = tool) {
  const signatures = runTool([String(apksigner), 'verify', '--verbose', '--print-certs', String(apk)]);
  let rotation = null, digest;
  if (previous !== null) {
    const lineage = runTool([String(apksigner), 'lineage', '--in', String(apk), '--print-certs']);
    rotation = rotationIdentity(signatures, lineage, expected, previous);
    digest = expected;
  } else {
    const digests = new Set([...signatures.matchAll(/certificate SHA-256 digest: ([0-9a-fA-F]{64})/g)].map(match => match[1]));
    if (!/^Number of signers: 1$/m.test(signatures) || digests.size !== 1) throw new Error('APK must have exactly one verified signing certificate');
    digest = [...digests][0].toLowerCase();
    if (expected != null && digest !== expected) throw new Error('APK signing certificate does not match the expected digest');
  }
  return [digest, [...signatures.matchAll(/certificate DN: (.+)/g)].map(match => match[1]), rotation];
}
export function audit(apk, sdk, expected, production, packageName, version, previous = null, runTool = tool) {
  requireCredentialFreeApk(apk);
  const tools = join(sdk, 'build-tools', '37.0.0');
  const [digest, subjects, rotation] = signingIdentity(join(tools, 'apksigner'), apk, expected, previous, runTool);
  if (production && subjects.some(subject => /(?:^|,)\s*CN\s*=\s*Android\s*Debug\s*(?:,|$)/i.test(subject))) throw new Error('Production APK uses an Android debug certificate');
  const badging = runTool([join(tools, 'aapt'), 'dump', 'badging', apk]);
  const line = badging.split(/\r?\n/).find(line => line.startsWith('package: ')) || '';
  const values = Object.fromEntries([...line.matchAll(/(\w+)='([^']*)'/g)].map(match => [match[1], match[2]]));
  if (!values.name || values.versionName !== version) throw new Error('APK package metadata or version is invalid');
  if (packageName != null && values.name !== packageName) throw new Error('APK package does not match the expected application');
  if (badging.includes('application-debuggable')) throw new Error('APK is debuggable');
  const manifest = runTool([join(tools, 'aapt'), 'dump', 'xmltree', apk, 'AndroidManifest.xml']);
  if (manifestBoolean(manifest, 'debuggable')) throw new Error('APK is debuggable');
  if (manifestBoolean(manifest, 'testOnly')) throw new Error('APK is test-only');
  runTool([join(tools, 'zipalign'), '-c', '-P', '16', '4', apk]);
  if (!/^[+-]?\d+$/.test(values.versionCode || '') || !Number.isSafeInteger(Number(values.versionCode))) throw new Error('APK version code is invalid');
  return {
    path: apk, bytes: statSync(apk).size, sha256: sha256(apk), package: values.name,
    version_name: values.versionName, version_code: Number(values.versionCode), certificate_sha256: digest,
    ...(rotation === null ? {} : { signing_rotation: rotation }), certificate_subjects: subjects,
    debuggable: false, test_only: false, shell_profileable: shellProfileable(manifest),
    bootstrap_credential_assets: [], native_libraries: nativeInventory(apk),
  };
}

const HELP = `Inspect already-built APKs; this does not build, install, or prove device behavior.
Usage: node scripts/release-audit.mjs [options] APK [APK ...]
  --sdk PATH                         Android SDK (build-tools/37.0.0)
  --expected-certificate SHA256       Required signing certificate
  --expected-previous-certificate SHA256
                                     Require embedded old-to-new API 33 v3.1 lineage
  --production                       Require expected certificate and reject debug signer
  --require-profileable              Require shell profiling
  --package NAME                     Expected application package
  --version VERSION                  Expected version name (default: 0.1.0)
  --minimum-version-code INTEGER      Required update floor
  --current-control                  Require native topics, exact sources/mapping/DEX and tunnels
  --control-generation GENERATION    native-topics-v1 (default) or embedded-python-v1
  --control-source-root PATH         Frozen source checkout for native topics qualification
  --mapping PATH                     Nonempty R8 mapping artifact
  --expected-abi APK=ABI[,ABI]        Exact ABI binding for every APK; repeatable
  --relative-paths                   Record basenames; artifacts must be beside report
  --output PATH                      Write JSON report instead of stdout
  -h, --help                         Show this help
`;
function parseArgs(argv) {
  const args = {
    apk: [], sdk: process.env.ANDROID_HOME || join(homedir(), '.android/sdk'),
    expectedCertificate: null, expectedPreviousCertificate: null, production: false,
    requireProfileable: false, package: null, version: '0.1.0', minimumVersionCode: null,
    currentControl: false, controlGeneration: 'native-topics-v1', controlSourceRoot: null, mapping: null, expectedAbi: [], relativePaths: false, output: null,
  };
  const booleans = new Map([
    ['--production', 'production'], ['--require-profileable', 'requireProfileable'],
    ['--current-control', 'currentControl'], ['--relative-paths', 'relativePaths'],
  ]);
  const values = new Map([
    ['--sdk', 'sdk'], ['--expected-certificate', 'expectedCertificate'],
    ['--expected-previous-certificate', 'expectedPreviousCertificate'], ['--package', 'package'],
    ['--version', 'version'], ['--minimum-version-code', 'minimumVersionCode'],
    ['--control-generation', 'controlGeneration'], ['--control-source-root', 'controlSourceRoot'],
    ['--mapping', 'mapping'], ['--expected-abi', 'expectedAbi'], ['--output', 'output'],
  ]);
  for (let index = 0; index < argv.length; index++) {
    const arg = argv[index];
    if (arg === '--') { args.apk.push(...argv.slice(index + 1)); break; }
    if (arg === '--help' || arg === '-h') return { help: true };
    const equals = arg.indexOf('='), flag = equals < 0 ? arg : arg.slice(0, equals);
    if (booleans.has(flag)) {
      if (equals >= 0) throw new Error(`${flag} does not take a value`);
      args[booleans.get(flag)] = true;
    } else if (values.has(flag)) {
      const value = equals >= 0 ? arg.slice(equals + 1) : argv[++index];
      if (value === undefined || value.startsWith('--')) throw new Error(`${flag} requires a value`);
      const name = values.get(flag);
      if (name === 'expectedAbi') args.expectedAbi.push(value);
      else if (name === 'expectedCertificate' || name === 'expectedPreviousCertificate') args[name] = certificateDigest(value);
      else if (name === 'minimumVersionCode') {
        if (!/^[+-]?\d+$/.test(value) || !Number.isSafeInteger(Number(value))) throw new Error(`${flag} requires an integer`);
        args[name] = Number(value);
      } else args[name] = value;
    } else if (arg.startsWith('-')) throw new Error(`Unknown option ${flag}`);
    else args.apk.push(arg);
  }
  if (!args.apk.length) throw new Error('At least one APK is required');
  if (!['native-topics-v1', 'embedded-python-v1'].includes(args.controlGeneration)) throw new Error('Unknown Control payload generation');
  if ((args.controlGeneration !== 'native-topics-v1' || args.controlSourceRoot !== null) && !args.currentControl) throw new Error('Control generation/source options require --current-control');
  if (args.currentControl && args.controlGeneration === 'native-topics-v1' && args.mapping === null) throw new Error('--current-control native-topics-v1 requires --mapping');
  if (args.production && args.expectedCertificate === null) throw new Error('--production requires --expected-certificate');
  if (args.expectedPreviousCertificate !== null && (args.expectedCertificate === null || args.expectedPreviousCertificate === args.expectedCertificate)) {
    throw new Error('--expected-previous-certificate requires a distinct --expected-certificate');
  }
  return args;
}
function resolvedPath(path) {
  const absolute = resolve(path);
  if (existsSync(absolute)) return realpathSync(absolute);
  const parent = dirname(absolute);
  return parent === absolute ? absolute : join(resolvedPath(parent), basename(absolute));
}
/** Optional dependencies support tests without SDK calls; the CLI always uses real tools. */
export function main(argv = process.argv.slice(2), dependencies = {}) {
  const inspect = dependencies.audit || audit;
  const writeOutput = dependencies.writeOutput || writeFileSync;
  const stdout = dependencies.stdout || (text => process.stdout.write(text));
  const stderr = dependencies.stderr || (text => process.stderr.write(text));
  let args;
  try { args = parseArgs(argv); }
  catch (error) { stderr(`release-audit.mjs: error: ${error.message}\n`); return 2; }
  if (args.help) { stdout(HELP); return 0; }
  try {
    const rows = args.apk.map(path => inspect(resolvedPath(path), args.sdk, args.expectedCertificate, args.production, args.package, args.version, args.expectedPreviousCertificate));
    if (args.minimumVersionCode !== null && (args.minimumVersionCode < 1 || rows.some(row => row.version_code < args.minimumVersionCode))) throw new Error('APK version code is below the required update floor');
    if (args.currentControl) args.apk.forEach((path, index) => { rows[index].control_payload = inspectCurrentControlPayload(path, { generation: args.controlGeneration, mapping: args.mapping, sourceRoot: args.controlSourceRoot ?? undefined }); });
    if (args.requireProfileable && rows.some(row => !row.shell_profileable)) throw new Error('APK is not shell-profileable');
    if (args.expectedAbi.length) {
      const expectedAbis = new Map();
      for (const value of args.expectedAbi) {
        const separator = value.indexOf('='), name = value.slice(0, separator), abis = value.slice(separator + 1);
        if (separator < 0 || !name || !abis || expectedAbis.has(name)) throw new Error('Invalid or duplicate expected ABI mapping');
        expectedAbis.set(name, new Set(abis.split(',')));
      }
      const names = new Set(args.apk.map(path => basename(path)));
      if (names.size !== args.apk.length || !sameSet(new Set(expectedAbis.keys()), names)) throw new Error('Expected ABI mappings must name every APK exactly once');
      for (const row of rows) {
        if (!sameSet(new Set(row.native_libraries.map(lib => lib.abi)), expectedAbis.get(basename(row.path)))) throw new Error('APK native ABIs do not match its expected filename binding');
      }
    }
    if (new Set(rows.map(row => row.certificate_sha256)).size !== 1) throw new Error('APK signing certificates differ');
    const report = {
      result: 'pass', mode: args.production ? 'production' : 'preview',
      scope: 'Signature, manifest, absence of bootstrap credential assets, and 16 KiB packaging checks.', apks: rows,
    };
    if (args.mapping !== null) {
      const size = statSync(args.mapping).size;
      if (!size) throw new Error('R8 mapping is empty');
      report.r8_mapping = { path: resolvedPath(args.mapping), bytes: size, sha256: sha256(args.mapping) };
    }
    if (args.relativePaths) {
      if (args.output === null) throw new Error('--relative-paths requires --output');
      const directory = dirname(resolvedPath(args.output));
      const paths = [...args.apk, ...(args.mapping === null ? [] : [args.mapping])];
      if (paths.some(path => dirname(resolvedPath(path)) !== directory)) throw new Error('Relative artifacts must be beside the output report');
      for (const row of rows) row.path = basename(row.path);
      if (report.r8_mapping) report.r8_mapping.path = basename(args.mapping);
    }
    const encoded = JSON.stringify(report, null, 2) + '\n';
    if (args.output !== null) writeOutput(args.output, encoded);
    else stdout(encoded);
    return 0;
  } catch (error) {
    stderr(`Release audit failed: ${error.message}\n`);
    return 1;
  }
}
function invokedDirectly() {
  if (!process.argv[1]) return false;
  try { return realpathSync(process.argv[1]) === realpathSync(fileURLToPath(import.meta.url)); }
  catch { return false; } // Imports under node -e or a missing unrelated entrypoint stay inert.
}
if (invokedDirectly()) process.exitCode = main();
