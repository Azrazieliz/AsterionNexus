#!/usr/bin/env python3
"""Run the production retained multi-source query against actual SQLite."""
import base64
import pathlib
import random
import shutil
import sqlite3
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
HARNESS = r'''
package com.asterion.nexus;
import java.io.*;
import java.util.*;
public class RetainedQueryHarness {
  static String decode(String s){return new String(Base64.getDecoder().decode(s),java.nio.charset.StandardCharsets.UTF_8);}
  static String encode(String s){return Base64.getEncoder().encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  public static void main(String[] args)throws Exception{
    BufferedReader in=new BufferedReader(new InputStreamReader(System.in));String line;
    while((line=in.readLine())!=null){
      String[] p=line.split("\t",-1);for(int i=1;i<p.length;i++)p[i]=decode(p[i]);
      List<NexusRetainedOrder.Source> sources=Arrays.asList(
        new NexusRetainedOrder.Source(0,"inv0",173,"c0","terabox"),
        new NexusRetainedOrder.Source(1,"inv1",129,"c1","device-tree"),
        new NexusRetainedOrder.Source(2,"inv2",211,"c2","registry-all"));
      NexusRetainedOrder.Plan plan=new NexusRetainedOrder.Plan(sources,p[1],p[2],p[3],
        p[4].isEmpty()?null:Long.valueOf(p[4]),p[5].isEmpty()?null:Long.valueOf(p[5]));
      NexusRetainedOrder.Query q;
      if(p[0].equals("anchor"))q=plan.anchor(Integer.parseInt(p[6]),Long.parseLong(p[7]));
      else q=plan.page(p.length==7?null:new NexusRetainedOrder.Anchor(p[7],Long.parseLong(p[8]),Long.parseLong(p[9]),p[10]),Integer.parseInt(p[6]));
      System.out.print(encode(q.sql));for(String arg:q.args)System.out.print("\t"+encode(arg));System.out.println();
    }
  }
}
'''


class RetainedOrderTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        harness = pathlib.Path(cls.temp.name) / "RetainedQueryHarness.java"
        harness.write_text(HARNESS)
        compiler = ["javac"] if shutil.which("javac") else ["java", "com.sun.tools.javac.Main"]
        subprocess.run(compiler + ["-d", cls.temp.name,
            str(ROOT / "rounder/src/main/java/com/openlocal/office/core/FgDirectoryOrder.java"),
            str(ROOT / "app/src/main/java/com/asterion/nexus/NexusRetainedOrder.java"), str(harness)], check=True)
        cls.java = subprocess.Popen(["java", "-cp", cls.temp.name, "com.asterion.nexus.RetainedQueryHarness"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)

    @classmethod
    def tearDownClass(cls):
        cls.java.stdin.close(); cls.java.wait(timeout=10); cls.java.stdout.close(); cls.temp.cleanup()

    def query(self, operation, order, name="", mime="", minimum="", maximum="", *tail):
        fields = [order, name, mime, minimum, maximum, *tail]
        encoded = [base64.b64encode(str(v).encode()).decode() for v in fields]
        self.java.stdin.write("\t".join([operation, *encoded]) + "\n"); self.java.stdin.flush()
        return [base64.b64decode(v).decode() for v in self.java.stdout.readline().strip().split("\t")]

    def population(self):
        db = sqlite3.connect(":memory:")
        db.execute("CREATE TABLE inventory_entries(inventory_id TEXT,ordinal INTEGER,asset_id TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,md5 TEXT,mime TEXT,revision TEXT,display_name TEXT,modified INTEGER,registered_donor TEXT,PRIMARY KEY(inventory_id,ordinal))")
        rng = random.Random(27389); rows = []
        for source in range(3):
            for ordinal in range(260):
                modified = rng.choice([0, -1, 1700000000000, 1700000001000])
                if source == 0 and ordinal % 2 == 0 and modified > 0:
                    modified //= 1000  # historical seconds mix with canonical ms
                rows.append((f"inv{source}", ordinal, f"asset{ordinal}", ordinal + 1,
                    f"/Folder/{ordinal:04}", rng.choice([-1, 0, 7, 10000000000]), "", rng.choice(["image/png", "video/mp4"]),
                    f"revision{ordinal}", rng.choice(["Same", "same", "A%_", "Zebra", "α", ""]), modified, ""))
        rng.shuffle(rows); db.executemany("INSERT INTO inventory_entries VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", rows)
        return db

    def page(self, db, order, anchor=None, name="", mime="", minimum="", maximum="", limit=17):
        tail = [limit] + ([] if anchor is None else list(anchor))
        sql, *args = self.query("page", order, name, mime, minimum, maximum, *tail)
        return db.execute(sql, args).fetchall()

    def anchor(self, db, order, row, name="", mime="", minimum="", maximum=""):
        sql, *args = self.query("anchor", order, name, mime, minimum, maximum, row[11], row[0])
        result = db.execute(sql, args).fetchall()
        self.assertEqual(len(result), 1)
        return result[0]

    def expected(self, db, order, name="", mime="", minimum="", maximum=""):
        # Independent ordering oracle; no production keyset predicate used.
        rows = db.execute("SELECT * FROM inventory_entries").fetchall()
        decorated = []
        for r in rows:
            source = int(r[0][-1])
            if r[1] >= [173, 129, 211][source]: continue
            label = r[9] or r[4]
            folded = label.translate(str.maketrans("ABCDEFGHIJKLMNOPQRSTUVWXYZ", "abcdefghijklmnopqrstuvwxyz"))
            if name and name.lower() not in folded: continue
            if mime and not r[7].startswith(mime): continue
            if minimum != "" and r[5] < int(minimum): continue
            if maximum != "" and (r[5] < 0 or r[5] > int(maximum)): continue
            date = r[10] * 1000 if source == 0 and 1000000000 <= r[10] < 100000000000 else r[10]
            stable = f"c{source}:{r[1]:019}"
            key = (folded, stable)
            if "first" in order:
                value = date if "Newest" in order or "Oldest" in order else r[5]
                known = value > 0 if "Newest" in order or "Oldest" in order else value >= 0
                metric = value if known else 0
                key = (not known, -metric if "Newest" in order or "Largest" in order else metric, *key)
            decorated.append((key, source, r))
        if order == "Name Z–A":
            # Stable tie is ascending even when names descend.
            decorated.sort(key=lambda x: x[0][1]); decorated.sort(key=lambda x: x[0][0], reverse=True)
        else: decorated.sort(key=lambda x: x[0])
        return [tuple(r[1:]) + (source,) for _, source, r in decorated]

    def test_every_order_pages_the_entire_pinned_multi_source_scope(self):
        for order in ["Name A–Z", "Name Z–A", "Newest first", "Oldest first", "Largest first", "Smallest first"]:
            with self.subTest(order=order), self.population() as db:
                found = []; anchor = None
                while True:
                    page = self.page(db, order, anchor)
                    found += page[:16]
                    if len(page) <= 16: break
                    anchor = self.anchor(db, order, page[16])
                self.assertEqual(found, self.expected(db, order))
                self.assertEqual(len(found), 513)
                self.assertEqual(len({(r[11], r[0]) for r in found}), 513)

    def test_literals_and_exact_ranges_filter_before_the_page_limit(self):
        for bounds in [("", ""), (0, 0), (0, 10000000000), (1, 10000000000)]:
            with self.subTest(bounds=bounds), self.population() as db:
                found = []; anchor = None
                while True:
                    page = self.page(db, "Largest first", anchor, "a%_", "image/", *bounds)
                    found += page[:16]
                    if len(page) <= 16: break
                    anchor = self.anchor(db, "Largest first", page[16], "a%_", "image/", *bounds)
                self.assertEqual(found, self.expected(db, "Largest first", "a%_", "image/", *bounds))

    def test_reply_budget_continuation_can_resume_at_any_unconsumed_row(self):
        with self.population() as db:
            first = self.page(db, "Newest first")
            anchor = self.anchor(db, "Newest first", first[3])
            following = self.page(db, "Newest first", anchor)
            self.assertEqual(following[0], first[3])
            self.assertEqual(following, self.expected(db, "Newest first")[3:20])


if __name__ == "__main__": unittest.main()
