// Local build records and signer-report parsing; Node built-ins only. No device access.
import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { readFile, readdir, realpath, stat, writeFile } from 'node:fs/promises';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

export function signerPin(badging, report) {
  if (!/^package: name='app\.smallthingz\.control\.uiqa\.cloud' /.test(badging)) {
    throw new Error('Only the exact isolated Control QA package is accepted');
  }
  const counts = [...report.matchAll(/^Number of signers: (\d+)$/gm)].map(match => match[1]);
  const certs = [...new Set([...report.matchAll(/^(?:Signer #\d+|V[0-9.]+ Signer):? certificate SHA-256 digest: ([0-9a-fA-F]{64})$/gm)].map(match => match[1]))];
  if (counts.length !== 1 || counts[0] !== '1' || certs.length !== 1 || certs[0] === '0'.repeat(64)) {
    throw new Error('Exactly one verified QA APK signer is required');
  }
  return certs[0].toLowerCase();
}

// TSV cells escape backslashes first, then tabs and line breaks.
export function tsv(rows) {
  return rows.map(row => row.map(value => String(value).replaceAll('\\', '\\\\')
    .replaceAll('\t', '\\t').replaceAll('\r', '\\r').replaceAll('\n', '\\n')).join('\t')).join('\n') + '\n';
}

export async function digest(path) {
  const hash = createHash('sha256');
  let bytes = 0;
  for await (const block of createReadStream(path)) {
    bytes += block.length;
    hash.update(block);
  }
  return [path, bytes, hash.digest('hex')];
}

async function sourceFiles(directory) {
  const files = [];
  for (const entry of await readdir(directory, { withFileTypes: true })) {
    if (entry.name === 'build') continue;
    const path = join(directory, entry.name);
    if (entry.isDirectory()) files.push(...await sourceFiles(path));
    else if (entry.isFile() || (entry.isSymbolicLink() && (await stat(path)).isFile())) files.push(path);
  }
  return files.sort();
}

export async function receipt(out, qa, pin, source, jdk, sdk) {
  if (!/^[0-9a-f]{64}$/.test(pin) || pin === '0'.repeat(64)) throw new Error('Invalid build pin');
  const manifest = [['path', 'bytes', 'sha256']];
  for (const path of await sourceFiles(source)) {
    const [, bytes, hash] = await digest(path);
    manifest.push([relative(source, path), bytes, hash]);
  }
  const manifestPath = join(out, 'source-manifest.tsv');
  await writeFile(manifestPath, tsv(manifest), { mode: 0o600 });
  const rows = [['field', 'value', 'bytes', 'sha256'],
    ['qa_input', ...await digest(qa)], ['jdk', jdk, '', ''], ['sdk', sdk, '', ''],
    ['build_tools', '37.0.0', '', ''], ['source_manifest', ...await digest(manifestPath)],
    ['manifest', ...await digest(join(source, 'AndroidManifest.xml'))],
    ['pinned_qa_cert_sha256', pin, '', ''],
    ['apk', ...await digest(join(out, 'control-mcp-provider-fixture.apk'))],
    ['launcher', ...await digest(join(out, 'fixture-floating-launch.jar'))],
    ['device_qualified', 'false', '', '']];
  const result = tsv(rows);
  await writeFile(join(out, 'build-receipt.tsv'), result, { mode: 0o600 });
  return result;
}

async function isMainModule() {
  if (!process.argv[1]) return false;
  try {
    return await realpath(process.argv[1]) === await realpath(fileURLToPath(import.meta.url));
  } catch {
    // Importers such as eval/stdin may supply an argv[1] that is not a file.
    return false;
  }
}

if (await isMainModule()) {
  try {
    const [mode, ...args] = process.argv.slice(2);
    if (mode === 'pin' && args.length === 1) {
      process.stdout.write(signerPin(await readFile(join(args[0], 'qa-badging.txt'), 'utf8'),
        await readFile(join(args[0], 'qa-signature.txt'), 'utf8')) + '\n');
    } else if (mode === 'receipt' && args.length === 6) {
      process.stdout.write(await receipt(...args));
    } else {
      throw new Error('Usage: build-support.mjs pin RUN | receipt RUN QA_APK PIN SOURCE JDK SDK');
    }
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
