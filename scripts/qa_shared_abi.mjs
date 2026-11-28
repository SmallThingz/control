#!/usr/bin/env node
/**
 * Generate the uiQa external ABI with TraceReferences; check APK DEX linkage.
 * Offline only: reads existing models, classfiles and APKs, never builds.
 * Checks descriptor presence and direct parent package access, not member access,
 * invocation behavior, class-loader identity or reflection.
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { inflateRawSync } from 'node:zlib';
import { spawnSync } from 'node:child_process';
import { isDeepStrictEqual } from 'node:util';

const SCRIPT = fileURLToPath(import.meta.url);
const compare = (a, b) => a < b ? -1 : a > b ? 1 : 0;
const tupleCompare = (a, b) => {
  for (let i = 0; i < Math.min(a.length, b.length); i++) {
    const c = compare(a[i], b[i]);
    if (c) return c;
  }
  return a.length - b.length;
};
// JS Set compares arrays by identity; member descriptors require value equality.
export class TupleSet extends Map {
  constructor(values = []) { super(); for (const value of values) this.add(value); }
  add(value) { super.set(JSON.stringify(value), value); return this; }
  has(value) { return super.has(JSON.stringify(value)); }
  [Symbol.iterator]() { return this.values(); }
}
export class Definition {
  constructor(parents = [], { methods = [], fields = [], annotation = false, access_flags = 1 } = {}) {
    this.parents = parents;
    this.methods = new TupleSet(methods);
    this.fields = new TupleSet(fields);
    this.annotation = annotation;
    this.access_flags = access_flags;
  }
}
export const sha = p => createHash('sha256').update(fs.readFileSync(p)).digest('hex');
export const descriptor_types = value => new Set(value.match(/L[^;<>]+;/g) ?? []);
const addAll = (target, values) => { for (const value of values) target.add(value); };
const packageOf = name => name.slice(0, Math.max(0, name.lastIndexOf('/')));
const ascii = value => value.replace(/[\u007f-\uffff]/g, c => '\\u' + c.charCodeAt(0).toString(16).padStart(4, '0'));
const json = value => ascii(JSON.stringify(value, null, 2)) + '\n';
// Match the compact Python CLI summaries, including their spaces.
const summary = value => ascii(JSON.stringify(value)).replace(/([,:])(?=(?:[^"\\]|\\.|"(?:[^"\\]|\\.)*")*$)/g, '$1 ');

const crcTable = Array.from({ length: 256 }, (_, n) => {
  for (let i = 0; i < 8; i++) n = (n & 1) ? 0xedb88320 ^ (n >>> 1) : n >>> 1;
  return n >>> 0;
});
const crc32 = data => {
  let crc = 0xffffffff;
  for (const byte of data) crc = crcTable[(crc ^ byte) & 255] ^ (crc >>> 8);
  return (crc ^ 0xffffffff) >>> 0;
};
const safe64 = (data, offset) => {
  const n = data.readBigUInt64LE(offset);
  if (n > BigInt(Number.MAX_SAFE_INTEGER)) throw new Error('ZIP offset exceeds safe integer range');
  return Number(n);
};

/** Native ZIP reader, including data descriptors, ZIP64 and APK signing blocks.
 * Central-directory offsets select entries; local headers need not carry sizes.
 */
export function read_zip(filename) {
  const data = fs.readFileSync(filename);
  let end = -1;
  for (let p = data.length - 22; p >= Math.max(0, data.length - 65557); p--) {
    if (data.readUInt32LE(p) === 0x06054b50 && p + 22 + data.readUInt16LE(p + 20) === data.length) {
      end = p; break;
    }
  }
  if (end < 0) throw new Error('Not a ZIP archive');
  if (data.readUInt16LE(end + 4) || data.readUInt16LE(end + 6)) throw new Error('Multi-disk ZIP is unsupported');
  let count = data.readUInt16LE(end + 10), offset = data.readUInt32LE(end + 16);
  if (count === 0xffff || offset === 0xffffffff || data.readUInt32LE(end + 12) === 0xffffffff) {
    if (end < 20 || data.readUInt32LE(end - 20) !== 0x07064b50) throw new Error('Missing ZIP64 directory');
    const z = safe64(data, end - 12);
    if (data.readUInt32LE(z) !== 0x06064b50 || data.readUInt32LE(z + 16) || data.readUInt32LE(z + 20)) {
      throw new Error('Invalid ZIP64 directory');
    }
    count = safe64(data, z + 32); offset = safe64(data, z + 48);
  }
  const entries = [], extents = [], centralOffset = offset;
  for (let i = 0; i < count; i++) {
    if (data.readUInt32LE(offset) !== 0x02014b50) throw new Error('Invalid ZIP directory');
    const flags = data.readUInt16LE(offset + 8), method = data.readUInt16LE(offset + 10);
    const crc = data.readUInt32LE(offset + 16);
    let compressed = data.readUInt32LE(offset + 20), size = data.readUInt32LE(offset + 24);
    const namesize = data.readUInt16LE(offset + 28), extrasize = data.readUInt16LE(offset + 30);
    let local = data.readUInt32LE(offset + 42);
    const rawName = data.subarray(offset + 46, offset + 46 + namesize);
    const name = rawName.toString('utf8');
    const extraStart = offset + 46 + namesize, extraEnd = extraStart + extrasize;
    for (let p = extraStart; p < extraEnd;) {
      const tag = data.readUInt16LE(p), length = data.readUInt16LE(p + 2);
      if (p + 4 + length > extraEnd) throw new Error('Invalid ZIP extra field');
      if (tag === 1) {
        let at = p + 4;
        if (size === 0xffffffff) { size = safe64(data, at); at += 8; }
        if (compressed === 0xffffffff) { compressed = safe64(data, at); at += 8; }
        if (local === 0xffffffff) local = safe64(data, at);
      }
      p += 4 + length;
    }
    const extent = { local, end: centralOffset };
    extents.push(extent);
    entries.push({ name, read() {
      if (flags & 1) throw new Error('Encrypted ZIP entry');
      if (local + 30 > data.length) throw new Error('Truncated ZIP local header');
      if (local + 30 > extent.end) throw new Error('Overlapping ZIP entries or central directory');
      if (data.readUInt32LE(local) !== 0x04034b50) throw new Error('Invalid ZIP local header');
      const localNameSize = data.readUInt16LE(local + 26);
      const start = local + 30 + localNameSize + data.readUInt16LE(local + 28);
      if (start + compressed > data.length) throw new Error('Truncated ZIP entry');
      if (start + compressed > extent.end) throw new Error('Overlapping ZIP entries or central directory');
      if (!data.subarray(local + 30, local + 30 + localNameSize).equals(rawName)) {
        throw new Error('ZIP local filename disagrees with central directory');
      }
      const packed = data.subarray(start, start + compressed);
      let result;
      if (method === 0) result = packed;
      else if (method === 8) result = inflateRawSync(packed, { maxOutputLength: Math.max(1, size) });
      else throw new Error('Unsupported ZIP compression: ' + method);
      if (result.length !== size || crc32(result) !== crc) throw new Error('Corrupt ZIP entry: ' + name);
      return result;
    } });
    offset = extraEnd + data.readUInt16LE(offset + 32);
  }
  // Physical order, not central-directory order, defines each entry's boundary.
  // Signing blocks and data descriptors may occupy gaps between these extents.
  let boundary = centralOffset;
  for (const extent of extents.sort((a, b) => b.local - a.local)) {
    if (extent.local === boundary) throw new Error('Overlapping ZIP entries or central directory');
    extent.end = boundary;
    boundary = extent.local;
  }
  return entries;
}

/** Deterministic stored ZIP, byte-compatible with the original ZipInfo writer. */
export function write_zip(filename, entries) {
  const local = [], central = [];
  let offset = 0, directorySize = 0;
  for (const [name, bytes] of entries) {
    const data = Buffer.from(bytes), encoded = Buffer.from(name), crc = crc32(data);
    const flags = /^[\x00-\x7f]*$/.test(name) ? 0 : 0x800;
    const header = Buffer.alloc(30);
    header.writeUInt32LE(0x04034b50); header.writeUInt16LE(20, 4);
    header.writeUInt16LE(flags, 6); header.writeUInt16LE(33, 12);
    header.writeUInt32LE(crc, 14); header.writeUInt32LE(data.length, 18);
    header.writeUInt32LE(data.length, 22); header.writeUInt16LE(encoded.length, 26);
    const record = Buffer.alloc(46);
    record.writeUInt32LE(0x02014b50); record.writeUInt16LE(0x314, 4);
    record.writeUInt16LE(20, 6); record.writeUInt16LE(flags, 8); record.writeUInt16LE(33, 14);
    record.writeUInt32LE(crc, 16); record.writeUInt32LE(data.length, 20);
    record.writeUInt32LE(data.length, 24); record.writeUInt16LE(encoded.length, 28);
    record.writeUInt32LE(0o600 << 16, 38); record.writeUInt32LE(offset, 42);
    local.push(header, encoded, data); central.push(record, encoded);
    offset += header.length + encoded.length + data.length;
    directorySize += record.length + encoded.length;
  }
  if (entries.length >= 0xffff || offset + directorySize > 0xffffffff) throw new Error('Source class JAR exceeds ZIP32 limits');
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50); end.writeUInt16LE(entries.length, 8); end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(directorySize, 12); end.writeUInt32LE(offset, 16);
  fs.writeFileSync(filename, Buffer.concat([...local, ...central, end]));
}

export function classfile(data) {
  if (data.subarray(0, 4).toString('hex') !== 'cafebabe') throw new Error('Not a classfile');
  let pos = 8;
  const u1 = () => data.readUInt8(pos++);
  const u2 = () => { const n = data.readUInt16BE(pos); pos += 2; return n; };
  const u4 = () => { const n = data.readUInt32BE(pos); pos += 4; return n; };
  const count = u2(), cp = Array(count).fill(null);
  for (let i = 1; i < count; i++) {
    const tag = u1();
    if (tag === 1) { const n = u2(); cp[i] = data.subarray(pos, pos + n).toString('utf8'); pos += n; }
    else if ([7, 8, 16, 19, 20].includes(tag)) cp[i] = [tag, u2()];
    else if ([9, 10, 11, 12, 17, 18].includes(tag)) cp[i] = [tag, u2(), u2()];
    else if ([3, 4].includes(tag)) u4();
    else if ([5, 6].includes(tag)) { u4(); u4(); i++; }
    else if (tag === 15) { u1(); u2(); }
    else throw new Error('Unknown classfile constant tag ' + tag);
  }
  const name = index => { const value = cp[cp[index][1]]; return value.startsWith('[') ? value : 'L' + value + ';'; };
  const flags = u2(), owner = u2(), parent = u2(), parents = parent ? [name(parent)] : [];
  const interfaces = u2();
  for (let i = 0; i < interfaces; i++) parents.push(name(u2()));
  const attributes = () => {
    const count = u2();
    for (let i = 0; i < count; i++) { u2(); const size = u4(); pos += size; }
    if (pos > data.length) throw new Error('Truncated classfile attributes');
  };
  const members = () => {
    const result = new TupleSet(), count = u2();
    for (let i = 0; i < count; i++) { u2(); result.add([cp[u2()], cp[u2()]]); attributes(); }
    return result;
  };
  const fields = members(), methods = members(), refs = new Set();
  cp.forEach((value, index) => {
    if (typeof value === 'string') addAll(refs, descriptor_types(value));
    else if (Array.isArray(value) && value[0] === 7) addAll(refs, descriptor_types(name(index)));
  });
  return [name(owner), new Definition(parents, { methods, fields, annotation: Boolean(flags & 0x2000), access_flags: flags }), refs];
}
export function jar_definitions(paths) {
  const definitions = new Map(), refs = new Set();
  for (const filename of paths) {
    for (const entry of read_zip(filename)) {
      if (!entry.name.endsWith('.class') || entry.name.startsWith('META-INF/')) continue;
      const [name, definition, types] = classfile(entry.read());
      if (definitions.has(name) && !isDeepStrictEqual(definitions.get(name), definition)) {
        throw new Error('Conflicting class definitions: ' + name);
      }
      definitions.set(name, definition); addAll(refs, types);
    }
  }
  return [definitions, refs];
}

export function dex(data) {
  if (!/^dex\n0(?:3[5-9]|40)\0$/.test(data.subarray(0, 8).toString('ascii'))) throw new Error('Unsupported DEX version');
  if (data.readUInt32LE(40) !== 0x12345678) throw new Error('Unsupported DEX byte order');
  const uleb = start => {
    let value = 0, pos = start;
    for (let shift = 0; shift < 35; shift += 7) {
      const byte = data.readUInt8(pos++);
      value += (byte & 127) * 2 ** shift;
      if (byte < 128) return [value, pos];
    }
    throw new Error('Invalid ULEB128');
  };
  const table = (header, widths) => {
    const count = data.readUInt32LE(header), offset = data.readUInt32LE(header + 4);
    const size = widths.reduce((a, b) => a + b, 0);
    if (offset + count * size > data.length) throw new Error('Truncated DEX table');
    return Array.from({ length: count }, (_, i) => {
      let p = offset + i * size;
      return widths.map(width => { const n = data.readUIntLE(p, width); p += width; return n; });
    });
  };
  const strings = table(56, [4]).map(([offset]) => {
    const [, start] = uleb(offset), end = data.indexOf(0, start);
    if (end < 0) throw new Error('Unterminated DEX string');
    return data.subarray(start, end).toString('utf8');
  });
  const types = table(64, [4]).map(([index]) => strings[index]);
  const type_list = offset => offset ? Array.from({ length: data.readUInt32LE(offset) },
    (_, i) => types[data.readUInt16LE(offset + 4 + i * 2)]) : [];
  const prototypes = table(72, [4, 4, 4]).map(([, result, args]) => '(' + type_list(args).join('') + ')' + types[result]);
  const fields = table(80, [2, 2, 4]).map(([owner, kind, name]) => [types[owner], strings[name], types[kind]]);
  const methods = table(88, [2, 2, 4]).map(([owner, proto, name]) => [types[owner], strings[name], prototypes[proto]]);
  const definitions = new Map();
  for (const [owner, flags, parent, interfaces, , , class_data] of table(96, [4, 4, 4, 4, 4, 4, 4, 4])) {
    const parents = [...(parent === 0xffffffff ? [] : [types[parent]]), ...type_list(interfaces)];
    const definition = new Definition(parents, { annotation: Boolean(flags & 0x2000), access_flags: flags });
    if (class_data) {
      let pos = class_data;
      const next = () => { const [n, end] = uleb(pos); pos = end; return n; };
      const sizes = [next(), next(), next(), next()];
      sizes.forEach((count, group) => {
        let index = 0;
        for (let i = 0; i < count; i++) {
          index += next(); next(); // delta and member access flags
          if (group >= 2) { next(); definition.methods.add(methods[index].slice(1)); }
          else definition.fields.add(fields[index].slice(1));
        }
      });
    }
    definitions.set(types[owner], definition);
  }
  return [definitions, new Set(types), new TupleSet(methods), new TupleSet(fields)];
}
export function apk(filename) {
  const definitions = new Map(), types = new Set(), methods = new TupleSet(), fields = new TupleSet();
  const entries = read_zip(filename).filter(e => /^classes(?:[2-9]|[1-9][0-9]+)?\.dex$/.test(e.name))
    .sort((a, b) => compare(a.name, b.name));
  if (!entries.length) throw new Error('APK has no DEX definitions');
  for (const entry of entries) {
    const [ds, ts, ms, fs] = dex(entry.read());
    for (const [name, definition] of ds) {
      if (definitions.has(name)) throw new Error('Duplicate DEX class definition');
      definitions.set(name, definition);
    }
    addAll(types, ts); addAll(methods, ms); addAll(fields, fs);
  }
  return [definitions, types, methods, fields];
}
export function resolves(definitions, owner, member, kind, visited = new Set()) {
  if (visited.has(owner) || !definitions.has(owner)) return false;
  visited.add(owner);
  const definition = definitions.get(owner);
  if (definition[kind].has(member)) return true;
  if (kind === 'methods' && ['<init>', '<clinit>'].includes(member[0])) return false;
  return definition.parents.some(p => resolves(definitions, p, member, kind, visited));
}
export function inheritance_access_errors(program, definitions) {
  const errors = [];
  for (const [child, definition] of [...program].sort(([a], [b]) => compare(a, b))) {
    for (const parent of definition.parents) {
      const target = definitions.get(parent);
      if (target && !(target.access_flags & 1) && packageOf(child) !== packageOf(parent)) {
        errors.push({ child, parent, child_access_flags: definition.access_flags, parent_access_flags: target.access_flags });
      }
    }
  }
  return errors;
}
export function package_access_pins(definitions, kept) {
  const children = new Map();
  for (const [child, definition] of definitions) for (const parent of definition.parents) {
    if (!children.has(parent)) children.set(parent, new Set());
    children.get(parent).add(child);
  }
  const pending = [...kept].filter(n => definitions.has(n) && !(definitions.get(n).access_flags & 1));
  const visited = new Set(), pins = new Set();
  while (pending.length) {
    const parent = pending.pop();
    if (visited.has(parent)) continue;
    visited.add(parent);
    for (const child of children.get(parent) ?? []) {
      if (packageOf(child) !== packageOf(parent)) throw new Error('Original target has inaccessible parent: ' + child + ' -> ' + parent);
      if (!kept.has(child)) pins.add(child);
      if (!(definitions.get(child).access_flags & 1)) pending.push(child);
    }
  }
  return [...pins].sort(compare);
}

// Exact hidden framework overloads only. These are never evidence of support.
export const HIDDEN_OWNER = 'Landroidx/test/internal/runner/hidden/ExposedInstrumentationApi;';
export const HIDDEN_ARGUMENTS = [
  'Landroid/app/Activity;Landroid/content/Intent;I',
  'Landroid/app/Activity;Landroid/content/Intent;ILandroid/os/Bundle;',
  'Landroid/app/Activity;Landroid/content/Intent;ILandroid/os/Bundle;Landroid/os/UserHandle;',
  'Landroid/app/Fragment;Landroid/content/Intent;ILandroid/os/Bundle;',
  'Ljava/lang/String;Landroid/content/Intent;ILandroid/os/Bundle;',
];
export const HIDDEN_METHODS = new TupleSet(HIDDEN_ARGUMENTS.map(args => [HIDDEN_OWNER, 'execStartActivity',
  '(Landroid/content/Context;Landroid/os/IBinder;Landroid/os/IBinder;' + args + ')Landroid/app/Instrumentation$ActivityResult;']));
// VM metadata, not a blanket dalvik.* exemption.
export const VM_METADATA = new Set(['AnnotationDefault', 'EnclosingClass', 'EnclosingMethod', 'InnerClass',
  'MemberClasses', 'MethodParameters', 'Signature', 'SourceDebugExtension', 'Throws'].map(n => 'Ldalvik/annotation/' + n + ';'));
export const platform_jars = android => [path.normalize(android), path.join(path.dirname(android), 'optional/android.test.base.jar'),
  path.join(path.dirname(android), 'optional/android.test.runner.jar')];
const hashes = paths => Object.fromEntries(paths.map(p => [p, sha(p)]));

export function check(args, { write_report = (p, report) => fs.writeFileSync(p, json(report)) } = {}) {
  const [platform] = jar_definitions(platform_jars(args.android_jar));
  const [app] = apk(args.app_apk), [tests, types, methods, fields] = apk(args.test_apk);
  if ([...app.keys()].some(n => tests.has(n))) throw new Error('App/test DEX define duplicate classes');
  const definitions = new Map([...platform, ...app, ...tests]);
  const inaccessible_parents = inheritance_access_errors(new Map([...app, ...tests]), definitions);
  const missing_types = [...new Set([...types].flatMap(value => [...descriptor_types(value)])
    .filter(t => !definitions.has(t) && !VM_METADATA.has(t)))].sort(compare);
  const missing_methods = [...methods].filter(m => !HIDDEN_METHODS.has(m) &&
    !(m[0].startsWith('[') && m[1] === 'clone' && m[2] === '()Ljava/lang/Object;') &&
    !resolves(definitions, m[0], m.slice(1), 'methods')).sort(tupleCompare);
  const missing_fields = [...fields].filter(f => !resolves(definitions, f[0], f.slice(1), 'fields')).sort(tupleCompare);
  const report = {
    app_sha256: sha(args.app_apk), test_sha256: sha(args.test_apk), missing_types, missing_methods, missing_fields,
    inaccessible_parents,
    sdk_hidden_methods_unverified: [...methods].filter(m => HIDDEN_METHODS.has(m)).sort(tupleCompare),
    vm_metadata_types: [...types].filter(t => VM_METADATA.has(t)).sort(compare),
    platform_jars: hashes(platform_jars(args.android_jar)), app_classes: app.size, test_classes: tests.size,
    scope: 'DEX symbolic type/member presence with superclass/interface lookup and direct parent package access; not member access, class-loader identity, invocation kind, reflection or execution',
    passed: !(missing_types.length || missing_methods.length || missing_fields.length || inaccessible_parents.length),
  };
  write_report(args.output, report);
  console.log(summary(Object.fromEntries(['inaccessible_parents', 'missing_fields', 'missing_methods', 'missing_types'].map(k => [k, report[k].length]))));
  return report.passed ? 0 : 1;
}

// AGP model XML needs only elements and attributes. Parse the structure (not a
// regex search for package tags) and fail closed on malformed/unsupported input.
function model_xml(filename) {
  const text = fs.readFileSync(filename, 'utf8').replace(/^\uFEFF/, '');
  const root = { children: [] }, stack = [root];
  const decode = value => value.replace(/[\t\r\n]/g, ' ').replace(/&([^;]+);/g, (_, entity) => {
    const known = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };
    if (Object.hasOwn(known, entity)) return known[entity];
    if (/^#(?:[0-9]+|x[0-9a-fA-F]+)$/.test(entity)) return String.fromCodePoint(entity[1] === 'x' ? parseInt(entity.slice(2), 16) : Number(entity.slice(1)));
    throw new Error('Unsupported XML entity: ' + entity);
  });
  let pos = 0;
  while (pos < text.length) {
    if (text.startsWith('<!--', pos) || text.startsWith('<?', pos)) {
      const marker = text.startsWith('<!--', pos) ? '-->' : '?>', end = text.indexOf(marker, pos);
      if (end < 0) throw new Error('Unterminated XML declaration/comment');
      pos = end + marker.length; continue;
    }
    if (text[pos] !== '<') {
      const end = text.indexOf('<', pos), next = end < 0 ? text.length : end;
      if (text.slice(pos, next).trim()) throw new Error('Unexpected XML text');
      pos = next; continue;
    }
    const match = /^<\s*(\/?)\s*([\w:.-]+)/.exec(text.slice(pos));
    if (!match) throw new Error('Unsupported XML markup');
    pos += match[0].length;
    const closing = Boolean(match[1]), node = { name: match[2], attributes: Object.create(null), children: [] };
    while (true) {
      const whitespace = /^\s*/.exec(text.slice(pos))[0]; pos += whitespace.length;
      if (text.startsWith('/>', pos) || text[pos] === '>') break;
      const attr = /^([\w:.-]+)\s*=\s*(?:"([^"<]*)"|'([^'<]*)')/.exec(text.slice(pos));
      if (closing || !attr || !whitespace || Object.hasOwn(node.attributes, attr[1])) throw new Error('Invalid XML attribute');
      const value = attr[2] ?? attr[3];
      if (/&(?!(?:amp|lt|gt|quot|apos|#\d+|#x[\da-fA-F]+);)/.test(value)) throw new Error('Invalid XML entity');
      node.attributes[attr[1]] = decode(value); pos += attr[0].length;
    }
    const empty = text.startsWith('/>', pos); pos += empty ? 2 : 1;
    if (closing) {
      if (empty || stack.length === 1 || stack.pop().name !== node.name) throw new Error('Mismatched XML element');
    } else {
      stack.at(-1).children.push(node);
      if (!empty) stack.push(node);
    }
  }
  if (stack.length !== 1 || root.children.length !== 1) throw new Error('Incomplete XML model');
  return root.children[0];
}
export function runtime_model(directory) {
  const libraries = model_xml(path.join(directory, 'uiQa-artifact-libraries.xml'));
  const jars = new Map(libraries.children.map(x => [x.attributes.name, (x.attributes.jars ?? '').split(path.delimiter)]));
  const pkg = model_xml(path.join(directory, 'uiQa-artifact-dependencies.xml')).children.find(x => x.name === 'package');
  if (!pkg || pkg.attributes.roots === undefined) throw new Error('Runtime model has no package roots');
  const result = new Map();
  for (const name of pkg.attributes.roots.split(',')) {
    if (!jars.has(name)) throw new Error('Unknown runtime model root: ' + name);
    const paths = jars.get(name);
    if (!(paths.length === 1 && paths[0] === '')) result.set(name, paths);
  }
  return result;
}
export function allowed_diagnostic(message) {
  if (['CanIgnoreReturnValue', 'MustBeClosed', 'InlineMe'].some(n => message === 'Missing class com.google.errorprone.annotations.' + n)) return true;
  if (['Missing class java.lang.invoke.StringConcatFactory',
    'Missing method java.lang.invoke.CallSite java.lang.invoke.StringConcatFactory.makeConcatWithConstants(java.lang.invoke.MethodHandles$Lookup, java.lang.String, java.lang.invoke.MethodType, java.lang.String, java.lang.Object[])'].includes(message)) return true;
  const prefix = 'Missing method android.app.Instrumentation$ActivityResult androidx.test.internal.runner.hidden.ExposedInstrumentationApi.execStartActivity(android.content.Context, android.os.IBinder, android.os.IBinder, ';
  return ['android.app.Activity, android.content.Intent, int',
    'android.app.Activity, android.content.Intent, int, android.os.Bundle',
    'android.app.Activity, android.content.Intent, int, android.os.Bundle, android.os.UserHandle',
    'android.app.Fragment, android.content.Intent, int, android.os.Bundle',
    'java.lang.String, android.content.Intent, int, android.os.Bundle'].some(ending => message === prefix + ending + ')');
}
export function trace_diagnostics(diagnostic) {
  const messages = [];
  for (const line of diagnostic.split(/\r\n|[\n\r]/)) {
    if (!line.trim()) continue;
    // Match the complete R8 diagnostic, including context, before applying the
    // exact allowance. No other Missing-prefixed line may ride along with it.
    const match = /^(?:Warning: )?(Missing (?:class|method|field) .+?) \(referenced from: (\S.*)\)$/.exec(line);
    if (!match) throw new Error('Unexpected TraceReferences output; inspect trace.log');
    if (!allowed_diagnostic(match[1])) throw new Error('Unresolved TraceReferences diagnostics; inspect trace.log');
    messages.push(match[1]);
  }
  return messages;
}
export const HEADER = `# Generated by scripts/qa_shared_abi.mjs generate. Attach ONLY to uiQa.
# Exact shared dependency boundary referenced by the compiled test harness and
# its retained AndroidX/JUnit support classes; no app-wide or package-wide keep.
# TraceReferences resolves inherited members; descriptor/annotation types are
# supplemented from source classfiles. Exact class-only, allowshrinking pins
# preserve package access beneath non-public ABI ancestors; no member wildcard.
# Regenerate after test/dependency changes; audit both resulting APKs with check.
`;
function classfiles(directory) {
  const result = [];
  const visit = dir => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const p = path.join(dir, entry.name);
      if (entry.isDirectory()) visit(p);
      else if (entry.name.endsWith('.class')) result.push(p);
    }
  };
  if (fs.existsSync(directory)) visit(directory);
  return result.sort((a, b) => tupleCompare(a.split(path.sep), b.split(path.sep)));
}
export function generate(args, {
  write_report = (p, report) => fs.writeFileSync(p, json(report)),
  run_trace = (command) => spawnSync(command[0], command.slice(1), { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 }),
} = {}) {
  const app = runtime_model(args.app_model), tests = runtime_model(args.test_model);
  const sources = [...new Set([...tests].filter(([n]) => !app.has(n)).flatMap(([, paths]) => paths))].sort(compare);
  const explicit_targets = (args.target_jar ?? []).map(p => fs.realpathSync(p));
  for (const p of explicit_targets) {
    if (!fs.statSync(p).isFile()) throw new Error('Explicit target must be an existing class JAR');
    try { read_zip(p); } catch { throw new Error('Explicit target must be an existing class JAR'); }
  }
  const targets = [...new Set([...app.values()].flat().concat(explicit_targets))].sort(compare);
  const output = args.output;
  fs.mkdirSync(output, { recursive: true });
  const classes = classfiles(args.test_classes);
  if (!classes.length) throw new Error('No compiled test classfiles; compile them in the root build first');
  const scratch = path.join(path.dirname(SCRIPT), '../.tmp');
  fs.mkdirSync(scratch, { recursive: true });
  const temp = fs.mkdtempSync(path.join(scratch, 'control-qa-abi-'));
  let report;
  try {
    const source_jar = path.join(temp, 'test-classes.jar');
    write_zip(source_jar, classes.map(p => [path.relative(args.test_classes, p).split(path.sep).join('/'), fs.readFileSync(p)]));
    const [source_defs, source_types] = jar_definitions([source_jar, ...sources]), [target_defs] = jar_definitions(targets);
    if ([...source_defs.keys()].some(n => target_defs.has(n))) throw new Error('Overlapping test-only and main dependency classes; review dependency model');
    const command = [args.java, '-Xmx1g', '-cp', args.trace_jar, 'com.android.tools.r8.tracereferences.TraceReferences',
      '--keep-rules', '--map-diagnostics:MissingDefinitionsDiagnostic', 'error', 'warning'];
    for (const p of platform_jars(args.android_jar)) command.push('--lib', p);
    for (const p of [source_jar, ...sources]) command.push('--source', p);
    for (const p of targets) command.push('--target', p);
    command.push('--output', path.join(output, 'trace.pro'));
    const result = run_trace(command);
    if (result.error) throw result.error;
    const diagnostic = (result.stdout ?? '') + (result.stderr ?? '');
    fs.writeFileSync(path.join(output, 'trace.log'), diagnostic);
    if (result.status !== 0) throw new Error('Unresolved TraceReferences diagnostics; inspect trace.log');
    const messages = trace_diagnostics(diagnostic);
    let rules = fs.readFileSync(path.join(output, 'trace.pro'), 'utf8');
    const kept = new Set([...rules.matchAll(/^-keep (?:class|interface|enum|@interface) ([^ {]+)/gm)].map(m => 'L' + m[1].replaceAll('.', '/') + ';'));
    const supplemental = [...source_types].filter(t => target_defs.has(t) && !kept.has(t)).sort(compare);
    for (const name of supplemental) rules += '-keep ' + (target_defs.get(name).annotation ? '@interface' : 'class') + ' ' + name.slice(1, -1).replaceAll('/', '.') + ' {\n}\n';
    const access_pins = package_access_pins(target_defs, new Set([...kept, ...supplemental]));
    if (access_pins.length) rules += '# Same-package descendants of non-public ABI ancestors; no members retained.\n';
    for (const name of access_pins) {
      const definition = target_defs.get(name);
      const kind = definition.annotation ? '@interface' : (definition.access_flags & 0x200 ? 'interface' : 'class');
      rules += '-keep,allowshrinking ' + kind + ' ' + name.slice(1, -1).replaceAll('/', '.') + ' {\n}\n';
    }
    fs.writeFileSync(path.join(output, 'rules.pro'), HEADER + rules);
    report = {
      tool_sha256: sha(args.trace_jar), script_sha256: sha(SCRIPT), source_classfiles: classes.length,
      compiled_test_classes: Object.fromEntries(classes.map(p => [path.relative(args.test_classes, p).split(path.sep).join('/'), sha(p)])),
      platform_jars: hashes(platform_jars(args.android_jar)),
      models: hashes([args.app_model, args.test_model].flatMap(d => ['uiQa-artifact-libraries.xml', 'uiQa-artifact-dependencies.xml'].map(f => path.join(d, f)))),
      sources: hashes(sources), targets: hashes(targets), explicit_target_jars: hashes(explicit_targets), test_classes_sha256: sha(source_jar),
      source_dependencies: [...tests.keys()].filter(n => !app.has(n)).sort(compare),
      kept_types: kept.size + supplemental.length + access_pins.length, referenced_abi_types: kept.size + supplemental.length,
      supplemental_types: supplemental, package_access_pins: access_pins, accepted_non_runtime_diagnostics: messages,
      rules_sha256: sha(path.join(output, 'rules.pro')),
    };
    write_report(path.join(output, 'inputs.json'), report);
  } finally { fs.rmSync(temp, { recursive: true, force: true }); }
  console.log(summary({ kept_types: report.kept_types, supplemental_types: report.supplemental_types }));
  return 0;
}

const OPTIONS = {
  generate: ['app-model', 'test-model', 'test-classes', 'trace-jar', 'java', 'android-jar', 'output'],
  check: ['app-apk', 'test-apk', 'android-jar', 'output'],
};
const usage = mode => `usage: qa_shared_abi.mjs ${mode ?? '{generate,check}'}${mode ? OPTIONS[mode].map(n => ` --${n} ${n.replaceAll('-', '_').toUpperCase()}`).join('') + (mode === 'generate' ? ' [--target-jar TARGET_JAR]' : '') : ' ...'}`;
export function main(argv = process.argv.slice(2)) {
  const mode = argv[0];
  if (['-h', '--help'].includes(mode)) {
    console.log(usage() + '\n\nGenerate the uiQa external ABI with TraceReferences; check APK DEX linkage.\nOffline only. Reads existing models, classfiles and APKs; never invokes a build.'); return 0;
  }
  const fail = message => { console.error(usage(Object.hasOwn(OPTIONS, mode) ? mode : undefined) + '\nqa_shared_abi.mjs: error: ' + message); return 2; };
  if (!Object.hasOwn(OPTIONS, mode)) return fail(mode ? `invalid choice: '${mode}' (choose from 'generate', 'check')` : 'the following arguments are required: mode');
  const args = { mode, target_jar: [] };
  const names = [...OPTIONS[mode], ...(mode === 'generate' ? ['target-jar'] : [])];
  for (let i = 1; i < argv.length; i++) {
    const token = argv[i];
    if (token === '-h' || token === '--help') {
      console.log(usage(mode) + (mode === 'generate' ? '\n\n--target-jar: Actual tested app/project class JAR absent from runtime model jars; repeatable' : '')); return 0;
    }
    if (!token.startsWith('--')) return fail('unrecognized arguments: ' + token);
    const equal = token.indexOf('='), option = token.slice(2, equal < 0 ? undefined : equal);
    const matches = names.filter(n => n.startsWith(option));
    const name = names.includes(option) ? option : matches.length === 1 ? matches[0] : null;
    if (!name) return fail(matches.length > 1 ? 'ambiguous option: --' + option : 'unrecognized arguments: ' + token);
    const value = equal < 0 ? argv[++i] : token.slice(equal + 1);
    if (value === undefined || (equal < 0 && value.startsWith('-'))) return fail('argument --' + name + ': expected one argument');
    if (name === 'target-jar') args.target_jar.push(value);
    else args[name.replaceAll('-', '_')] = value;
  }
  const missing = OPTIONS[mode].filter(n => args[n.replaceAll('-', '_')] === undefined);
  if (missing.length) return fail('the following arguments are required: ' + missing.map(n => '--' + n).join(', '));
  return mode === 'generate' ? generate(args) : check(args);
}
function isEntrypoint() {
  if (!process.argv[1]) return false;
  try { return fs.realpathSync(process.argv[1]) === fs.realpathSync(SCRIPT); }
  catch { return false; } // Imports from eval/stdin may have no filesystem entrypoint.
}
if (isEntrypoint()) {
  try { process.exitCode = main(); }
  catch (error) { console.error(error.message); process.exitCode = 1; }
}
