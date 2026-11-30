#!/usr/bin/env node
/** Sign and audit a built Control preview APK with the private local signing key. */
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { createHash, randomBytes } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { gzipSync } from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

export const ROOT = path.dirname(path.dirname(fileURLToPath(import.meta.url)));
export const CORE_CERT = '451d06e1441fd8288e80d82b28598c36668478744db78f192c9e17ec459977fd';
export const ALIAS = 'rc-preview';
export const PASSWORD_ENV = 'RC_SIGNING_PASSWORD';
export class SigningError extends Error {}
const fail = message => { throw new SigningError(message); };
const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
const within = (root, candidate) => { const relative = path.relative(root, candidate); return relative === '' || (!path.isAbsolute(relative) && relative !== '..' && !relative.startsWith(`..${path.sep}`)); };

export function publicEnvironment(environment = process.env) {
  const clean = { ...environment };
  delete clean[PASSWORD_ENV];
  return clean;
}

export function run(command, environment = publicEnvironment()) {
  const result = spawnSync(command[0], command.slice(1), {
    env: environment, stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: Infinity,
  });
  // Never expose argv, environment, subprocess diagnostics, or spawn error text.
  if (result.error || result.status !== 0) fail(`Signing tool failed${Number.isInteger(result.status) ? ` with exit ${result.status}` : ''}.`);
  return result.stdout;
}

function checkPrivate(info, mode, directory) {
  if (!(directory ? info.isDirectory() : info.isFile()) || info.uid !== process.getuid() || (info.mode & 0o7777) !== mode) {
    fail(`Expected an owned, non-symlink ${mode.toString(8)} signing ${directory ? 'directory' : 'file'}.`);
  }
}
export function privatePath(filename, mode, directory = false) {
  checkPrivate(fs.lstatSync(filename), mode, directory);
}
export function writePrivate(filename, data) {
  const fd = fs.openSync(filename, fs.constants.O_WRONLY | fs.constants.O_CREAT | fs.constants.O_EXCL | fs.constants.O_NOFOLLOW, 0o600);
  try { fs.writeFileSync(fd, data); fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
}
function readPrivate(filename) {
  privatePath(filename, 0o600);
  const fd = fs.openSync(filename, fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW);
  try {
    checkPrivate(fs.fstatSync(fd), 0o600, false);
    const bytes = fs.readFileSync(fd);
    if (bytes.some(byte => byte > 0x7f)) fail('Existing RC signing metadata must be ASCII.');
    return bytes.toString('ascii').replace(/^[\x09-\x0d\x1c-\x20]+|[\x09-\x0d\x1c-\x20]+$/g, '');
  }
  finally { fs.closeSync(fd); }
}
function resolvedMissing(filename) {
  try { return fs.realpathSync(filename); }
  catch (error) {
    if (error.code !== 'ENOENT') throw error;
    const parent = path.dirname(filename);
    if (parent === filename) throw error;
    return path.join(resolvedMissing(parent), path.basename(filename));
  }
}

export function certificate(keytool, key, environment, execute = run) {
  const der = execute([keytool, '-exportcert', '-alias', ALIAS, '-keystore', key, '-storepass:env', PASSWORD_ENV], environment);
  const digest = sha256(der);
  if (!der.length || digest === CORE_CERT) fail('RC requires its own certificate, distinct from Core.');
  return digest;
}

export function signingMaterial(keytool, expectedCertificate = null, { environment = process.env, root = ROOT, execute = run } = {}) {
  const data = environment.XDG_DATA_HOME || path.join(os.homedir(), '.local/share');
  if (!path.isAbsolute(data)) fail('XDG_DATA_HOME must be absolute.');
  const directory = path.join(data, 'rc/signing');
  if (within(fs.realpathSync(root), resolvedMissing(directory))) fail('The RC signing directory must be outside the repository.');
  let created = false;
  if (expectedCertificate === null) {
    fs.mkdirSync(path.dirname(directory), { recursive: true });
    try { fs.mkdirSync(directory, { mode: 0o700 }); created = true; }
    catch (error) { if (error.code !== 'EEXIST') throw error; }
  }
  privatePath(directory, 0o700, true);
  const key = path.join(directory, 'preview.p12');
  const passwordFile = path.join(directory, 'password');
  const fingerprint = path.join(directory, 'certificate.sha256');
  const complete = ['preview.p12', 'password', 'certificate.sha256'];
  const present = fs.readdirSync(directory);
  if (!created && (!complete.every(name => present.includes(name)) || present.some(name => ![...complete, '.lock'].includes(name)))) {
    fail('Existing RC signing state is incomplete or unexpected; it was not changed.');
  }
  const lockPath = path.join(directory, '.lock');
  const lockFd = fs.openSync(lockPath, fs.constants.O_RDWR | fs.constants.O_CREAT | fs.constants.O_NOFOLLOW, 0o600);
  let closed = false;
  const lock = { close() { if (!closed) { closed = true; fs.closeSync(lockFd); } } };
  try {
    privatePath(lockPath, 0o600);
    const info = fs.fstatSync(lockFd);
    checkPrivate(info, 0o600, false);
    const current = fs.lstatSync(lockPath);
    if (info.dev !== current.dev || info.ino !== current.ino) fail('Signing lock changed during acquisition.');
    // flock(2) belongs to this open file description. The inherited descriptor in
    // the short-lived utility shares it; our descriptor retains it until close().
    // This interoperates with the former Python signer and releases on process exit.
    const acquired = spawnSync('flock', ['--exclusive', '--nonblock', '3'], {
      stdio: ['ignore', 'pipe', 'pipe', lockFd], env: publicEnvironment(environment),
    });
    if (acquired.error) fail('The local flock utility is required for signing.');
    if (acquired.status !== 0) fail('RC signing state is locked or unavailable.');
    let password;
    if (created) {
      password = randomBytes(32).toString('hex');
      writePrivate(passwordFile, `${password}\n`);
    } else {
      for (const filename of [key, passwordFile, fingerprint]) privatePath(filename, 0o600);
      password = readPrivate(passwordFile);
      if (!/^[0-9a-f]{64}$/.test(password)) fail('Existing RC password file has an unexpected format.');
    }
    const env = { ...environment, [PASSWORD_ENV]: password };
    let digest;
    if (created) {
      execute([keytool, '-genkeypair', '-noprompt', '-storetype', 'PKCS12', '-keystore', key,
        '-alias', ALIAS, '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000',
        '-dname', 'CN=RC Preview,OU=Local Preview,O=SmallThingz',
        '-storepass:env', PASSWORD_ENV, '-keypass:env', PASSWORD_ENV], env);
      // Do not follow a replaced key path when setting its permissions.
      const fd = fs.openSync(key, fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW);
      try {
        const info = fs.fstatSync(fd);
        if (!info.isFile() || info.uid !== process.getuid()) fail('Expected an owned, non-symlink signing file.');
        fs.fchmodSync(fd, 0o600);
      } finally { fs.closeSync(fd); }
      privatePath(key, 0o600);
      digest = certificate(keytool, key, env, execute);
      writePrivate(fingerprint, `${digest}\n`);
    } else {
      digest = certificate(keytool, key, env, execute);
      if (readPrivate(fingerprint) !== digest) fail('Existing RC certificate pin does not match its key; nothing was replaced.');
      if (expectedCertificate !== null && digest !== expectedCertificate) fail('Existing RC certificate does not match the required update signer.');
    }
    return { key, env, digest, lock };
  } catch (error) {
    lock.close();
    // Interrupted initialization remains incomplete and is never auto-regenerated.
    throw error;
  }
}

function surrogateEscape(bytes) {
  let text = '';
  for (let index = 0; index < bytes.length;) {
    const first = bytes[index];
    const size = first < 0x80 ? 1 : first >= 0xc2 && first <= 0xdf ? 2 : first >= 0xe0 && first <= 0xef ? 3 : first >= 0xf0 && first <= 0xf4 ? 4 : 0;
    let decoded;
    if (size && index + size <= bytes.length) {
      try { decoded = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes.subarray(index, index + size)); } catch {}
    }
    if (decoded !== undefined) { text += decoded; index += size; }
    else { text += String.fromCharCode(0xdc00 + first); index++; }
  }
  return text;
}
function codepointOrder(a, b) {
  const left = Array.from(a, character => character.codePointAt(0));
  const right = Array.from(b, character => character.codePointAt(0));
  for (let index = 0; index < Math.min(left.length, right.length); index++) {
    if (left[index] !== right[index]) return left[index] - right[index];
  }
  return left.length - right.length;
}

export function declaredCoreClasses(dump) {
  // Match ASCII record labels before decoding. Unrelated modified UTF-8 strings
  // in dexdump output must not break or satisfy the class-declaration gate.
  const descriptors = [...Buffer.from(dump).toString('latin1').matchAll(/(?:^|\n)[ \t\r\n\v\f]*Class descriptor[ \t\r\n\v\f]+: '(L[^']+;)'/g)].map(match => match[1]);
  if (!descriptors.length) fail('DEX inspection returned no class declarations.');
  const core = descriptors.filter(name => name.startsWith('Ldev/aicore/')).sort();
  if (core.some(name => !/^Ldev\/aicore\/app\/(?:phone\/[^;]+|R(?:\$[^;]+)?|BuildConfig);$/.test(name))) {
    fail('Unexpected declared Core or IPC class outside RC phone and generated R/BuildConfig.');
  }
  return core.map(name => surrogateEscape(Buffer.from(name, 'latin1'))).sort(codepointOrder);
}

export function inspectStandaloneArchive(archive, dexdump, stage, inspectNative, execute = run) {
  const core = [];
  const names = archive.namelist();
  const [libraries, pythonRuntime] = inspectNative(archive);
  const notices = ['assets/openai-tunnel-LICENSE.txt', 'assets/openai-tunnel-NOTICE.txt',
    'assets/cloudflared-LICENSE.txt', 'assets/cloudflared-THIRD-PARTY-NOTICES.txt'];
  if (notices.some(name => !names.includes(name) || archive.getinfo(name).file_size === 0)) fail('Expected public notices for both Android tunnel clients.');
  for (const name of names) {
    if (name.startsWith('assets/') && (name.startsWith('assets/models/') || name.startsWith('assets/model/') ||
        ['.gguf', '.tflite', '.onnx', '.ort', '.safetensors', '.pte'].includes(path.posix.extname(name).toLowerCase()) ||
        path.posix.basename(name) === 'model-probe-identity.json')) fail('Unexpected model asset in standalone RC.');
    if (/^classes\p{Decimal_Number}*\.dex(?![\s\S])/u.test(name)) {
      const dex = path.join(stage, name);
      writePrivate(dex, archive.read(name));
      try { core.push(...declaredCoreClasses(execute([dexdump, dex]))); }
      finally { fs.unlinkSync(dex); }
    }
  }
  const payload = { nativeLibraries: [...libraries].sort(), retainedCoreNamespaceDeclarations: core,
    scope: 'Actual class declarations permit the owned phone namespace and generated R/BuildConfig. This does not establish source/dependency closure of R8-obfuscated classes; the Gradle dependency/source manifest provides that evidence.' };
  if (pythonRuntime != null) payload.embeddedPython = pythonRuntime;
  return payload;
}

function executable(filename) {
  try { fs.accessSync(filename, fs.constants.X_OK); return fs.statSync(filename).isFile(); } catch { return false; }
}
function which(command, environment = process.env) {
  if (!command) return null;
  if (command.includes(path.sep)) return executable(command) ? command : null;
  return (environment.PATH || '').split(path.delimiter).map(directory => path.join(directory, command)).find(executable) || null;
}
export function parseOptions(argv, environment = process.env) {
  let values;
  try {
    ({ values } = parseArgs({ args: argv, options: {
      sdk: { type: 'string', default: environment.ANDROID_SDK_ROOT || environment.ANDROID_HOME || path.join(os.homedir(), '.android/sdk') },
      keytool: { type: 'string', default: environment.JAVA_HOME ? path.join(environment.JAVA_HOME, 'bin/keytool') : 'keytool' },
      'output-dir': { type: 'string', default: path.join(ROOT, 'dist') },
      'expected-certificate': { type: 'string' }, help: { type: 'boolean', short: 'h' },
    } }));
  } catch { fail('Invalid signing arguments; use --help for usage.'); }
  if (values['expected-certificate'] !== undefined && (values['expected-certificate'].length !== 64 || !/^[0-9a-f]{64}$/.test(values['expected-certificate']))) fail('--expected-certificate must be a lowercase SHA-256 fingerprint');
  return values;
}

export function auditCommand(audit, sdk, digest, apk, compressedMapping, receipt) {
  return [process.execPath, audit, '--sdk', sdk, '--package', 'app.smallthingz.control',
    '--version', '0.1.0', '--minimum-version-code', '37', '--expected-certificate', digest,
    '--expected-abi', `${path.basename(apk)}=arm64-v8a`, '--mapping', compressedMapping,
    '--current-control', '--control-generation', 'native-topics-v1', '--control-source-root', ROOT,
    '--relative-paths', '--output', receipt, apk];
}

export function publishArtifacts(stage, output, names) {
  // Each replacement is atomic; callers put the hash-binding receipt last.
  for (const name of names) {
    const filename = path.join(stage, name);
    fs.chmodSync(filename, 0o644);
    const fd = fs.openSync(filename, fs.constants.O_RDONLY);
    try { fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
    fs.renameSync(filename, path.join(output, name));
  }
  const fd = fs.openSync(output, fs.constants.O_RDONLY | fs.constants.O_DIRECTORY);
  try { fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
}

export async function main(argv = process.argv.slice(2)) {
  const args = parseOptions(argv);
  if (args.help) {
    console.log('Usage: node scripts/sign-preview.mjs [--sdk PATH] [--keytool PATH] [--output-dir PATH] [--expected-certificate SHA256]\nSign and audit a built Control preview APK. Requires local Node, flock, keytool and Android SDK build-tools 37.0.0.');
    return 0;
  }
  process.umask(0o077);
  const output = path.resolve(args['output-dir']);
  const unsigned = path.join(ROOT, 'app/build/outputs/apk/release/app-release-unsigned.apk');
  const mapping = path.join(ROOT, 'app/build/outputs/mapping/release/mapping.txt');
  const audit = path.join(ROOT, 'scripts/release-audit.mjs');
  const tools = path.join(args.sdk, 'build-tools/37.0.0');
  const signer = path.join(tools, 'apksigner');
  const isFile = filename => { try { return fs.statSync(filename).isFile(); } catch { return false; } };
  if (!which(args.keytool) || ![unsigned, mapping, audit].every(isFile) || !fs.statSync(mapping).size ||
      !['apksigner', 'aapt', 'zipalign', 'dexdump'].every(name => executable(path.join(tools, name))) || !which('flock')) {
    fail('Build the RC release and its R8 mapping first; the SDK signer, keytool and flock must be available.');
  }
  const { requireCredentialFreeApk, inspectControlNativePayload, ZipArchive } = await import('./release-payload.mjs');
  requireCredentialFreeApk(unsigned);
  for (const directory of [path.join(ROOT, 'build'), output]) {
    try { if (fs.lstatSync(directory).isSymbolicLink()) fail('Artifact directories must not be symlinks.'); }
    catch (error) { if (error.code !== 'ENOENT') throw error; }
    try { fs.mkdirSync(directory); } catch (error) { if (error.code !== 'EEXIST' || !fs.statSync(directory).isDirectory()) throw error; }
  }
  const material = signingMaterial(args.keytool, args['expected-certificate'] ?? null);
  let stage;
  try {
    stage = fs.mkdtempSync(path.join(output, '.rc-sign-'));
    const apk = path.join(stage, 'control-arm64-v8a.apk');
    const compressedMapping = path.join(stage, 'control-arm64-v8a-mapping.txt.gz');
    const receipt = path.join(stage, 'control-arm64-v8a-release.json');
    run([signer, 'sign', '--ks', material.key, '--ks-key-alias', ALIAS,
      '--ks-pass', `env:${PASSWORD_ENV}`, '--key-pass', `env:${PASSWORD_ENV}`, '--out', apk, unsigned], material.env);
    writePrivate(compressedMapping, gzipSync(fs.readFileSync(mapping), { level: 9, mtime: 0 }));
    const payload = inspectStandaloneArchive(new ZipArchive(apk), path.join(tools, 'dexdump'), stage, inspectControlNativePayload);
    run(auditCommand(audit, args.sdk, material.digest, apk, compressedMapping, receipt));
    const report = JSON.parse(fs.readFileSync(receipt, 'utf8'));
    report.standalone_payload = payload;
    fs.writeFileSync(receipt, `${JSON.stringify(report, null, 2)}\n`);
    const checksum = `${apk}.sha256`;
    const artifact = path.join(output, path.basename(apk));
    const checksumPath = within(ROOT, artifact) ? path.relative(ROOT, artifact) : artifact;
    writePrivate(checksum, `${report.apks[0].sha256}  ${checksumPath}\n`);
    publishArtifacts(stage, output, [compressedMapping, apk, checksum, receipt].map(filename => path.basename(filename)));
    console.log(JSON.stringify({ state: 'preview_signed_and_audited', apk: artifact,
      certificateSha256: material.digest, production: false, published: false }));
    return 0;
  } finally {
    try { if (stage) fs.rmSync(stage, { recursive: true, force: true }); }
    finally { material.lock.close(); }
  }
}

if (process.argv[1] && fs.realpathSync(process.argv[1]) === fs.realpathSync(fileURLToPath(import.meta.url))) {
  try { process.exitCode = await main(); }
  catch (error) {
    console.error(`control preview signing failed: ${error instanceof SigningError ? error.message : 'Unable to complete signing; private paths and tool diagnostics were withheld.'}`);
    process.exitCode = 1;
  }
}
