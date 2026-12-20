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
    /* PRODUCTION CATEGORY */
    static class Cursor implements AutoCloseable {
        boolean moveToNext(){return false;}
        public void close(){}
    }
    static class HomeMedia {HomeMedia(String scope,Cursor rows){}}
    static void printQuery(String sql,String[] params){
        System.out.println(enc(sql));
        for(String param:params)System.out.println(enc(param));
    }
    static class Catalogue {
        Cursor rawQuery(String sql,String[] params){printQuery(sql,params);return new Cursor();}
    }
    static void home(String scope,int generation,String kind,int count){
        Catalogue db=new Catalogue();
        List<HomeMedia> result=new ArrayList<>();
        /* PRODUCTION HOME QUERY */
    }
    static String homeDirectoryKind(String name){
        /* PRODUCTION HOME DIRECTORY KIND */
        return kind;
    }
    static String enc(String x){return Base64.getEncoder().encodeToString(x.getBytes(StandardCharsets.UTF_8));}
    public static void main(String[] args) {
        if(args[0].equals("mime")){
            for(int i=1;i<args.length;i++)System.out.println(typeFor(args[i]));
            return;
        }
        if(args[0].equals("home")){
            home(args[1],Integer.parseInt(args[2]),args[3],Integer.parseInt(args[4]));
            return;
        }
        if(args[0].equals("home-directory")){
            for(int i=1;i<args.length;i++)System.out.println(homeDirectoryKind(args[i]));
            return;
        }
        android.os.Build.VERSION.SDK_INT=Integer.parseInt(args[0]);
        String scope=args[1],category=args[2],text=args[3],filename=args[4],order=args[5];
        int gen=Integer.parseInt(args[6]),LIMIT=Integer.parseInt(args[7]),offset=Integer.parseInt(args[8]);
        Long minimum=args[9].isEmpty()?null:Long.valueOf(args[9]);
        Long maximum=args[10].isEmpty()?null:Long.valueOf(args[10]);
        boolean affected="affected".equals(category);
        /* PRODUCTION QUERY */
        printQuery(sql,params.toArray(new String[0]));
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
        category = index[index.index("    private static String category("):index.index("    private void cancelPendingQuery(")]
        home = index[index.index("    public static java.util.List<HomeMedia> cachedHomeMedia("):]
        home_query = home[home.index("            if(generation>0){"):home.index("        }catch(android.database.SQLException unavailable)")]
        folder = home[home.index("boolean firstVisit,java.util.Set<String> requestedShelves"):]
        classification_start = folder.index("                    String kind=")
        classification = folder[classification_start:folder.index("\n", classification_start)]
        harness.write_text(HARNESS.replace("/* PRODUCTION QUERY */", query).replace("/* PRODUCTION MIME */", mime)
                           .replace("/* PRODUCTION CATEGORY */", category).replace("/* PRODUCTION HOME QUERY */", home_query)
                           .replace("/* PRODUCTION HOME DIRECTORY KIND */", classification))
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
            CREATE INDEX objects_home_recency ON objects(scope,generation,kind,modified DESC,path);
            CREATE TABLE preview_marks(scope TEXT,path TEXT,marked INTEGER,PRIMARY KEY(scope,path));
        ''')

    def add(self, name, kind, object_id, *, folder=False, owner="selected", generation=8, size=48, modified=22):
        self.db.execute("INSERT INTO objects VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        (owner, generation, "/Shelf/"+name, name, name.lower(), kind, int(folder),
                         size, modified, "/Shelf", 2, 0, object_id, "a"*32))

    def query(self, *, category="nexus_video", filename="", minimum="", maximum="", offset=0, sdk=30):
        args = [str(sdk), "selected", category, "Archive", filename, "Name A–Z", "8", "2", str(offset), minimum, maximum]
        wire = subprocess.check_output(self.java + args, text=True).splitlines()
        sql, *params = [base64.b64decode(value).decode() for value in wire]
        return self.db.execute(sql, params).fetchall()

    def home(self, kind, count):
        wire = subprocess.check_output(self.java + ["home", "selected", "8", kind, str(count)], text=True).splitlines()
        sql, *params = [base64.b64decode(value).decode() for value in wire]
        return self.db.execute(sql, params).fetchall()

    def test_home_includes_same_account_saved_videos_before_shelf_limit(self):
        self.add("Normal.mp4", "video", 9007199254740992, modified=29)
        self.add("M4V.M4V", "file", 9007199254740993, modified=36)
        self.add("Mpeg.mpeg", "file", 9007199254740994, modified=30)
        self.add("Older.mpg", "file", 9007199254740995, modified=18)
        self.add("M4V.M4V", "file", 80, owner="other", modified=80)
        self.add("Mpeg.mpeg", "file", 81, generation=7, modified=81)
        self.add("Preview.m4v.jpeg", "image", 82, modified=82)
        self.add("Folder.mpg", "file", 83, folder=True, modified=83)
        self.add("No clock.m4v", "file", 84, modified=0)
        self.add("No object.m4v", "file", 0, modified=85)
        self.add("No data.m4v", "file", 86, size=0, modified=86)
        self.add("Stale video label.jpeg", "video", 87, modified=87)
        videos = self.home("video", 3)
        self.assertEqual([("M4V.M4V", 9007199254740993), ("Mpeg.mpeg", 9007199254740994),
                          ("Normal.mp4", 9007199254740992)], [(row[1], row[5]) for row in videos])
        self.assertTrue(all(row[2] == "video" and row[6] == "/Shelf" and row[7] == 2 and row[8] == "a"*32 for row in videos))
        self.assertEqual([82], [row[5] for row in self.home("image", 3)])
        self.assertEqual(["file", "video"], [row[0] for row in self.db.execute(
            "SELECT kind FROM objects WHERE scope='selected' AND generation=8 AND name IN ('M4V.M4V','Normal.mp4') ORDER BY name")])

    def test_cached_home_directory_fallback_uses_the_same_video_kind(self):
        kinds = subprocess.check_output(self.java + ["home-directory", "A.M4V", "A.mpg", "A.MPEG", "A.mp4", "A.m4v.jpeg", "A.wav"],
                                        text=True).splitlines()
        self.assertEqual(["video", "video", "video", "video", "image", "audio"], kinds)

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
