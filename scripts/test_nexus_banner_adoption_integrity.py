#!/usr/bin/env python3
"""Exercise the actual two-index adopted-preview integrity cursor on SQLite."""
from pathlib import Path
import re
import sqlite3

source = (Path(__file__).resolve().parents[1] / 'app/src/main/java/com/asterion/nexus/NexusPreviewPreparationJob.kt').read_text()
sql = re.search(r'val rows=db.rawQuery\("""(SELECT path,MAX\(revision\).*?LIMIT 64)"""', source, re.S).group(1)
db = sqlite3.connect(':memory:')
db.executescript('''
CREATE TABLE preview_results(scope TEXT,folder TEXT,epoch TEXT,path TEXT,ready INTEGER,revision INTEGER);
CREATE INDEX preview_integrity_ready ON preview_results(scope,folder,epoch,path) WHERE ready=1;
CREATE TABLE banner_adoptions(scope TEXT,path TEXT,PRIMARY KEY(scope,path));
''')
db.executemany('INSERT INTO preview_results VALUES(?,?,?,?,?,?)', [
    ('owner', '/album', 'current', f'/album/{n:04}', 1, n) for n in range(0, 400, 2)
] + [('owner','/album','old','/album/9999',1,9999),('other','/album','current','/album/5000',1,5000)])
db.executemany('INSERT INTO banner_adoptions VALUES(?,?)', [
    ('owner',f'/album/{n:04}') for n in range(1,400,2)
] + [('owner','/album/0000'),('owner','/other/0000'),('other','/album/1234')])

def next_page(after):
    return db.execute(sql,('owner','/album','current',after,'owner','/album/','/album0',after)).fetchall()

after = ''
seen = []
for _ in range(3):
    page = next_page(after)
    seen.extend(page)
    after = page[-1][0]
# Simulated interruption/reopening restores only the committed path, not
# an offset that shifts when repair withdraws an earlier adoption.
db.execute('DELETE FROM banner_adoptions WHERE scope=? AND path=?',('owner','/album/0001'))
while True:
    page = next_page(after)
    if not page:
        break
    seen.extend(page)
    after = page[-1][0]
assert len(seen) == 400
assert len({path for path, _ in seen}) == 400
assert seen[0] == ('/album/0000', 0)
assert seen[1] == ('/album/0001', -1)
assert all(path == f'/album/{idx:04}' and rev == (idx if idx%2==0 else -1) for idx,(path,rev) in enumerate(seen))
print('PASS: 400 mixed current ready and adoption-only identities; exact ready revision precedence; committed cursor survives removal; independently scoped and stale-epoch records excluded.')
