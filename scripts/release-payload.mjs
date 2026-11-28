/** Read APK payload metadata without extracting credentials or executing the APK.
 * Public inspectors are synchronous and accept an APK path, Buffer or ZipArchive.
 * inspectControlNativePayload returns [Set<string>, runtimeMetadata | null].
 */
import { readFileSync, statSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { inflateRawSync, gunzipSync } from 'node:zlib';

export const CREDENTIAL_ASSETS = new Set(['assets/control-mcp', 'assets/control-chatgpt-tunnel']);
export const ABI_DIR = 'lib/arm64-v8a/';
export const CONTROL_LIBRARIES = new Set([
  'libphone_bridge.so', 'librc_files.so', 'librc_run.so', 'librc_tunnel_launcher.so',
  'librc_openai_tunnel.so', 'librc_cloudflared.so',
].map(name => ABI_DIR + name));
export const PYTHON_LIBRARIES = new Set([
  'libpython3.so', 'libpython3.13.so', 'libsqlite3_chaquopy.so', 'libsqlite3_python.so',
  'libcrypto_chaquopy.so', 'libcrypto_python.so', 'libssl_chaquopy.so', 'libssl_python.so',
  'libchaquopy_java.so',
].map(name => ABI_DIR + name));
export const PYTHON_ASSETS = 'assets/chaquopy/';
export const PYTHON_APP = PYTHON_ASSETS + 'app.imy';
export const PYTHON_STDLIB = PYTHON_ASSETS + 'stdlib-arm64-v8a.imy';
export const PYTHON_REQUIRED_ASSETS = new Set([
  PYTHON_APP, PYTHON_STDLIB, PYTHON_ASSETS + 'stdlib-common.imy',
  PYTHON_ASSETS + 'bootstrap.imy', PYTHON_ASSETS + 'build.json',
]);
export const PYTHON_APP_FILES = new Set(['topics.py', 'control_topics_adapter.py', 'control_topics_archive.py']);
export const SQLITE_EXTENSION = '_sqlite3.cpython-313-aarch64-linux-android.so';
export const SQLITE_SHA256 = '962445ae677bb3ed18360dee871dbf23fcc094772acb1e7daeb4c0ad58704f65';
export const TOPICS_SHA256 = 'bc52b8bca1a3dcfba3dfbabfcc60f1f97cd03303746dd3202c1002c740f2fb68';
export const TUNNEL_BINARIES = Object.freeze({
  [ABI_DIR + 'librc_openai_tunnel.so']: '5f1d01a0ee50afd17608bef2a844f4bd6ff3eecf727c38994523a7c21e1cc9d1',
  [ABI_DIR + 'librc_cloudflared.so']: 'be226f356c308a3e66511650185cdc4008e92a81227d7c787a31cec062f29a02',
});
export const TUNNEL_NOTICES = new Set([
  'assets/openai-tunnel-LICENSE.txt', 'assets/openai-tunnel-NOTICE.txt',
  'assets/cloudflared-LICENSE.txt', 'assets/cloudflared-THIRD-PARTY-NOTICES.txt',
]);
export const PYTHON_NOTICES = Object.freeze({
  'assets/licenses/chaquopy.txt': '345a9fdfeed355d37b18569ef277ba56eb0ab7c0b17a08a90163ce8d33d2b862',
  'assets/licenses/cpython.txt': '78b12c3a81360b357002334f0e70ea0e92eebf7a9b358805c03c48484945f3bb',
  'assets/licenses/openssl-python.txt': '7d5450cb2d142651b8afa315b5f238efc805dad827d91ba367d8516bc9d49e7a',
});

export const digestBytes = data => createHash('sha256').update(data).digest('hex');
const sameSet = (a, b) => a.size === b.size && [...a].every(value => b.has(value));
const crcTable = Uint32Array.from({ length: 256 }, (_, n) => {
  for (let bit = 0; bit < 8; bit++) n = (n >>> 1) ^ ((n & 1) ? 0xedb88320 : 0);
  return n >>> 0;
});
function crc32(bytes) {
  let crc = 0xffffffff;
  for (const byte of bytes) crc = (crc >>> 8) ^ crcTable[(crc ^ byte) & 255];
  return (crc ^ 0xffffffff) >>> 0;
}
const cp437 = [...'ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■ '];
function zipName(bytes, flags) {
  if (flags & 0x800) return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  return [...bytes].map(b => b < 128 ? String.fromCharCode(b) : cp437[b - 128]).join('');
}
function safeNumber(value) {
  if (value > BigInt(Number.MAX_SAFE_INTEGER)) throw new Error('ZIP value exceeds safe integer range');
  return Number(value);
}

/** Built-in-only ZIP reader. No files are extracted. Supports stored/deflated APK
 * and nested runtime entries, data descriptors, ZIP64 and archive comments.
 * entries expose filename, file_size, compress_size, compress_type, header_offset;
 * namelist(), getinfo(name), read(nameOrEntry, limit) mirror the previous reader.
 */
export class ZipArchive {
  constructor(input) {
    this.data = Buffer.isBuffer(input) ? input : readFileSync(input);
    const data = this.data;
    let end = -1;
    for (let pos = data.length - 22; pos >= Math.max(0, data.length - 65557); pos--) {
      if (data.readUInt32LE(pos) === 0x06054b50 && pos + 22 + data.readUInt16LE(pos + 20) === data.length) {
        end = pos;
        break;
      }
    }
    if (end < 0) throw new Error('Invalid ZIP end of central directory');
    let count = data.readUInt16LE(end + 10);
    let centralSize = data.readUInt32LE(end + 12);
    let centralOffset = data.readUInt32LE(end + 16);
    let centralEnd = end;
    if (data.readUInt16LE(end + 4) || data.readUInt16LE(end + 6)
        || data.readUInt16LE(end + 8) !== count) throw new Error('Multi-disk ZIP is unsupported');
    if (end >= 20 && data.readUInt32LE(end - 20) === 0x07064b50) {
      if (data.readUInt32LE(end - 16) !== 0 || data.readUInt32LE(end - 4) !== 1) throw new Error('Multi-disk ZIP is unsupported');
      const zip64 = safeNumber(data.readBigUInt64LE(end - 12));
      this.bounds(zip64, 56);
      if (data.readUInt32LE(zip64) !== 0x06064b50 || data.readUInt32LE(zip64 + 16)
          || data.readUInt32LE(zip64 + 20) || data.readBigUInt64LE(zip64 + 24) !== data.readBigUInt64LE(zip64 + 32)) {
        throw new Error('Invalid ZIP64 end of central directory');
      }
      if (zip64 + 12 + safeNumber(data.readBigUInt64LE(zip64 + 4)) !== end - 20) throw new Error('Invalid ZIP64 record size');
      count = safeNumber(data.readBigUInt64LE(zip64 + 32));
      centralSize = safeNumber(data.readBigUInt64LE(zip64 + 40));
      centralOffset = safeNumber(data.readBigUInt64LE(zip64 + 48));
      centralEnd = zip64;
    } else if (count === 0xffff || centralSize === 0xffffffff || centralOffset === 0xffffffff) {
      throw new Error('Missing ZIP64 end of central directory');
    }
    // Match ZIP's concatenated-prefix convention; APK signing blocks are already
    // included in the recorded central offset and do not affect this adjustment.
    const prefix = centralEnd - centralSize - centralOffset;
    if (prefix < 0 || count > centralSize / 46) throw new Error('Invalid ZIP central directory bounds');
    centralOffset += prefix;
    this.centralOffset = centralOffset;
    this.bounds(centralOffset, centralSize);
    this.entries = [];
    this.byName = new Map();
    let pos = centralOffset;
    for (let i = 0; i < count; i++) {
      this.bounds(pos, 46);
      if (data.readUInt32LE(pos) !== 0x02014b50) throw new Error('Invalid ZIP central directory entry');
      const flags = data.readUInt16LE(pos + 8);
      const nameSize = data.readUInt16LE(pos + 28);
      const extraSize = data.readUInt16LE(pos + 30);
      const commentSize = data.readUInt16LE(pos + 32);
      const next = pos + 46 + nameSize + extraSize + commentSize;
      if (next > centralEnd) throw new Error('Truncated ZIP central directory entry');
      const rawName = data.subarray(pos + 46, pos + 46 + nameSize);
      const item = {
        filename: zipName(rawName, flags), flags, rawName,
        compress_type: data.readUInt16LE(pos + 10), crc: data.readUInt32LE(pos + 16),
        compress_size: data.readUInt32LE(pos + 20), file_size: data.readUInt32LE(pos + 24),
        header_offset: data.readUInt32LE(pos + 42), disk: data.readUInt16LE(pos + 34),
      };
      let extra = pos + 46 + nameSize;
      const extraEnd = extra + extraSize;
      while (extra + 4 <= extraEnd) {
        const id = data.readUInt16LE(extra), size = data.readUInt16LE(extra + 2);
        extra += 4;
        if (extra + size > extraEnd) throw new Error('Truncated ZIP extra field');
        if (id === 1) {
          let at = extra;
          for (const field of ['file_size', 'compress_size', 'header_offset', 'disk']) {
            const sentinel = field === 'disk' ? 0xffff : 0xffffffff;
            if (item[field] !== sentinel) continue;
            const width = field === 'disk' ? 4 : 8;
            if (at + width > extra + size) throw new Error('Truncated ZIP64 extra field');
            item[field] = width === 4 ? data.readUInt32LE(at) : safeNumber(data.readBigUInt64LE(at));
            at += width;
          }
        }
        extra += size;
      }
      if (item.disk || ['file_size', 'compress_size', 'header_offset'].some(k => item[k] === 0xffffffff)) {
        throw new Error('Invalid ZIP64 entry or multi-disk ZIP');
      }
      item.header_offset += prefix;
      this.entries.push(item);
      this.byName.set(item.filename, item);
      pos = next;
    }
    if (pos !== centralEnd) throw new Error('Invalid ZIP central directory size');
    let entryEnd = centralOffset;
    for (const item of [...this.entries].sort((a, b) => b.header_offset - a.header_offset)) {
      item.end_offset = entryEnd;
      entryEnd = item.header_offset;
    }
  }
  bounds(offset, size) {
    if (!Number.isSafeInteger(offset) || !Number.isSafeInteger(size) || offset < 0 || size < 0 || offset + size > this.data.length) {
      throw new Error('Truncated ZIP entry');
    }
  }
  namelist() { return this.entries.map(item => item.filename); }
  infolist() { return this.entries; }
  getinfo(name) {
    const item = this.byName.get(name);
    if (!item) throw new Error(`Missing required APK entry ${name}`);
    return item;
  }
  dataOffset(item) {
    this.bounds(item.header_offset, 30);
    const start = item.header_offset, data = this.data;
    if (data.readUInt32LE(start) !== 0x04034b50) throw new Error('Invalid native ZIP local header');
    const nameSize = data.readUInt16LE(start + 26), extraSize = data.readUInt16LE(start + 28);
    this.bounds(start + 30, nameSize + extraSize);
    if (!data.subarray(start + 30, start + 30 + nameSize).equals(item.rawName)
        || data.readUInt16LE(start + 8) !== item.compress_type || data.readUInt16LE(start + 6) !== item.flags) {
      throw new Error('ZIP local header disagrees with central directory');
    }
    const offset = start + 30 + nameSize + extraSize;
    this.bounds(offset, item.compress_size);
    if (offset + item.compress_size > item.end_offset) throw new Error('Overlapping ZIP entries or central directory');
    return offset;
  }
  read(nameOrEntry, limit = 256 * 1024 * 1024) {
    const item = typeof nameOrEntry === 'string' ? this.getinfo(nameOrEntry) : nameOrEntry;
    if (item.file_size > limit) throw new Error(`Unexpected size for required APK entry ${item.filename}`);
    if (item.flags & 0x41) throw new Error('Encrypted ZIP entries are unsupported');
    const offset = this.dataOffset(item);
    const compressed = this.data.subarray(offset, offset + item.compress_size);
    let result;
    if (item.compress_type === 0) result = compressed;
    else if (item.compress_type === 8) result = inflateRawSync(compressed, { maxOutputLength: Math.max(1, Math.min(limit, item.file_size)) });
    else throw new Error('Unsupported APK ZIP compression method');
    if (result.length !== item.file_size || crc32(result) !== item.crc) throw new Error('ZIP entry size or CRC mismatch');
    return result;
  }
}

export const openArchive = input => input instanceof ZipArchive ? input : new ZipArchive(input);
export function requireCredentialFreeApk(apk) {
  if (openArchive(apk).namelist().some(name => CREDENTIAL_ASSETS.has(name))) {
    throw new Error('APK contains a bundled credential asset and cannot be distributed');
  }
}
function readLimited(archive, name, limit) {
  const item = archive.getinfo(name);
  if (item.file_size <= 0 || item.file_size > limit) throw new Error(`Unexpected size for required APK entry ${name}`);
  return archive.read(item, limit);
}
function requireArm64Elf(archive, name) {
  const header = archive.read(name);
  if (header.length < 64 || !header.subarray(0, 6).equals(Buffer.from([127, 69, 76, 70, 2, 1])) || header.readUInt16LE(18) !== 183) {
    throw new Error(`Expected an AArch64 ELF in ${name}`);
  }
}
export function inspectLegacyControlNativePayload(input) {
  const archive = openArchive(input), names = archive.namelist();
  const libraries = names.filter(name => name.startsWith('lib/') && name.endsWith('.so'));
  const librarySet = new Set(libraries);
  if (librarySet.size !== libraries.length) throw new Error('APK contains duplicate native library entries');
  if (sameSet(librarySet, CONTROL_LIBRARIES) && !names.some(name => name.startsWith(PYTHON_ASSETS))) return [librarySet, null];
  if (!sameSet(librarySet, new Set([...CONTROL_LIBRARIES, ...PYTHON_LIBRARIES]))) {
    throw new Error('Unexpected native libraries or missing required ARM64 Control/Python libraries');
  }
  if (![...PYTHON_REQUIRED_ASSETS].every(name => names.includes(name))) throw new Error('APK is missing required embedded Python assets');
  for (const name of [...PYTHON_REQUIRED_ASSETS, ...Object.keys(PYTHON_NOTICES)]) {
    if (names.filter(value => value === name).length !== 1) throw new Error(`APK requires one ${name} entry`);
  }
  const metadataBytes = readLimited(archive, PYTHON_ASSETS + 'build.json', 128 * 1024);
  let metadata;
  try { metadata = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(metadataBytes)); }
  catch { throw new Error('Invalid embedded Python runtime metadata'); }
  if (metadata === null || Array.isArray(metadata) || typeof metadata !== 'object' || !['3.13', '3.13.16'].includes(metadata.python_version)) {
    throw new Error('Expected the pinned Python 3.13 runtime');
  }
  for (const [name, digest] of Object.entries(PYTHON_NOTICES)) {
    if (digestBytes(readLimited(archive, name, 64 * 1024)) !== digest) throw new Error(`Public Python runtime notice changed: ${name}`);
  }
  for (const name of PYTHON_LIBRARIES) requireArm64Elf(archive, name);
  const pythonApp = new ZipArchive(readLimited(archive, PYTHON_APP, 1024 * 1024));
  const sources = pythonApp.namelist().filter(name => !name.endsWith('/'));
  if (sources.length !== PYTHON_APP_FILES.size || !sameSet(new Set(sources), PYTHON_APP_FILES)) throw new Error('Unexpected embedded Python app sources');
  if (digestBytes(readLimited(pythonApp, 'topics.py', 256 * 1024)) !== TOPICS_SHA256) throw new Error('Bundled topics source does not match the pinned Control engine');
  const stdlib = new ZipArchive(readLimited(archive, PYTHON_STDLIB, 32 * 1024 * 1024));
  if (stdlib.namelist().filter(name => name === SQLITE_EXTENSION).length !== 1) throw new Error('Embedded Python requires exactly one ARM64 SQLite extension');
  requireArm64Elf(stdlib, SQLITE_EXTENSION);
  if (digestBytes(readLimited(stdlib, SQLITE_EXTENSION, 512 * 1024)) !== SQLITE_SHA256) throw new Error('Bundled SQLite extension does not match the pinned ARM64 runtime');
  return [librarySet, {
    version: '3.13.16', topicsSha256: TOPICS_SHA256, sqliteExtension: SQLITE_EXTENSION,
    publicNotices: Object.keys(PYTHON_NOTICES).sort(),
  }];
}
export function inspectLegacyEmbeddedControlPayload(input) {
  const archive = openArchive(input), names = archive.namelist();
  if (new Set(names).size !== names.length) throw new Error('APK contains duplicate entries');
  requireCredentialFreeApk(archive);
  const [, python] = inspectLegacyControlNativePayload(archive);
  if (python === null) throw new Error('Current Control requires the embedded Python/topics runtime');
  for (const [name, digest] of Object.entries(TUNNEL_BINARIES)) {
    if (digestBytes(readLimited(archive, name, 64 * 1024 * 1024)) !== digest) throw new Error(`Bundled tunnel binary does not match its packaging pin: ${name}`);
  }
  const notices = Object.fromEntries([...TUNNEL_NOTICES].sort().map(name => [name, digestBytes(readLimited(archive, name, 2 * 1024 * 1024))]));
  return { embedded_python: python, tunnel_binaries: { ...TUNNEL_BINARIES }, tunnel_notices: notices };
}

// Compatibility for the preview signer's historical shape-only inspection. This
// is NOT current-generation qualification; use inspectCurrentControlPayload.
export const inspectControlNativePayload = inspectLegacyControlNativePayload;

export const NATIVE_TOPICS_GENERATION = 'native-topics-v1';
export const NATIVE_TOPICS_SOURCE_SHA256 = Object.freeze({
  'app/src/main/java/dev/aicore/app/phone/PhoneTopics.kt': 'de4e1f69f6cc2557f98c9463d7a560fd706f96f7537e594d84c17d90d2432db9',
  'app/src/main/java/dev/aicore/app/phone/PhoneTopicsDatabase.kt': '8a9e02771a889472906ac335c38e848a32efdc8cae3252a4445375da15cff402',
  'app/src/main/java/dev/aicore/app/phone/PhoneTopicsArchive.kt': 'a060964f640decf52d071a806f5e681275c6a41b8531c3d2661ee3ce61d9f0dc',
  'app/src/main/java/dev/aicore/app/phone/PhoneAppTools.kt': 'c13ae0bbabfa1082630e775d7eb020da1cd7809c3292e1ad64a61af728b7771e',
});
const topicsPrefix = 'dev.aicore.app.phone.';
// These are existing methods, not additional keep rules or synthetic markers.
export const NATIVE_TOPICS_METHODS = Object.freeze([
  ['PhoneAppTools', 'dispatchTopics', 'java.lang.String', 'java.lang.String,java.lang.String'],
  ['PhoneTopics', 'dispatch', 'org.json.JSONObject', 'java.lang.String,java.lang.Object'],
  ['PhoneTopicsDatabase', 'initialize', 'void', 'android.database.sqlite.SQLiteDatabase'],
  ['PhoneTopicsDatabase', 'open', 'android.database.sqlite.SQLiteDatabase', 'java.io.File,boolean,boolean,boolean'],
  ['PhoneTopicsArchive', 'validate', 'void', 'java.io.File'],
  ['PhoneTopicsArchive', 'snapshot', 'void', 'java.io.File,java.io.File'],
].map(([owner, name, result, args]) => Object.freeze({ owner: topicsPrefix + owner, name, result, args })));

/** Declaration-only DEX audit: referenced type/method tables are not definitions.
 * Accepts standard standalone DEX 035-040. Checks integrity, bounds, ownership,
 * duplicate definitions and nonempty code items; does not execute bytecode.
 */
export function inspectDexDeclarations(data) {
  if (data.length < 112 || !/^dex\n0(?:3[5-9]|40)\0$/.test(data.subarray(0, 8).toString('latin1'))) throw new Error('Unsupported DEX version');
  const bounds = (offset, size) => {
    if (!Number.isSafeInteger(offset) || !Number.isSafeInteger(size) || offset < 0 || size < 0 || offset + size > data.length) throw new Error('Truncated DEX data');
  };
  const u16 = offset => { bounds(offset, 2); return data.readUInt16LE(offset); };
  const u32 = offset => { bounds(offset, 4); return data.readUInt32LE(offset); };
  if (u32(32) !== data.length || u32(36) !== 112 || u32(40) !== 0x12345678) throw new Error('Invalid DEX header');
  if (!createHash('sha1').update(data.subarray(32)).digest().equals(data.subarray(12, 32))) throw new Error('Invalid DEX signature');
  let a = 1, b = 0;
  for (const byte of data.subarray(12)) { a = (a + byte) % 65521; b = (b + a) % 65521; }
  if (((b * 65536 + a) >>> 0) !== u32(8)) throw new Error('Invalid DEX checksum');
  const uleb = offset => {
    let value = 0;
    for (let shift = 0; shift < 35; shift += 7) {
      bounds(offset, 1); const byte = data[offset++];
      value += (byte & 127) * 2 ** shift;
      if (!(byte & 128)) {
        if (value > 0xffffffff) break;
        return [value, offset];
      }
    }
    throw new Error('Invalid DEX ULEB128');
  };
  const table = (header, width, read) => {
    const count = u32(header), offset = u32(header + 4);
    bounds(offset, count * width);
    if (count && (offset < 112 || offset % 4)) throw new Error('Invalid DEX table offset');
    return Array.from({ length: count }, (_, index) => read(offset + index * width));
  };
  const at = (values, index) => {
    if (!Number.isInteger(index) || index < 0 || index >= values.length) throw new Error('Invalid DEX table index');
    return values[index];
  };
  const strings = table(56, 4, offset => {
    const [, start] = uleb(u32(offset)), end = data.indexOf(0, start);
    if (end < 0) throw new Error('Unterminated DEX string');
    // Required JVM names/signatures are ASCII. Unrelated modified-UTF8 strings
    // are not treated as evidence for any required class or method.
    return data.subarray(start, end).toString('utf8');
  });
  const types = table(64, 4, offset => at(strings, u32(offset)));
  const typeList = offset => {
    if (!offset) return [];
    const count = u32(offset); bounds(offset + 4, count * 2);
    return Array.from({ length: count }, (_, index) => at(types, u16(offset + 4 + index * 2)));
  };
  const prototypes = table(72, 12, offset => '(' + typeList(u32(offset + 8)).join('') + ')' + at(types, u32(offset + 4)));
  const fields = table(80, 8, offset => ({ owner: at(types, u16(offset)), name: at(strings, u32(offset + 4)), type: at(types, u16(offset + 2)) }));
  const methods = table(88, 8, offset => ({ owner: at(types, u16(offset)), name: at(strings, u32(offset + 4)), descriptor: at(prototypes, u16(offset + 2)) }));
  const classes = new Set(), declarations = new Map();
  table(96, 32, offset => {
    const owner = at(types, u32(offset));
    if (classes.has(owner)) throw new Error('Duplicate DEX class definition');
    classes.add(owner);
    let pos = u32(offset + 24);
    if (!pos) return;
    const next = () => { const [value, end] = uleb(pos); pos = end; return value; };
    const counts = [next(), next(), next(), next()];
    const definedFields = new Set();
    counts.forEach((count, group) => {
      let index = 0;
      if (count > (group < 2 ? fields.length : methods.length)) throw new Error('Invalid DEX declaration count');
      for (let n = 0; n < count; n++) {
        index += next(); const flags = next(), item = at(group < 2 ? fields : methods, index);
        if (item.owner !== owner) throw new Error('DEX declaration belongs to a different class');
        if (group < 2) {
          if (definedFields.has(index)) throw new Error('Duplicate DEX field definition');
          definedFields.add(index); continue;
        }
        const codeOffset = next(), key = item.owner + '->' + item.name + item.descriptor;
        if (declarations.has(key)) throw new Error('Duplicate DEX method definition');
        if (codeOffset) {
          bounds(codeOffset, 16);
          const instructions = u32(codeOffset + 12);
          if (codeOffset % 4 || !instructions || (flags & 0x500)) throw new Error('Invalid DEX method code');
          bounds(codeOffset + 16, instructions * 2);
        } else if (!(flags & 0x500)) throw new Error('Concrete DEX method has no code');
        declarations.set(key, { ...item, code: codeOffset !== 0 });
      }
    });
  });
  return { classes, declarations, types: new Set(types) };
}

/** R8 class/method mappings, including source-qualified inline frames and
 * residualsignature metadata. Each frame is tied to its concrete residual
 * method, so mapping strings or class-table references alone cannot qualify.
 */
export function inspectTopicsMapping(text) {
  const classes = new Map(), groups = [];
  let owner = null, residualOwner = null, lastGroup = null, lastRecordWasField = false;
  for (const line of text.split(/\r?\n/)) {
    if (!line.trim()) continue;
    if (line.trimStart().startsWith('#')) {
      if (line.includes('com.android.tools.r8.residualsignature') && !lastRecordWasField) {
        let metadata;
        try { metadata = JSON.parse(line.trimStart().slice(1).trim()); }
        catch { throw new Error('Invalid R8 residual signature metadata'); }
        if (!lastGroup || typeof metadata.signature !== 'string') throw new Error('Orphan R8 residual signature metadata');
        lastGroup.residualSignature = metadata.signature;
      }
      continue;
    }
    const classLine = /^(\S+) -> (\S+):$/.exec(line);
    if (classLine) {
      [, owner, residualOwner] = classLine;
      if (classes.has(owner)) throw new Error('Duplicate R8 source class mapping');
      classes.set(owner, residualOwner); lastGroup = null; lastRecordWasField = false; continue;
    }
    if (!owner || !/^\s/.test(line)) throw new Error('Invalid R8 mapping record');
    const method = /^\s+(?:(\d+):(\d+):)?(\S+) ([^\s(]+)\(([^)]*)\)(?::\d+(?::\d+)?)? -> (\S+)$/.exec(line);
    if (!method) {
      if (/^\s+\S+ \S+ -> \S+$/.test(line)) { lastGroup = null; lastRecordWasField = true; continue; } // Field mapping.
      throw new Error('Unrecognized R8 mapping member');
    }
    lastRecordWasField = false;
    const [, first, last, result, qualifiedName, args, residualName] = method;
    const dot = qualifiedName.lastIndexOf('.');
    const frame = { owner: dot < 0 ? owner : qualifiedName.slice(0, dot), name: qualifiedName.slice(dot + 1), result, args };
    const range = first === undefined ? null : first + ':' + last;
    if (!lastGroup || range === null || lastGroup.range !== range || lastGroup.residualName !== residualName || lastGroup.residualOwner !== residualOwner) {
      lastGroup = { residualOwner, residualName, range, frames: [] };
      groups.push(lastGroup);
    }
    lastGroup.frames.push(frame);
  }
  if (!classes.size) throw new Error('R8 mapping has no source class records');
  if ([...classes.keys()].some(name => name === 'com.chaquo.python' || name.startsWith('com.chaquo.python.')) || groups.some(group => group.frames.some(frame => frame.owner.startsWith('com.chaquo.python.')))) {
    throw new Error('Native topics mapping contains Chaquopy classes');
  }
  const primitives = { void: 'V', boolean: 'Z', byte: 'B', char: 'C', short: 'S', int: 'I', long: 'J', float: 'F', double: 'D' };
  const type = name => {
    let arrays = '';
    while (name.endsWith('[]')) { arrays += '['; name = name.slice(0, -2); }
    return arrays + (primitives[name] || 'L' + (classes.get(name) || name).replaceAll('.', '/') + ';');
  };
  for (const group of groups) {
    const outer = group.frames.at(-1);
    group.ownerDescriptor = 'L' + group.residualOwner.replaceAll('.', '/') + ';';
    group.descriptor = group.residualSignature || '(' + (outer.args ? outer.args.split(',').map(arg => type(arg.trim())).join('') : '') + ')' + type(outer.result);
    if (!/^\((?:\[*(?:[ZBCSIJFD]|L[^;()]+;))*\)(?:V|\[*(?:[ZBCSIJFD]|L[^;()]+;))$/.test(group.descriptor)) throw new Error('Invalid R8 residual method descriptor');
  }
  return { classes, groups };
}
function readBoundedFile(path, limit) {
  const size = statSync(path).size;
  if (size <= 0 || size > limit) throw new Error('Unexpected source or mapping artifact size');
  return readFileSync(path);
}
export function inspectNativeTopicsControlPayload(input, { mapping, sourceRoot } = {}) {
  const archive = openArchive(input), names = archive.namelist();
  if (names.length !== new Set(names).size) throw new Error('APK contains duplicate entries');
  requireCredentialFreeApk(archive);
  if (names.some(name => name === 'assets/chaquopy' || name.startsWith(PYTHON_ASSETS))) throw new Error('Native topics APK must not contain a Chaquopy bundle');
  const libraries = new Set(names.filter(name => name.startsWith('lib/') && name.endsWith('.so')));
  if (!sameSet(libraries, CONTROL_LIBRARIES)) throw new Error('Native topics requires exactly the six ARM64 Control libraries');
  for (const name of CONTROL_LIBRARIES) requireArm64Elf(archive, name);
  for (const [name, digest] of Object.entries(TUNNEL_BINARIES)) {
    if (digestBytes(readLimited(archive, name, 64 * 1024 * 1024)) !== digest) throw new Error(`Bundled tunnel binary does not match its packaging pin: ${name}`);
  }
  const notices = Object.fromEntries([...TUNNEL_NOTICES].sort().map(name => [name, digestBytes(readLimited(archive, name, 2 * 1024 * 1024))]));
  if (mapping === undefined || mapping === null) throw new Error('Native topics qualification requires the matching R8 mapping');
  const mappingArtifact = Buffer.isBuffer(mapping) ? mapping : readBoundedFile(mapping, 32 * 1024 * 1024);
  if (!mappingArtifact.length || mappingArtifact.length > 32 * 1024 * 1024) throw new Error('Unexpected R8 mapping size');
  const mappingBytes = mappingArtifact[0] === 0x1f && mappingArtifact[1] === 0x8b ? gunzipSync(mappingArtifact, { maxOutputLength: 32 * 1024 * 1024 }) : mappingArtifact;
  const mapped = inspectTopicsMapping(new TextDecoder('utf-8', { fatal: true }).decode(mappingBytes));
  const root = sourceRoot ?? resolve(dirname(fileURLToPath(import.meta.url)), '..');
  for (const [name, digest] of Object.entries(NATIVE_TOPICS_SOURCE_SHA256)) {
    if (digestBytes(readBoundedFile(resolve(root, name), 256 * 1024)) !== digest) throw new Error(`Native topics source differs from the qualified source snapshot: ${name}`);
  }
  const dexNames = names.filter(name => /^classes(?:[2-9]|[1-9][0-9]+)?\.dex$/.test(name));
  if (!dexNames.includes('classes.dex')) throw new Error('Native topics APK has no primary DEX');
  if (names.some(name => name.endsWith('.dex') && !dexNames.includes(name))) throw new Error('Unexpected DEX entry outside the native topics multidex contract');
  const classes = new Set(), declarations = new Map(), dexEntries = [];
  for (const name of dexNames.sort()) {
    const bytes = readLimited(archive, name, 64 * 1024 * 1024), dex = inspectDexDeclarations(bytes);
    if ([...dex.types].some(type => type.includes('Lcom/chaquo/python/'))) throw new Error('Native topics DEX contains Chaquopy types');
    for (const owner of dex.classes) {
      if (classes.has(owner)) throw new Error('Duplicate DEX class definition across APK entries');
      classes.add(owner);
    }
    for (const [key, method] of dex.declarations) declarations.set(key, { ...method, dex: name });
    dexEntries.push({ path: name, sha256: digestBytes(bytes) });
  }
  if (!declarations.get('Ldev/aicore/app/phone/PhoneAppTools;->dispatchTopics(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;')?.code) {
    throw new Error('Native topics requires the exact concrete PhoneAppTools.dispatchTopics DEX declaration');
  }
  const implementations = NATIVE_TOPICS_METHODS.map(required => {
    const candidates = mapped.groups.filter(group => group.frames.some(frame => Object.keys(required).every(key => required[key] === frame[key])));
    const matches = candidates.flatMap(group => {
      const method = declarations.get(group.ownerDescriptor + '->' + group.residualName + group.descriptor);
      return method?.code ? [{ dex: method.dex, owner: method.owner, name: method.name, descriptor: method.descriptor, inlined: group.frames.length > 1 }] : [];
    });
    if (!matches.length) throw new Error(`Native topics implementation is absent from mapped DEX definitions: ${required.owner}.${required.name}`);
    return { source_owner: required.owner, source_method: required.name, residual_methods: matches };
  });
  return {
    native_topics: {
      generation: NATIVE_TOPICS_GENERATION, source_sha256: { ...NATIVE_TOPICS_SOURCE_SHA256 },
      mapping_artifact_sha256: digestBytes(mappingArtifact), mapping_sha256: digestBytes(mappingBytes),
      dex_entries: dexEntries, implementations,
      scope: 'Qualified source snapshot and supplied R8 mapping bound to concrete APK DEX method definitions, including mapped inline frames. Static provenance only; does not prove runtime behavior or independently attest the build inputs.',
    },
    tunnel_binaries: { ...TUNNEL_BINARIES }, tunnel_notices: notices,
  };
}
/** Select a generation explicitly for historical embedded-Python audits. There
 * is no native-libraries-only fallback for current native-topics qualification.
 */
export function inspectCurrentControlPayload(input, { generation = NATIVE_TOPICS_GENERATION, ...options } = {}) {
  if (generation === NATIVE_TOPICS_GENERATION) return inspectNativeTopicsControlPayload(input, options);
  if (generation === 'embedded-python-v1') return inspectLegacyEmbeddedControlPayload(input);
  throw new Error('Unknown Control payload generation');
}
