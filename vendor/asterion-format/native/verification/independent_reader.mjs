/* Independent, read-only neutral byte observer for the later G01 evaluation.
 * No native Asterion library, package writer, model or Mechanism is imported.
 * The host supplies an already-open regular-file descriptor and explicit
 * resource and authority policies. This module does not open paths or execute
 * file-owned programs. Integers and offsets retain their full uint64 domain.
 * Generic primitive references: nodejs.org/api/{fs,crypto,zlib}.html; RFC 8878.
 */
import {fstatSync, readSync} from 'node:fs';
import {createHash, createPublicKey, verify as cryptoVerify} from 'node:crypto';
import * as zlib from 'node:zlib';

export class ObservationFault extends Error {
  constructor(code, message, details = {}) { super(message); this.code = code; this.details = details; }
}
const fail = (code, message, details) => { throw new ObservationFault(code, message, details); };
const MAX64 = (1n << 64n) - 1n;
const SAFE = BigInt(Number.MAX_SAFE_INTEGER);
const ceilDiv = (a, b) => (a + b - 1n) / b;
function whole(value, name) {
  if (typeof value === 'number' && Number.isSafeInteger(value)) value = BigInt(value);
  if (typeof value !== 'bigint' || value < 0n) fail('invalid_budget', `Invalid exact nonnegative ${name}`);
  return value;
}
function small(value, name, maximum = Number.MAX_SAFE_INTEGER) {
  value = whole(value, name);
  if (value > BigInt(maximum)) fail('resource_exhausted', `${name} exceeds the admitted addressable extent`);
  return Number(value);
}
function exactDigest(value) {
  if (typeof value === 'string') {
    if (!/^[0-9a-f]{64}$/.test(value)) fail('invalid_identity', 'Expected exact lowercase SHA256 digest');
    return value;
  }
  if (!Buffer.isBuffer(value) || value.length !== 32) fail('invalid_identity', 'Expected exact SHA256 bytes');
  return value.toString('hex');
}
export class ObservationBudget {
  constructor({memoryBytes, work, outputBytes = 1 << 20, cancelled = () => false}) {
    this.maximum = whole(memoryBytes, 'memory grant'); this.workMaximum = whole(work, 'work grant');
    this.outputMaximum = whole(outputBytes, 'output grant'); this.cancelled = cancelled;
    this.live = 0n; this.peak = 0n; this.work = 0n; this.output = 0n;
    if (!this.maximum || !this.workMaximum || !this.outputMaximum || typeof cancelled !== 'function') fail('invalid_budget', 'Positive host observation grants required');
  }
  charge({work = 0n, reserve = 0n, output = 0n} = {}) {
    if (this.cancelled()) fail('cancelled', 'Independent observation cancelled');
    work = whole(work, 'work charge'); reserve = whole(reserve, 'memory charge'); output = whole(output, 'output charge');
    if (this.work + work > this.workMaximum || this.live + reserve > this.maximum || this.output + output > this.outputMaximum)
      fail('resource_exhausted', 'Independent reader work, memory or output grant exhausted');
    this.work += work; this.live += reserve; this.output += output;
    if (this.live > this.peak) this.peak = this.live;
  }
  release(bytes) {
    bytes = whole(bytes, 'memory release');
    if (bytes > this.live) fail('invalid_budget', 'Independent memory ownership mismatch');
    this.live -= bytes;
  }
  receipt() { return {work: this.work, peakAdmittedBytes: this.peak, liveAdmittedBytes: this.live, outputBytes: this.output}; }
}
class Allocation {
  constructor(budget) { this.budget = budget; this.bytes = 0n; this.closed = false; }
  reserve(bytes) {
    bytes = whole(bytes, 'allocation');
    if (this.closed) fail('invalid_budget', 'Closed independent allocation');
    this.budget.charge({reserve: bytes}); this.bytes += bytes;
  }
  release(bytes) {
    bytes = whole(bytes, 'allocation release');
    if (this.closed || bytes > this.bytes) fail('invalid_budget', 'Independent allocation release mismatch');
    this.budget.release(bytes); this.bytes -= bytes;
  }
  close() { if (!this.closed) { this.budget.release(this.bytes); this.bytes = 0n; this.closed = true; } }
}
export const DEFAULT_LIMITS = Object.freeze({
  rawRecordBytes: 64n << 20n, storedRecordBytes: 64n << 20n, directoryBytes: 64n << 20n,
  directoryEntries: 1000000n, recoveryScanBytes: 8n << 20n, recoveryCandidates: 256n,
  zstdWindowLog: 25n, readBytes: 1n << 30n, cborItems: 1000000n, cborDepth: 128n,
  closureChunks: 1000000n, closureBytes: 64n << 30n, closureDepth: 1024n,
});
function limits(input) {
  if(input===null||typeof input!=='object'||Array.isArray(input))fail('invalid_budget','Independent limits require named exact fields');
  const result = {};
  for (const key of Object.keys(input)) if (!Object.hasOwn(DEFAULT_LIMITS,key)) fail('invalid_budget', 'Unknown independent reader limit', {key});
  for (const [key, fallback] of Object.entries(DEFAULT_LIMITS)) {
    result[key] = whole(input[key] ?? fallback, key);
    if (!result[key]) fail('invalid_budget', 'Independent reader limits must be positive', {key});
  }
  if (result.zstdWindowLog < 10n || result.zstdWindowLog > 30n || result.cborDepth > 512n)
    fail('invalid_budget', 'Unsupported independent decoder stack/window grant');
  return Object.freeze(result);
}

class Node {
  constructor(kind, value, start, end) { this.kind = kind; this.value = value; this.start = start; this.end = end; }
  field(key) {
    if (this.kind !== 'map') fail('invalid_cbor', 'Native envelope requires an exact CBOR map');
    const numeric = typeof key === 'bigint' || typeof key === 'number';
    if (numeric) key = whole(key, 'field key');
    for (const [candidate, value] of this.value)
      if (candidate.kind === (numeric ? 'uint' : 'text') && candidate.value === key) return value;
    fail('invalid_cbor', 'Native envelope lacks a required field', {key: String(key)});
  }
  fields(count) {
    if (this.kind !== 'map' || this.value.length !== count) fail('invalid_cbor', 'Native envelope exact field set differs');
    for (let i = 0; i < count; ++i) this.field(i);
    return this;
  }
}
function expect(node, kind) {
  if (!(node instanceof Node) || node.kind !== kind) fail('invalid_cbor', 'Native value has the wrong exact type', {expected: kind, actual: node?.kind});
  return node.value;
}
function uint(node, maximum = MAX64) {
  const value = expect(node, 'uint');
  if (value > maximum) fail('invalid_cbor', 'Native unsigned field exceeds its exact domain');
  return value;
}
function bytes(node, length = null) {
  const value = expect(node, 'bytes');
  if (length !== null && value.length !== length) fail('invalid_cbor', 'Native byte field extent differs');
  return value;
}
function tagged(node, tag, length) {
  const [actual, value] = expect(node, 'tag');
  if (actual !== BigInt(tag)) fail('invalid_identity', 'Native identity tag differs');
  return bytes(value, length);
}
function uuidValid(value) { return value.length === 16 && (value[6] >> 4) === 4 && (value[8] & 0xc0) === 0x80; }
function namespace(node) {
  const value = tagged(node, 60002, 16);
  if (!uuidValid(value)) fail('invalid_identity', 'Native namespace is not UUIDv4');
  return value.toString('hex');
}
function uuidText(hex) { return `${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20)}`; }
function semantic(node) {
  const value = tagged(node, 60000, 32);
  if (!uuidValid(value.subarray(0,16)) || !uuidValid(value.subarray(16))) fail('invalid_identity', 'Semantic identity requires two actual UUIDv4 components');
  return value.toString('hex');
}
function chunkReference(node) {
  const [tag, body] = expect(node, 'tag'), row = expect(body, 'array');
  if (tag !== 60003n || row.length !== 3) fail('invalid_closure', 'Typed chunk reference arity/tag differs');
  return {digest: tagged(row[0], 60001, 32).toString('hex'), kind: uint(row[1], 65535n), raw: uint(row[2])};
}
function half(value) {
  const sign = value & 0x8000 ? -1 : 1, exponent = (value >>> 10) & 31, fraction = value & 1023;
  if (exponent === 31) return fraction ? NaN : sign * Infinity;
  return sign * (exponent ? 2 ** (exponent - 15) * (1 + fraction / 1024) : fraction * 2 ** -24);
}
function exactlyHalf(value) {
  if (!Number.isFinite(value) || value === 0) return true;
  value = Math.abs(value);
  if (value > 65504 || value < 2 ** -24) return false;
  if (value < 2 ** -14) return Number.isInteger(value * 2 ** 24);
  const binary = Buffer.allocUnsafe(8); binary.writeDoubleBE(value);
  const exponent = ((binary[0] & 127) << 4 | binary[1] >>> 4) - 1023;
  return Number.isInteger(value / 2 ** (exponent - 10));
}
export class CanonicalDocument {
  constructor(data, budget, inputLimits = {}, {borrowed = false} = {}) {
    if (!Buffer.isBuffer(data)) fail('invalid_cbor', 'Actual byte buffer required');
    this.data = data; this.budget = budget; this.limits = limits(inputLimits);
    this.allocation = new Allocation(budget); this.at = 0; this.items = 0n; this.root = null;
    try {
      if (!borrowed) this.allocation.reserve(data.length);
      this.root = this.node(0n);
      if (this.at !== data.length) fail('invalid_cbor', 'Trailing data after canonical native CBOR');
    } catch (error) { this.close(); throw error; }
  }
  take(length) {
    length = small(length, 'CBOR field length', this.data.length);
    if (this.at + length > this.data.length) fail('invalid_cbor', 'Truncated canonical CBOR');
    const value = this.data.subarray(this.at, this.at + length); this.at += length; return value;
  }
  argument(extra) {
    if (extra < 24) return BigInt(extra);
    if (extra > 27) fail('invalid_cbor', 'Indefinite or reserved CBOR argument');
    const size = 1 << (extra - 24), encoded = this.take(size);
    let value = 0n; for (const octet of encoded) value = value << 8n | BigInt(octet);
    if (value < [24n,256n,65536n,1n << 32n][extra - 24]) fail('invalid_cbor', 'Nonpreferred integer or length');
    return value;
  }
  node(depth) {
    this.budget.charge({work: 8n}); this.items++;
    if (depth > this.limits.cborDepth || this.items > this.limits.cborItems) fail('resource_exhausted', 'Independent CBOR stack/item grant exhausted');
    this.allocation.reserve(192);
    const start = this.at, first = this.take(1)[0], major = first >>> 5, extra = first & 31;
    if (major === 7) {
      if (extra >= 20 && extra <= 22) return new Node(extra === 22 ? 'null' : 'bool', extra === 22 ? null : extra === 21, start, this.at);
      if (extra < 25 || extra > 27) fail('invalid_cbor', 'Unsupported native CBOR simple value');
      const encoded = this.take(1 << (extra - 24));
      const value = extra === 25 ? half(encoded.readUInt16BE()) : extra === 26 ? encoded.readFloatBE() : encoded.readDoubleBE();
      if (Number.isNaN(value) && (extra !== 25 || encoded.readUInt16BE() !== 0x7e00)) fail('invalid_cbor', 'Noncanonical NaN');
      if (extra === 26 && exactlyHalf(value) || extra === 27 && Object.is(Math.fround(value), value)) fail('invalid_cbor', 'Nonpreferred floating width');
      return new Node('float', value, start, this.at);
    }
    const argument = this.argument(extra);
    if (major < 2) return new Node(major === 0 ? 'uint' : 'negative', argument, start, this.at);
    if (major === 2 || major === 3) {
      const encoded = this.take(argument);
      if (major === 2) return new Node('bytes', encoded, start, this.at);
      this.allocation.reserve(argument * 4n + 128n);
      const scratch = new Allocation(this.budget); let text;
      try {
        scratch.reserve(argument * 8n + 128n); this.budget.charge({work: argument});
        try { text = new TextDecoder('utf-8', {fatal: true, ignoreBOM: true}).decode(encoded); }
        catch (error) { fail('invalid_cbor', 'Native text is not exact UTF-8'); }
        if (text.normalize('NFC') !== text) fail('invalid_cbor', 'Native text is not NFC');
      } finally { scratch.close(); }
      return new Node('text', text, start, this.at);
    }
    if (major === 4 || major === 5) {
      const terms = argument * (major === 5 ? 2n : 1n);
      if (terms > this.limits.cborItems - this.items || terms > BigInt(this.data.length - this.at)) fail('resource_exhausted', 'CBOR collection exceeds remaining item/input grant');
      this.allocation.reserve(argument * (major === 5 ? 128n : 32n) + 128n);
      const size = small(argument, 'CBOR collection'), values = []; let previous = null;
      for (let i = 0; i < size; ++i) {
        const item = this.node(depth + 1n);
        if (major === 4) values.push(item);
        else {
          const encoded = this.data.subarray(item.start, item.end);
          if (previous !== null) {
            this.budget.charge({work: BigInt(previous.length + encoded.length)});
            if (Buffer.compare(previous, encoded) >= 0) fail('invalid_cbor', 'Duplicate or nonlexicographic encoded map key');
          }
          previous = encoded; values.push([item, this.node(depth + 1n)]);
        }
      }
      return new Node(major === 5 ? 'map' : 'array', values, start, this.at);
    }
    if (major === 6) return new Node('tag', [argument, this.node(depth + 1n)], start, this.at);
    fail('invalid_cbor', 'Unknown CBOR major type');
  }
  span(node) { return this.data.subarray(node.start, node.end); }
  close() { this.root = null; this.data = null; this.allocation.close(); }
}

function head(major, value) {
  value = whole(value, 'CBOR argument');
  if (value < 24n) return Buffer.from([(major << 5) | Number(value)]);
  for (const [bound, marker, size] of [[255n,24,1],[65535n,25,2],[0xffffffffn,26,4],[MAX64,27,8]]) {
    if (value <= bound) {
      const output = Buffer.alloc(size + 1); output[0] = major << 5 | marker;
      for (let i = size; i > 0; --i) { output[i] = Number(value & 255n); value >>= 8n; }
      return output;
    }
  }
  fail('invalid_cbor', 'Canonical argument exceeds uint64');
}
function textBytes(value) { const data = Buffer.from(value, 'utf8'); return Buffer.concat([head(3, data.length), data]); }
function u64le(value) { const result = Buffer.alloc(8); result.writeBigUInt64LE(whole(value, 'uint64')); return result; }
function domainHash(domain, payload) {
  return createHash('sha256').update('ASTERION\0SHA256\0', 'ascii').update(u64le(domain.length)).update(domain)
    .update(u64le(payload.length)).update(payload).digest();
}
function chunkHash(kind, payload) {
  const domain = Buffer.from('chunk/v1/\0\0', 'binary'); domain.writeUInt16LE(small(kind, 'chunk kind', 65535), 9);
  return domainHash(domain, payload).toString('hex');
}
export function crc32c(value) {
  let state = 0xffffffff;
  for (const octet of value) { state ^= octet; for (let i = 0; i < 8; ++i) state = state >>> 1 ^ (state & 1 ? 0x82f63b78 : 0); }
  return (state ^ 0xffffffff) >>> 0;
}
const P = (1n << 255n) - 19n, ORDER = (1n << 252n) + 27742317777372353535851937790883648493n;
const mod = value => (value % P + P) % P;
function power(base, exponent) { let result = 1n; base = mod(base); while (exponent) { if (exponent & 1n) result = result * base % P; base = base * base % P; exponent >>= 1n; } return result; }
function littleInteger(value) { let result = 0n; for (let i = value.length - 1; i >= 0; --i) result = result << 8n | BigInt(value[i]); return result; }
function nonweakPoint(encoded) {
  const word = littleInteger(encoded), y0 = word & ((1n << 255n) - 1n), sign = word >> 255n;
  if (encoded.length !== 32 || y0 >= P) fail('invalid_signature', 'Noncanonical Ed25519 point');
  const d = mod(-121665n * power(121666n, P - 2n));
  const denominator = mod(d * y0 * y0 + 1n);
  if (!denominator) fail('invalid_signature', 'Invalid Ed25519 field denominator');
  const ratio = mod((y0 * y0 - 1n) * power(denominator, P - 2n));
  let x = power(ratio, (P + 3n) / 8n), y = y0;
  if (x * x % P !== ratio) x = x * power(2n, (P - 1n) / 4n) % P;
  if (x * x % P !== ratio || x === 0n && sign !== 0n) fail('invalid_signature', 'Compressed Ed25519 point is not canonically on curve');
  if ((x & 1n) !== sign) x = P - x;
  for (let i = 0; i < 3; ++i) {
    const xx = x * x % P, yy = y * y % P, t = d * xx * yy % P, plus = mod(1n + t), minus = mod(1n - t);
    if (!plus || !minus) fail('invalid_signature', 'Invalid Ed25519 doubling');
    [x,y] = [mod(2n * x * y * power(plus, P - 2n)), mod((yy + xx) * power(minus, P - 2n))];
  }
  if (x === 0n && y === 1n) fail('invalid_signature', 'Small-order Ed25519 point');
}
function verifySignature(key, signature, message, budget) {
  if (key.length !== 32 || signature.length !== 64 || littleInteger(signature.subarray(32)) >= ORDER) fail('invalid_signature', 'Ed25519 extent or scalar');
  budget.charge({work: 100000n + BigInt(message.length)});
  const scratch = new Allocation(budget);
  try {
    scratch.reserve(65536n + BigInt(message.length) * 2n); nonweakPoint(key); nonweakPoint(signature.subarray(0,32));
    const publicKey = createPublicKey({key: Buffer.concat([Buffer.from('302a300506032b6570032100','hex'),key]), format:'der', type:'spki'});
    if (!cryptoVerify(null, message, publicKey, signature)) fail('invalid_signature', 'Independent Ed25519 verification failed');
  } catch (error) { if (error instanceof ObservationFault) throw error; fail('invalid_signature', 'Generic verifier rejected actual public signature'); }
  finally { scratch.close(); }
}

function frameWindow(encoded, rawSize, maximum, budget) {
  if (encoded.length < 6 || encoded.readUInt32LE(0) !== 0xfd2fb528) fail('invalid_codec', 'An ordinary Zstandard frame is required');
  const descriptor = encoded[4], single = Boolean(descriptor & 32), flag = descriptor >>> 6; let at = 5, window = null;
  if (descriptor & 8) fail('invalid_codec', 'Reserved Zstandard frame bit');
  if (!single) { const descriptor = encoded[at++], base = 1n << BigInt(10 + (descriptor >>> 3)); window = base + (base >> 3n) * BigInt(descriptor & 7); }
  const dictionarySize = [0,1,2,4][descriptor & 3], contentSize = [single ? 1 : 0,2,4,8][flag];
  if (at + dictionarySize + contentSize > encoded.length) fail('invalid_codec', 'Truncated Zstandard frame header');
  if (littleInteger(encoded.subarray(at,at+dictionarySize)) !== 0n) fail('invalid_codec', 'External Zstandard dictionary is not part of this native record');
  at += dictionarySize;
  const declared = contentSize ? littleInteger(encoded.subarray(at,at+contentSize)) + (contentSize === 2 ? 256n : 0n) : null;
  at += contentSize;
  if (declared !== null && declared !== rawSize) fail('invalid_codec', 'Zstandard content size differs from actual record');
  if (single) window = declared;
  if (window === null || window > maximum) fail('resource_exhausted', 'Zstandard window exceeds admitted memory');
  for (;;) {
    budget.charge({work: 1n});
    if (at + 3 > encoded.length) fail('invalid_codec', 'Truncated Zstandard block header');
    const word = encoded.readUIntLE(at,3), kind = word >>> 1 & 3, size = word >>> 3; at += 3;
    if (kind === 3 || BigInt(size) > (window < 131072n ? window : 131072n)) fail('invalid_codec', 'Reserved or oversized Zstandard block');
    at += kind === 1 ? 1 : size;
    if (at > encoded.length) fail('invalid_codec', 'Truncated Zstandard block');
    if (word & 1) break;
  }
  if (descriptor & 4) at += 4;
  if (at !== encoded.length) fail('invalid_codec', 'Native Zstandard record contains another frame or trailing data');
  return window;
}
class Payload {
  constructor(kind, data, allocation) { this.kind = kind; this.data = data; this.allocation = allocation; }
  close() { this.data = null; this.allocation.close(); }
}
class Candidate {
  constructor(commit, directory, allocation, payload, document, info) { Object.assign(this,{commit,directory,allocation,payload,document,info}); }
  close() { this.directory.clear(); this.info = null; this.document.close(); this.payload.close(); this.allocation.close(); }
}

export class IndependentPackageReader {
  static implementation = 'asterion.independent-javascript-reader/1';
  constructor(fd, budget, {limits: grant = {}, trustedKeys = null, revokedKeys = [], minimumEpoch = {}, revision = null} = {}) {
    if (!Number.isSafeInteger(fd) || fd < 0 || !(budget instanceof ObservationBudget)) fail('invalid_source', 'Host-opened descriptor and explicit observation budget required');
    this.fd = fd; this.budget = budget; this.limits = limits(grant);
    const status = fstatSync(fd,{bigint:true});
    if (!status.isFile()) fail('invalid_source', 'Independent observation requires an ordinary file');
    this.original = [status.dev,status.ino,status.size,status.mtimeNs,status.ctimeNs]; this.size = status.size;
    this.trust = trustedKeys; this.revoked = new Set(revokedKeys); this.epochs = minimumEpoch;
    this.readBytes = 0n; this.scanBytes = 0n; this.rejected = 0n;
    this.selected = null; this.retainedHistory = false; this.closed = false; this.base = new Allocation(budget);
    try { this.base.reserve(65536); this.header(); this.select(revision === null ? null : exactDigest(revision)); }
    catch (error) { this.close(); throw error; }
  }
  read(offset, length) {
    offset = whole(offset,'file offset'); length = whole(length,'read length');
    if (this.closed || offset + length > this.size) fail('invalid_container', 'Read exceeds actual pinned file extent');
    if (this.readBytes + length > this.limits.readBytes) fail('resource_exhausted', 'Independent source-read grant exhausted');
    this.budget.charge({work: ceilDiv(length,32n) + 1n}); this.readBytes += length;
    const count = small(length, 'read allocation', 0x7fffffff), result = Buffer.alloc(count);
    for (let at = 0; at < count; at += 65536) {
      this.budget.charge(); const expected = Math.min(65536,count-at);
      if (readSync(this.fd,result,at,expected,offset+BigInt(at)) !== expected) fail('changed_source', 'Pinned source changed or returned a short read');
    }
    return result;
  }
  header() {
    if (this.size < 144n) fail('invalid_container', 'No complete native commit');
    const data = this.read(0,32);
    if (data.subarray(0,8).toString('ascii') !== 'ASTERION' || data.readUInt16LE(8) !== 1 || data.readUInt16LE(10) !== 0 || data.readUInt32LE(12) !== 0 || data.readUInt32LE(16) !== 32 || data.subarray(20).some(v=>v!==0))
      fail('invalid_container', 'Unsupported neutral header');
  }
  footer(offset) {
    offset = whole(offset,'commit offset');
    if (offset < 32n || offset + 112n > this.size) fail('invalid_container', 'Commit trailer extent');
    const data = this.read(offset,112); this.budget.charge({work:832n});
    if (data.subarray(0,8).toString('ascii') !== 'ASTRCMT1' || data.subarray(108).some(v=>v!==0) || crc32c(data.subarray(0,104)) !== data.readUInt32LE(104))
      fail('invalid_container', 'Commit magic, reserved bytes or CRC32C differ');
    const start=data.readBigUInt64LE(8), length=data.readBigUInt64LE(16), end=data.readBigUInt64LE(96);
    let previous=data.readBigUInt64LE(88);
    if (end !== offset+112n || start < 32n || length < 56n || length > this.limits.directoryBytes+56n || start+length > offset) fail('invalid_container','Commit locator bounds');
    if (previous === MAX64) previous=null;
    else if (previous < 32n || previous+112n > offset) fail('invalid_container','Commit previous pointer is not backward');
    return {offset,locatorOffset:start,locatorLength:length,locatorDigest:data.subarray(24,56).toString('hex'),manifestDigest:data.subarray(56,88).toString('hex'),previous,end};
  }
  payload(digest, location, boundary, locator=false) {
    if (location.offset < 32n || location.length < 56n || location.offset+location.length > boundary) fail('invalid_container','Record exceeds committed extent');
    const prefix=this.read(location.offset,56), kind=BigInt(prefix.readUInt16LE(0)), codec=prefix.readUInt16LE(2);
    const raw=prefix.readBigUInt64LE(8), stored=prefix.readBigUInt64LE(16);
    if (prefix.readUInt32LE(4) !== 0 || ![0,1].includes(codec) || kind !== location.kind || raw !== location.raw || prefix.subarray(24).toString('hex') !== digest || stored+56n !== location.length)
      fail('invalid_container','Actual record prefix differs from locator');
    if (raw > (locator?this.limits.directoryBytes:this.limits.rawRecordBytes) || stored > (locator?this.limits.directoryBytes:this.limits.storedRecordBytes))
      fail('resource_exhausted','Located raw/stored bytes exceed admitted extent');
    if (codec === 0 && raw !== stored || locator && (codec !== 0 || kind !== 9n)) fail('invalid_container','Raw record or locator codec differs');
    const allocation=new Allocation(this.budget);
    try {
      allocation.reserve(stored*2n+raw*2n+65536n+(codec?1n<<this.limits.zstdWindowLog:0n));
      const encoded=this.read(location.offset+56n,stored); let data;
      if (codec) {
        if (typeof zlib.zstdDecompressSync !== 'function' || zlib.constants.ZSTD_d_windowLogMax === undefined)
          fail('unavailable_independent_reader','This host runtime lacks the admitted generic Zstandard decoder');
        frameWindow(encoded,raw,1n<<this.limits.zstdWindowLog,this.budget);
        try { data=zlib.zstdDecompressSync(encoded,{maxOutputLength:Math.max(1,small(raw,'decoded record',0x7fffffff)),
          params:{[zlib.constants.ZSTD_d_windowLogMax]:Number(this.limits.zstdWindowLog)}}); }
        catch(error) { fail('invalid_codec','Actual Zstandard record failed independent decoding'); }
      } else data=encoded;
      this.budget.charge({work:raw+1n});
      if (BigInt(data.length)!==raw || chunkHash(kind,data)!==digest) fail('invalid_digest','Actual raw bytes fail typed chunk hash');
      return new Payload(kind,data,allocation);
    } catch(error) {allocation.close();throw error;}
  }
  directory(commit, allocation) {
    const payload=this.payload(commit.locatorDigest,{offset:commit.locatorOffset,length:commit.locatorLength,kind:9n,raw:commit.locatorLength-56n},commit.offset,true);
    let document;
    try {
      document=new CanonicalDocument(payload.data,this.budget,this.limits,{borrowed:true});
      const rows=expect(document.root,'map');
      if (BigInt(rows.length)>this.limits.directoryEntries) fail('resource_exhausted','Locator entry grant exhausted');
      allocation.reserve(BigInt(rows.length)*768n+4096n);
      const directory=new Map(), ranges=[]; let previous=null;
      for (const [key,value] of rows) {
        const digest=bytes(key,32).toString('hex'), row=expect(value,'array');
        if (previous!==null && previous>=digest || row.length!==4) fail('invalid_container','Locator order or entry arity');
        previous=digest;
        const location={offset:uint(row[0]),length:uint(row[1]),kind:uint(row[2],65535n),raw:uint(row[3])};
        if (location.offset<32n || location.length<56n || location.offset+location.length>commit.locatorOffset || location.kind===9n)
          fail('invalid_container','Located record interval or kind');
        if (location.raw>this.limits.rawRecordBytes || location.length-56n>this.limits.storedRecordBytes) fail('resource_exhausted','Located byte extent exceeds admitted record');
        directory.set(digest,location);ranges.push([location.offset,location.offset+location.length]);
      }
      this.budget.charge({work:BigInt(rows.length)*BigInt(Math.max(1,Math.ceil(Math.log2(rows.length+1))))});
      ranges.sort((a,b)=>a[0]<b[0]?-1:a[0]>b[0]?1:0);
      for(let i=1;i<ranges.length;++i) if(ranges[i-1][1]>ranges[i][0]) fail('invalid_container','Locator record intervals overlap');
      return directory;
    } finally {document?.close();payload.close();}
  }
  manifest(document, allocation, authorize) {
    const envelope=document.root.fields(3);
    if(expect(envelope.field(0),'text')!=='asterion.signed-revision/1') fail('invalid_manifest','Signed revision schema');
    const body=envelope.field(1).fields(14);
    if(expect(body.field(0),'text')!=='asterion.revision/1') fail('invalid_manifest','Logical revision schema');
    const ns=namespace(body.field(1)), genesis=tagged(body.field(2),60001,32).toString('hex');
    this.budget.charge({work:BigInt(body.end-body.start)});
    const revision=domainHash(Buffer.from('revision/v1'),document.span(body)).toString('hex');
    const parentRows=expect(body.field(3),'array'), rootRows=expect(body.field(5),'map'), exportRows=expect(body.field(11),'map');
    const dependencyRows=expect(body.field(10),'array'), groups=[8,9,12].map(i=>expect(body.field(i),'array'));
    if(parentRows.length>64) fail('invalid_manifest','Logical parent vector extent');
    allocation.reserve(BigInt(parentRows.length+rootRows.length+exportRows.length+dependencyRows.length+groups.reduce((n,v)=>n+v.length,0))*512n+16384n);
    const parents=parentRows.map(row=>tagged(row,60001,32).toString('hex'));
    if(new Set(parents).size!==parents.length) fail('invalid_manifest','Duplicate logical parent');
    const profile=body.field(4).kind==='null'?null:expect(body.field(4),'text');
    if(profile!==null && !/^(?:K0[1-7]|E0[1-9])$/.test(profile)) fail('invalid_manifest','Unregistered derivative profile');
    const roots=new Map(), exports=new Map(), dependencies=[], extra=[];
    for(const [key,value] of rootRows) {
      const role=expect(key,'text'); if(!role || Buffer.byteLength(role)>4096) fail('invalid_manifest','Semantic role extent');
      roots.set(role,tagged(value,60001,32).toString('hex'));
    }
    for(const i of [6,7]) if(body.field(i).kind!=='null') extra.push(tagged(body.field(i),60001,32).toString('hex'));
    for(const group of groups) {
      let previous=null;
      for(const row of group) { const digest=tagged(row,60001,32).toString('hex');if(previous!==null&&previous>=digest) fail('invalid_manifest','Manifest root set order');previous=digest;extra.push(digest); }
    }
    for(const item of dependencyRows) {
      const row=expect(item,'array'); if(row.length!==5) fail('invalid_manifest','Dependency pin arity');
      dependencies.push({namespace:namespace(row[0]),revision:tagged(row[1],60001,32).toString('hex'),manifest:tagged(row[2],60001,32).toString('hex'),class:uint(row[3],3n)});
    }
    for(const [key,value] of exportRows) {
      const role=expect(key,'text'),row=expect(value,'array');
      if(!role || Buffer.byteLength(role)>4096 || row.length!==4) fail('invalid_manifest','Export name or arity');
      const id=semantic(row[0]); if(id.slice(0,32)!==ns) fail('invalid_manifest','Export mechanism belongs to another namespace');
      exports.set(role,{id,contract:tagged(row[1],60001,32).toString('hex'),closure:tagged(row[2],60001,32).toString('hex')});
    }
    const signatures=expect(envelope.field(2),'array');
    if(signatures.length<1 || signatures.length>64) fail('invalid_manifest','Publication signature count');
    let previous=null, authorized=false;
    for(const signed of signatures) {
      signed.fields(3);const key=bytes(signed.field(0),32), signature=bytes(signed.field(2),64), keyHex=key.toString('hex'), scope=signed.field(1).fields(5);
      if(previous!==null && previous>=keyHex) fail('invalid_signature','Publication signer order or duplicate');previous=keyHex;
      if(namespace(scope.field(0))!==ns || expect(scope.field(1),'array').length || expect(scope.field(2),'text')!=='revision.publish') fail('invalid_signature','Publication scope differs from native file');
      const epoch=uint(scope.field(4)), scratch=new Allocation(this.budget);
      try {
        scratch.reserve(BigInt(scope.end-scope.start)*2n+512n);
        const message=Buffer.concat([head(4,3),textBytes('asterion.authority/1'),head(6,60001),head(2,32),Buffer.from(revision,'hex'),document.span(scope)]);
        verifySignature(key,signature,message,this.budget);
      } finally {scratch.close();}
      const name=uuidText(ns);
      if(this.trust!==null && (this.trust[name]??[]).includes(keyHex) && !this.revoked.has(keyHex) && epoch>=whole(this.epochs[name]??0,'authority epoch') && scope.field(3).kind==='null') authorized=true;
    }
    if(authorize && this.trust!==null && !authorized) fail('untrusted_authority','No actual in-scope host-trusted signature');
    return {namespace:ns,revision,genesis,parents,profile,roots,exports,dependencies,extra,authorized};
  }
  genesis(directory, commit, info) {
    const location=directory.get(info.genesis);
    if(!location || location.kind!==10n || location.raw>16384n) fail('invalid_identity','Actual namespace genesis unavailable');
    const payload=this.payload(info.genesis,location,commit.locatorOffset);let document;
    try {
      document=new CanonicalDocument(payload.data,this.budget,this.limits,{borrowed:true});const row=expect(document.root,'array');
      if(row.length!==2) fail('invalid_identity','Genesis envelope arity');
      const body=row[0].fields(4),owner=expect(body.field(2),'text');
      if(expect(body.field(0),'text')!=='asterion.genesis/1' || namespace(body.field(1))!==info.namespace || !owner || Buffer.byteLength(owner)>4096)
        fail('invalid_identity','Genesis schema, namespace or owner');
      verifySignature(bytes(body.field(3),32),bytes(row[1],64),domainHash(Buffer.from('genesis/v1'),document.span(body)),this.budget);
    } finally {document?.close();payload.close();}
  }
  candidate(offset, authorize) {
    const allocation=new Allocation(this.budget);let payload,document;
    try {
      const commit=this.footer(offset),directory=this.directory(commit,allocation),location=directory.get(commit.manifestDigest);
      if(!location || location.kind!==1n) fail('invalid_manifest','Committed signed manifest unavailable');
      payload=this.payload(commit.manifestDigest,location,commit.locatorOffset);
      document=new CanonicalDocument(payload.data,this.budget,this.limits,{borrowed:true});
      const info=this.manifest(document,allocation,authorize);this.genesis(directory,commit,info);
      return new Candidate(commit,directory,allocation,payload,document,info);
    } catch(error) {document?.close();payload?.close();allocation.close();throw error;}
  }
  tryCandidate(offset, authorize) {
    try {return this.candidate(offset,authorize);}
    catch(error) {
      if(!(error instanceof ObservationFault) || ['resource_exhausted','cancelled','unavailable_independent_reader','changed_source'].includes(error.code)) throw error;
      if(++this.rejected>this.limits.recoveryCandidates) fail('resource_exhausted','Independent recovery candidate grant exhausted');
      return null;
    }
  }
  select(required) {
    const tail=this.size-112n;let selected=this.tryCandidate(tail,required===null);
    const lower=this.size-this.limits.recoveryScanBytes>32n?this.size-this.limits.recoveryScanBytes:32n;let end=this.size;
    while(!selected && end>lower) {
      const start=end-65536n>lower?end-65536n:lower,scratch=new Allocation(this.budget);
      try {
        scratch.reserve((end-start)*2n+65536n);const block=this.read(start,end-start);this.scanBytes+=BigInt(block.length);
        for(let at=block.length-8;at>=0;) {
          at=block.lastIndexOf('ASTRCMT1',at,'ascii');if(at<0)break;
          const offset=start+BigInt(at);
          if(offset!==tail && offset+112n<=this.size) {selected=this.tryCandidate(offset,required===null);if(selected)break;}
          --at;
        }
      } finally {scratch.close();}
      if(start===lower)break;end=start+7n;
    }
    if(!selected) fail('invalid_container','No complete authorized native commit in admitted recovery interval');
    this.selected=selected;const storage=selected.commit,ns=selected.info.namespace,genesis=selected.info.genesis;let traversed=0n;
    while(required!==null && this.selected.info.revision!==required) {
      const previous=this.selected.commit.previous;
      if(previous===null || traversed>=this.limits.recoveryCandidates) {
        this.selected.close();this.selected=null;this.selected=this.candidate(storage.offset,false);
        let found=false,count=0n;
        for(const [digest,location]of this.selected.directory) {
          if(location.kind!==1n)continue;
          if(++count>this.limits.recoveryCandidates)fail('resource_exhausted','Retained logical manifest search grant exhausted');
          const payload=this.payload(digest,location,storage.locatorOffset),metadata=new Allocation(this.budget);let document,matched;
          try {document=new CanonicalDocument(payload.data,this.budget,this.limits,{borrowed:true});const info=this.manifest(document,metadata,false);matched=info.namespace===ns&&info.genesis===genesis&&info.revision===required;}
          finally {document?.close();payload.close();metadata.close();}
          if(matched) {this.replaceManifest(digest,location);this.retainedHistory=true;found=true;break;}
        }
        if(!found)fail('unavailable_revision','Exact revision absent from retained physical and logical history');break;
      }
      this.selected.close();this.selected=null;this.selected=this.candidate(previous,false);
      if(this.selected.info.namespace!==ns || this.selected.info.genesis!==genesis)fail('invalid_identity','Historical footer changes native namespace genesis');
      ++traversed;
    }
    if(required!==null && this.trust!==null && !this.selected.info.authorized)fail('untrusted_authority','Pinned historical revision lacks actual trusted publication signature');
  }
  replaceManifest(digest,location) {
    const selected=this.selected,payload=this.payload(digest,location,selected.commit.locatorOffset);let document,info;
    try {document=new CanonicalDocument(payload.data,this.budget,this.limits,{borrowed:true});info=this.manifest(document,selected.allocation,true);}
    catch(error){document?.close();payload.close();throw error;}
    selected.document.close();selected.payload.close();selected.document=document;selected.payload=payload;selected.info=info;
  }
  ensureOpen() {if(this.closed || !this.selected)fail('closed_source','Independent package reader is closed');}
  chunk(digest) {
    this.ensureOpen();digest=exactDigest(digest);const location=this.selected.directory.get(digest);
    if(!location)fail('missing_closure','Required native bytes are not materialized',{digest});
    return this.payload(digest,location,this.selected.commit.locatorOffset);
  }
  report() {
    this.ensureOpen();const {info,commit}=this.selected;
    return {implementation:IndependentPackageReader.implementation,namespace:uuidText(info.namespace),revision:info.revision,
      signedManifestChunk:chunkHash(1n,this.selected.payload.data),profile:info.profile,authority:info.authorized?'authorized-for-observation':'verified-origin-only',
      committedBytes:commit.end,physicalBytes:this.size,ignoredTailBytes:this.size-commit.end,readBytes:this.readBytes,recoveryScanBytes:this.scanBytes,
      rejectedFooters:this.rejected,retainedLogicalRevision:this.retainedHistory,locatedChunks:BigInt(this.selected.directory.size),mechanismsExecuted:false,domainCompetenceObserved:false};
  }
  required(info,replay,optional) {
    const roots=new Set([info.genesis,...info.roots.values(),...info.extra]);
    for(const row of info.exports.values()){roots.add(row.contract);roots.add(row.closure);}
    for(const pin of info.dependencies)if(pin.class===0n||pin.class===2n||pin.class===1n&&replay||pin.class===3n&&optional)roots.add(pin.manifest);
    return roots;
  }
  closure({roots=null,includeReplay=false,includeOptional=false}={}) {
    this.ensureOpen();
    if(roots!==null&&!Array.isArray(roots))fail('invalid_closure','Explicit closure roots must be an admitted finite array');
    const metadata=new Allocation(this.budget),frontier=new Allocation(this.budget);
    try {
      const owner=this.selected.info,bound=roots===null?1+owner.roots.size+owner.extra.length+owner.exports.size*2+owner.dependencies.length:roots.length;
      if(!Number.isSafeInteger(bound)||bound<0)fail('invalid_closure','Explicit closure roots must be an admitted array');
      metadata.reserve(BigInt(bound)*512n+4096n);
      const selectedRoots=[...(roots===null?this.required(owner,includeReplay,includeOptional):new Set(roots.map(exactDigest)))].sort();
      frontier.reserve(BigInt(selectedRoots.length)*384n);
      const pending=selectedRoots.slice().reverse().map(digest=>({digest,expected:null,depth:0n}));
      const seen=new Map(),pins=new Map(),identities=new Map();let total=0n;
      const include=category=>category===0n||category===2n||category===1n&&includeReplay||category===3n&&includeOptional;
      const observe=(digest,info)=>{
        if(digest!==null) {
          const expected=pins.get(digest);
          if(expected&&(expected.namespace!==info.namespace||expected.revision!==info.revision))fail('invalid_closure','Dependency pin differs from actual signed manifest identity');
          if(!identities.has(digest)){metadata.reserve(512);identities.set(digest,{namespace:info.namespace,revision:info.revision});}
        }
        for(const pin of info.dependencies) {
          if(!include(pin.class))continue;
          const old=pins.get(pin.manifest),actual=identities.get(pin.manifest),visited=seen.get(pin.manifest);
          if(old&&(old.namespace!==pin.namespace||old.revision!==pin.revision)||actual&&(actual.namespace!==pin.namespace||actual.revision!==pin.revision)||visited&&visited.kind!==1n)
            fail('invalid_closure','Conflicting or false exact foreign revision pin');
          if(!old){metadata.reserve(640);pins.set(pin.manifest,{namespace:pin.namespace,revision:pin.revision});}
        }
      };
      observe(null,owner);
      while(pending.length) {
        this.budget.charge({work:1n});const {digest,expected,depth}=pending.pop();frontier.release(384);
        if(depth>this.limits.closureDepth)fail('resource_exhausted','Native closure traversal depth grant exhausted');
        const previous=seen.get(digest);
        if(previous) {
          if(expected&&(expected.kind!==previous.kind||expected.raw!==previous.raw))fail('invalid_closure','Conflicting typed references to one digest');
          continue;
        }
        if(BigInt(seen.size)>=this.limits.closureChunks)fail('resource_exhausted','Native closure chunk-count grant exhausted');
        const payload=this.chunk(digest);
        try {
          const actual={kind:payload.kind,raw:BigInt(payload.data.length)};
          if(expected&&(expected.kind!==actual.kind||expected.raw!==actual.raw)||pins.has(digest)&&actual.kind!==1n)fail('invalid_closure','Actual chunk kind/extent differs from typed dependency');
          total+=actual.raw;if(total>this.limits.closureBytes)fail('resource_exhausted','Native closure raw-byte grant exhausted');
          const children=this.dependencies(digest,payload,includeReplay,includeOptional,frontier,observe);
          metadata.reserve(512);seen.set(digest,actual);
          // Each returned edge owns exactly one live frontier reservation.
          // Moving it into the DFS stack does not create another data copy.
          for(let i=children.length-1;i>=0;--i){children[i].depth=depth+1n;pending.push(children[i]);}
        } finally {payload.close();}
      }
      const ordered=new Allocation(this.budget);
      let digest;
      try {
        ordered.reserve(BigInt(seen.size)*64n+4096n);this.budget.charge({work:BigInt(seen.size)*BigInt(Math.max(1,Math.ceil(Math.log2(seen.size+1))))});
        const hash=createHash('sha256').update('ASTERION/independent-closure/v1\0','ascii');
        for(const key of [...seen.keys()].sort()) {
          const actual=seen.get(key),header=Buffer.alloc(10);header.writeUInt16LE(Number(actual.kind),0);header.writeBigUInt64LE(actual.raw,2);
          hash.update(Buffer.from(key,'hex')).update(header);
        }
        digest=hash.digest('hex');
      } finally {ordered.close();}
      return {complete:true,chunks:BigInt(seen.size),rawBytes:total,closureDigest:digest,roots:selectedRoots,
        includeReplay,includeOptional,readBytes:this.readBytes,scope:'all and only reachable declared byte dependencies',pinsChecked:BigInt(pins.size)};
    } finally {frontier.close();metadata.close();}
  }
  dependencies(digest,payload,replay,optional,frontier,observe) {
    if(payload.kind===6n)return [];
    const document=new CanonicalDocument(payload.data,this.budget,this.limits,{borrowed:true}),scratch=new Allocation(this.budget);
    try {
      const root=document.root;
      if(payload.kind===1n) {
        const info=this.manifest(document,scratch,false);this.genesis(this.selected.directory,this.selected.commit,info);observe(digest,info);
        scratch.reserve(BigInt(1+info.roots.size+info.extra.length+info.exports.size*2+info.dependencies.length)*256n+4096n);
        const roots=this.required(info,replay,optional);frontier.reserve(BigInt(roots.size)*384n);
        return [...roots].sort().map(digest=>({digest,expected:null}));
      }
      if(payload.kind===7n) {
        const node=this.merkleNode(root),result=[];
        for(const target of [node.value,node.left,node.right])if(target!==null){frontier.reserve(384);result.push({digest:target,expected:null});}
        return result;
      }
      if(payload.kind===8n) {
        root.fields(3);const operation=expect(root.field(1),'text');
        if(expect(root.field(0),'text')!=='asterion.closure/1'||!operation||Buffer.byteLength(operation)>4096)fail('invalid_closure','Closure schema or operation role');
        const result=[];let previous=null;
        for(const edge of expect(root.field(2),'array')) {
          const row=expect(edge,'array');if(row.length!==3)fail('invalid_closure','Closure edge arity');
          const target=chunkReference(row[0]),category=uint(row[1],3n),scope=expect(row[2],'text');
          if(!scope||Buffer.byteLength(scope)>4096)fail('invalid_closure','Closure edge scope extent');
          if(previous) {
            let order=previous.digest<target.digest?-1:previous.digest>target.digest?1:previous.category<category?-1:previous.category>category?1:0;
            if(order===0)order=scalarOrder(previous.scope,scope);
            if(order>=0)fail('invalid_closure','Closure edge order or duplicate');
          }
          previous={digest:target.digest,category,scope};
          if(category===0n||category===2n||category===1n&&replay||category===3n&&optional) {
            frontier.reserve(384);result.push({digest:target.digest,expected:{kind:target.kind,raw:target.raw}});
          }
        }
        return result;
      }
      if(![2n,3n,4n,5n,10n].includes(payload.kind))fail('unsupported_closure','Unknown native chunk kind lacks independent dependency semantics',{kind:String(payload.kind)});
      scratch.reserve(document.items*16n+4096n);
      const result=[],pending=[root];
      while(pending.length) {
        this.budget.charge({work:1n});const node=pending.pop();
        if(node.kind==='tag') {
          if(node.value[0]===60003n) {
            const target=chunkReference(node);frontier.reserve(384);result.push({digest:target.digest,expected:{kind:target.kind,raw:target.raw}});
          } else pending.push(node.value[1]);
        } else if(node.kind==='array') {for(const child of node.value)pending.push(child);}
        else if(node.kind==='map'){for(const [key,value]of node.value){pending.push(key);pending.push(value);}}
      }
      return result;
    } finally {scratch.close();document.close();}
  }
  merkleNode(root) {
    const row=expect(root,'array');if(row.length!==9||uint(row[0])!==1n)fail('invalid_merkle','Native AVL node schema');
    const key=bytes(row[1]),minimum=bytes(row[7]),maximum=bytes(row[8]),height=uint(row[5],128n),count=uint(row[6]);
    if(!key.length||key.length>4096||!minimum.length||minimum.length>4096||!maximum.length||maximum.length>4096||Buffer.compare(minimum,key)>0||Buffer.compare(key,maximum)>0||!height||!count)
      fail('invalid_merkle','Native AVL key, extrema, height or count bounds');
    return {key,minimum,maximum,height,count,value:tagged(row[2],60001,32).toString('hex'),
      left:row[3].kind==='null'?null:tagged(row[3],60001,32).toString('hex'),right:row[4].kind==='null'?null:tagged(row[4],60001,32).toString('hex')};
  }
  merkle(root,{semanticNamespace=null,expectedKind=null}={}) {
    this.ensureOpen();root=exactDigest(root);const path=new Allocation(this.budget),active=new Set();let count=0n;
    const walk=(digest,depth)=>{
      this.budget.charge({work:1n});
      if(depth>128 || ++count>this.limits.closureChunks)fail('resource_exhausted','Independent AVL path/node grant exhausted');
      if(active.has(digest))fail('invalid_merkle','Cyclic AVL index');
      path.reserve(65536);active.add(digest);
      try {
        const payload=this.chunk(digest);let document,node;
        try {
          if(payload.kind!==7n||payload.data.length>16384)fail('invalid_merkle','Actual AVL kind or encoded extent');
          document=new CanonicalDocument(payload.data,this.budget,this.limits,{borrowed:true});node=this.merkleNode(document.root);
        } finally {document?.close();payload.close();}
        if(semanticNamespace!==null&&(node.key.length!==32||node.key.subarray(0,16).toString('hex')!==semanticNamespace||!uuidValid(node.key.subarray(0,16))||!uuidValid(node.key.subarray(16))))
          fail('invalid_merkle','Semantic table key differs from actual UUID namespace');
        if(expectedKind!==null) {
          const payload=this.chunk(node.value);let document;
          try {document=new CanonicalDocument(payload.data,this.budget,this.limits,{borrowed:true});if(payload.kind!==expectedKind||semantic(document.root.field('id'))!==node.key.toString('hex'))fail('invalid_merkle','Semantic record actual kind or identity differs from index');}
          finally {document?.close();payload.close();}
        }
        const left=node.left===null?null:walk(node.left,depth+1),right=node.right===null?null:walk(node.right,depth+1);
        const lh=left?.height??0n,rh=right?.height??0n;
        if((lh>rh?lh-rh:rh-lh)>1n||node.height!==1n+(lh>rh?lh:rh)||node.count!==1n+(left?.count??0n)+(right?.count??0n))fail('invalid_merkle','AVL balance, subtree height or count witness is false');
        if(left&&Buffer.compare(left.maximum,node.key)>=0||right&&Buffer.compare(right.minimum,node.key)<=0)fail('invalid_merkle','AVL child ordering is false');
        if(!node.minimum.equals(left?.minimum??node.key)||!node.maximum.equals(right?.maximum??node.key))fail('invalid_merkle','AVL extrema differ from actual child subtrees');
        return node;
      } finally {active.delete(digest);path.release(65536);}
    };
    try {const summary=walk(root,0);return {root,entries:summary.count,height:summary.height,nodesRead:count,complete:true};}
    finally {path.close();}
  }
  verifySemanticTables() {
    this.ensureOpen();const info=this.selected.info,kinds={objects:2n,assertions:3n,relations:4n,mechanisms:5n},result={};
    for(const [role,root]of info.roots) {
      const kind=Object.hasOwn(kinds,role)?kinds[role]:null;
      Object.defineProperty(result,role,{value:this.merkle(root,{semanticNamespace:kind===null?null:info.namespace,expectedKind:kind}),enumerable:true});
    }
    return result;
  }
  unchangedSource() {
    const status=fstatSync(this.fd,{bigint:true}),actual=[status.dev,status.ino,status.size,status.mtimeNs,status.ctimeNs];
    if(actual.some((value,i)=>value!==this.original[i]))fail('changed_source','Pinned file identity, extent or metadata changed during independent observation');
    return true;
  }
  close() {if(!this.closed){this.selected?.close();this.selected=null;this.base.close();this.closed=true;}}
}

// JS relational string comparison is UTF-16 order. Native scope ordering is
// lexicographic UTF-8, which agrees with scalar order for valid Unicode.
function scalarOrder(a,b) {
  let ai=0,bi=0;
  while(ai<a.length&&bi<b.length) {
    const av=a.codePointAt(ai),bv=b.codePointAt(bi);if(av!==bv)return av<bv?-1:1;
    ai+=av>65535?2:1;bi+=bv>65535?2:1;
  }
  return ai<a.length?1:bi<b.length?-1:0;
}
