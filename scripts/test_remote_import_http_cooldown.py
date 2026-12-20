"""Offline SQLite regression for a provider cooldown on exact remote imports."""
from pathlib import Path
import re
import sqlite3

SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/azrael/pixivdumpsync"
worker = (SOURCE / "TeraBoxRemoteOriginals.kt").read_text()
transport = (SOURCE / "NduTeraboxClient.kt").read_text()
ddl = re.search(r'db.execSQL\("""(CREATE TABLE remote_originals\(.*?)"""\)', worker, re.S)[1]
defer = worker.split("private fun deferThrottledAccount", 1)[1].split("arrayOf(deadline,", 1)[0]
defer = "".join(re.findall(r'"([^"]*)"', defer))
claim = worker.index('// Persist uncertainty BEFORE the network write.')
submit = worker.index("client.submitRemoteOriginal")
assert worker.rindex("FgProviderRateGate.admit(ctx)", 0, claim) < claim < submit
assert worker.count("client.submitRemoteOriginal") == 1
assert 'status==429' in transport and 'conn.getHeaderField("Retry-After")' in transport
assert 'catch(throttle:FgProviderRateGate.RateLimitedException){throw throttle}' in transport
assert 'attempt=job.attempts,retryAfter=maxOf(job.retryAfter,deadline)' in worker
assert 'taskPage=TeraBoxRemoteOriginals.nextTaskPage' in worker

db = sqlite3.connect(":memory:")
db.execute(ddl)
for name, account, phase, until, hold in [
    ("queued", "A", "QUEUED", 100, 0), ("accepted", "A", "SUBMITTED", 200, 0),
    ("later", "A", "SUBMITTED", 990, 0), ("held", "A", "SUBMITTED", 150, 2),
    ("paused", "A", "PAUSED", 150, 0), ("sibling", "B", "SUBMITTED", 150, 0),
]:
    db.execute(
        "INSERT INTO remote_originals(id,account_scope,url_cipher,category,filename,destination,"
        "state,task_id,attempts,retry_after,created_at,updated_at,task_page,login_recovery) "
        "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (name, account, "sealed", "images", "exact.png", "/chosen", phase,
         "saved-ticket" if phase == "SUBMITTED" else None, 4, until, 3, 10, 4, hold),
    )
assert db.execute(defer, (600, 300, "A", 600)).rowcount == 2
db.commit()
reopened = sqlite3.connect(":memory:")
db.backup(reopened)
rows = dict((x[0], x[1:]) for x in reopened.execute(
    "SELECT id,state,task_id,retry_after,attempts,updated_at,task_page,login_recovery "
    "FROM remote_originals"))
assert rows == {
    "queued": ("QUEUED", None, 600, 4, 300, 4, 0),
    "accepted": ("SUBMITTED", "saved-ticket", 600, 4, 300, 4, 0),
    "later": ("SUBMITTED", "saved-ticket", 990, 4, 10, 4, 0),
    "held": ("SUBMITTED", "saved-ticket", 150, 4, 10, 4, 2),
    "paused": ("PAUSED", None, 150, 4, 10, 4, 0),
    "sibling": ("SUBMITTED", "saved-ticket", 150, 4, 10, 4, 0),
}
assert reopened.execute(defer, (550, 301, "A", 550)).rowcount == 0
print("Remote HTTP cooldown persistence and exact account/state/attempt fences: passed")
