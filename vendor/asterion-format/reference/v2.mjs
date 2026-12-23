// Independent indexed reader and byte-compatible writer for the v2 SQLite wire profile.
import { DatabaseSync } from 'node:sqlite';
import { createHash } from 'node:crypto';
import { openSync, closeSync } from 'node:fs';
import { inflateSync } from 'node:zlib';
import { runtime } from './runtime.mjs';
const schema = {
  blocks: 'CREATE TABLE blocks(hash TEXT PRIMARY KEY, codec TEXT NOT NULL, size INTEGER NOT NULL, payload BLOB NOT NULL) WITHOUT ROWID',
  snapshots: 'CREATE TABLE snapshots(hash TEXT PRIMARY KEY, manifest BLOB NOT NULL) WITHOUT ROWID',
  heads: 'CREATE TABLE heads(name TEXT PRIMARY KEY, hash TEXT NOT NULL) WITHOUT ROWID',
};
const bytes = x => Buffer.from(runtime.canonical(x), 'ascii');
const sha = x => createHash('sha256').update(x).digest('hex');
function check(condition, message) { if (!condition) throw new Error(message); }
export function openPackage(path) {
  const db = new DatabaseSync(path, {readOnly: true, allowExtension: false});
  try {
    db.exec('PRAGMA trusted_schema=OFF');
    check(db.prepare('PRAGMA application_id').get().application_id === 0x41535452 &&
      db.prepare('PRAGMA user_version').get().user_version === 2, 'Unsupported container');
    const tables = db.prepare('SELECT name,sql FROM sqlite_master').all();
    check(tables.length === 3 && tables.every(t => schema[t.name] === t.sql), 'Invalid schema');
    function manifest(rev = head()) {
      const row = db.prepare('SELECT manifest FROM snapshots WHERE hash=? AND length(manifest)<=33554432').get(rev);
      check(row && sha(row.manifest) === rev, 'Manifest integrity');
      const value = JSON.parse(Buffer.from(row.manifest));
      check(bytes(value).equals(Buffer.from(row.manifest)), 'Noncanonical manifest');
      return value;
    }
    const head = (branch='main') => db.prepare('SELECT hash FROM heads WHERE name=?').get(branch)?.hash;
    function block(key, max=33554432) {
      const row=db.prepare('SELECT * FROM blocks WHERE hash=? AND size BETWEEN 0 AND ? AND length(payload)<=?').get(key,max,max);
      check(row && ['zlib','raw'].includes(row.codec), 'Invalid block');
      const data=row.codec==='raw' ? Buffer.from(row.payload) : inflateSync(row.payload,{maxOutputLength:Math.max(1,row.size)});
      check(data.length===row.size && sha(data)===key,'Block integrity');
      return data;
    }
    function object(id, rev=head()) {
      const data=block(manifest(rev).objects[id]);
      const value=JSON.parse(data);
      check(value.id===id && bytes(value).equals(data),'Object integrity');
      return value;
    }
    return {head,manifest,object,block,close:()=>db.close()};
  } catch(error) { db.close(); throw error; }
}
export function writePackage(path, id, objects) {
  closeSync(openSync(path,'wx'));
  const db=new DatabaseSync(path);
  try {
    db.exec('BEGIN; PRAGMA application_id=1095980114; PRAGMA user_version=2');
    for(const sql of Object.values(schema)) db.exec(sql);
    const index=Object.create(null);
    for(const obj of objects) {
      check(!Object.hasOwn(index,obj.id),'Duplicate object');
      const raw=bytes(obj), key=sha(raw);
      db.prepare('INSERT INTO blocks VALUES(?,?,?,?)').run(key,'raw',raw.length,raw);
      index[obj.id]=key;
    }
    const manifest={version:2,id,profile:'knowledge',objects:index,resources:{},dependencies:{},embedded:{},
      entrypoints:[],metadata:{},parent:null,reason:'edit'};
    const raw=bytes(manifest),rev=sha(raw);
    db.prepare('INSERT INTO snapshots VALUES(?,?)').run(rev,raw);
    db.prepare('INSERT INTO heads VALUES(?,?)').run('main',rev);
    db.exec('COMMIT');
    return rev;
  } finally {db.close();}
}
