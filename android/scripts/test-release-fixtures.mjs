/** Small, synthetic in-memory ZIP/ELF fixtures; never builds or signs an APK. */
import { deflateRawSync } from 'node:zlib';
export function elf({ bits = 64, endian = 'LE', machine = 183, alignment = 16384n, offset = 0n, address = 0n, type = 1 } = {}) {
  const data = Buffer.alloc(128);
  Buffer.from([127, 69, 76, 70, bits === 64 ? 2 : 1, endian === 'LE' ? 1 : 2]).copy(data);
  data['writeUInt16' + endian](machine, 18);
  if (bits === 64) {
    data['writeBigUInt64' + endian](64n, 32);
    data['writeUInt16' + endian](56, 54); data['writeUInt16' + endian](1, 56);
    data['writeUInt32' + endian](type, 64);
    for (const [at, value] of [[72, offset], [80, address], [112, alignment]]) data['writeBigUInt64' + endian](value, at);
  } else {
    data['writeUInt32' + endian](64, 28);
    data['writeUInt16' + endian](32, 42); data['writeUInt16' + endian](1, 44);
    data['writeUInt32' + endian](type, 64);
    for (const [at, value] of [[68, offset], [72, address], [92, alignment]]) data['writeUInt32' + endian](Number(value), at);
  }
  return data;
}
function checksum(data) {
  let crc = 0xffffffff;
  for (const byte of data) {
    crc ^= byte;
    for (let n = 0; n < 8; n++) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  }
  return (crc ^ 0xffffffff) >>> 0;
}
export function zip(entries, { method = 0, align = 0, descriptor = false, zip64 = false, comment = '', prefix = Buffer.alloc(0) } = {}) {
  const local = [], central = [];
  let offset = 0;
  for (const [filename, contents] of entries instanceof Map || Array.isArray(entries) ? entries : Object.entries(entries)) {
    const name = Buffer.from(filename), data = Buffer.from(contents);
    const compressed = method === 8 ? deflateRawSync(data) : data;
    const header = Buffer.alloc(30);
    const padding = align ? (align - ((prefix.length + offset + 30 + name.length) % align)) % align : 0;
    header.writeUInt32LE(0x04034b50); header.writeUInt16LE(20, 4);
    header.writeUInt16LE(0x800 | (descriptor ? 8 : 0), 6); header.writeUInt16LE(method, 8);
    if (!descriptor) {
      header.writeUInt32LE(checksum(data), 14); header.writeUInt32LE(compressed.length, 18); header.writeUInt32LE(data.length, 22);
    }
    header.writeUInt16LE(name.length, 26); header.writeUInt16LE(padding, 28);
    const record = Buffer.alloc(46), extra = Buffer.alloc(zip64 ? 28 : 0);
    if (zip64) {
      extra.writeUInt16LE(1); extra.writeUInt16LE(24, 2);
      extra.writeBigUInt64LE(BigInt(data.length), 4); extra.writeBigUInt64LE(BigInt(compressed.length), 12); extra.writeBigUInt64LE(BigInt(offset), 20);
    }
    record.writeUInt32LE(0x02014b50); record.writeUInt16LE(zip64 ? 45 : 20, 6);
    record.writeUInt16LE(0x800 | (descriptor ? 8 : 0), 8); record.writeUInt16LE(method, 10);
    record.writeUInt32LE(checksum(data), 16);
    record.writeUInt32LE(zip64 ? 0xffffffff : compressed.length, 20); record.writeUInt32LE(zip64 ? 0xffffffff : data.length, 24);
    record.writeUInt16LE(name.length, 28); record.writeUInt16LE(extra.length, 30);
    record.writeUInt32LE(zip64 ? 0xffffffff : offset, 42);
    const tail = Buffer.alloc(descriptor ? 16 : 0);
    if (descriptor) {
      tail.writeUInt32LE(0x08074b50); tail.writeUInt32LE(checksum(data), 4); tail.writeUInt32LE(compressed.length, 8); tail.writeUInt32LE(data.length, 12);
    }
    local.push(header, name, Buffer.alloc(padding), compressed, tail);
    central.push(record, name, extra);
    offset += header.length + name.length + padding + compressed.length + tail.length;
  }
  const directory = Buffer.concat(central), end = Buffer.alloc(22), count = central.length / 3;
  const trailer = [];
  if (zip64) {
    const end64 = Buffer.alloc(56), locator = Buffer.alloc(20);
    end64.writeUInt32LE(0x06064b50); end64.writeBigUInt64LE(44n, 4);
    end64.writeUInt16LE(45, 12); end64.writeUInt16LE(45, 14);
    end64.writeBigUInt64LE(BigInt(count), 24); end64.writeBigUInt64LE(BigInt(count), 32);
    end64.writeBigUInt64LE(BigInt(directory.length), 40); end64.writeBigUInt64LE(BigInt(offset), 48);
    locator.writeUInt32LE(0x07064b50); locator.writeBigUInt64LE(BigInt(prefix.length + offset + directory.length), 8); locator.writeUInt32LE(1, 16);
    trailer.push(end64, locator);
  }
  const commentBytes = Buffer.from(comment);
  end.writeUInt32LE(0x06054b50); end.writeUInt16LE(zip64 ? 0xffff : count, 8); end.writeUInt16LE(zip64 ? 0xffff : count, 10);
  end.writeUInt32LE(zip64 ? 0xffffffff : directory.length, 12); end.writeUInt32LE(zip64 ? 0xffffffff : offset, 16);
  end.writeUInt16LE(commentBytes.length, 20);
  return Buffer.concat([prefix, ...local, directory, ...trailer, end, commentBytes]);
}
export const OLD = 'a'.repeat(64), NEW = 'b'.repeat(64), OTHER = 'c'.repeat(64);
export function profile(scheme, minimum, maximum, digest) {
  const prefix = `${scheme} Signer: (minSdkVersion=${minimum}, maxSdkVersion=${maximum}) `;
  return prefix + 'certificate DN: CN=Release\n' + prefix + `certificate SHA-256 digest: ${digest}\n` + prefix + 'key algorithm: RSA\n';
}
export const VERIFY = `Verifies
Verified using v1 scheme (JAR signing): false
Verified using v2 scheme (APK Signature Scheme v2): false
Verified using v3 scheme (APK Signature Scheme v3): true
Verified using v3.1 scheme (APK Signature Scheme v3.1): true
Verified using v3.2 scheme (APK Signature Scheme v3.2): false
Verified using v4 scheme (APK Signature Scheme v4): false
Verified for SourceStamp: false
Number of signers: 1
` + profile('V3.1', 33, 2147483647, NEW) + profile('V3.0', 24, 32, OLD);
export function lineageSigner(number, digest) {
  return `Signer #${number} in lineage certificate DN: CN=Release
Signer #${number} in lineage certificate SHA-256 digest: ${digest}
Has installed data capability: true
Has shared UID capability    : true
Has permission capability    : true
Has rollback capability      : false
Has auth capability          : true
`;
}
export const LINEAGE = lineageSigner(1, OLD) + lineageSigner(2, NEW);
export const SINGLE = `Verifies\nNumber of signers: 1\nSigner #1 certificate DN: CN=Release\nSigner #1 certificate SHA-256 digest: ${NEW}\n`;
export const MANIFEST = 'E: manifest\n  E: application\n    E: profileable\n      A: android:shell(0x0101056e)=(type 0x12)0xffffffff\n';

/** Synthetic declaration tables with integrity hashes; no Android compiler. */
export function dexFixture(definitions, references = []) {
  const split = descriptor => [...descriptor.matchAll(/\[*(?:[ZBCSIJFDV]|L[^;]+;)/g)].map(match => match[0]);
  const methods = [...definitions, ...references].sort((a, b) => (a.owner + a.name + a.descriptor).localeCompare(b.owner + b.name + b.descriptor));
  const owners = [...new Set(definitions.map(item => item.owner))].sort();
  const prototypes = [...new Set(methods.map(item => item.descriptor))];
  const types = [...new Set(['Ljava/lang/Object;', ...methods.map(item => item.owner), ...prototypes.flatMap(split)])].sort();
  const strings = [...new Set([...types, ...methods.map(item => item.name)])].sort();
  const uleb = value => {
    const bytes = [];
    do { let byte = value & 127; value = Math.floor(value / 128); if (value) byte |= 128; bytes.push(byte); } while (value);
    return Buffer.from(bytes);
  };
  let data = Buffer.alloc(112);
  data.write('dex\n039\0'); data.writeUInt32LE(112, 36); data.writeUInt32LE(0x12345678, 40);
  const append = value => { const start = data.length; data = Buffer.concat([data, value]); return start; };
  const align = () => { if (data.length % 4) append(Buffer.alloc(4 - data.length % 4)); };
  const table = (header, count, width) => {
    align(); const start = count ? append(Buffer.alloc(count * width)) : 0;
    data.writeUInt32LE(count, header); data.writeUInt32LE(start, header + 4); return start;
  };
  const stringTable = table(56, strings.length, 4), typeTable = table(64, types.length, 4);
  const protoTable = table(72, prototypes.length, 12); table(80, 0, 8);
  const methodTable = table(88, methods.length, 8), classTable = table(96, owners.length, 32), dataOffset = data.length;
  strings.forEach((value, i) => { const start = append(Buffer.concat([uleb(value.length), Buffer.from(value), Buffer.from([0])])); data.writeUInt32LE(start, stringTable + i * 4); });
  types.forEach((value, i) => data.writeUInt32LE(strings.indexOf(value), typeTable + i * 4));
  prototypes.forEach((descriptor, i) => {
    const [argsText, result] = descriptor.slice(1).split(')'), args = split(argsText);
    data.writeUInt32LE(types.indexOf(result), protoTable + i * 12 + 4);
    if (args.length) {
      align(); const list = Buffer.alloc(4 + args.length * 2); list.writeUInt32LE(args.length);
      args.forEach((arg, n) => list.writeUInt16LE(types.indexOf(arg), 4 + n * 2));
      const start = append(list); data.writeUInt32LE(start, protoTable + i * 12 + 8);
    }
  });
  const codeOffsets = new Map();
  methods.forEach((method, i) => {
    data.writeUInt16LE(types.indexOf(method.owner), methodTable + i * 8);
    data.writeUInt16LE(prototypes.indexOf(method.descriptor), methodTable + i * 8 + 2);
    data.writeUInt32LE(strings.indexOf(method.name), methodTable + i * 8 + 4);
    if (definitions.includes(method) && !method.abstract) {
      align(); const code = Buffer.alloc(18); code.writeUInt16LE(8); code.writeUInt32LE(1, 12); code.writeUInt16LE(0x0e, 16);
      codeOffsets.set(i, append(code));
    }
  });
  owners.forEach((owner, i) => {
    const records = methods.map((method, index) => [method, index]).filter(([method]) => method.owner === owner && definitions.includes(method));
    let prior = 0;
    const members = records.flatMap(([method, index]) => { const delta = index - prior; prior = index; return [uleb(delta), uleb(method.abstract ? 0x401 : 9), uleb(codeOffsets.get(index) || 0)]; });
    const start = append(Buffer.concat([uleb(0), uleb(0), uleb(records.length), uleb(0), ...members]));
    data.writeUInt32LE(types.indexOf(owner), classTable + i * 32); data.writeUInt32LE(1, classTable + i * 32 + 4);
    data.writeUInt32LE(types.indexOf('Ljava/lang/Object;'), classTable + i * 32 + 8); data.writeUInt32LE(0xffffffff, classTable + i * 32 + 16);
    data.writeUInt32LE(start, classTable + i * 32 + 24);
  });
  data.writeUInt32LE(data.length, 32); data.writeUInt32LE(data.length - dataOffset, 104); data.writeUInt32LE(dataOffset, 108);
  // Import is at module scope below; all fixture generation remains synchronous.
  createHash('sha1').update(data.subarray(32)).digest().copy(data, 12);
  let a = 1, b = 0; for (const byte of data.subarray(12)) { a = (a + byte) % 65521; b = (b + a) % 65521; }
  data.writeUInt32LE((b * 65536 + a) >>> 0, 8);
  return data;
}
import { createHash } from 'node:crypto';
