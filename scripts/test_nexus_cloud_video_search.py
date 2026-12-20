#!/usr/bin/env python3
"""Exercise the exact retained TeraBox query against isolated SQLite rows."""
import base64
import pathlib
import shutil
import sqlite3
import subprocess
import tempfile
import unittest
import unicodedata

CORE = pathlib.Path(__file__).resolve().parents[1] / "rounder/src/main/java/com/openlocal/office/core"
HARNESS = r'''
package com.openlocal.office.core;
import java.util.*;
import java.nio.charset.StandardCharsets;
public class CloudVideoSearchHarness {
    static class android {static class os {static class Build {static class VERSION {static int SDK_INT;}}}}
    /* PRODUCTION MIME */
    static String enc(String x){return Base64.getEncoder().encodeToString(x.getBytes(StandardCharsets.UTF_8));}
    public static void main(String[] args) {
        if(args[0].equals("mime")){
            for(int i=1;i<args.length;i++)System.out.println(typeFor(args[i]));
            return;
        }
        android.os.Build.VERSION.SDK_INT=Integer.parseInt(args[0]);
        String scope=args[1],category=args[2],text=args[3],filename=args[4],order=args[5];
        int gen=Integer.parseInt(args[6]),LIMIT=Integer.parseInt(args[7]),offset=Integer.parseInt(args[8]);
        Long minimum=args[9].isEmpty()?null:Long.valueOf(args[9]);
        Long maximum=args[10].isEmpty()?null:Long.valueOf(args[10]);
        boolean affected="affected".equals(category);
        /* PRODUCTION QUERY */
        System.out.println(enc(sql));
        for(String param:params)System.out.println(enc(param));
    }
}
'''


class CloudVideoSearchTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.work.cleanup)
        client = (CORE / "FgTeraboxClient.java").read_text()
        mime = client[client.index("    private static String typeFor("):client.index("    public static boolean image(")]
        index = (CORE / "FgTeraboxSearchIndex.java").read_text()
        method = index.index("    public synchronized void search(String text,String category,int offset,int request,String order")
        start = index.index("                    ArrayList<String> params=new ArrayList<>();", method)
        query = index[start:index.index("                    try(Cursor cursor=", start)]
        harness = pathlib.Path(cls.work.name) / "CloudVideoSearchHarness.java"
        harness.write_text(HARNESS.replace("/* PRODUCTION QUERY */", query).replace("/* PRODUCTION MIME */", mime))
        compiler = ["javac"] if shutil.which("javac") else ["java", "com.sun.tools.javac.Main"]
        production_sources = [CORE / "FgDirectoryOrder.java", CORE / "FgFilenameSearch.java"]
        # The same independent cases can run against the exact prior source.
        format_source = CORE / "FgTeraboxVideoFormats.java"
        if format_source.exists():
            production_sources.append(format_source)
        subprocess.run(compiler + ["-d", cls.work.name, *map(str, production_sources), str(harness)], check=True)
        cls.java = ["java", "-cp", cls.work.name, "com.openlocal.office.core.CloudVideoSearchHarness"]

    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.create_function("nexus_fold_name", 1, lambda s: unicodedata.normalize("NFKC", s).lower().replace("ς", "σ"))
        self.db.executescript('''
            CREATE TABLE objects(scope TEXT,generation INTEGER,path TEXT,name TEXT,needle TEXT,kind TEXT,
                folder INTEGER,size INTEGER,modified INTEGER,parent TEXT,listing_page INTEGER,
                preview_missing INTEGER,fs_id INTEGER,checksum TEXT,PRIMARY KEY(scope,generation,path));
            CREATE TABLE preview_marks(scope TEXT,path TEXT,marked INTEGER,PRIMARY KEY(scope,path));
        ''')

    def add(self, name, kind, object_id, *, folder=False, owner="selected", generation=8, size=48):
        self.db.execute("INSERT INTO objects VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        (owner, generation, "/Shelf/"+name, name, name.lower(), kind, int(folder),
                         size, 22, "/Shelf", 2, 0, object_id, "a"*32))

    def query(self, *, category="nexus_video", filename="", minimum="", maximum="", offset=0, sdk=30):
        args = [str(sdk), "selected", category, "Archive", filename, "Name A–Z", "8", "2", str(offset), minimum, maximum]
        wire = subprocess.check_output(self.java + args, text=True).splitlines()
        sql, *params = [base64.b64decode(value).decode() for value in wire]
        return self.db.execute(sql, params).fetchall()

    def test_existing_m4v_and_mpeg_survive_exact_selected_account_pagination(self):
        self.add("Archive 0 MP4.mp4", "video", 9007199254740992)
        self.add("Archive 1 M4V.M4V", "file", 9007199254740993)
        self.add("Archive 2 MPEG.mpeg", "file", 9007199254740994)
        self.add("Archive 3 MPG.mpg", "file", 9007199254740995)
        self.add("Archive 4 M4V.M4V.jpeg", "image", 41)
        self.add("Archive 1 M4V.M4V", "file", 42, owner="other")
        self.add("Archive 2 MPEG.mpeg", "file", 43, generation=7)
        self.add("Archive unrelated.mp3", "audio", 44)
        self.add("Archive 9", "folder", 45, folder=True)
        for sdk in [29, 30]:
            with self.subTest(sdk=sdk):
                rows = [picked for offset in range(0, 7, 2) for picked in self.query(offset=offset, sdk=sdk)[:2]]
                self.assertEqual([45, 9007199254740992, 9007199254740993, 9007199254740994, 9007199254740995],
                                 [row[10] for row in rows])
                self.assertTrue(all(row[6] == "/Shelf" and row[7] == 2 and row[11] == "a"*32 for row in rows))

    def test_literal_and_size_filter_apply_before_limit_and_preserve_matching_folder(self):
        self.add("Archive MPEG", "folder", 7, folder=True, size=-1)
        self.add("Archive MPEG 0.mpg", "file", 9, size=11)
        self.add("Archive MPEG 1.mpeg", "file", 10, size=12)
        self.add("Archive MPEG 2.m4v", "file", 11, size=13)
        self.add("Archive MPEG 3.RAR", "archive", 12, size=12)
        self.add("Archive video.mp4", "video", 13, size=12)
        self.assertEqual([7, 10], [row[10] for row in self.query(filename="mPeG", minimum="12", maximum="12")])

    def test_images_and_audio_remain_separate_and_browser_mime_is_unchanged(self):
        self.add("Archive.M4V", "file", 9)
        self.add("Archive.jpeg", "image", 10)
        self.add("Archive.wav", "audio", 11)
        self.assertEqual([10], [row[10] for row in self.query(category="nexus_image")])
        self.assertEqual([11], [row[10] for row in self.query(category="nexus_audio")])
        mimes = subprocess.check_output(self.java + ["mime", "A.M4V", "A.mpg", "A.MPEG", "A.MOV", "A.mkv",
                                                   "A.M4V.jpeg", "A.WAV", "A.mp4.zip"], text=True).splitlines()
        self.assertEqual(["video/mp4", "video/mpeg", "video/mpeg", "video/quicktime", "video/x-matroska",
                          "image/jpeg", "audio/wav", "application/zip"], mimes)


if __name__ == "__main__":
    unittest.main()
