"""Offline SQLite regression for exact server-import custody through IPC."""
from pathlib import Path
import re
import sqlite3

SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/azrael/pixivdumpsync"
ipc = (SOURCE / "AsterionDownloadIPC.kt").read_text()
routing = (SOURCE / "CloudOriginalRouting.kt").read_text()
remote = (SOURCE / "TeraBoxRemoteOriginals.kt").read_text()


def define(source, table):
    return re.search(r'db.execSQL\("""(CREATE TABLE ' + table + r'\(.*?)"""\)', source, re.S)[1]


def statement(subject):
    return "".join(re.findall(r'"([^"]*)"', subject))


new_ddl = define(ipc, "requests")
v4_ddl = new_ddl.replace(",cloud_account_scope TEXT", "")
migration = re.search(r'"(ALTER TABLE requests ADD COLUMN cloud_account_scope TEXT)"', ipc)[1]
scope_fence = statement(ipc.split('put("cloud_account_scope",accountScope)\n        },', 1)[1]
                        .split(",arrayOf(id,originalId,accountScope)", 1)[0])
selected = statement(ipc.split("fun inFlightCloud", 1)[1].split('arrayOf(limit', 1)[0])
receipt_evidence = re.search(r'val receiptEvidence="([^"]+)"', remote)[1]
protected_lookup = remote.split("fun hasVerifiedReceipt", 1)[1].split(".use{it.moveToFirst()}", 1)[0]
receipt = statement(protected_lookup.replace("+receiptEvidence+", '+"' + receipt_evidence + '"+')
                    .split("rawQuery(", 1)[1].split("arrayOf(id,account)", 1)[0])
assert routing.index("pinRemote(TeraBoxRemoteOriginals.identity(url),account)") < routing.index("TeraBoxRemoteQueue(context)")
assert 'if(NexusBookOutputPolicy.required(module)!=null)' in routing
assert "cloud.stateForId(job.originalId,job.accountScope)" in ipc
assert "cloud.hasVerifiedReceipt(job.originalId,job.accountScope)" in ipc

db = sqlite3.connect(":memory:")
db.execute(v4_ddl)
db.execute("INSERT INTO requests(id,secret,category,name,sender,last_update,state,cloud_original_id) "
           "VALUES('legacy','sealed','ARTWORK','old','peer',7,'QUEUED',?)", ("a" * 64,))
db.execute(migration)
db.execute(define(remote, "remote_originals"))
original = "a" * 64
for account, state, fs_id in [("A", "SUBMITTED", None), ("B", "VERIFIED", 22)]:
    db.execute("INSERT INTO remote_originals(id,account_scope,url_cipher,category,filename,destination,"
               "state,remote_path,remote_size,remote_fs_id,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
               (original, account, "sealed", "images", "exact.png", "/chosen", state,
                "/chosen/exact.png", 91, fs_id, 1, 2))
db.execute("INSERT INTO requests(id,secret,category,name,sender,last_update) "
           "VALUES('exact','sealed','ARTWORK','new','peer',8)")
pin = "UPDATE requests SET cloud_original_id=?,cloud_account_scope=? WHERE " + scope_fence
assert db.execute(pin, (original, "A", "exact", original, "A")).rowcount == 1
db.commit()
reopened = sqlite3.connect(":memory:")
db.backup(reopened)
db.close()
db = reopened
assert db.execute(pin, (original, "A", "exact", original, "A")).rowcount == 1
assert db.execute(pin, (original, "B", "exact", original, "B")).rowcount == 0
assert db.execute(pin, ("b" * 64, "A", "exact", "b" * 64, "A")).rowcount == 0
db.execute("UPDATE requests SET state='QUEUED' WHERE id='exact'")
assert db.execute(selected, (10,)).fetchall() == [("exact", original, "peer", "A")]
assert db.execute(receipt, (original, "A")).fetchone() is None
assert db.execute(receipt, (original, "B")).fetchone() == (1,)
db.execute("UPDATE remote_originals SET state='VERIFIED',remote_fs_id=11 WHERE account_scope='A'")
assert db.execute(receipt, (original, "A")).fetchone() == (1,)
db.execute("UPDATE remote_originals SET remote_path='/other/exact.png' WHERE account_scope='A'")
assert db.execute(receipt, (original, "A")).fetchone() is None
# Android's special book path may return false without a submitted transfer.
# The same original locator is not permission to attach another selection.
staging = routing.split("if(NexusBookOutputPolicy.required(module)!=null)", 1)[1]
assert staging.index("return NexusDownloadStaging.enqueue") < staging.index("pinRemote(")
pending = ipc.split("private fun runPending(", 1)[1]
rejected = pending.split("if(!accepted){", 1)[1].split('db.status(item.id,"QUEUED"', 1)[0]
assert 'if(db.rejectUnaccepted(item))report(context,item,"ERROR")' in rejected
assert "continue" in rejected
rejection = re.search(r'internal fun rejectUnaccepted.*?return writableDatabase.update\("requests",values,\s*"([^"]+)"',
                      ipc, re.S)[1]
for job, module, state in [("book", "BOOKS", "PENDING"), ("comic", "COMICS", "RETRY"),
                           ("unbound-legacy", "BOOKS", "QUEUED")]:
    db.execute("INSERT INTO requests(id,secret,category,name,sender,last_update,state) VALUES(?,?,?,?,?,?,?)",
               (job, "sealed", module, "exact", "peer", 9, state))
db.commit()
reopened = sqlite3.connect(":memory:")
db.backup(reopened)
db.close()
db = reopened
reject = "UPDATE requests SET state='ERROR' WHERE " + rejection
assert db.execute(reject, ("book", "other-peer")).rowcount == 0
assert db.execute(reject, ("book", "peer")).rowcount == 1
assert db.execute(reject, ("comic", "peer")).rowcount == 1
assert db.execute(reject, ("unbound-legacy", "peer")).rowcount == 0
assert db.execute("SELECT id,state,download_id,cloud_original_id FROM requests "
                  "WHERE category IN ('BOOKS','COMICS') ORDER BY id").fetchall() == [
    ("book", "ERROR", 0, None), ("comic", "ERROR", 0, None), ("unbound-legacy", "QUEUED", 0, None)]
print("Inter-app receipt migration, restart, exact account/destination and admission rejection: passed")
