#!/usr/bin/env python3
"""Execute the production Java keyset SQL against real SQLite populations."""
import base64
import pathlib
import random
import sqlite3
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
JAVA = ROOT / "rounder/src/main/java/com/openlocal/office/core/FgDirectoryOrder.java"
HARNESS = r'''
import com.openlocal.office.core.FgDirectoryOrder;
import java.io.*;
import java.util.Base64;
public class DirectoryQueryHarness {
  static class SQLiteDatabase {
    java.util.List<String> statements=new java.util.ArrayList<>();
    void execSQL(String sql){statements.add(sql);}
  }
  /* MIGRATION */
  static String decode(String s){return new String(Base64.getDecoder().decode(s),java.nio.charset.StandardCharsets.UTF_8);}
  static String encode(String s){return Base64.getEncoder().encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  public static void main(String[] args)throws Exception{
    BufferedReader in=new BufferedReader(new InputStreamReader(System.in));
    String line;
    while((line=in.readLine())!=null){
      String[] p=line.split("\t",-1);
      if(p[0].equals("migration")){
        SQLiteDatabase db=new SQLiteDatabase();createDirectoryViews(db);
        System.out.println(String.join("\t",db.statements.stream().map(DirectoryQueryHarness::encode).toArray(String[]::new)));continue;
      }
      String order=decode(p[1]);
      if(p[0].equals("order"))System.out.println(encode(FgDirectoryOrder.orderBy(order)));
      else{
        FgDirectoryOrder.Predicate q=FgDirectoryOrder.after(order,decode(p[2]),decode(p[3]),p[4].equals("1"),Long.parseLong(p[5]),Long.parseLong(p[6]));
        System.out.print(encode(q.sql));for(String arg:q.args)System.out.print("\t"+encode(arg));System.out.println();
      }
    }
  }
}
'''


class DirectoryOrderTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        harness = pathlib.Path(cls.temp.name) / "DirectoryQueryHarness.java"
        source=(JAVA.parent / "FgTeraboxSearchIndex.java").read_text()
        start=source.index("    private static void createDirectoryViews(SQLiteDatabase db){")
        end=source.index("    private static void createCorpusDeltaIndexes",start)
        harness.write_text(HARNESS.replace("/* MIGRATION */",source[start:end]))
        compiler = ["javac"] if shutil.which("javac") else ["java", "com.sun.tools.javac.Main"]
        subprocess.run(compiler + ["-d", cls.temp.name, str(JAVA), str(harness)], check=True)
        cls.java = subprocess.Popen(["java", "-cp", cls.temp.name, "DirectoryQueryHarness"],
                                    stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)

    @classmethod
    def tearDownClass(cls):
        cls.java.stdin.close()
        cls.java.wait(timeout=10)
        cls.java.stdout.close()
        cls.temp.cleanup()

    def production(self, operation, order, *fields):
        def encoded(s):
            return base64.b64encode(str(s).encode()).decode()
        values = [operation, encoded(order)]
        if fields:
            values += [encoded(fields[0]), encoded(fields[1]), *map(str, fields[2:])]
        self.java.stdin.write("\t".join(values) + "\n")
        self.java.stdin.flush()
        return [base64.b64decode(v).decode() for v in self.java.stdout.readline().strip().split("\t")]

    def population(self):
        db = sqlite3.connect(":memory:")
        db.execute("CREATE TABLE objects(path TEXT PRIMARY KEY,name TEXT,folder INTEGER,size INTEGER,modified INTEGER)")
        rng = random.Random(8017)
        rows = [(f"/Real folder/{i:05d}", rng.choice(["same", "Same", "Zebra", "a%_", "001", "α"]),
                 int(i % 29 == 0), rng.choice([-1, 0, 7, 10000000000, None]), rng.choice([0, 17, 91, None]))
                for i in range(517)]
        rng.shuffle(rows)
        db.executemany("INSERT INTO objects VALUES(?,?,?,?,?)", rows)
        return db

    def test_all_orders_page_every_row_once_with_ties_unknowns_and_folders(self):
        for order in ["Folder order", "Name A–Z", "Name Z–A", "Newest first", "Oldest first", "Largest first", "Smallest first"]:
            with self.subTest(order=order), self.population() as db:
                clause = self.production("order", order)[0]
                expected = db.execute("SELECT * FROM objects ORDER BY " + clause).fetchall()
                actual = []
                while True:
                    where, args = "", []
                    if actual:
                        path, name, folder, size, modified = actual[-1]
                        where, *args = self.production("after", order, path, name, folder,
                                                      -1 if size is None else size, 0 if modified is None else modified)
                        where = " WHERE " + where
                    page = db.execute("SELECT * FROM objects" + where + " ORDER BY " + clause + " LIMIT 19", args).fetchall()
                    if not page:
                        break
                    actual += page
                    self.assertLessEqual(len(actual), len(expected))
                self.assertEqual(expected, actual)
                self.assertEqual(517, len({r[0] for r in actual}))

    def test_additive_migration_and_transactional_folder_invalidation(self):
        source=(JAVA.parent / "FgTeraboxSearchIndex.java").read_text()
        import re
        schema=re.search(r'db\.execSQL\("(CREATE TABLE objects [^";]+)"\)',source).group(1)
        with sqlite3.connect(":memory:") as db:
            db.execute(schema)
            insert="INSERT INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent) VALUES(?,?,?,?,?,?,?,?,?,?)"
            original=("owner",1,"/A/old","old","old","image",0,17,91,"/A")
            db.execute(insert,original)
            for sql in self.production("migration",""):
                db.execute(sql)
            self.assertEqual(original,db.execute("SELECT scope,generation,path,name,needle,kind,folder,size,modified,parent FROM objects").fetchone())
            def version(parent):
                row=db.execute("SELECT revision FROM directory_revisions WHERE scope='owner' AND generation=1 AND parent=?",(parent,)).fetchone()
                return row[0] if row else 0
            self.assertEqual(1,version("/A"))
            db.execute(insert,("other",1,"/A/x","x","x","image",0,19,92,"/A"))
            self.assertEqual(1,version("/A"))
            db.execute("UPDATE objects SET preview_missing=1 WHERE scope='owner'")
            self.assertEqual(1,version("/A"))
            db.commit()
            db.execute("UPDATE objects SET name='new' WHERE scope='owner'")
            self.assertEqual(2,version("/A"))
            db.rollback()
            self.assertEqual(1,version("/A"))
            db.execute("UPDATE objects SET path='/B/old',parent='/B' WHERE scope='owner'")
            self.assertEqual(2,version("/A"))
            self.assertEqual(1,version("/B"))
            db.execute("DELETE FROM objects WHERE scope='owner'")
            self.assertEqual(2,version("/B"))

    def test_filters_apply_before_pagination_and_zero_is_known(self):
        with self.population() as db:
            clause = self.production("order", "Smallest first")[0]
            rows = db.execute("SELECT * FROM objects WHERE instr(lower(name),lower(?))>0 AND (folder=1 OR size>=?) AND (folder=1 OR size<=?) ORDER BY " + clause,
                              ("same", 0, 0)).fetchall()
            self.assertTrue(rows)
            self.assertTrue(all(r[2] == 1 or r[3] == 0 for r in rows))
            self.assertTrue(all(r[1].lower() == "same" for r in rows))


if __name__ == "__main__":
    unittest.main()
