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
v4_ddl = new_ddl.replace(",cloud_account_scope TEXT", "").replace(",\n            managed_selection TEXT,managed_plan TEXT", "")
migration = re.search(r'"(ALTER TABLE requests ADD COLUMN cloud_account_scope TEXT)"', ipc)[1]
scope_fence = statement(ipc.split('put("cloud_account_scope",accountScope)\n        },', 1)[1]
                        .split(",arrayOf(id,originalId,accountScope)", 1)[0])
selected = statement(ipc.split("fun inFlightCloud", 1)[1].split('arrayOf(limit', 1)[0])
def predicate(name):
    return re.search(r'val '+name+r'="""(.*?)"""',remote,re.S)[1]

protected_lookup = remote.split("fun hasVerifiedReceipt", 1)[1].split(".use{it.moveToFirst()}", 1)[0]
assert "if(account !in access.scopes)return false" in protected_lookup
assert "(listOf(id,account)+access.bindings).toTypedArray()" in protected_lookup
assert "slots.flatMap{listOf(it.scope,it.browserScope)}" in remote
receipt = statement(protected_lookup.replace("+access.receipt+", '+"EVIDENCE"+')
                    .split("rawQuery(", 1)[1].split("(listOf(id,account)", 1)[0])
receipt = receipt.replace("EVIDENCE",predicate("receiptEvidence")+" AND "+predicate("nexusReceiptRevision")+
                          " AND ("+" OR ".join([predicate("receiptAccountPair")]*2)+")")
bindings=("A","browser-a","B","browser-b")
assert routing.index("pinRemote(TeraBoxRemoteOriginals.identity(url),account)") < routing.index("TeraBoxRemoteQueue(context)")
assert 'if(NexusBookOutputPolicy.required(module)!=null)' in routing
assert "cloud.stateForId(job.originalId,job.accountScope)" in ipc
assert "cloud.hasVerifiedReceipt(job.originalId,job.accountScope)" in ipc

db = sqlite3.connect(":memory:")
db.execute(v4_ddl)
db.execute("INSERT INTO requests(id,secret,category,name,sender,last_update,state,cloud_original_id) "
           "VALUES('legacy','sealed','ARTWORK','old','peer',7,'QUEUED',?)", ("a" * 64,))
db.execute(migration)
for change in re.findall(r'"(ALTER TABLE requests ADD COLUMN managed_[^"]+)"', ipc):
    db.execute(change)
managed_index = statement(ipc.split("private fun createManagedSelectionIndex", 1)[1]
                          .split("override fun onUpgrade", 1)[0])
db.execute(managed_index)
db.execute(define(remote, "remote_originals"))
original = "a" * 64
for account, state, fs_id in [("A", "SUBMITTED", None), ("B", "VERIFIED", 22)]:
    db.execute("INSERT INTO remote_originals(id,account_scope,url_cipher,category,filename,destination,"
               "state,remote_path,remote_size,remote_fs_id,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
               (original, account, "sealed", "images", "exact.png", "/chosen", state,
                "/chosen/exact.png", 91, fs_id, 1, 2))
db.execute("UPDATE remote_originals SET remote_modified=1,remote_browser_scope='browser-'||lower(account_scope)")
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
assert db.execute(receipt, (original, "A", *bindings)).fetchone() is None
assert db.execute(receipt, (original, "B", *bindings)).fetchone() == (1,)
db.execute("UPDATE remote_originals SET state='VERIFIED',remote_fs_id=11 WHERE account_scope='A'")
assert db.execute(receipt, (original, "A", *bindings)).fetchone() == (1,)
assert db.execute(receipt,(original,"A","A","browser-b","B","browser-a")).fetchone() is None
db.execute("UPDATE remote_originals SET remote_modified=0 WHERE account_scope='A'")
assert db.execute(receipt,(original,"A",*bindings)).fetchone() is None
db.execute("UPDATE remote_originals SET remote_modified=1,remote_path='/other/exact.png' WHERE account_scope='A'")
assert db.execute(receipt, (original, "A", *bindings)).fetchone() is None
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
# Modern book requests bind their one encrypted selection only after the
# exact Android offer is durable; the old URL is not a migration witness.
admission = (SOURCE / "AndroidTransferAdmission.kt").read_text()
publish = admission.split("private fun publish(", 1)[1].split("private fun findAndroid", 1)[0]
assert publish.index("DirectRetryVault.remember") < publish.index("publishManagedBookAdmission") < publish.index('db.delete("android_admission"')
assert "plan.request==request.copy(id=0L)" in ipc
assert "it!=route.destination" in ipc and "route.accountScope!=account" in ipc
assert "Reservation(account,category,route.destination)" in ipc
assert "bound.previous==null&&request.interAppBook" in publish
assert "preferLocal=false).state==NexusSavedOriginal.State.CLOUD_RECEIPT" in ipc
assert "download_id>0 AND managed_plan IS NULL" in ipc
book_pin = re.search(r'put\("managed_plan",saved\).*?"(id=\? AND sender=\? AND state IN .*?managed_plan IS NULL)"', ipc, re.S)[1]
accept_book = re.search(r'val bound=writableDatabase.update.*?"(id=\? AND sender=\? AND state IN .*?managed_plan=\?)"', ipc, re.S)[1]
complete_book = re.search(r'internal fun completeManagedBook.*?"(id=\? AND sender=\? AND state=\'QUEUED\' AND managed_plan=\?)"', ipc, re.S)[1]
db.execute("INSERT INTO requests(id,secret,category,name,sender,last_update,state) VALUES(?,?,?,?,?,?,?)",
    ("modern", "sealed", "BOOKS", "exact", "peer", 9, "PENDING"))
pin_book = "UPDATE requests SET managed_selection=?,managed_plan=? WHERE " + book_pin
assert db.execute(pin_book, ("selection-1", "cipher-1", "modern", "peer")).rowcount == 1
assert db.execute(pin_book, ("selection-2", "cipher-2", "modern", "peer")).rowcount == 0
try:
    db.execute(pin_book, ("selection-1", "cipher-copy", "book", "peer"))
except sqlite3.IntegrityError:
    raise AssertionError("Terminal historical request should not be rebound")
new_book = "INSERT INTO requests(id,secret,category,name,sender,last_update,state) VALUES(?,?,?,?,?,?,?)"
db.execute(new_book, ("sibling", "sealed", "BOOKS", "other", "peer", 9, "PENDING"))
try:
    db.execute(pin_book, ("selection-1", "cipher-copy", "sibling", "peer"))
    raise AssertionError("One exact Android selection cannot own two IPC rows")
except sqlite3.IntegrityError:
    pass
assert db.execute(pin_book, ("selection-3", "cipher-3", "unbound-legacy", "peer")).rowcount == 0
db.commit()
reopened = sqlite3.connect(":memory:")
db.backup(reopened)
db.close()
db = reopened
accept = "UPDATE requests SET download_id=42,state='QUEUED' WHERE " + accept_book
done = "UPDATE requests SET state='COMPLETED' WHERE " + complete_book
assert db.execute(accept, ("modern", "peer", "cipher-2")).rowcount == 0
assert db.execute(accept, ("modern", "peer", "cipher-1")).rowcount == 1
assert db.execute(accept, ("modern", "peer", "cipher-1")).rowcount == 0
assert db.execute(done, ("modern", "other-peer", "cipher-1")).rowcount == 0
assert db.execute(done, ("modern", "peer", "cipher-2")).rowcount == 0
assert db.execute(done, ("modern", "peer", "cipher-1")).rowcount == 1
assert db.execute(done, ("unbound-legacy", "peer", "cipher-1")).rowcount == 0
# Upgrade a deployed v6 database without writing any request rows.
# The SQL below comes from the actual cursor/table functions.
cursor_schema = define(ipc, "managed_book_probe")
cursor_init = re.search(r'"(INSERT INTO managed_book_probe[^"]+)"', ipc)[1]
queue = re.search(r'private val bookQueue="([^"]+)"', ipc)[1]
index = re.search(r'"(CREATE INDEX interapp_managed_book_probe_order[^"]+)"', ipc)[1] + queue
cursor_cas = re.search(r'"(slot=1 AND generation=\?)"', ipc)[1]
queries = ipc.split("internal fun inFlightBooks", 1)[1].split("internal fun checkpointBookProbe", 1)[0].replace("+bookQueue+", '+"' + queue + '"+')
upper_query = statement(queries.split("val upper=readableDatabase.rawQuery(", 1)[1].split(",null)", 1)[0])
page_query = statement(queries.split("val entries=readableDatabase.rawQuery(", 1)[1].split("arrayOf(cursor.after", 1)[0])
slot_state = re.search(r'"(SELECT after_id,upper_id,generation FROM managed_book_probe WHERE slot=1)"', ipc)[1]
for job_index in range(1, 502):
    key = f"{job_index:064x}"
    db.execute("INSERT INTO requests(id,secret,category,name,sender,last_update,state,managed_selection,managed_plan) "
               "VALUES(?,?,?,?,?,?,?,?,?)", (key, "sealed", "BOOKS", "exact", "peer", job_index, "QUEUED", key, "cipher"))
before = db.execute("SELECT id,last_update,state,managed_plan FROM requests ORDER BY id").fetchall()
db.execute(cursor_schema)
db.execute(cursor_init)
db.execute(index)
assert before == db.execute("SELECT id,last_update,state,managed_plan FROM requests ORDER BY id").fetchall()
last = f"{501:064x}"
first = f"{1:064x}"
assert db.execute(upper_query).fetchone() == (last,)
def checkpoint(conn, generation, after, upper):
    return conn.execute("UPDATE managed_book_probe SET after_id=?,upper_id=?,generation=? WHERE " + cursor_cas,
                        (after, upper, generation + 1, generation)).rowcount
def page(conn, bounds, cap):
    return [r[0] for r in conn.execute(page_query, (*bounds, cap))]
assert checkpoint(db, 0, "", last) == 1
batch = page(db, ("", last), 500)
assert len(batch) == 500 and batch[0] == first and not last in batch
assert not any("unbound" in v for v in batch)
assert any("interapp_managed_book_probe_order" in row[3]
           for row in db.execute("EXPLAIN QUERY PLAN " + page_query, ("", last, 500)))
# The plans in the first chunk may all be unreadable. That doesn't remove
# any candidate or stop the cursor at them. Crash after that checkpoint.
assert "add(BookProbe(id,plan))" in ipc and "(index+1)%16==0" in ipc
sixteenth = batch[15]
assert checkpoint(db, 1, sixteenth, last) == 1
db.commit()
reopened = sqlite3.connect(":memory:")
db.backup(reopened)
db.close()
db = reopened
after, upper, generation = db.execute(slot_state).fetchone()
assert (after, upper, generation) == (sixteenth, last, 2)
assert checkpoint(db, 1, first, last) == 0
# A higher new request cannot indefinitely shift a fixed sweep's end.
future = f"{900:064x}"
db.execute("INSERT INTO requests(id,secret,category,name,sender,last_update,state,managed_selection,managed_plan) "
           "VALUES(?,?,?,?,?,?,?,?,?)", (future, "sealed", "BOOKS", "exact", "peer", 0, "QUEUED", future, "cipher"))
rest = page(db, (after, upper), 500)
assert rest[0] == batch[16] and rest[-1] == last and len(rest) == 485 and future not in rest
assert checkpoint(db, generation, "", "") == 1
assert db.execute(upper_query).fetchone() == (future,)
assert page(db, ("", future), 1000)[0] == first
assert page(db, ("", future), 1000)[-1] == future
# Checkpointing has not relabelled any request or altered its last_update.
assert before == db.execute("SELECT id,last_update,state,managed_plan FROM requests WHERE id<>? ORDER BY id", (future,)).fetchall()
print("Inter-app imports, exact managed custody, fair bounded probe and restart: passed")
