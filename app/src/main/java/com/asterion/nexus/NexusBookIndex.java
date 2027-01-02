package com.asterion.nexus;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import com.openlocal.office.core.BookArchive;
import com.openlocal.office.core.PagedDocxPreview;
import org.jsoup.Jsoup;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Private, resumable source-text index. No content or query ever leaves the phone.
 * Source originals are immutable; EPUB/DOCX indexing never rewrites them.
 * PDF, CBZ and image OCR are NOT represented as indexed before an actual OCR model.
 */
public final class NexusBookIndex {
    static final int JOB_ID=28172;
    private static final long TURN_MS=45000L;
    private final long deadline;
    static final int PLAIN_PAGE=32768;
    private final Context app;
    public static final class Hit {
        public final String sha256,title,excerpt;
        public final int chapter;
        public final boolean boundary;
        public final long location;
        Hit(String sha,String title,String excerpt,int chapter){this(sha,title,excerpt,chapter,false,0);}
        Hit(String sha,String title,String excerpt,int chapter,boolean boundary,long location){
            sha256=sha;this.title=title;this.excerpt=excerpt;this.chapter=chapter;
            this.boundary=boundary;this.location=location;
        }
        public NexusRegistry.Item displayedItem(NexusRegistry registry){
            if(location<=0)return null;
            NexusRegistry.Item chosen=registry.findLocation(location,sha256);
            return chosen!=null && title.equals(chosen.displayName)?chosen:null;
        }
    }
    static void addScriptEvidence(SQLiteDatabase db){
        db.execSQL("ALTER TABLE chapters ADD COLUMN script_sample TEXT");
        // Old complete postings contain the complete unigram evidence.
        // Only truncated records need another pass over private text. Keep
        // every original, FTS body, search hit and owner decision in place.
        db.execSQL("UPDATE books SET translation_checked=0 WHERE translation_checked=1 AND "+
            "sha IN (SELECT sha FROM chapters WHERE cjk_full=0 AND cjk_ready=1)");
        db.execSQL("UPDATE chapters SET cjk_ready=0 WHERE cjk_full=0 AND cjk_ready=1");
    }
    static void addPlainOffset(SQLiteDatabase db){
        db.execSQL("ALTER TABLE books ADD COLUMN plain_bytes INTEGER");
        db.execSQL("ALTER TABLE books ADD COLUMN plain_units INTEGER");
        db.execSQL("ALTER TABLE books ADD COLUMN plain_stamp BLOB");
    }
    static final class DB extends SQLiteOpenHelper {
        DB(Context c){super(c,"nexus_book_index_v1.sqlite",null,19);setWriteAheadLoggingEnabled(true);}
        @Override public void onCreate(SQLiteDatabase db){
            db.execSQL("CREATE TABLE books(sha TEXT PRIMARY KEY,title TEXT NOT NULL,mime TEXT NOT NULL,chapter_count INTEGER NOT NULL DEFAULT 0,next_chapter INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'queued',error TEXT,updated INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE chapters(rowid INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL REFERENCES books(sha),chapter INTEGER NOT NULL,title TEXT NOT NULL,characters INTEGER NOT NULL,UNIQUE(sha,chapter))");
            db.execSQL("CREATE VIRTUAL TABLE book_text USING fts4(chapter_id,title,body,tokenize=unicode61)");
            db.execSQL("CREATE INDEX idx_books_pending ON books(state,updated)");
            db.execSQL("CREATE INDEX idx_chapter_book ON chapters(sha,chapter)");
            addV2(db);
            addV3(db);
            addV4(db);
            addV5(db);
            NexusPlainBoundary.install(db);
            addV7(db);
            addV8(db);
            addV9(db);
            addScriptEvidence(db);
            addPlainOffset(db);
            addEpubStreaming(db);
            NexusDocumentTextIndex.install(db);
            addWordProjection(db);
            NexusSpreadsheetTextIndex.install(db);
            addEpubReadingEvidence(db);
            addEpubMetadataEvidence(db);
        }
        private void addEpubReadingEvidence(SQLiteDatabase db){
            // Old body-only script samples never proved that accessibility
            // wording, a head title or an image caption attribute was English.
            // Retain every completed index and re-examine only missing literal
            // evidence, not search postings, source ratings or editions.
            db.execSQL("ALTER TABLE chapters ADD COLUMN reading_script_sample TEXT");
            db.execSQL("ALTER TABLE books ADD COLUMN reading_script_retry INTEGER NOT NULL DEFAULT 0");
            db.execSQL("CREATE INDEX idx_epub_missing_reading_sample ON chapters(sha,chapter) WHERE reading_script_sample IS NULL");
            db.execSQL("CREATE INDEX idx_epub_reading_wake ON books(reading_script_retry,updated) WHERE mime='application/epub+zip' AND translation_checked=0");
            db.execSQL("UPDATE books SET translation_checked=0 WHERE mime='application/epub+zip' AND state IN ('complete','partial')");
        }
        private void addEpubMetadataEvidence(SQLiteDatabase db){
            db.execSQL("ALTER TABLE books ADD COLUMN reading_metadata_sample TEXT");
            db.execSQL("UPDATE books SET translation_checked=0 WHERE mime='application/epub+zip' AND state IN ('complete','partial')");
        }
        private void addWordProjection(SQLiteDatabase db){
            db.execSQL("CREATE TABLE word_index_projection(sha TEXT PRIMARY KEY,location INTEGER NOT NULL,bytes INTEGER NOT NULL,mime TEXT NOT NULL,kind TEXT NOT NULL,account TEXT NOT NULL,blocks INTEGER NOT NULL,first_page INTEGER NOT NULL,page_count INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE word_index_pages(sha TEXT NOT NULL,page INTEGER NOT NULL,pieces INTEGER NOT NULL,characters INTEGER NOT NULL,bytes INTEGER NOT NULL,body_sha256 TEXT NOT NULL,PRIMARY KEY(sha,page))");
            db.execSQL("CREATE TABLE word_index_text(sha TEXT NOT NULL,page INTEGER NOT NULL,ordinal INTEGER NOT NULL,body TEXT NOT NULL,PRIMARY KEY(sha,page,ordinal))");
            db.execSQL("CREATE TRIGGER word_index_removed AFTER DELETE ON books BEGIN DELETE FROM word_index_projection WHERE sha=old.sha; DELETE FROM word_index_pages WHERE sha=old.sha; DELETE FROM word_index_text WHERE sha=old.sha; END");
            db.execSQL("CREATE TRIGGER word_index_failed AFTER UPDATE OF state ON books WHEN new.state IN ('failed','unsupported') BEGIN DELETE FROM word_index_projection WHERE sha=new.sha; DELETE FROM word_index_pages WHERE sha=new.sha; DELETE FROM word_index_text WHERE sha=new.sha; END");
        }
        private void addEpubStreaming(SQLiteDatabase db){
            db.execSQL("CREATE TABLE epub_index_parts(sha TEXT NOT NULL,chapter INTEGER NOT NULL,ordinal INTEGER NOT NULL,body TEXT NOT NULL,PRIMARY KEY(sha,chapter,ordinal))");
            db.execSQL("CREATE TRIGGER epub_index_parts_removed AFTER DELETE ON books BEGIN DELETE FROM epub_index_parts WHERE sha=old.sha; END");
            db.execSQL("CREATE TRIGGER epub_index_parts_failed AFTER UPDATE OF state ON books WHEN new.state IN ('failed','unsupported') BEGIN DELETE FROM epub_index_parts WHERE sha=new.sha; END");
        }
        private void addV9(SQLiteDatabase db){
            // Old jobs have no selected-row evidence. Do not invent it by
            // filling in the first alias during migration.
            db.execSQL("ALTER TABLE books ADD COLUMN source_location INTEGER CHECK(source_location>0)");
        }
        private void addV8(SQLiteDatabase db){
            // NULL: no owner-language receipt (including historical OCR).
            // Keep the indexed words, never relabel observations retroactively.
            db.execSQL("ALTER TABLE chapters ADD COLUMN ocr_language TEXT");
        }
        private void addV7(SQLiteDatabase db){
            // NULL is an older index whose display label has no origin
            // marker. Its body and non-ambiguous titles remain available.
            db.execSQL("ALTER TABLE chapters ADD COLUMN declared_title INTEGER");
        }
        private void addV5(SQLiteDatabase db){
            db.execSQL("CREATE TABLE book_search_revision(id INTEGER PRIMARY KEY CHECK(id=1),epoch TEXT NOT NULL,revision INTEGER NOT NULL)");
            db.execSQL("INSERT INTO book_search_revision VALUES(1,lower(hex(randomblob(16))),0)");
            for(String table:new String[]{"books","chapters"})for(String event:new String[]{"INSERT","UPDATE","DELETE"})
                db.execSQL("CREATE TRIGGER book_search_"+table+"_"+event+" AFTER "+event+" ON "+table+
                    " BEGIN UPDATE book_search_revision SET revision=revision+1 WHERE id=1; END");
        }
        private void addV4(SQLiteDatabase db){
            db.execSQL("ALTER TABLE books ADD COLUMN declared_languages TEXT");
        }
        private void addV2(SQLiteDatabase db){
            db.execSQL("ALTER TABLE chapters ADD COLUMN source_method TEXT NOT NULL DEFAULT 'legacy_text'");
            db.execSQL("ALTER TABLE chapters ADD COLUMN model_id TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE chapters ADD COLUMN model_version TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE chapters ADD COLUMN coverage TEXT NOT NULL DEFAULT 'legacy_unverified'");
            db.execSQL("ALTER TABLE chapters ADD COLUMN cjk_ready INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE chapters ADD COLUMN cjk_full INTEGER NOT NULL DEFAULT 0");
            db.execSQL("CREATE VIRTUAL TABLE book_cjk USING fts4(terms,tokenize=unicode61)");
            db.execSQL("CREATE INDEX idx_chapters_cjk ON chapters(cjk_ready,rowid)");
        }
        private void addV3(SQLiteDatabase db){
            db.execSQL("ALTER TABLE books ADD COLUMN translation_checked INTEGER NOT NULL DEFAULT 0");
            db.execSQL("CREATE INDEX idx_translation_seed ON books(translation_checked,state)");
        }
        @Override public void onUpgrade(SQLiteDatabase db,int before,int after){
            if(before==1&&after>=2){
                addV2(db);
                // Old partial/unsupported PDF rows must be revisited for OCR.
                // Keep all searchable text and original identities.
                db.execSQL("UPDATE books SET state='queued',next_chapter=0 WHERE mime='application/pdf' AND state IN ('partial','unsupported')");
                before=2;
            }
            if(before==2&&after>=3){addV3(db);before=3;}
            if(before==3&&after>=4){addV4(db);before=4;}
            if(before==4&&after>=5){addV5(db);before=5;}
            if(before==5&&after>=6){NexusPlainBoundary.install(db);before=6;}
            if(before==6&&after>=7){addV7(db);before=7;}
            if(before==7&&after>=8){addV8(db);before=8;}
            if(before==8&&after>=9){addV9(db);before=9;}
            if(before==9&&after>=10){addScriptEvidence(db);before=10;}
            if(before==10&&after>=11){addPlainOffset(db);before=11;}
            if(before==11&&after>=12){addEpubStreaming(db);before=12;}
            if(before==12&&after>=13){NexusDocumentTextIndex.install(db);before=13;}
            if(before==13&&after>=14){
                addWordProjection(db);
                // Older ordinary page readers stopped at demo-sized text,
                // Word package and archive limits. They retained only the
                // exception class, not its detailed reason. Give the exact
                // improved formats one source-bound retry, preserving every
                // completed chapter and the durable continuation cursor.
                // Never revive deliberate pauses or known identity failures.
                db.execSQL("UPDATE books SET state='queued',error='Updated index reader; retrying retained original',updated=? "+
                    "WHERE state='failed' AND error IN ('IOException','IllegalArgumentException','Not enough working memory for this document. Saved sections were kept.') "+
                    "AND lower(mime) IN ('application/epub+zip','application/pdf','application/vnd.openxmlformats-officedocument.wordprocessingml.document','application/zip','application/vnd.comicbook+zip','application/x-cbz')",
                    new Object[]{System.currentTimeMillis()});
                before=14;
            }
            if(before==14&&after>=15){
                boolean hash=false;try(Cursor columns=db.rawQuery("PRAGMA table_info(word_index_pages)",null)){
                    while(columns.moveToNext())if("body_sha256".equals(columns.getString(1)))hash=true;
                }
                if(!hash)db.execSQL("ALTER TABLE word_index_pages ADD COLUMN body_sha256 TEXT");
                before=15;
            }
            if(before==15&&after>=16){NexusSpreadsheetTextIndex.install(db);before=16;}
            if(before==16&&after>=17){
                // One-time reconsideration of exact standalone book files.
                // The normal bounded seed cursor checks physical book
                // identity; generic indexed documents are not translated.
                db.execSQL("UPDATE books SET translation_checked=0 WHERE state IN ('complete','partial') AND mime IN ('text/plain','application/vnd.openxmlformats-officedocument.wordprocessingml.document')");
                before=17;
            }
            if(before==17&&after>=18){addEpubReadingEvidence(db);before=18;}
            if(before==18&&after>=19){addEpubMetadataEvidence(db);before=19;}
            if(before==after)return;
            throw new IllegalStateException("No destructive book-index migration");
        }
    }
    public NexusBookIndex(Context context){this(context,Long.MAX_VALUE);}
    NexusBookIndex(Context context,long until){
        app=context.getApplicationContext();
        deadline=until;
    }
    // Coverage and search use a separate read-only connection. Never
    // attach a second database to the index writer or its WAL session.
    SQLiteDatabase coverageReader(){
        String path;
        try(DB helper=new DB(app)){path=helper.getReadableDatabase().getPath();}
        SQLiteDatabase db=SQLiteDatabase.openDatabase(path,null,SQLiteDatabase.OPEN_READONLY);
        try{
            db.setCustomScalarFunction("nexus_fold_name",com.openlocal.office.core.FgFilenameSearch::fold);
            db.execSQL("ATTACH DATABASE ? AS registry",new Object[]{new NexusRegistry(app).searchDatabase().toURI().toASCIIString()+"?mode=ro"});
            return db;
        }catch(RuntimeException failure){db.close();throw failure;}
    }
    public static boolean supported(String mime){
        return "application/pdf".equalsIgnoreCase(mime) || "text/plain".equalsIgnoreCase(mime) || "application/epub+zip".equalsIgnoreCase(mime) ||
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document".equalsIgnoreCase(mime)||comic(mime)||NexusRarBook.supported(mime);
    }
    /** Private FTS support is wider than translation/book workflows. Never
     * make ordinary documents eligible for automatic book translation. */
    public static boolean privateTextSupported(String mime,String name){
        return supported(mime)||NexusDocumentTextIndex.profile(mime,name)!=null;
    }
    private static boolean privateTextSupported(NexusRegistry.Item item){
        return item!=null&&privateTextSupported(item.mime,item.displayName);
    }
    private static boolean comic(String mime){
        return "application/vnd.comicbook+zip".equalsIgnoreCase(mime)||"application/x-cbz".equalsIgnoreCase(mime)||"application/zip".equalsIgnoreCase(mime)||"application/x-zip-compressed".equalsIgnoreCase(mime);
    }
    private boolean seedExisting(){
        android.content.SharedPreferences prefs=app.getSharedPreferences("nexus_book_seed_v4",0);
        NexusRegistry.BookSeedPage page=new NexusRegistry(app).bookCandidatesAfter(prefs.getLong("cursor",0),100);
        for(NexusRegistry.Item item:page.items)enqueueRecord(item);
        if(!prefs.edit().putLong("cursor",page.cursor).commit())throw new IllegalStateException("Book seed cursor not saved");
        boolean zip=seedZipBooks(),documents=seedDocuments(),grids=seedGridDocuments(),legacyGrid=seedLegacyGridDocuments(),fiction=seedFictionBooks(),mobi=seedMobi();
        return page.more||zip||documents||grids||legacyGrid||fiction||mobi;
    }
    private boolean seedZipBooks(){
        android.content.SharedPreferences prefs=app.getSharedPreferences("nexus_book_zip_seed_v1",0);
        NexusRegistry.BookSeedPage page=new NexusRegistry(app).zipBookCandidatesAfter(prefs.getLong("cursor",0),100);
        for(NexusRegistry.Item item:page.items)if(automaticBook(item))enqueueRecord(item);
        if(!prefs.edit().putLong("cursor",page.cursor).commit())throw new IllegalStateException("ZIP seed cursor not saved");
        return page.more;
    }
    private boolean seedDocuments(){
        android.content.SharedPreferences prefs=app.getSharedPreferences("nexus_document_text_seed_v1",0);
        NexusRegistry.BookSeedPage page=new NexusRegistry(app).documentTextCandidatesAfter(prefs.getLong("cursor",0),100);
        for(NexusRegistry.Item item:page.items)if(NexusDocumentTextIndex.profile(item.mime,item.displayName)!=null)enqueueRecord(item);
        if(!prefs.edit().putLong("cursor",page.cursor).commit())throw new IllegalStateException("Document text seed cursor not saved");
        return page.more;
    }
    private boolean seedGridDocuments(){
        android.content.SharedPreferences prefs=app.getSharedPreferences("nexus_grid_text_seed_v1",0);
        NexusRegistry.BookSeedPage page=new NexusRegistry(app).gridTextCandidatesAfter(prefs.getLong("cursor",0),100);
        for(NexusRegistry.Item item:page.items)
            if(NexusSpreadsheetTextIndex.grid(NexusDocumentTextIndex.profile(item.mime,item.displayName)))enqueueRecord(item);
        if(!prefs.edit().putLong("cursor",page.cursor).commit())throw new IllegalStateException("Spreadsheet text seed cursor not saved");
        return page.more;
    }
    /** Historic BIFF plaintext associations are replaced only for actual
     * legacy worksheet locations, not by resetting the book/index frontier. */
    private boolean seedLegacyGridDocuments(){
        android.content.SharedPreferences prefs=app.getSharedPreferences("nexus_legacy_grid_text_seed_v1",0);
        NexusRegistry.BookSeedPage page=new NexusRegistry(app).legacyGridTextCandidatesAfter(prefs.getLong("cursor",0),100);
        for(NexusRegistry.Item item:page.items)
            if(NexusSpreadsheetTextIndex.XLS.equals(NexusDocumentTextIndex.profile(item.mime,item.displayName)))enqueueRecord(item);
        if(!prefs.edit().putLong("cursor",page.cursor).commit())throw new IllegalStateException("Legacy worksheet index seed cursor not saved");
        return page.more;
    }
    private boolean seedFictionBooks(){
        android.content.SharedPreferences prefs=app.getSharedPreferences("nexus_fb2_text_seed_v1",0);
        NexusRegistry.BookSeedPage page=new NexusRegistry(app).fictionBookCandidatesAfter(prefs.getLong("cursor",0),100);
        for(NexusRegistry.Item item:page.items)
            if((NexusDocumentTextIndex.METHOD+":fb2").equals(NexusDocumentTextIndex.profile(item.mime,item.displayName)))enqueueRecord(item);
        if(!prefs.edit().putLong("cursor",page.cursor).commit())throw new IllegalStateException("FictionBook seed cursor not saved");
        return page.more;
    }
    private boolean seedMobi(){
        android.content.SharedPreferences prefs=app.getSharedPreferences("nexus_mobi_text_seed_v1",0);
        NexusRegistry.BookSeedPage page=new NexusRegistry(app).mobiCandidatesAfter(prefs.getLong("cursor",0),100);
        for(NexusRegistry.Item item:page.items)
            if((NexusDocumentTextIndex.METHOD+":mobi").equals(NexusDocumentTextIndex.profile(item.mime,item.displayName)))enqueueRecord(item);
        if(!prefs.edit().putLong("cursor",page.cursor).commit())throw new IllegalStateException("Mobipocket seed cursor not saved");
        return page.more;
    }
    private boolean automaticBook(NexusRegistry.Item item){
        if(!privateTextSupported(item))return false;
        if(NexusDocumentTextIndex.profile(item.mime,item.displayName)!=null)return true;
        if(!"application/zip".equalsIgnoreCase(item.mime)&&!"application/x-zip-compressed".equalsIgnoreCase(item.mime))return true;
        if(java.util.Set.of("downloader/comics","downloader/comic-selection","nexus-comic","nexus-book-assembly")
                .contains(item.sourceKind))return true;
        return NexusCloudRetention.registeredBookArchive(app,item);
    }
    public void enqueueAutomatic(NexusRegistry.Item item){
        if(automaticBook(item))enqueue(item);
    }
    /** Job creation does not read media or block the initiating acquisition. */
    public void enqueue(NexusRegistry.Item item){
        if(!privateTextSupported(item))return;
        enqueueRecord(item);schedule();
    }
    private void enqueueRecord(NexusRegistry.Item item){
        if(!privateTextSupported(item))return;
        DB helper=new DB(app);
        try{
            ContentValues row=new ContentValues();
            row.put("sha",item.sha256);row.put("title",item.displayName);
            row.put("source_location",item.locationId);
            row.put("mime",item.mime);row.put("updated",System.currentTimeMillis());
            String profile=NexusDocumentTextIndex.profile(item.mime,item.displayName);
            if(profile!=null&&!NexusTranslationReadingReadiness.standaloneBook(app,item))row.put("translation_checked",1);
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                db.insertWithOnConflict("books",null,row,SQLiteDatabase.CONFLICT_IGNORE);
                if(profile!=null){
                    boolean bound=NexusDocumentTextIndex.ensure(db,item,profile,false);
                    if(!bound&&(NexusSpreadsheetTextIndex.grid(profile)||(NexusDocumentTextIndex.METHOD+":fb2").equals(profile)||(NexusDocumentTextIndex.METHOD+":mobi").equals(profile))){
                        String previous=null;
                        try(Cursor legacy=db.rawQuery("SELECT title FROM books WHERE sha=? AND source_location IS NULL",new String[]{item.sha256})){
                            if(legacy.moveToFirst())previous=legacy.getString(0);
                        }
                        if(previous!=null){
                            NexusRegistry.Item exact=sourceFor(new NexusRegistry(app),item.sha256,0L,previous);
                            if(exact!=null&&exact.locationId==item.locationId)NexusDocumentTextIndex.ensure(db,item,profile,true);
                        }
                    }
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            boolean needsCertifiedUpgrade=false;
            if(comic(item.mime))try(Cursor check=db.rawQuery("SELECT 1 FROM books WHERE sha=? AND source_location=? "+
                "AND (state='blocked_ocr' OR state IN ('complete','partial') AND EXISTS(SELECT 1 FROM chapters WHERE chapters.sha=books.sha AND coverage<>'certified_rendered_text'))",
                new String[]{item.sha256,Long.toString(item.locationId)})){
                needsCertifiedUpgrade=check.moveToFirst();
            }
            if(needsCertifiedUpgrade&&NexusCertifiedComicText.current(app,item,0)!=null){
                // If this exact physical edition was previously indexed
                // only through generic OCR, upgrade its own page projection
                // once. Preserve all unrelated books and source identities.
                db.execSQL("UPDATE books SET state='queued',next_chapter=0,translation_checked=1,error=NULL,updated=? "+
                    "WHERE sha=? AND source_location=? AND (state='blocked_ocr' OR state IN ('complete','partial') AND "+
                    "EXISTS(SELECT 1 FROM chapters WHERE chapters.sha=books.sha AND coverage<>'certified_rendered_text'))",
                    new Object[]{System.currentTimeMillis(),item.sha256,item.locationId});
            }
            if("application/pdf".equalsIgnoreCase(item.mime)){
                // Upgrade the exact selected PDF's old native-first index
                // one page at a time. Old searchable rows survive until a
                // new source observation replaces each; no other copy or
                // unrelated source is reset by this migration.
                db.execSQL(NexusPdfIndexPolicy.UPGRADE,new Object[]{System.currentTimeMillis(),item.sha256,item.locationId});
            }
            // Recover only historical MIME rejection for the exact copy.
            // An archive already inspected and found to contain no pages
            // keeps its unsupported result instead of looping on every open.
            if("application/zip".equalsIgnoreCase(item.mime)){
                db.execSQL("UPDATE books SET mime=?,state='queued',error=NULL,updated=? "+
                    "WHERE sha=? AND source_location=? AND state='unsupported' AND mime='application/octet-stream'",
                    new Object[]{item.mime,System.currentTimeMillis(),item.sha256,item.locationId});
            }
        }finally{helper.close();}
    }
    public void schedule(){NexusBookWake.INDEX.request(app);}
    public void retryUnavailableCloudSources(){
        DB helper=new DB(app);
        int changed;
        try{
            ContentValues values=new ContentValues();
            values.put("state","queued");values.putNull("error");
            changed=helper.getWritableDatabase().update("books",values,
                "state='waiting_remote' AND updated<=?",
                new String[]{Long.toString(System.currentTimeMillis()-120000L)});
        }finally{helper.close();}
        // The ordinary cloud wake also checks newly indexed existing books.
        // This is a local metadata frontier, never a remote full reindex.
        schedule();
    }
    static final class Pending {
        final String sha,mime,title;final int next,total;final long location;
        Pending(String sha,String mime,String title,int next,long location,int total){
            this.sha=sha;this.mime=mime;this.title=title;this.next=next;this.location=location;this.total=total;
        }
        // Page-count limits belong to the selected format's actual reader.
        // No Reader-supported count is a reason to allocate all page bodies.
        void requireExtent(int count)throws IOException{
            if(count<1||next<0||next>count||total<0||next>0&&total!=count)
                throw new IOException("Indexed sections no longer match this document");
        }
    }
    Pending nextPending(){
        DB helper=new DB(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT sha,mime,title,next_chapter,source_location,chapter_count FROM books WHERE state IN ('queued','running') ORDER BY updated ASC LIMIT 1",null)){
            return c.moveToFirst()?new Pending(c.getString(0),c.getString(1),c.getString(2),c.getInt(3),c.getLong(4),c.getInt(5)):null;
        }finally{helper.close();}
    }
    /** Legacy jobs have no selected location. Use the same evidence as
     * opening a search match; a coincident hash is not a request to read
     * another account's copy or launch translation from it. */
    static long legacySource(SQLiteDatabase db,String sha,String title){
        try(Cursor c=db.rawQuery("SELECT CASE WHEN COUNT(*)=1 THEN MIN(id) "+
            "WHEN SUM(display_name=?)=1 THEN MIN(CASE WHEN display_name=? THEN id END) END "+
            "FROM locations WHERE sha256=?",new String[]{title,title,sha})){
            return c.moveToFirst()&&!c.isNull(0)?c.getLong(0):0L;
        }
    }
    private static NexusRegistry.Item sourceFor(NexusRegistry registry,String sha,long location,String title){
        if(location==0)try(SQLiteOpenHelper helper=registry.retainedResultIndex()){
            location=legacySource(helper.getReadableDatabase(),sha,title);
        }
        return location>0?registry.findLocation(location,sha):null;
    }
    public boolean indexNext(AtomicBoolean stop){
        if(interrupted(stop))return true;
        boolean seedMore=NexusExistingGalleryBooks.advance(app,stop);
        seedMore|=seedExisting();
        DB edgeDb=new DB(app);
        try{seedMore|=NexusPlainBoundary.backfill(edgeDb.getWritableDatabase(),stop);}
        finally{edgeDb.close();}
        if(interrupted(stop))return true;
        boolean cjkMore=backfillCjk(stop);
        if(interrupted(stop))return true;
        boolean readingMore=backfillEpubReadingEvidence(stop);
        if(interrupted(stop))return true;
        boolean translationMore=seedTranslations(stop);
        if(interrupted(stop))return true;
        Pending pending=nextPending();
        if(pending==null)return seedMore||cjkMore||readingMore||translationMore;
        NexusRegistry registry=new NexusRegistry(app);
        NexusRegistry.Item source=sourceFor(registry,pending.sha,pending.location,pending.title);
        if(source==null){mark(pending.sha,"failed","Original registry item is unavailable",-1,-1);return seedMore||cjkMore||readingMore||translationMore||hasQueued();}
        if(!privateTextSupported(source)){
            mark(pending.sha,"unsupported","No verified text reader",-1,-1);
            return seedMore||cjkMore||readingMore||translationMore||hasQueued();
        }
        mark(pending.sha,"running","",pending.next,-1);
        try{
            String projection=NexusDocumentTextIndex.profile(source.mime,source.displayName);
            if(projection==null&&(pending.next==0||"cloud-verified".equals(source.sourceKind)||!registry.localPresent(source)))
                NexusCloudRetention.requireProcessingSource(app,source);
            if(projection!=null)indexDocument(pending,source,projection,stop);
            else if(source.mime.equalsIgnoreCase("application/epub+zip"))indexEpub(pending,source,stop);
            else if("text/plain".equalsIgnoreCase(source.mime))indexPlainText(pending,source,stop);
            else if("application/pdf".equalsIgnoreCase(source.mime))indexPdf(pending,source,stop);
            else if(NexusRarBook.supported(source.mime))indexRar(pending,source,stop);
            else if(comic(source.mime))indexComic(pending,source,stop);
            else indexDocx(pending,source,stop);
        }catch(Exception|OutOfMemoryError error){
            if(stop.get()||Thread.currentThread().isInterrupted()){
                mark(pending.sha,"queued","Interrupted safely; will resume",-1,-1);
            }else if(error instanceof NexusCloudRetention.SourceUnavailable||
                    (("cloud-verified".equals(source.sourceKind)||!registry.localPresent(source))&&
                        (error instanceof com.openlocal.office.core.FgProviderRateGate.RateLimitedException||
                            com.openlocal.office.core.FgCloudTransportFault.interrupted(error)))){
                mark(pending.sha,"waiting_remote","Waiting for the verified TeraBox original",-1,-1);
            }else if(error instanceof NexusMobiText.Unsupported unavailable){
                mark(pending.sha,"unsupported",unavailable.getMessage(),-1,-1);
            }else if(error instanceof NexusBookOcr.EngineUnavailable){
                mark(pending.sha,"blocked_ocr","Compatible native OCR model unavailable",-1,-1);
            }else if(error instanceof NexusPlainCursor.Mismatch){
                mark(pending.sha,"failed","The text index no longer matches the original. Verify the file and retry from the beginning.",0,0);
            }else if(error instanceof EOFException&&"text/plain".equalsIgnoreCase(source.mime)){
                mark(pending.sha,"failed","The text stream ended early. Restore the original and retry from the last saved section.",-1,-1);
            }else if(error instanceof NexusPhoneBudget.NotReady pressure){
                String reason=switch(pressure.getReason()){
                    case HEAT -> "Phone too warm for OCR";
                    case MEMORY -> "Not enough free memory for OCR";
                    case POWER -> "Waiting for more battery charge";
                };
                mark(pending.sha,"queued",reason+". Saved sections kept; retrying automatically.",-1,-1);
                // Keep the existing JobScheduler backoff. Do not immediately
                // reopen the same source or spin through the other books.
                throw pressure;
            }else if(error instanceof OutOfMemoryError){
                mark(pending.sha,"failed","Not enough working memory for this document. Saved sections were kept.",-1,-1);
            }else if(error instanceof TextIndexStorage||error instanceof NexusBookOcr.StorageUnavailable||
                    error instanceof android.database.sqlite.SQLiteFullException){
                mark(pending.sha,"failed","Free phone storage and retry indexing. Saved sections were kept.",-1,-1);
            }else{
                mark(pending.sha,"failed",error.getClass().getSimpleName(),-1,-1);
            }
        }
        return seedMore||cjkMore||readingMore||translationMore||seedTranslations(stop)||hasQueued();
    }
    private static boolean interrupted(AtomicBoolean stop){
        return stop.get()||Thread.currentThread().isInterrupted();
    }
    /** Keep an opened archive for adjacent pages while another page of
     * comparable cost would fit. No resumable state lives in this clock. */
    static final class Turn {
        private final long until;
        private long previous=-1L,slowest;
        Turn(long now,long deadline){until=Math.min(deadline,now+TURN_MS);}
        boolean admits(long now){
            if(now>=until||now<previous)return false;
            if(previous>=0)slowest=Math.max(slowest,now-previous);
            previous=now;
            return slowest<until-now;
        }
    }
    private Turn turn(){return new Turn(android.os.SystemClock.elapsedRealtime(),deadline);}
    private boolean yieldPage(Turn turn,Pending p,int page,int count,AtomicBoolean stop){
        if(!interrupted(stop)&&turn.admits(android.os.SystemClock.elapsedRealtime()))return false;
        mark(p.sha,"queued","",page,count);
        return true;
    }
    private void indexDocument(Pending p,NexusRegistry.Item item,String profile,AtomicBoolean stop)throws Exception{
        NexusDocumentTextIndex.Work work=NexusDocumentTextIndex.prepare(app,item,profile,stop);
        NexusDocumentTextIndex.Binding binding=work.binding();int count=binding.total();
        if(count<1||work.next()<0||work.next()>count)throw new IOException("Invalid projected document extent");
        Turn turn=turn();
        if(NexusSpreadsheetTextIndex.grid(profile)){
            // Ordinary spreadsheets can contain millions of small cells.
            // Commit a bounded multi-field transaction rather than opening
            // and syncing the private index once per cell. The exact cursor
            // and each body's evidence still commit with every batch.
            int page=work.next();
            try(DB helper=new DB(app)){
                SQLiteDatabase db=helper.getWritableDatabase();
                while(page<count){
                    if(yieldPage(turn,p,page,count,stop))return;
                    int next=page;boolean deferred=false;
                    db.beginTransactionNonExclusive();
                    try{
                        int end=(int)Math.min((long)count,(long)page+64L);
                        for(;next<end;next++){
                            if(interrupted(stop))throw new InterruptedIOException("Spreadsheet indexing cancelled");
                            if(next>page&&!turn.admits(android.os.SystemClock.elapsedRealtime())){deferred=true;break;}
                            String body=NexusDocumentTextIndex.page(db,p.sha,binding,next);
                            recordInto(db,p.sha,next,"Text section "+(next+1),body,count,NexusDocumentTextIndex.METHOD,"","",
                                body.isBlank()?"empty":"native_text",false,null,null,binding);
                        }
                        db.setTransactionSuccessful();
                    }finally{db.endTransaction();}
                    page=next;
                    if(deferred){mark(p.sha,"queued","",page,count);return;}
                }
            }
            finishCoverage(item,count,stop);return;
        }
        for(int page=work.next();page<count;page++){
            if(yieldPage(turn,p,page,count,stop))return;
            String body;
            try(DB helper=new DB(app)){body=NexusDocumentTextIndex.page(helper.getReadableDatabase(),p.sha,binding,page);}
            if(interrupted(stop))throw new InterruptedIOException("Private document indexing cancelled");
            record(p.sha,page,"Text section "+(page+1),body,count,NexusDocumentTextIndex.METHOD,"","",
                body.isBlank()?"empty":"native_text",false,null,null,binding);
        }
        finishCoverage(item,count,stop);
    }
    private void indexEpub(Pending p,NexusRegistry.Item item,AtomicBoolean stop)throws Exception {
        Uri uri=NexusLibraryProvider.uriForItem(app,item);
        try(BookArchive archive=new BookArchive(app,uri,true,null,
                ()->NexusCloudRetention.openProcessingDescriptor(app,item))){
            int count=archive.chapterCount();
            p.requireExtent(count);
            // This metadata was read as part of the actual package opening.
            // Retain it once, without re-reading/indexing the chapters.
            DB helper=new DB(app);
            try{
                JSONArray languages=archive.metadata().optJSONArray("declaredLanguages");
                helper.getWritableDatabase().execSQL("UPDATE books SET declared_languages=? WHERE sha=?",
                    new Object[]{languages==null?"[]":languages.toString(),p.sha});
                // The spine can be fully English while the exact owned
                // publication description and navigation still contain
                // readable untranslated words. It is not safe to infer
                // that those separate package files are English.
                try{ensureEpubMetadataEvidence(helper.getWritableDatabase(),archive,p.sha,item,stop);}
                catch(Exception unavailable){if(interrupted(stop))throw unavailable;}
            }finally{helper.close();}
            if(p.next>0)restoreDeclaredTitles(p.sha,archive,stop);
            Turn turn=turn();
            for(int i=p.next;i<count;i++){
                if(yieldPage(turn,p,i,count,stop))return;
                if(archive.chapterBytes(i)>2L*1024*1024){
                    streamEpubChapter(p,item,archive,i,count,stop);
                }else{
                    JSONObject chapter=archive.chapter(i);
                    String title=chapter.optString("title","Chapter "+(i+1));
                    String html=chapter.optString("html","");
                    String plain=Jsoup.parse(html).body().text();
                    recordEpub(p.sha,i,title,plain,count,archive.chapterHasDeclaredTitle(i),
                        NexusEpubReadingScripts.dom(html,stop));
                }
            }
            finishCoverage(item,count,stop);
        }
    }

    /** Stream the exact oversized XHTML source into ordered private
     * staging fragments. The existing FTS chapter identity remains the
     * authoritative Reader/search anchor; assemble the full native SQLite
     * index without Java chapter-body or cursor-window materialization.
     * Interrupted fragments are not falsely published as a completed chapter. */
    private void streamEpubChapter(Pending p,NexusRegistry.Item item,BookArchive archive,int chapter,int total,AtomicBoolean stop)throws Exception{
        String title=archive.chapterTitle(chapter);
        boolean declared=archive.chapterHasDeclaredTitle(chapter);
        String indexedTitle=declared?title:"";
        NexusCjkTerms.Builder terms=new NexusCjkTerms.Builder();
        terms.append(indexedTitle);terms.append("\n");
        try(DB helper=new DB(app);InputStream source=archive.chapterStream(chapter)){
            SQLiteDatabase db=helper.getWritableDatabase();
            String number=Integer.toString(chapter);
            final int[] ordinal={0},characters={0};
            final long[] bytes={0L};
            StringBuilder buffer=new StringBuilder(65536);
            // Real token boundaries and complete body text, preserving
            // separators at block boundaries across processing fragments.
            class Text {
                boolean separated=false,content=false;
                void separator(){if(content)separated=true;}
                void emit(int point)throws IOException{
                    if(Character.isWhitespace(point)||Character.isSpaceChar(point)){separator();return;}
                    if(separated&&content){buffer.append(' ');separated=false;}
                    buffer.appendCodePoint(point);content=true;
                    if(buffer.length()>=65536)flush();
                }
                void flush()throws IOException{
                    if(buffer.length()==0)return;
                    if(interrupted(stop))throw new InterruptedIOException("EPUB indexing paused");
                    String text=buffer.toString();buffer.setLength(0);
                    byte[] encoded=text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    if(NexusPhoneBudget.INSTANCE.spendable(app.getFilesDir())<indexHeadroom(encoded.length,0,0,db.getPageSize()))
                        throw new TextIndexStorage();
                    db.execSQL("INSERT OR REPLACE INTO epub_index_parts(sha,chapter,ordinal,body) VALUES(?,?,?,?)",
                        new Object[]{p.sha,chapter,ordinal[0]++,text});
                    bytes[0]=Math.addExact(bytes[0],encoded.length);
                    characters[0]=Math.addExact(characters[0],text.length());terms.append(text);
                }
            }
            Text text=new Text();
            Set<String> blocks=new HashSet<>(Arrays.asList("address","article","aside","blockquote","br","caption","dd","div",
                "dl","dt","figcaption","figure","footer","form","h1","h2","h3","h4","h5","h6","header","hr","li","main",
                "nav","ol","p","pre","section","table","tbody","td","tfoot","th","thead","tr","ul"));
            org.xmlpull.v1.XmlPullParser parser=android.util.Xml.newPullParser();
            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
            parser.setInput(source,"UTF-8");
            int body=0,skip=0;boolean hadBody=false;
            NexusEpubReadingScripts.Stream reading=new NexusEpubReadingScripts.Stream();
            while(true){
                if(interrupted(stop))throw new InterruptedIOException("EPUB indexing paused");
                int event=parser.nextToken();
                if(event==org.xmlpull.v1.XmlPullParser.END_DOCUMENT)break;
                observeReadingStream(reading,parser,event);
                if(event==org.xmlpull.v1.XmlPullParser.DOCDECL){
                    String declaration=parser.getText();
                    if(declaration!=null&&(declaration.contains("[")||declaration.toUpperCase(Locale.ROOT).contains("ENTITY")))
                        throw new IOException("EPUB contains unsupported entity declarations");
                }else if(event==org.xmlpull.v1.XmlPullParser.START_TAG){
                    String name=parser.getName().toLowerCase(Locale.ROOT);
                    if(name.equals("body")){body++;hadBody=true;}
                    if(name.equals("script")||name.equals("style"))skip++;
                    if(body>0&&skip==0&&blocks.contains(name))text.separator();
                }else if(event==org.xmlpull.v1.XmlPullParser.END_TAG){
                    String name=parser.getName().toLowerCase(Locale.ROOT);
                    if(body>0&&skip==0&&blocks.contains(name))text.separator();
                    if(name.equals("body"))body--;
                    if(name.equals("script")||name.equals("style"))skip--;
                }else if(body>0&&skip==0&&(event==org.xmlpull.v1.XmlPullParser.TEXT||
                    event==org.xmlpull.v1.XmlPullParser.CDSECT||event==org.xmlpull.v1.XmlPullParser.ENTITY_REF)){
                    String value=parser.getText();if(value==null)throw new IOException("Unresolved EPUB text entity");
                    for(int offset=0;offset<value.length();){
                        if((offset&65535)==0&&interrupted(stop))throw new InterruptedIOException("EPUB indexing paused");
                        int point=value.codePointAt(offset);offset+=Character.charCount(point);
                        if(point==0||point==0xfffd)throw new IOException("EPUB contains invalid reading text");
                        text.emit(point);
                    }
                }
            }
            if(!hadBody||body!=0||skip!=0)throw new IOException("Incomplete EPUB body coverage");
            text.flush();
            NexusCjkTerms.Terms projected=terms.finish();
            // The FTS4 engine materializes one native SQLite chapter text
            // value at final commit. That is a genuine engine/resource
            // limit, not the former fixed two-million-character ceiling.
            long headroom=indexHeadroom(bytes[0],title.length(),projected.text.length(),db.getPageSize());
            if(NexusPhoneBudget.INSTANCE.spendable(app.getFilesDir())<headroom)throw new TextIndexStorage();
            db.beginTransaction();
            try{
                if(interrupted(stop))throw new InterruptedIOException("EPUB indexing paused");
                db.execSQL("DELETE FROM epub_index_parts WHERE sha=? AND chapter=? AND ordinal>=?",
                    new Object[]{p.sha,chapter,ordinal[0]});
                try(Cursor check=db.rawQuery("SELECT count(*),coalesce(sum(length(CAST(body AS BLOB))),0) FROM epub_index_parts WHERE sha=? AND chapter=?",
                    new String[]{p.sha,number})){
                    if(!check.moveToFirst()||check.getInt(0)!=ordinal[0]||check.getLong(1)!=bytes[0])
                        throw new IOException("Incomplete staged EPUB body coverage");
                }
                ContentValues row=new ContentValues();row.put("sha",p.sha);row.put("chapter",chapter);
                row.put("title",title);row.put("characters",characters[0]);
                db.insertWithOnConflict("chapters",null,row,SQLiteDatabase.CONFLICT_IGNORE);
                long id;
                try(Cursor c=db.rawQuery("SELECT rowid FROM chapters WHERE sha=? AND chapter=?",new String[]{p.sha,number})){
                    if(!c.moveToFirst())throw new IOException("Chapter ledger insert failed");
                    id=c.getLong(0);
                }
                db.execSQL("INSERT OR REPLACE INTO book_text(docid,chapter_id,title,body) "+
                    "SELECT ?,?,?,coalesce(group_concat(body,''),'') FROM (SELECT body FROM epub_index_parts WHERE sha=? AND chapter=? ORDER BY ordinal)",
                    new Object[]{id,id,indexedTitle,p.sha,chapter});
                db.execSQL("UPDATE chapters SET title=?,characters=?,source_method='native_text',model_id='',model_version='',coverage=?,declared_title=?,ocr_language=NULL WHERE rowid=?",
                    new Object[]{title,characters[0],characters[0]==0?"empty":"native_text",declared?1:0,id});
                writeCjk(db,id,projected);
                db.execSQL("UPDATE chapters SET reading_script_sample=? WHERE rowid=?",new Object[]{reading.finish(),id});
                ContentValues progress=new ContentValues();progress.put("next_chapter",chapter+1);progress.put("chapter_count",total);
                progress.put("state","running");progress.putNull("error");progress.put("updated",System.currentTimeMillis());
                if(db.update("books",progress,"sha=? AND next_chapter=? AND state='running' AND (source_location IS NULL OR source_location=?)",
                    new String[]{p.sha,number,Long.toString(item.locationId)})!=1)
                    throw new IOException("EPUB index changed while writing streamed chapter");
                db.execSQL("DELETE FROM epub_index_parts WHERE sha=? AND chapter=?",new Object[]{p.sha,chapter});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
    }
    private void ensureEpubMetadataEvidence(SQLiteDatabase db,BookArchive archive,String sha,NexusRegistry.Item item,AtomicBoolean stop)throws Exception{
        try(Cursor row=db.rawQuery("SELECT reading_metadata_sample FROM books WHERE sha=?",new String[]{sha})){
            if(!row.moveToFirst())throw new IOException("Book index changed");
            if(!row.isNull(0))return;
        }
        int count=archive.readingMetadataCount();if(count<=0)throw new IOException("Missing exact package reading metadata");
        NexusCjkTerms.Scripts scripts=new NexusCjkTerms.Scripts();
        for(int i=0;i<count;i++)try(InputStream source=archive.readingMetadataStream(i)){
            org.xmlpull.v1.XmlPullParser parser=android.util.Xml.newPullParser();
            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
            parser.setInput(source,"UTF-8");NexusEpubReadingScripts.Stream reading=new NexusEpubReadingScripts.Stream(archive.readingMetadataKind(i));
            for(int event;(event=parser.nextToken())!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT;){
                if(interrupted(stop))throw new InterruptedIOException("Reading metadata witness interrupted");
                observeReadingStream(reading,parser,event);
            }
            scripts.add(reading.finish());
        }
        if(interrupted(stop))throw new InterruptedIOException("Reading metadata witness interrupted");
        NexusRegistry.Item live=new NexusRegistry(app).findLocation(item.locationId,sha);
        if(live==null||live.length!=item.length||!live.mime.equals(item.mime)||!live.accountKey.equals(item.accountKey)||!live.sourceKind.equals(item.sourceKind))
            throw new IOException("Reading metadata source changed");
        ContentValues witness=new ContentValues();witness.put("reading_metadata_sample",scripts.text());
        if(db.update("books",witness,"sha=? AND reading_metadata_sample IS NULL AND (source_location IS NULL OR source_location=?)",new String[]{sha,Long.toString(item.locationId)})!=1)
            throw new IOException("Reading metadata witness no longer current");
    }
    private static void observeReadingStream(NexusEpubReadingScripts.Stream reading,org.xmlpull.v1.XmlPullParser parser,int event)throws IOException {
        switch(event){
            case org.xmlpull.v1.XmlPullParser.DOCDECL:reading.declaration(parser.getText());break;
            case org.xmlpull.v1.XmlPullParser.START_TAG:
                String name=parser.getName();
                if(reading.start(name)){
                    String type=parser.getAttributeValue("","type"),meta=parser.getAttributeValue("","name");
                    for(int i=0;i<parser.getAttributeCount();i++)reading.attribute(name,parser.getAttributeNamespace(i),parser.getAttributeName(i),parser.getAttributeValue(i),type,meta);
                }
                break;
            case org.xmlpull.v1.XmlPullParser.END_TAG:reading.end(parser.getName());break;
            case org.xmlpull.v1.XmlPullParser.TEXT:case org.xmlpull.v1.XmlPullParser.CDSECT:case org.xmlpull.v1.XmlPullParser.ENTITY_REF:reading.text(parser.getText());break;
        }
    }
    /** Publish the additional literal witness in the same chapter
     * transaction as the existing body projection and cursor. */
    private void recordEpub(String sha,int chapter,String title,String body,int total,boolean declared,String scripts){
        try(DB helper=new DB(app)){
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransactionNonExclusive();
            try{
                recordInto(db,sha,chapter,title,body,total,"native_text","","",body.isBlank()?"empty":"native_text",declared,null,null,null);
                db.execSQL("UPDATE chapters SET reading_script_sample=? WHERE sha=? AND chapter=?",new Object[]{scripts,sha,chapter});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
    }
    /** Existing EPUBs may have indexed body text but no language witness
     * for the actual readable slots. Process a bounded turn of exact missing
     * chapters independently; never throw away FTS or re-download a certified
     * unchanged source to repeat an already completed witness. */
    private boolean backfillEpubReadingEvidence(AtomicBoolean stop){
        try(DB helper=new DB(app)){
            SQLiteDatabase db=helper.getWritableDatabase();
            String sha,title;long location;int count;
            try(Cursor c=db.rawQuery("SELECT b.sha,b.title,b.source_location,b.chapter_count FROM books b "+
                "WHERE b.mime='application/epub+zip' AND b.translation_checked=0 AND b.state IN ('complete','partial') "+
                "AND b.chapter_count>0 AND b.reading_script_retry<=? AND (b.reading_metadata_sample IS NULL OR EXISTS(SELECT 1 FROM chapters c WHERE c.sha=b.sha AND c.chapter>=0 AND c.chapter<b.chapter_count AND c.reading_script_sample IS NULL)) "+
                "ORDER BY b.reading_script_retry,b.updated LIMIT 1",new String[]{Long.toString(System.currentTimeMillis())})){
                if(!c.moveToFirst())return false;
                sha=c.getString(0);title=c.getString(1);location=c.getLong(2);count=c.getInt(3);
            }
            if(interrupted(stop))return true;
            NexusRegistry registry=new NexusRegistry(app);
            NexusRegistry.Item item=sourceFor(registry,sha,location,title);
            try{
                if(item==null||!"application/epub+zip".equals(item.mime)||
                    "nexus-translation".equals(item.sourceKind)||"nexus-comic-release".equals(item.sourceKind)){
                    // A derived book needs no automatic translation; a
                    // missing original remains pending, not negative evidence.
                    if(item!=null&&("nexus-translation".equals(item.sourceKind)||"nexus-comic-release".equals(item.sourceKind))){
                        db.execSQL("UPDATE books SET translation_checked=1 WHERE sha=?",new Object[]{sha});return true;
                    }
                    throw new IOException("Exact readable original unavailable");
                }
                NexusCloudRetention.requireProcessingSource(app,item);
                Uri uri=NexusLibraryProvider.uriForItem(app,item);
                try(BookArchive archive=new BookArchive(app,uri,true,null,()->NexusCloudRetention.openProcessingDescriptor(app,item))){
                    if(count<=0||archive.chapterCount()!=count)throw new IOException("Retained reading extent changed");
                    ensureEpubMetadataEvidence(db,archive,sha,item,stop);
                    Turn turn=turn();boolean processed=false;
                    while(!processed||turn.admits(android.os.SystemClock.elapsedRealtime())){
                        if(interrupted(stop))return true;
                        int chapter;
                        try(Cursor c=db.rawQuery("SELECT chapter FROM chapters WHERE sha=? AND reading_script_sample IS NULL AND chapter>=0 AND chapter<? ORDER BY chapter LIMIT 1",new String[]{sha,Integer.toString(count)})){
                            if(!c.moveToFirst())break;chapter=c.getInt(0);
                        }
                        String scripts;
                        if(archive.chapterBytes(chapter)<=2L*1024*1024){
                            scripts=NexusEpubReadingScripts.dom(archive.chapter(chapter).getString("html"),stop);
                        }else try(InputStream source=archive.chapterStream(chapter)){
                            org.xmlpull.v1.XmlPullParser parser=android.util.Xml.newPullParser();
                            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
                            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
                            parser.setInput(source,"UTF-8");NexusEpubReadingScripts.Stream reading=new NexusEpubReadingScripts.Stream();
                            for(int event;(event=parser.nextToken())!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT;){
                                if(interrupted(stop))return true;observeReadingStream(reading,parser,event);
                            }
                            scripts=reading.finish();
                        }
                        if(interrupted(stop))return true;
                        NexusRegistry.Item live=registry.findLocation(item.locationId,sha);
                        if(live==null||live.length!=item.length||!live.mime.equals(item.mime)||!live.accountKey.equals(item.accountKey)||!live.sourceKind.equals(item.sourceKind))
                            throw new IOException("Readable original changed");
                        ContentValues witness=new ContentValues();witness.put("reading_script_sample",scripts);
                        if(db.update("chapters",witness,"sha=? AND chapter=? AND reading_script_sample IS NULL AND EXISTS(SELECT 1 FROM books WHERE sha=? AND (source_location IS NULL OR source_location=?) AND chapter_count=?)",
                            new String[]{sha,Integer.toString(chapter),sha,Long.toString(item.locationId),Integer.toString(count)})!=1)
                            throw new IOException("Retained reading witness no longer current");
                        processed=true;
                    }
                }
                return true;
            }catch(Exception|OutOfMemoryError unavailable){
                if(interrupted(stop))return true;
                // Do not change the Reader's valid index or its existing
                // edition. An unavailable original is revisited on a later
                // ordinary Library wake, without a hot retry loop.
                db.execSQL("UPDATE books SET reading_script_retry=? WHERE sha=?",new Object[]{System.currentTimeMillis()+15*60*1000L,sha});
                return true;
            }
        }
    }
    /** The old archive reader emitted "Chapter N" for both missing
     * labels and genuine NAV/NCX titles. A normal verified open already
     * has all chapter labels in memory. Recover only positive exact
     * matches, without rereading members or rescheduling downloads. */
    void restoreDeclaredTitles(String sha,BookArchive archive,AtomicBoolean stop){
        int count=archive.chapterCount();
        if(sha==null||count<1)return;
        DB helper=new DB(app);
        try{
            ArrayList<String> batch=new ArrayList<>(128);
            for(int i=0;i<count;i++){
                if(interrupted(stop))return;
                if(archive.chapterHasDeclaredTitle(i)&&("Chapter "+(i+1)).equals(archive.chapterTitle(i)))
                    batch.add(Integer.toString(i));
                if(!batch.isEmpty()&&(batch.size()==128||i==count-1)){
                    String slots=String.join(",",Collections.nCopies(batch.size(),"?"));
                    batch.add(sha);
                    batch.add(Integer.toString(count));
                    helper.getWritableDatabase().execSQL("UPDATE chapters SET declared_title=1 "+
                        "WHERE declared_title IS NULL AND title=('Chapter '||(chapter+1)) AND chapter IN ("+slots+") "+
                        "AND sha IN (SELECT sha FROM books WHERE sha=? AND lower(mime)='application/epub+zip' "+
                        "AND chapter_count=?)",batch.toArray());
                    batch.clear();
                }
            }
        }finally{helper.close();}
    }
    static final class TextIndexStorage extends RuntimeException {}
    static long indexHeadroom(long bodyBytes,int titleChars,int projectedChars,long pageBytes){
        if(bodyBytes<0||titleChars<0||projectedChars<0||pageBytes<1)
            throw new IllegalArgumentException("Invalid book index extent");
        // The text, FTS terms, postings and WAL are admitted one section
        // at a time. Three UTF-8 bytes per UTF-16 unit also bounds pairs.
        return 4L*(bodyBytes+3L*titleChars+3L*projectedChars)+16L*pageBytes;
    }
    record PlainAt(NexusPlainCursor cursor,String previous){}
    /** A pre-upgrade book may already have thousands of complete native
     * sections. Recover byte and UTF-16 counts from the private projection
     * once, without fetching the same cloud prefix again. */
    static PlainAt resumePlain(SQLiteDatabase db,String sha,long location,long length,int next)throws IOException{
        if(next==0)return new PlainAt(NexusPlainCursor.START,"");
        String[] args={sha,Integer.toString(next)};
        String previous;
        NexusPlainCursor saved=null;
        try(Cursor row=db.rawQuery("SELECT t.body,b.plain_bytes,b.plain_units,b.plain_stamp,b.source_location "+
            "FROM books b JOIN chapters c ON c.sha=b.sha AND c.chapter=b.next_chapter-1 "+
            "JOIN book_text t ON t.docid=c.rowid WHERE b.sha=? AND b.next_chapter=? AND b.state='running' "+
            "AND c.source_method='native_text' AND c.characters BETWEEN 1 AND 32769",args)){
            if(!row.moveToFirst()||row.isNull(0)||!row.isNull(4)&&row.getLong(4)!=location)
                throw new NexusPlainCursor.Mismatch();
            previous=row.getString(0);
            if(!row.isNull(1)||!row.isNull(2)||!row.isNull(3)){
                if(row.isNull(1)||row.isNull(2)||row.isNull(3)||row.isNull(4))throw new NexusPlainCursor.Mismatch();
                saved=new NexusPlainCursor(next,row.getLong(1),row.getLong(2));
                if(!java.security.MessageDigest.isEqual(row.getBlob(3),saved.stamp(sha,location,length,previous)))
                    throw new NexusPlainCursor.Mismatch();
            }
        }
        if(saved==null){
            try(Cursor c=db.rawQuery("SELECT COUNT(*),SUM(length(CAST(t.body AS BLOB))),SUM(c.characters) "+
                "FROM chapters c JOIN book_text t ON t.docid=c.rowid WHERE c.sha=? AND c.chapter>=0 AND c.chapter<? "+
                "AND c.source_method='native_text' AND c.characters BETWEEN 1 AND 32769",args)){
                if(!c.moveToFirst()||c.getInt(0)!=next)throw new NexusPlainCursor.Mismatch();
                saved=new NexusPlainCursor(next,c.getLong(1),c.getLong(2));
                saved.stamp(sha,location,length,previous);
            }
        }
        return new PlainAt(saved,previous);
    }
    private void indexPlainText(Pending p,NexusRegistry.Item item,AtomicBoolean stop)throws Exception {
        PlainAt from;
        DB helper=new DB(app);
        try{from=resumePlain(helper.getReadableDatabase(),p.sha,item.locationId,item.length,p.next);}
        finally{helper.close();}
        NexusPlainCursor progress=from.cursor();
        try(InputStream input=openSource(item)){
            if(p.next>0)progress.resume(input,from.previous(),stop);
            Reader reader=new InputStreamReader(input,
                java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT));
            char[] chars=new char[PLAIN_PAGE];
            char carry=progress.carry(reader,item.length);
            Turn turn=turn();
            if(!turn.admits(android.os.SystemClock.elapsedRealtime())){
                mark(p.sha,"queued","",-1,-1);return;
            }
            while(true){
                int n=0;
                while(n<chars.length){
                    if(interrupted(stop)){mark(p.sha,"queued","",-1,-1);return;}
                    int read=reader.read(chars,n,chars.length-n);
                    if(read<0)break;
                    if(read==0)throw new IOException("Text stream made no progress");
                    n+=read;
                }
                if(n==0){
                    if(progress.bytes()<item.length)throw new EOFException("Missing text sections");
                    break;
                }
                if(interrupted(stop)){mark(p.sha,"queued","",-1,-1);return;}
                PlainSplit split=plainSplit(chars,n,carry);
                carry=split.carry();
                if(n<PLAIN_PAGE&&split.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<item.length-progress.bytes())
                    throw new EOFException("Incomplete text section");
                var after=progress.advance(split.text(),item.length);
                if(n<PLAIN_PAGE)after.requireEnd(item.length);
                record(p.sha,progress.pages(),"Text section "+after.pages(),split.text(),0,"native_text","","",
                    split.text().isBlank()?"empty":"native_text",false,null,
                    new PlainWrite(item.locationId,after,after.bytes()-progress.bytes(),
                        after.stamp(p.sha,item.locationId,item.length,split.text())));
                progress=after;
                // Yield to the same durable queue. The next slice rejoins
                // the admitted source rather than decoding the prefix again.
                if(after.bytes()<item.length&&!turn.admits(android.os.SystemClock.elapsedRealtime())){
                    mark(p.sha,"queued","",-1,-1);return;
                }
            }
            if(carry!=0)throw new NexusPlainCursor.Mismatch();
            progress.requireEnd(item.length);
            finishCoverage(item,progress.pages(),stop);
        }
    }
    record PlainSplit(String text,char carry){}
    static PlainSplit plainSplit(char[] next,int count,char prior)throws IOException{
        if(count<1||count>PLAIN_PAGE||count>next.length)throw new IOException("Invalid plain-text section");
        if(prior!=0&&(!Character.isHighSurrogate(prior)||!Character.isLowSurrogate(next[0])))
            throw new IOException("Truncated Unicode boundary");
        char carry=Character.isHighSurrogate(next[count-1])?next[count-1]:0;
        int chars=carry==0?count:count-1;
        String text=new String(next,0,chars);
        if(prior!=0)text=prior+text;
        return new PlainSplit(text,carry);
    }
    static int safePlainBoundary(String original,int boundary){
        if(boundary>0&&boundary<original.length()&&Character.isHighSurrogate(original.charAt(boundary-1))&&
            Character.isLowSurrogate(original.charAt(boundary)))return boundary-1;
        return boundary;
    }
    @FunctionalInterface private interface TextPiece {void append(String text)throws IOException;}
    @FunctionalInterface private interface PageFeed {void read(TextPiece consumer)throws Exception;}
    /** A Reader's logical page remains one search anchor. Large native text
     * is streamed through bounded private FTS staging fragments instead of
     * imposing a character count on the page. A normal small page still has
     * the existing single-write path. The destination FTS value's genuine
     * SQLite limit and current storage/workspace remain authoritative. */
    private boolean indexPageText(Pending pending,NexusRegistry.Item item,int page,String title,int total,
                                  AtomicBoolean stop,String method,String model,String version,String coverage,
                                  String language,boolean requireText,PageFeed feed)throws Exception{
        String sha=pending.sha;
        try(DB helper=new DB(app)){
            SQLiteDatabase db=helper.getWritableDatabase();
            String number=Integer.toString(page);
            StringBuilder buffer=new StringBuilder(65536);
            NexusCjkTerms.Builder terms=new NexusCjkTerms.Builder();
            terms.append("\n"); // native page titles are structural, not authored title terms
            class Parts implements TextPiece {
                int ordinal,characters;long bytes;boolean nonblank;
                @Override public void append(String body)throws IOException{
                    if(body==null)throw new IOException("Native page text unavailable");
                    for(int offset=0;offset<body.length();){
                        if(interrupted(stop))throw new InterruptedIOException("Page indexing paused");
                        int end=Math.min(body.length(),offset+Math.max(1,65536-buffer.length()));
                        if(end<body.length()&&Character.isHighSurrogate(body.charAt(end-1))&&Character.isLowSurrogate(body.charAt(end)))end--;
                        if(end==offset){flush();continue;}
                        String part=body.substring(offset,end);
                        if(!nonblank&&!part.isBlank())nonblank=true;
                        buffer.append(part);offset=end;
                        if(buffer.length()>=65535)flush();
                    }
                }
                void flush()throws IOException{
                    if(buffer.length()==0)return;
                    if(interrupted(stop))throw new InterruptedIOException("Page indexing paused");
                    String body=buffer.toString();buffer.setLength(0);
                    long encoded=body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                    if(NexusPhoneBudget.INSTANCE.spendable(app.getFilesDir())<indexHeadroom(encoded,0,0,db.getPageSize()))throw new TextIndexStorage();
                    db.execSQL("INSERT OR REPLACE INTO epub_index_parts(sha,chapter,ordinal,body) VALUES(?,?,?,?)",
                        new Object[]{sha,page,ordinal++,body});
                    bytes=Math.addExact(bytes,encoded);characters=Math.addExact(characters,body.length());terms.append(body);
                }
            }
            Parts parts=new Parts();feed.read(parts);
            if(requireText&&!parts.nonblank){
                db.execSQL("DELETE FROM epub_index_parts WHERE sha=? AND chapter=?",new Object[]{sha,page});
                return false;
            }
            String effective=coverage==null?(parts.nonblank?"native_text":"empty"):coverage;
            if(parts.ordinal==0){
                db.execSQL("DELETE FROM epub_index_parts WHERE sha=? AND chapter=?",new Object[]{sha,page});
                record(sha,page,title,buffer.toString(),total,method,model,version,effective,false,language);
                return true;
            }
            parts.flush();NexusCjkTerms.Terms projected=terms.finish();
            if(NexusPhoneBudget.INSTANCE.spendable(app.getFilesDir())<indexHeadroom(parts.bytes,title.length(),projected.text.length(),db.getPageSize()))throw new TextIndexStorage();
            // No Java materialization of the full text or cursor-window read.
            db.beginTransactionNonExclusive();
            try{
                if(interrupted(stop))throw new InterruptedIOException("Page indexing paused");
                db.execSQL("DELETE FROM epub_index_parts WHERE sha=? AND chapter=? AND ordinal>=?",new Object[]{sha,page,parts.ordinal});
                try(Cursor check=db.rawQuery("SELECT count(*),coalesce(sum(length(CAST(body AS BLOB))),0) FROM epub_index_parts WHERE sha=? AND chapter=?",new String[]{sha,number})){
                    if(!check.moveToFirst()||check.getInt(0)!=parts.ordinal||check.getLong(1)!=parts.bytes)throw new IOException("Incomplete native page text fragments");
                }
                ContentValues row=new ContentValues();row.put("sha",sha);row.put("chapter",page);row.put("title",title);row.put("characters",parts.characters);
                db.insertWithOnConflict("chapters",null,row,SQLiteDatabase.CONFLICT_IGNORE);
                long id;try(Cursor cursor=db.rawQuery("SELECT rowid FROM chapters WHERE sha=? AND chapter=?",new String[]{sha,number})){
                    if(!cursor.moveToFirst())throw new IOException("Page ledger insert failed");id=cursor.getLong(0);
                }
                db.execSQL("INSERT OR REPLACE INTO book_text(docid,chapter_id,title,body) SELECT ?,?,?,coalesce(group_concat(body,''),'') FROM (SELECT body FROM epub_index_parts WHERE sha=? AND chapter=? ORDER BY ordinal)",new Object[]{id,id,"",sha,page});
                db.execSQL("UPDATE chapters SET title=?,characters=?,source_method=?,model_id=?,model_version=?,coverage=?,declared_title=0,ocr_language=? WHERE rowid=?",new Object[]{title,parts.characters,method,model,version,effective,language,id});
                writeCjk(db,id,projected);
                ContentValues progress=new ContentValues();progress.put("next_chapter",page+1);progress.put("chapter_count",total);progress.put("state","running");progress.putNull("error");progress.put("updated",System.currentTimeMillis());
                if(db.update("books",progress,"sha=? AND next_chapter=? AND state='running' AND (source_location IS NULL OR source_location=?)",new String[]{sha,number,Long.toString(item.locationId)})!=1)throw new IOException("Native page source changed during index issue");
                db.execSQL("DELETE FROM epub_index_parts WHERE sha=? AND chapter=?",new Object[]{sha,page});db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            return true;
        }
    }
    private void indexPdf(Pending p,NexusRegistry.Item item,AtomicBoolean stop)throws Exception {
        android.os.ParcelFileDescriptor fd=NexusCloudRetention.openProcessingDescriptor(app,item);
        android.graphics.pdf.PdfRenderer renderer;
        try{renderer=new android.graphics.pdf.PdfRenderer(fd);}
        catch(Exception e){fd.close();throw e;}
        try(android.graphics.pdf.PdfRenderer pdf=renderer){
            int count=pdf.getPageCount();
            if(!NexusPdfSession.supportsPages(count))throw new IOException("PDF page count invalid");
            p.requireExtent(count);
            Turn turn=turn();
            for(int i=p.next;i<count;i++){
                if(yieldPage(turn,p,i,count,stop))return;
                try(android.graphics.pdf.PdfRenderer.Page page=pdf.openPage(i)){
                    // Native text alone does not establish visual-source
                    // coverage. Reuse the same verified source projection
                    // as the opened PDF's Ask/Summarise route; recorded OCR
                    // model identity remains provenance rather than a claim
                    // of independent semantic correctness.
                    NexusPhoneBudget.INSTANCE.ready(app,new android.os.CancellationSignal());
                    NexusTranslationQueue queue=new NexusTranslationQueue(app);String language=queue.ownerOcrLanguage(p.sha);
                    NexusPdfTextEdition.IndexedEvidence evidence=NexusPdfTextEdition.indexedEvidence(app,page,i,language,()->interrupted(stop));
                    if(interrupted(stop))throw new InterruptedIOException("PDF indexing stopped");
                    if(!Objects.equals(language,queue.ownerOcrLanguage(p.sha)))throw new IOException("OCR language changed during PDF recognition");
                    indexPageText(p,item,i,"Page "+(i+1),count,stop,NexusPdfIndexPolicy.METHOD,evidence.getModel(),evidence.getVersion(),
                        evidence.getCoverage(),language,false,consumer->consumer.append(evidence.getText()));
                }
            }
            finishCoverage(item,count,stop);
        }
    }
    private void indexComic(Pending p,NexusRegistry.Item item,AtomicBoolean stop)throws Exception{
        try(BookArchive archive=new BookArchive(app,NexusLibraryProvider.uriForItem(app,item),false,null,
                ()->NexusCloudRetention.openProcessingDescriptor(app,item))){
            int count=archive.imageCount();
            if(count==0){mark(p.sha,"unsupported","This ZIP archive contains no readable comic pages.",0,0);return;}
            p.requireExtent(count);
            NexusCertifiedComicText.Binding certified=NexusCertifiedComicText.current(app,item,count);
            Turn turn=turn();
            for(int i=p.next;i<count;i++){
                if(yieldPage(turn,p,i,count,stop))return;
                String path=Uri.parse(archive.archiveEntry(i)).getEncodedPath();
                android.webkit.WebResourceResponse response=archive.response(path);
                if(response==null||response.getData()==null)throw new IOException("Comic page unavailable");
                try(InputStream page=response.getData()){
                    if(certified!=null){
                        NexusCertifiedComicText.Page evidence=NexusCertifiedComicText.read(app,certified,i,archive.imageName(i),page,()->interrupted(stop));
                        indexPageText(p,item,i,"Page "+(i+1),count,stop,"certified_comic_ocr",
                            evidence.getModel(),evidence.getVersion(),"certified_rendered_text","en",false,consumer->consumer.append(evidence.getText()));
                    }else recordOcr(p,item,i,"Page "+(i+1),count,stop,language->NexusBookOcr.recognize(app,page,language));
                }
            }
            finishCoverage(item,count,stop);
        }
    }
    private void indexRar(Pending p,NexusRegistry.Item item,AtomicBoolean stop)throws Exception{
        try(NexusRarBook book=NexusCloudRetention.openRar(app,item)){
            int count=book.count();
            p.requireExtent(count);
            Turn turn=turn();
            for(int i=p.next;i<count;i++){
                if(yieldPage(turn,p,i,count,stop))return;
                final int index=i;
                recordOcr(p,item,i,"Page "+(i+1),count,stop,language->{
                    try(InputStream page=new ByteArrayInputStream(book.page(index))){
                        return NexusBookOcr.recognize(app,page,language);
                    }
                });
            }
            finishCoverage(item,count,stop);
        }
    }
    private interface OcrCapture { NexusBookOcr.Result read(String language)throws Exception; }
    private void recordOcr(Pending p,NexusRegistry.Item item,int page,String title,int count,AtomicBoolean stop,OcrCapture input)throws Exception{
        String sha=p.sha;
        if(interrupted(stop))throw new InterruptedIOException("OCR cancelled");
        NexusPhoneBudget.INSTANCE.ready(app,new android.os.CancellationSignal());
        NexusTranslationQueue queue=new NexusTranslationQueue(app);
        String language=queue.ownerOcrLanguage(sha);
        NexusBookOcr.Result result=input.read(language);
        if(interrupted(stop))throw new InterruptedIOException("OCR cancelled");
        if(!Objects.equals(language,queue.ownerOcrLanguage(sha)))
            throw new IOException("OCR language changed during recognition");

        String coverage=result.getText().isBlank()?"ocr_no_text":
            result.getLinesRecognized()<result.getBoxesDetected()?"ocr_partial_regions":"ocr_unvalidated";
        indexPageText(p,item,page,title,count,stop,"native_ocr",result.getModelId(),result.getModelVersion(),coverage,language,false,consumer->consumer.append(result.getText()));
    }
    private void finishCoverage(NexusRegistry.Item item,int count,AtomicBoolean stop)throws IOException{
        if(interrupted(stop))throw new InterruptedIOException("Book index cancelled before coverage");
        String sha=item.sha256;
        NexusRegistry.Item source=new NexusRegistry(app).findLocation(item.locationId,sha);
        if(source==null||source.length!=item.length||!source.mime.equals(item.mime)||
            !source.sourceKind.equals(item.sourceKind)||!source.accountKey.equals(item.accountKey))
            throw new IOException("Source unavailable after indexing");
        NexusCloudRetention.requireProcessingSource(app,source);
        if(count<1)throw new IOException("No verified section count");
        DB helper=new DB(app);
        SQLiteDatabase db=helper.getWritableDatabase();
        db.beginTransactionNonExclusive();
        boolean complete=false;
        try{
            int indexed,verified;
            // Unique ordinals bound the count to this edition's real extent.
            // A chapter ledger row without its searchable body is not coverage.
            try(Cursor c=db.rawQuery("SELECT count(*),coalesce(sum(CASE WHEN (c.coverage='native_text' "+
                "AND c.characters>0) OR (c.coverage='certified_rendered_text' AND c.source_method='certified_comic_ocr' AND c.characters>=0) "+
                "OR (c.source_method='native_projection_v1' AND c.coverage IN ('native_text','empty')) THEN 1 ELSE 0 END),0) "+
                "FROM chapters c JOIN book_text ON book_text.docid=c.rowid "+
                "WHERE c.sha=? AND c.chapter>=0 AND c.chapter<?",
                new String[]{sha,Integer.toString(count)})){
                if(!c.moveToFirst())throw new IOException("Book coverage read unavailable");
                indexed=c.getInt(0);verified=c.getInt(1);
            }
            if(interrupted(stop))throw new InterruptedIOException("Book index cancelled before coverage commit");
            if(NexusSpreadsheetTextIndex.grid(NexusDocumentTextIndex.profile(item.mime,item.displayName))&&
                !NexusSpreadsheetTextIndex.complete(db,sha,count))throw new IOException("Incomplete spreadsheet coordinate coverage");
            int missing=count-indexed;
            int uncertain=indexed-verified;
            String detail=missing+" not indexed; "+uncertain+" indexed with unvalidated OCR or incomplete text";
            ContentValues values=new ContentValues();
            complete=missing==0&&uncertain==0;
            values.put("state",complete?"complete":"partial");
            values.put("error",missing==0&&uncertain==0?"":detail);
            values.put("next_chapter",count);values.put("chapter_count",count);
            values.put("updated",System.currentTimeMillis());
            values.put("source_location",source.locationId);
            if(db.update("books",values,"sha=? AND state='running' AND (source_location IS NULL OR source_location=?)",
                new String[]{sha,Long.toString(source.locationId)})!=1)
                throw new IOException("Book became unavailable before coverage was committed");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
        if(complete&&NexusDocumentTextIndex.profile(item.mime,item.displayName)==null&&("application/epub+zip".equalsIgnoreCase(item.mime)||"text/plain".equalsIgnoreCase(item.mime)
            ||"application/pdf".equalsIgnoreCase(item.mime)
            ||"application/vnd.openxmlformats-officedocument.wordprocessingml.document".equalsIgnoreCase(item.mime))){
            NexusPreferenceEvidence.markLibraryChanged(app,sha);
            try{NexusLiterarySemantics.requestOrdinary(app,sha);}
            catch(RuntimeException ignored){/* optional exact semantic study; indexed reading remains valid */}
        }
    }
    private InputStream openSource(NexusRegistry.Item item)throws IOException{
        return new android.os.ParcelFileDescriptor.AutoCloseInputStream(
            NexusCloudRetention.openProcessingDescriptor(app,item));
    }
    private record WordPrepared(int blocks,int first,int count){}
    private static String hexDigest(byte[] bytes){
        StringBuilder result=new StringBuilder(bytes.length*2);
        for(byte b:bytes)result.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        return result.toString();
    }
    private static void clearWord(SQLiteDatabase db,String sha){
        db.delete("word_index_projection","sha=?",new String[]{sha});db.delete("word_index_pages","sha=?",new String[]{sha});db.delete("word_index_text","sha=?",new String[]{sha});
    }
    private WordPrepared retainedWord(SQLiteDatabase db,Pending p,NexusRegistry.Item item)throws IOException{
        try(Cursor row=db.rawQuery("SELECT blocks,first_page,page_count FROM word_index_projection WHERE sha=? AND location=? AND bytes=? AND mime=? AND kind=? AND account=?",new String[]{p.sha,Long.toString(item.locationId),Long.toString(item.length),item.mime,item.sourceKind,item.accountKey})){
            if(!row.moveToFirst())return null;
            WordPrepared ready=new WordPrepared(row.getInt(0),row.getInt(1),row.getInt(2));
            if(ready.blocks()<1||ready.count()!=Math.toIntExact(((long)ready.blocks()+35L)/36L)||p.next>ready.count())throw new IOException("Stored Word projection extent changed");
            // Explicit rebuild can move the FTS cursor behind the prepared
            // start, or behind parts already consumed. Reobserve the exact
            // original instead of treating absent staged rows as empty text.
            if(p.next<ready.first())return null;
            try(Cursor remaining=db.rawQuery("SELECT count(*) FROM word_index_pages WHERE sha=? AND page>=? AND page<? AND length(body_sha256)=64",new String[]{p.sha,Integer.toString(p.next),Integer.toString(ready.count())})){
                if(!remaining.moveToFirst()||remaining.getInt(0)!=ready.count()-p.next)return null;
            }
            return ready;
        }
    }
    private WordPrepared prepareWord(Pending p,NexusRegistry.Item item,AtomicBoolean stop,SQLiteDatabase db)throws Exception{
        // An unsealed projection is never promoted after a process stop.
        // A sealed exact projection is separate from original custody and
        // survives the ordinary bounded FTS issue windows.
        clearWord(db,p.sha);
        NexusSpreadsheetStream.Scratch scratch=new NexusSpreadsheetStream.Scratch(app,"word-index-sessions");
        boolean handed=false;
        try{
            NexusSpreadsheetStream.SelectedArchive source=NexusSpreadsheetStream.seekableArchive(scratch,
                NexusCloudRetention.openProcessingDescriptor(app,item),item.length,()->openSource(item));
            handed=true;
            try(PagedDocxPreview preview=PagedDocxPreview.open(source.descriptor(),source.expected(),scratch.directory,scratch,stop)){
                int blocks=preview.blockCount(),count=Math.toIntExact(((long)blocks+35L)/36L);p.requireExtent(count);
                if(blocks<1||p.next<0||p.next>count)throw new IOException("Invalid Word reading extent");
                // No private 45-second admission check here: the actual
                // one-time verified projection may take longer. Android or
                // owner cancellation is still checked throughout every block.
                for(int page=p.next;page<count;page++){
                    if(interrupted(stop))throw new InterruptedIOException("Word projection paused");
                    final int chapter=page,first=Math.multiplyExact(page,36),last=(int)Math.min((long)blocks,(long)first+36L);
                    db.beginTransactionNonExclusive();
                    try{
                        StringBuilder buffer=new StringBuilder(65536);
                        java.security.MessageDigest bodyDigest=java.security.MessageDigest.getInstance("SHA-256");
                        class Stage implements TextPiece{
                            int pieces,characters;long bytes;
                            @Override public void append(String body)throws IOException{
                                for(int offset=0;offset<body.length();){
                                    if(interrupted(stop))throw new InterruptedIOException("Word projection paused");
                                    int end=Math.min(body.length(),offset+Math.max(1,65536-buffer.length()));
                                    if(end<body.length()&&Character.isHighSurrogate(body.charAt(end-1))&&Character.isLowSurrogate(body.charAt(end)))end--;
                                    if(end==offset){flush();continue;}
                                    buffer.append(body,offset,end);offset=end;if(buffer.length()>=65535)flush();
                                }
                            }
                            void flush()throws IOException{
                                if(buffer.length()==0)return;String body=buffer.toString();buffer.setLength(0);
                                byte[] utf8=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);long actual=utf8.length;bodyDigest.update(utf8);
                                if(NexusPhoneBudget.INSTANCE.spendable(app.getFilesDir())<indexHeadroom(actual,0,0,db.getPageSize()))throw new TextIndexStorage();
                                db.execSQL("INSERT INTO word_index_text VALUES(?,?,?,?)",new Object[]{p.sha,chapter,pieces++,body});
                                bytes=Math.addExact(bytes,actual);characters=Math.addExact(characters,body.length());
                            }
                        }
                        Stage stage=new Stage();
                        for(int block=first;block<last;block++){
                            if(interrupted(stop))throw new InterruptedIOException("Document indexing paused");
                            JSONArray fragments=new JSONArray(preview.window(block,1));
                            if(fragments.length()!=1)throw new IOException("Incomplete Word block");
                            JSONArray row=fragments.getJSONArray(0);
                            if(row.getInt(0)!=block)throw new IOException("Word block order changed");
                            stage.append(Jsoup.parseBodyFragment(row.getString(1)).text());stage.append("\n");
                        }
                        stage.flush();db.execSQL("INSERT INTO word_index_pages(sha,page,pieces,characters,bytes,body_sha256) VALUES(?,?,?,?,?,?)",new Object[]{p.sha,chapter,stage.pieces,stage.characters,stage.bytes,hexDigest(bodyDigest.digest())});db.setTransactionSuccessful();
                    }finally{db.endTransaction();}
                }
                if(interrupted(stop))throw new InterruptedIOException("Word projection paused before seal");
                NexusRegistry.Item current=new NexusRegistry(app).findLocation(item.locationId,p.sha);
                if(current==null||current.length!=item.length||!current.mime.equals(item.mime)||!current.sourceKind.equals(item.sourceKind)||!current.accountKey.equals(item.accountKey))throw new IOException("Word source changed while preparing index");
                NexusCloudRetention.requireProcessingSource(app,current);
                db.beginTransactionNonExclusive();
                try{
                    try(Cursor proof=db.rawQuery("SELECT count(*) FROM word_index_pages WHERE sha=? AND page>=? AND page<?",new String[]{p.sha,Integer.toString(p.next),Integer.toString(count)})){
                        if(!proof.moveToFirst()||proof.getInt(0)!=count-p.next)throw new IOException("Incomplete staged Word page roster");
                    }
                    db.execSQL("INSERT INTO word_index_projection VALUES(?,?,?,?,?,?,?,?,?)",new Object[]{p.sha,item.locationId,item.length,item.mime,item.sourceKind,item.accountKey,blocks,p.next,count});
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
                return new WordPrepared(blocks,p.next,count);
            }
        }finally{if(!handed)scratch.close();}
    }
    private void indexDocx(Pending p,NexusRegistry.Item item,AtomicBoolean stop)throws Exception {
        try(DB helper=new DB(app)){
            SQLiteDatabase db=helper.getWritableDatabase();
            WordPrepared ready=retainedWord(db,p,item);if(ready==null)ready=prepareWord(p,item,stop,db);
            p.requireExtent(ready.count());
            // A crash after FTS commit but before stage deletion keeps only
            // redundant previous derived pieces; remove them by durable cursor.
            db.execSQL("DELETE FROM word_index_text WHERE sha=? AND page<?",new Object[]{p.sha,p.next});db.execSQL("DELETE FROM word_index_pages WHERE sha=? AND page<?",new Object[]{p.sha,p.next});
            Turn turn=turn();
            for(int i=p.next;i<ready.count();i++){
                if(yieldPage(turn,p,i,ready.count(),stop))return;
                final int page=i,first=Math.multiplyExact(i,36),last=(int)Math.min((long)ready.blocks(),(long)first+36L);
                final int count=ready.count();
                indexPageText(p,item,page,"Blocks "+(first+1)+"–"+last,count,stop,"native_text","","",null,null,false,consumer->{
                    int pieces,characters;long bytes;String bodySha;
                    try(Cursor summary=db.rawQuery("SELECT pieces,characters,bytes,body_sha256 FROM word_index_pages WHERE sha=? AND page=?",new String[]{p.sha,Integer.toString(page)})){
                        if(!summary.moveToFirst())throw new IOException("Prepared Word page unavailable");pieces=summary.getInt(0);characters=summary.getInt(1);bytes=summary.getLong(2);bodySha=summary.getString(3);
                    }
                    java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
                    int observed=0,units=0;long encoded=0;
                    try(Cursor rows=db.rawQuery("SELECT ordinal,body FROM word_index_text WHERE sha=? AND page=? ORDER BY ordinal",new String[]{p.sha,Integer.toString(page)})){
                        while(rows.moveToNext()){
                            if(rows.getInt(0)!=observed++)throw new IOException("Prepared Word fragment order changed");
                            String body=rows.getString(1);units=Math.addExact(units,body.length());byte[] utf8=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);encoded=Math.addExact(encoded,utf8.length);digest.update(utf8);consumer.append(body);
                        }
                    }
                    if(observed!=pieces||units!=characters||encoded!=bytes||!hexDigest(digest.digest()).equals(bodySha))throw new IOException("Prepared Word fragment coverage or digest changed");
                });
                db.delete("word_index_text","sha=? AND page=?",new String[]{p.sha,Integer.toString(page)});db.delete("word_index_pages","sha=? AND page=?",new String[]{p.sha,Integer.toString(page)});
            }
            finishCoverage(item,ready.count(),stop);clearWord(db,p.sha);
        }
    }
    private void record(String sha,int chapter,String title,String body,int total){
        record(sha,chapter,title,body,total,"native_text","","",body.isBlank()?"empty":"native_text",false);
    }
    private void record(String sha,int chapter,String title,String body,int total,String method,String model,String version,String coverage,boolean declaredTitle){
        record(sha,chapter,title,body,total,method,model,version,coverage,declaredTitle,null);
    }
    private void record(String sha,int chapter,String title,String body,int total,String method,String model,String version,
                        String coverage,boolean declaredTitle,String language){
        record(sha,chapter,title,body,total,method,model,version,coverage,declaredTitle,language,null);
    }
    record PlainWrite(long location,NexusPlainCursor cursor,long pageBytes,byte[] stamp){}
    static void commitPlain(SQLiteDatabase db,String sha,int chapter,PlainWrite plain){
        var state=plain.cursor();
        if(state.pages()!=chapter+1||!db.inTransaction())throw new IllegalStateException("Unbound text checkpoint");
        ContentValues update=new ContentValues();
        update.put("next_chapter",state.pages());update.put("chapter_count",0);
        update.put("source_location",plain.location());update.put("updated",System.currentTimeMillis());
        update.put("plain_bytes",state.bytes());update.put("plain_units",state.units());
        update.put("plain_stamp",plain.stamp());update.putNull("error");
        if(db.update("books",update,"sha=? AND next_chapter=? AND state='running' "+
            "AND (source_location IS NULL OR source_location=?)",
            new String[]{sha,Integer.toString(chapter),Long.toString(plain.location())})!=1)
            throw new IllegalStateException("Text checkpoint changed");
    }
    private void record(String sha,int chapter,String title,String body,int total,String method,String model,String version,
                        String coverage,boolean declaredTitle,String language,PlainWrite plain){
        record(sha,chapter,title,body,total,method,model,version,coverage,declaredTitle,language,plain,null);
    }
    private void record(String sha,int chapter,String title,String body,int total,String method,String model,String version,
                        String coverage,boolean declaredTitle,String language,PlainWrite plain,NexusDocumentTextIndex.Binding document){
        DB helper=new DB(app);
        SQLiteDatabase db=helper.getWritableDatabase();
        db.beginTransaction();
        try{
            recordInto(db,sha,chapter,title,body,total,method,model,version,coverage,declaredTitle,language,plain,document);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
    }
    private void recordInto(SQLiteDatabase db,String sha,int chapter,String title,String body,int total,String method,String model,String version,
                            String coverage,boolean declaredTitle,String language,PlainWrite plain,NexusDocumentTextIndex.Binding document){
        if(!db.inTransaction())throw new IllegalStateException("Unbound private text transaction");
        String indexedTitle=declaredTitle?title:"";
        NexusCjkTerms.Builder terms=new NexusCjkTerms.Builder();
        terms.append(indexedTitle);terms.append("\n");terms.append(body);
        NexusCjkTerms.Terms projected=terms.finish();
        long headroom=indexHeadroom(plain!=null?plain.pageBytes():3L*body.length(),
            title.length(),projected.text.length(),db.getPageSize());
        if(NexusPhoneBudget.INSTANCE.spendable(app.getFilesDir())<headroom)throw new TextIndexStorage();
        ContentValues row=new ContentValues();
        row.put("sha",sha);row.put("chapter",chapter);
        row.put("title",title);row.put("characters",body.length());
        db.insertWithOnConflict("chapters",null,row,SQLiteDatabase.CONFLICT_IGNORE);
        long id;
        try(Cursor c=db.rawQuery("SELECT rowid FROM chapters WHERE sha=? AND chapter=?",
                new String[]{sha,String.valueOf(chapter)})){
            if(!c.moveToFirst())throw new IllegalStateException("Chapter ledger insert failed");
            id=c.getLong(0);
        }
        db.execSQL("INSERT OR REPLACE INTO book_text(docid,chapter_id,title,body) VALUES(?,?,?,?)",
            new Object[]{id,id,indexedTitle,body});
        db.execSQL("UPDATE chapters SET title=?,characters=?,source_method=?,model_id=?,model_version=?,coverage=?,declared_title=?,ocr_language=? WHERE rowid=?",
            new Object[]{title,body.length(),method,model,version,coverage,declaredTitle?1:0,language,id});
        writeCjk(db,id,projected);
        if(plain!=null){
            NexusPlainBoundary.capture(db,id);
            commitPlain(db,sha,chapter,plain);
        }else if(document!=null){
            NexusPlainBoundary.capture(db,id);
            NexusDocumentTextIndex.consume(db,sha,document,chapter,body);
        }else db.execSQL("UPDATE books SET next_chapter=?,chapter_count=?,state='running',error=NULL,updated=? WHERE sha=?",
            new Object[]{chapter+1,total,System.currentTimeMillis(),sha});
    }
    private static void writeCjk(SQLiteDatabase db,long id,NexusCjkTerms.Terms terms){
        db.execSQL("INSERT OR REPLACE INTO book_cjk(docid,terms) VALUES(?,?)",new Object[]{id,terms.text});
        db.execSQL("UPDATE chapters SET cjk_ready=1,cjk_full=?,script_sample=? WHERE rowid=?",
            new Object[]{terms.complete?1:0,terms.scripts,id});
    }
    private boolean seedTranslations(AtomicBoolean stop){
        if(interrupted(stop))return true;
        DB helper=new DB(app);
        java.util.ArrayList<String[]> rows=new java.util.ArrayList<>();
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            try(Cursor c=db.rawQuery("SELECT sha,mime,declared_languages,source_location,title,reading_metadata_sample FROM books WHERE translation_checked=0 AND state IN ('complete','partial') AND NOT EXISTS(SELECT 1 FROM chapters WHERE chapters.sha=books.sha AND cjk_ready=0) AND (mime!='application/epub+zip' OR (reading_metadata_sample IS NOT NULL AND chapter_count>0 AND chapter_count=(SELECT count(*) FROM chapters WHERE chapters.sha=books.sha AND chapter>=0 AND chapter<books.chapter_count AND reading_script_sample IS NOT NULL))) LIMIT 8",null)){
                while(c.moveToNext())rows.add(new String[]{c.getString(0),c.getString(1),c.isNull(2)?"[]":c.getString(2),c.getString(3),c.getString(4),c.getString(5)});
            }
            NexusTranslationQueue queue=new NexusTranslationQueue(app);
            NexusRegistry registry=new NexusRegistry(app);
            for(String[] row:rows){
                if(interrupted(stop))return true;
                NexusRegistry.Item item=sourceFor(registry,row[0],row[3]==null?0L:Long.parseLong(row[3]),row[4]);
                if(item==null){
                    if("text/plain".equals(row[1])||"application/vnd.openxmlformats-officedocument.wordprocessingml.document".equals(row[1])){
                        // The one-time standalone-book reconsideration is
                        // not a reindex. An unresolved historical document
                        // location cannot erase a complete private index.
                        db.execSQL("UPDATE books SET translation_checked=1 WHERE sha=?",new Object[]{row[0]});
                        continue;
                    }
                    db.execSQL("UPDATE books SET state='failed',error='Restore the selected Library original and retry.' "+
                        "WHERE sha=? AND translation_checked=0 AND state IN ('complete','partial')",new Object[]{row[0]});
                    continue;
                }
                if(NexusDocumentTextIndex.profile(item.mime,item.displayName)!=null&&!NexusTranslationReadingReadiness.standaloneBook(app,item)){
                    db.execSQL("UPDATE books SET translation_checked=1 WHERE sha=?",new Object[]{row[0]});continue;
                }
                NexusTranslationReadingReadiness.reconsiderStandaloneBook(app,item);
                if(!"nexus-translation".equals(item.sourceKind)&&!"nexus-comic-release".equals(item.sourceKind)){
                    NexusCjkTerms.Scripts sample=new NexusCjkTerms.Scripts();
                    if(row[5]!=null)sample.add(row[5]);
                    boolean lost=false;
                    try(Cursor c=db.rawQuery("SELECT c.script_sample,CASE WHEN c.script_sample IS NULL AND c.cjk_full=1 "+
                        "THEN (SELECT terms FROM book_cjk WHERE docid=c.rowid) END,c.reading_script_sample,c.declared_title,c.title "+
                        "FROM chapters c JOIN books b ON b.sha=c.sha WHERE c.sha=? AND c.chapter>=0 "+
                        "AND (b.chapter_count<=0 OR c.chapter<b.chapter_count)",new String[]{row[0]})){
                        while(c.moveToNext()){
                            if(interrupted(stop))return true;
                            if("application/epub+zip".equals(row[1])){
                                if(c.isNull(2)){lost=true;break;}
                                sample.add(c.getString(2));
                                if(c.getInt(3)==1)sample.add(c.getString(4));
                            }else if(!c.isNull(0))sample.add(c.getString(0));
                            else if(c.isNull(1)||!sample.legacy(c.getString(1))){lost=true;break;}
                        }
                    }
                    if(interrupted(stop))return true;
                    if(lost){
                        // Keep other books moving. An incomplete language
                        // sample must never launch an automatic edition.
                        db.execSQL("UPDATE books SET state='failed',error='Missing private script evidence. Reindex this book.',"+
                            "next_chapter=0 WHERE sha=? AND translation_checked=0 AND state IN ('complete','partial')",new Object[]{row[0]});
                        continue;
                    }
                    queue.enqueue(row[0],row[1],sample.text(),row[2],item.locationId);
                }
                db.execSQL("UPDATE books SET translation_checked=1 WHERE sha=?",new Object[]{row[0]});
            }
        }finally{helper.close();}
        return rows.size()==8;
    }
    /** A two-million-character chapter may not fit in an Android cursor
     * window. Read code-point slices, including the actual indexed title,
     * without splitting a surrogate pair or losing a cross-slice bigram. */
    static NexusCjkTerms.Terms scanScripts(SQLiteDatabase db,long id,AtomicBoolean stop){
        final int width=65536;
        NexusCjkTerms.Builder terms=new NexusCjkTerms.Builder();
        for(String column:new String[]{"title","body"}){
            if(column.equals("body"))terms.append("\n");
            String sql="SELECT substr("+column+",?,"+width+") FROM book_text WHERE docid=?";
            for(long offset=1;;offset+=width){
                if(interrupted(stop))return null;
                try(Cursor c=db.rawQuery(sql,new String[]{Long.toString(offset),Long.toString(id)})){
                    if(!c.moveToFirst())throw new IllegalStateException("Indexed text changed");
                    if(c.isNull(0))break;
                    String text=c.getString(0);
                    terms.append(text);
                    if(text.codePointCount(0,text.length())<width)break;
                }
            }
        }
        return terms.finish();
    }
    private boolean backfillCjk(AtomicBoolean stop){
        DB helper=new DB(app);
        SQLiteDatabase db=helper.getWritableDatabase();
        int n=0;
        db.beginTransactionNonExclusive();
        try{
            long[] ids=new long[8];
            try(Cursor c=db.rawQuery("SELECT c.rowid FROM chapters c JOIN book_text ON book_text.docid=c.rowid WHERE c.cjk_ready=0 ORDER BY c.rowid LIMIT 8",null)){
                while(c.moveToNext())ids[n++]=c.getLong(0);
            }
            for(int i=0;i<n;i++){
                NexusCjkTerms.Terms terms=scanScripts(db,ids[i],stop);
                if(terms==null)break;
                writeCjk(db,ids[i],terms);
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
        return n==8;
    }
    public void retryBlocked(){
        DB helper=new DB(app);
        try{SQLiteDatabase db=helper.getWritableDatabase();db.execSQL("UPDATE books SET state='queued',error=NULL WHERE state='blocked_ocr'");
            db.execSQL(NexusPdfIndexPolicy.RETRY_UNRECONCILED,new Object[]{System.currentTimeMillis()});}
        finally{helper.close();}
        schedule();
    }
    /** Retry only a still-registered, verified supported original selected
     * by the owner. Never manufacture a book identity from a display URI. */
    public String retry(String sha){return retry(sha,0L);}
    public String retry(String sha,long selected){
        if(sha==null||!sha.matches("[0-9a-f]{64}")||selected<0)throw new IllegalArgumentException("Invalid book identity");
        NexusRegistry registry=new NexusRegistry(app);
        NexusRegistry.Item item=sourceFor(registry,sha,selected,"");
        if(!privateTextSupported(item))throw new IllegalStateException("Book original unavailable");
        enqueueRecord(item);
        String profile=NexusDocumentTextIndex.profile(item.mime,item.displayName);
        if(profile!=null){
            try(DB helper=new DB(app)){
                SQLiteDatabase db=helper.getWritableDatabase();db.beginTransactionNonExclusive();
                try{
                    if(!NexusDocumentTextIndex.ensure(db,item,profile,true))throw new IllegalStateException("This index belongs to a different Library copy");
                    db.execSQL("UPDATE books SET state='queued',error=NULL,translation_checked=1 WHERE sha=? AND source_location=? AND state IN ('failed','waiting_remote','partial','unsupported')",
                        new Object[]{sha,item.locationId});db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }
            schedule();return status(sha);
        }
        String language=new NexusTranslationQueue(app).ownerOcrLanguage(sha);
        DB helper=new DB(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                try(Cursor c=db.rawQuery("SELECT source_location FROM books WHERE sha=?",new String[]{sha})){
                    if(!c.moveToFirst())throw new IllegalStateException("Book index unavailable");
                    if(selected>0&&!c.isNull(0)&&selected!=c.getLong(0))
                        throw new IllegalStateException("This index belongs to a different Library copy. Reopen that copy to retry.");
                    if(selected>0&&c.isNull(0))
                        db.execSQL("UPDATE books SET state='partial' WHERE sha=? AND source_location IS NULL AND state='complete'",
                            new Object[]{sha});
                }
                if("text/plain".equalsIgnoreCase(item.mime)){
                    // A legacy 'complete' flag alone cannot reopen a text
                    // book. Rebuild only a genuinely incomplete projection.
                    if(completedPlainPages(db,sha)==0)
                        db.execSQL("UPDATE books SET state='partial' WHERE sha=? AND state='complete' "+
                            "AND (source_location IS NULL OR source_location=?)",new Object[]{sha,item.locationId});
                }
                // A missing projection is recoverable for all supported
                // formats, not just TXT. Only this explicitly chosen book
                // may restart. Keep its prior searchable rows until replaced.
                db.execSQL("UPDATE books SET state='partial' WHERE sha=? AND state='complete' "+
                    "AND (source_location IS NULL OR source_location=?) "+
                    "AND (chapter_count<1 OR next_chapter<>chapter_count OR chapter_count<>("+
                    "SELECT COUNT(*) FROM chapters c JOIN book_text ON book_text.docid=c.rowid "+
                    "WHERE c.sha=books.sha AND c.chapter>=0 AND c.chapter<books.chapter_count "+
                    "AND c.coverage='native_text' AND c.characters>0))",new Object[]{sha,item.locationId});
                db.execSQL(
                    "UPDATE books SET state='queued',error=NULL,translation_checked=0,source_location=COALESCE(source_location,?),"+
                    "next_chapter=CASE WHEN state='partial' OR (? IS NOT NULL AND EXISTS("+
                    "SELECT 1 FROM chapters c WHERE c.sha=books.sha AND c.source_method IN ('native_ocr','pdf_native_rendered_v1') "+
                    "AND c.ocr_language IS NOT ?)) THEN 0 ELSE next_chapter END WHERE sha=? "+
                    "AND state IN ('blocked_ocr','waiting_remote','failed','partial','unsupported')",new Object[]{item.locationId,language,language,sha});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
        finally{helper.close();}
        schedule();
        return status(sha);
    }
    static String coverageStatus(String state,int next,int total,int searchable,String reason){
        if("complete".equals(state)&&(total<1||next!=total||searchable!=total))state="partial";
        String label=switch(state){
            case "queued" -> "Indexing queued";
            case "running" -> "Indexing the original";
            case "complete" -> "Native text indexed";
            case "partial" -> "Partial text coverage";
            case "waiting_remote" -> "Waiting for the verified original";
            case "blocked_ocr" -> "Compatible OCR is unavailable";
            case "unsupported" -> "No compatible reader";
            case "failed" -> "Indexing needs attention";
            default -> "Index status unrecognized";
        };
        String count=total>0?searchable+" of "+total+" sections searchable":
            searchable>0?searchable+" sections searchable; final count unknown":"No searchable sections yet";
        String progress="running".equals(state)&&next>0?"\n"+next+" sections processed":"";
        return label+"\n"+count+progress+(reason==null||reason.isBlank()?"":"\n"+reason);
    }
    static String ocrStatus(String language,int previous){
        if(language==null || previous==0)return "";
        String name=switch(language){case "zh" -> "Chinese";case "ja" -> "Japanese";case "ko" -> "Korean";default -> throw new IllegalArgumentException();};
        return "\n"+previous+" OCR section(s) used a different or unconfirmed language. "+
            "Earlier results stay searchable. Retry the private index after this run to apply "+name+".";
    }
    public String status(String sha){return status(sha,null);}
    String status(String sha,android.os.CancellationSignal signal){
        String language=new NexusTranslationQueue(app).ownerOcrLanguage(sha);
        DB helper=new DB(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT b.state,b.next_chapter,b.chapter_count,b.error,"+
            "(SELECT count(*) FROM chapters c JOIN book_text ON book_text.docid=c.rowid WHERE c.sha=b.sha "+
            "AND c.chapter>=0 AND (b.chapter_count<=0 OR c.chapter<b.chapter_count) AND c.characters>0),"+
            "EXISTS(SELECT 1 FROM chapters c JOIN book_plain_pending p ON p.right_id=c.rowid WHERE c.sha=b.sha),"+
            "(SELECT count(*) FROM chapters c WHERE c.sha=b.sha AND c.source_method='native_ocr' "+
            "AND c.ocr_language IS NOT ? AND c.chapter>=0 AND (b.chapter_count<=0 OR c.chapter<b.chapter_count)),"+
            "EXISTS(SELECT 1 FROM chapters c WHERE c.sha=b.sha AND c.chapter>=0 AND c.chapter<b.chapter_count "+
            "AND c.coverage NOT IN ('native_text','certified_rendered_text')),EXISTS(SELECT 1 FROM chapters c WHERE c.sha=b.sha AND c.cjk_ready=0) "+
            "FROM books b WHERE b.sha=?",new String[]{language==null?"":language,sha},signal)){
            if(!c.moveToFirst())return "This original has not been queued for private indexing.";
            String state=c.getString(0);
            if("complete".equals(state)&&c.getInt(7)!=0)state="partial";
            return coverageStatus(state,c.getInt(1),c.getInt(2),c.getInt(4),c.getString(3))+
                (c.getInt(5)==0?"":"\nCross-section phrase indexing is still in progress.")+
                (c.getInt(8)==0?"":"\nScript and phrase indexing is still in progress.")+
                ocrStatus(language,c.getInt(6));
        }finally{helper.close();}
    }
    record PlainOpening(boolean ready,boolean pending,boolean retry,long bytes,String note){}
    /** Poll the single book row while its Reader is visible. Do not walk
     * the FTS projection while pages are still arriving. */
    PlainOpening plainOpening(NexusRegistry.Item item,boolean exact){
        DB helper=new DB(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            try(Cursor c=db.rawQuery("SELECT state,next_chapter,plain_bytes,error,source_location FROM books "+
                "WHERE sha=? AND lower(mime)='text/plain'",new String[]{item.sha256})){
                if(!c.moveToFirst())return new PlainOpening(false,false,true,0,"The original is saved. Prepare its reading pages.");
                String state=c.getString(0);
                boolean pending="running".equals(state)||"queued".equals(state);
                boolean complete="complete".equals(state)||"partial".equals(state);
                boolean scheduled=pending&&NexusBookWake.INDEX.scheduled(app);
                boolean bound=!c.isNull(4)&&c.getLong(4)==item.locationId;
                long location=exact?item.locationId:0;
                return openingState(complete&&(!exact||bound)&&completedPlainPages(db,item.sha256,location)>0,
                    pending&&(!exact||bound),scheduled,bound||c.isNull(4),
                    c.getInt(1),c.getLong(2),c.getString(3));
            }
        }finally{helper.close();}
    }
    static PlainOpening openingState(boolean verified,boolean pending,boolean scheduled,
                                     boolean bound,int pages,long bytes,String error){
        if(verified)return new PlainOpening(true,false,false,bytes,"Ready to read");
        if(pending&&scheduled)return new PlainOpening(false,true,false,pages>0?bytes:0,
            (pages==0?"Queued for private indexing":pages+" reading sections prepared")+
            ".\nThe book will open here when ready. You can also leave and reopen it later.");
        if(!bound)return new PlainOpening(false,false,false,bytes,
            "The index belongs to another Library copy. Open that copy to resume indexing.");
        String note=pending?"Android has not confirmed the background job. Check battery and storage restrictions.":
            error==null||error.isBlank()?"The reading pages are incomplete.":error;
        return new PlainOpening(false,false,true,bytes,note);
    }
    /** Prefer the exact selected location when no local original is
     * available. A matching digest does not authorize a different cloud row.
     * Local verified originals keep the existing content-addressed projection. */
    boolean canOpenPrivateMatch(NexusRegistry.Item item){
        if(!privateTextSupported(item))return false;
        String profile=NexusDocumentTextIndex.profile(item.mime,item.displayName);
        try(DB helper=new DB(app)){
            NexusDocumentTextIndex.Binding binding=NexusDocumentTextIndex.binding(helper.getReadableDatabase(),item.sha256);
            if(profile==null)return binding==null;
            return NexusDocumentTextIndex.same(binding,item,profile)&&binding.ready();
        }
    }
    int documentSections(NexusRegistry.Item item){
        String profile=NexusDocumentTextIndex.profile(item.mime,item.displayName);
        if(profile==null)return 0;
        try(DB helper=new DB(app)){
            NexusDocumentTextIndex.Binding binding=NexusDocumentTextIndex.binding(helper.getReadableDatabase(),item.sha256);
            return NexusDocumentTextIndex.same(binding,item,profile)&&binding.ready()?binding.total():0;
        }
    }
    NexusSpreadsheetTextIndex.Match gridMatch(NexusRegistry.Item item,int chapter,boolean crosses)throws IOException{
        try(DB helper=new DB(app)){return NexusSpreadsheetTextIndex.match(helper.getReadableDatabase(),item,chapter,crosses);}
    }
    int completedDocumentPages(NexusRegistry.Item item){
        String profile=NexusDocumentTextIndex.profile(item.mime,item.displayName);if(profile==null)return 0;
        try(DB helper=new DB(app)){return NexusDocumentTextIndex.completed(helper.getReadableDatabase(),item,profile);}
    }
    String completedDocumentPage(NexusRegistry.Item item,int count,int page)throws IOException{
        String profile=NexusDocumentTextIndex.profile(item.mime,item.displayName);
        if(profile==null)throw new IOException("Selected original has no document projection");
        try(DB helper=new DB(app)){return NexusDocumentTextIndex.completedPage(helper.getReadableDatabase(),item,profile,count,page);}
    }
    /** Actual native rich Word reader first logical page. Retrieve only a
     * bounded preview span from SQLite, never materialize an oversized
     * chapter in the gallery or infer text from a search excerpt. */
    String completedWordPreview(NexusRegistry.Item item,int characters){
        if(item==null||characters<1||!"application/vnd.openxmlformats-officedocument.wordprocessingml.document".equalsIgnoreCase(item.mime))return null;
        try(DB helper=new DB(app);Cursor row=helper.getReadableDatabase().rawQuery(
            "SELECT substr(book_text.body,1,?) FROM books b JOIN chapters c ON c.sha=b.sha JOIN book_text ON book_text.docid=c.rowid "+
            "WHERE b.sha=? AND b.source_location=? AND b.mime=? AND b.state IN ('complete','partial') AND b.next_chapter=b.chapter_count "+
            "AND c.chapter=0 AND c.source_method='native_text' AND c.coverage IN ('native_text','empty')",
            new String[]{Integer.toString(characters),item.sha256,Long.toString(item.locationId),item.mime})){
            return row.moveToFirst()&&!row.isNull(0)?row.getString(0):null;
        }
    }
    int completedPlainPages(String sha,long location){
        if(sha==null||!sha.matches("[a-f0-9]{64}")||location<0)return 0;
        DB helper=new DB(app);
        try{return completedPlainPages(helper.getReadableDatabase(),sha,location);}
        finally{helper.close();}
    }
    private static int completedPlainPages(SQLiteDatabase db,String sha){
        return completedPlainPages(db,sha,0);
    }
    private static int completedPlainPages(SQLiteDatabase db,String sha,long location){
        String query="SELECT b.chapter_count FROM books b WHERE b.sha=? AND lower(b.mime)='text/plain' "+
            "AND (?='0' OR b.source_location=?) "+
            "AND b.state IN ('complete','partial') AND b.chapter_count>0 AND b.next_chapter=b.chapter_count "+
            "AND b.chapter_count=(SELECT count(*) FROM chapters c JOIN book_text ON book_text.docid=c.rowid "+
            "WHERE c.sha=b.sha AND c.chapter>=0 AND c.chapter<b.chapter_count AND c.source_method='native_text' "+
            "AND c.coverage IN ('native_text','empty') AND c.characters BETWEEN 0 AND 32769)";
        try(Cursor row=db.rawQuery(query,new String[]{sha,Long.toString(location),Long.toString(location)})){
            return row.moveToFirst()?row.getInt(0):0;
        }
    }
    String completedPlainPage(String sha,long location,int count,int page)throws IOException{
        if(count<=0||page<0||page>=count)throw new IOException("Text page outside the completed index");
        DB helper=new DB(app);
        try(Cursor row=helper.getReadableDatabase().rawQuery(
            "SELECT book_text.body,c.characters FROM books b JOIN chapters c ON c.sha=b.sha "+
                "JOIN book_text ON book_text.docid=c.rowid WHERE b.sha=? AND lower(b.mime)='text/plain' "+
                "AND b.state IN ('complete','partial') AND b.chapter_count=? AND b.next_chapter=b.chapter_count "+
                "AND c.chapter=? AND c.source_method='native_text' AND c.coverage IN ('native_text','empty') "+
                "AND c.characters BETWEEN 0 AND 32769 AND (?='0' OR b.source_location=?)",
            new String[]{sha,Integer.toString(count),Integer.toString(page),Long.toString(location),Long.toString(location)})){
            if(!row.moveToFirst()||row.isNull(0))throw new IOException("Text index changed; reopen the original");
            String body=row.getString(0);
            if(body.length()!=row.getInt(1)||body.length()>PLAIN_PAGE+1)throw new IOException("Inconsistent indexed reading page");
            return body;
        }finally{helper.close();}
    }
    /** UTF-16 bounds for a page of exactly this completed projection.
     * Summing recorded lengths includes any surrogate carried into a page;
     * a nominal 32768-character stride alone is not a location proof. */
    long[] completedPlainBounds(String sha,long location,int count,int page)throws IOException{
        if(page<0||page>=count||count<=0)throw new IOException("Missing text page");
        DB helper=new DB(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT count(*),sum(x.characters),max(CASE WHEN x.chapter=? THEN x.characters ELSE NULL END) "+
            "FROM chapters x JOIN books b ON b.sha=x.sha JOIN book_text ON book_text.docid=x.rowid "+
            "WHERE b.sha=? AND lower(b.mime)='text/plain' AND b.state IN ('complete','partial') "+
            "AND b.chapter_count=? AND b.next_chapter=b.chapter_count AND x.chapter>=0 AND x.chapter<=? "+
            "AND x.characters BETWEEN 0 AND 32769 AND x.source_method='native_text' AND x.coverage IN ('native_text','empty') "+
            "AND (?='0' OR b.source_location=?)",
            new String[]{Integer.toString(page),sha,Integer.toString(count),Integer.toString(page),Long.toString(location),Long.toString(location)})){
            if(!c.moveToFirst()||c.getInt(0)!=page+1||c.isNull(2))throw new IOException("Text page changed");
            long end=c.getLong(1);
            return new long[]{end-c.getLong(2),end};
        }finally{helper.close();}
    }
    static long[] plainBounds(String text,int page)throws IOException{
        if(text==null||page<0||(long)page*PLAIN_PAGE>=text.length())throw new IOException("Missing text page");
        int start=page*PLAIN_PAGE;
        int end=(int)Math.min((long)text.length(),(long)start+PLAIN_PAGE);
        return new long[]{safePlainBoundary(text,start),safePlainBoundary(text,end)};
    }

    private void mark(String sha,String state,String error,int chapter,int total){
        DB helper=new DB(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            if(chapter>=0)db.execSQL("UPDATE books SET state=?,error=?,next_chapter=?,updated=? WHERE sha=?",
                new Object[]{state,error,chapter,System.currentTimeMillis(),sha});
            else db.execSQL("UPDATE books SET state=?,error=?,updated=? WHERE sha=?",
                new Object[]{state,error,System.currentTimeMillis(),sha});
            if(total>=0)db.execSQL("UPDATE books SET chapter_count=? WHERE sha=?",
                new Object[]{total,sha});
        }finally{helper.close();}
    }
    public boolean hasQueued(){
        DB helper=new DB(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT 1 FROM books WHERE state IN ('queued','running') LIMIT 1",null)){
            return c.moveToFirst();
        }finally{helper.close();}
    }
    /** Evidence from the exact selected private index row, not a guessed
     * raster coordinate or an external search result. Byte offsets are UTF-8
     * offsets in the indexed text, not positions in the rendered document. */
    public record Anchor(String matched,String excerpt,String method,String coverage,long byteOffset,int byteLength,int splitUnits){
        public Anchor(String matched,String excerpt,String method,String coverage,long byteOffset,int byteLength){
            this(matched,excerpt,method,coverage,byteOffset,byteLength,0);
        }
        public boolean crossesSection(){return splitUnits>0;}
    }
    static int[] firstBodySpan(String offsets){
        if(offsets==null||offsets.isBlank())return null;
        String[] parts=offsets.trim().split(" +");
        for(int i=0;i+3<parts.length;i+=4){
            try{
                int col=Integer.parseInt(parts[i]),start=Integer.parseInt(parts[i+2]),length=Integer.parseInt(parts[i+3]);
                if(col==2&&start>=0&&length>0&&length<=4096)return new int[]{start,length};
            }catch(NumberFormatException e){return null;}
        }
        return null;
    }
    // The longest supported query has at most 180 tokens. Stop once
    // the first complete phrase ends, even for overlapping repeated words.
    // A row that cannot supply a bounded complete span is a section match,
    // never a fabricated single-token highlight or a title match.
    private static final int OFFSET_PREFIX=256*1024;
    static int[] firstPhraseSpan(String offsets){
        if(offsets==null||offsets.isBlank())return null;
        boolean truncated=offsets.length()>OFFSET_PREFIX;
        StringTokenizer tokens=new StringTokenizer(offsets);
        int first=-1,end=-1,expected=0,position=-1;
        boolean matchedPosition=false;
        try{
            while(tokens.hasMoreTokens()){
                int column=Integer.parseInt(tokens.nextToken());
                int term=Integer.parseInt(tokens.nextToken());
                int start=Integer.parseInt(tokens.nextToken());
                int length=Integer.parseInt(tokens.nextToken());
                if(column!=2)continue;
                if(start<0||length<=0||term<0||start<position)return null;
                if(start!=position){
                    if(position>=0&&!matchedPosition)return first<0?null:new int[]{first,end-first};
                    position=start;matchedPosition=false;
                }
                if(!matchedPosition&&term==expected){
                    if(start<end)return null;
                    if(first<0)first=start;
                    end=Math.addExact(start,length);
                    expected++;matchedPosition=true;
                }
            }
            return first<0||truncated?null:new int[]{first,end-first};
        }catch(NoSuchElementException|NumberFormatException|ArithmeticException invalid){return null;}
    }
    /** Limit MATCH to reader-facing columns. The historic FTS4 schema
     * includes an indexed numeric ledger key; it is NOT book content.
     * Compute a preferred column per chapter before offset/limit, keeping
     * a single hit when both the heading and passage match. */
    static String matchedColumns(boolean oneChapter){
        return matchedColumns(oneChapter,false);
    }
    private static final String READING_SCOPE="reader_scope(entry) AS (SELECT rowid FROM chapters WHERE sha=? "+
        "AND chapter>=CAST(? AS INTEGER) AND chapter<CAST(? AS INTEGER))";
    private static String matchedColumns(boolean oneChapter,boolean scoped){
        String section=oneChapter?" AND docid=(SELECT rowid FROM chapters WHERE sha=? AND chapter=?)":"";
        if(scoped)section+=" AND docid IN (SELECT entry FROM reader_scope)";
        return "WITH "+(scoped?READING_SCOPE+", ":"")+"text_hits AS (SELECT docid AS chapter_row,2 AS field FROM book_text WHERE body MATCH ?"+section+
            " UNION ALL SELECT docid AS chapter_row,1 AS field FROM book_text WHERE title MATCH ?"+section+"), "+
            "preferred AS (SELECT chapter_row,max(field) AS field FROM text_hits GROUP BY chapter_row) ";
    }
    // TXT sections, PDF/comic pages and DOCX block ranges have synthetic
    // labels. They are useful in the reader, but are not original prose.
    private static final String READER_TITLE="(lower(b.mime)='application/epub+zip' AND "+
        "(c.declared_title=1 OR (c.declared_title IS NULL AND c.title!=('Chapter '||(c.chapter+1)))))";
    static final String READER_FIELD=" AND (preferred.field=2 OR "+READER_TITLE+")";
    private static String literalExcerpt(){
        return "CASE WHEN instr(book_text.body,?)=0 THEN substr(c.title,1,240) ELSE "+
            "substr(book_text.body,max(1,instr(book_text.body,?)-60),240) END";
    }

    public Anchor resolveHit(String sha,int chapter,String phrase){
        if(sha==null||!sha.matches("[a-f0-9]{64}")||chapter<0)return null;
        String query=phrase==null?"":phrase.trim();
        if(query.isEmpty()||query.length()>NexusPlainBoundary.LIMIT)return null;
        DB helper=new DB(app);SQLiteDatabase db=helper.getReadableDatabase();
        db.beginTransactionNonExclusive();
        try{
            Anchor result=null;
            if(NexusCjkTerms.contains(query)){
                String sql="SELECT c.source_method,c.coverage,"+literalExcerpt()+","+
                    "CASE WHEN instr(book_text.body,?)>0 THEN length(CAST(substr(book_text.body,1,instr(book_text.body,?)-1) AS BLOB)) ELSE -1 END "+
                     "FROM book_text JOIN chapters c ON book_text.docid=c.rowid JOIN books b ON c.sha=b.sha "+
                    "WHERE c.sha=? AND c.chapter=? AND (b.chapter_count<=0 OR c.chapter<b.chapter_count) AND "+
                    "(instr(book_text.body,?)>0 OR ("+READER_TITLE+" AND instr(c.title,?)>0))";
                try(Cursor c=db.rawQuery(sql,new String[]{query,query,query,query,sha,Integer.toString(chapter),query,query})){
                    if(c.moveToFirst()){
                        long offset=c.getLong(3);
                        result=new Anchor(offset>=0?query:"",c.getString(2),c.getString(0),c.getString(1),offset,
                            offset>=0?query.getBytes(java.nio.charset.StandardCharsets.UTF_8).length:0);
                    }
                }
            }else{
                String escaped="\""+query.replace("\"","\"\"")+"\"";
                String sql=matchedColumns(true)+
                    "SELECT c.rowid,c.source_method,c.coverage,substr(snippet(book_text,'','','…',preferred.field,36),1,512),"+
                    "CASE WHEN preferred.field=2 THEN substr(offsets(book_text),1,"+(OFFSET_PREFIX+1)+") END,preferred.field "+
                    "FROM book_text JOIN chapters c ON book_text.docid=c.rowid JOIN books b ON c.sha=b.sha "+
                    "JOIN preferred ON preferred.chapter_row=c.rowid "+
                    "WHERE c.sha=? AND c.chapter=? AND (b.chapter_count<=0 OR c.chapter<b.chapter_count) AND book_text MATCH ?";
                sql+=READER_FIELD;
                String number=Integer.toString(chapter);
                try(Cursor c=db.rawQuery(sql,new String[]{escaped,sha,number,escaped,sha,number,sha,number,escaped})){
                    if(c.moveToFirst()){
                        int[] span=firstPhraseSpan(c.getString(4));
                        String matched="";
                        if(span!=null&&span[1]<=4096){
                            try(Cursor bytes=db.rawQuery("SELECT substr(CAST(body AS BLOB),?,?) FROM book_text WHERE docid=?",
                                    new String[]{Long.toString((long)span[0]+1),Integer.toString(span[1]),Long.toString(c.getLong(0))})){
                                if(bytes.moveToFirst()){
                                    try{
                                        byte[] original=bytes.getBlob(0);
                                        if(original.length!=span[1])throw new IllegalStateException("Indexed body span changed");
                                        matched=java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                            .decode(java.nio.ByteBuffer.wrap(original)).toString();
                                    }catch(java.nio.charset.CharacterCodingException invalid){throw new IllegalStateException("Invalid indexed text span",invalid);}
                                }
                            }
                            if(matched.isEmpty())throw new IllegalStateException("Indexed body span unavailable");
                        }
                        long offset=span==null?(c.getInt(5)==1?-1L:-2L):span[0];
                        result=new Anchor(matched,c.getString(3),c.getString(1),c.getString(2),offset,span==null?0:span[1]);
                    }
                }
            }
            if(result==null)result=NexusPlainBoundary.resolve(db,sha,chapter,query);
            db.setTransactionSuccessful();
            return result;
        }finally{db.endTransaction();helper.close();}
    }
    public List<Hit> search(String phrase,int limit){return searchPage(phrase,0,limit);}
    public List<Hit> searchPage(String phrase,int offset,int limit){
        return searchPage(phrase,offset,limit,"Relevance","",null,null);
    }
    String searchViewStamp(){
        DB helper=new DB(app);
        try(Cursor row=helper.getReadableDatabase().rawQuery("SELECT epoch,revision FROM book_search_revision WHERE id=1",null)){
            if(!row.moveToFirst())throw new IllegalStateException("Missing book search frontier");
            return row.getString(0)+":"+row.getLong(1)+":"+new NexusRegistry(app).searchViewStamp();
        }finally{helper.close();}
    }
    /** Merge real in-section results and literal cross-section matches
     * before the shared sort and page boundary. Priority is one real body
     * match per section, then an adjacent literal stored at its start. */
    static String passageQuery(String query,boolean cjk,List<String> args){
        return passageQuery(query,cjk,args,false);
    }
    private static String passageQuery(String query,boolean cjk,List<String> args,boolean scoped){
        String edge=NexusPlainBoundary.union(query,cjk,args);
        if(scoped&&!edge.isEmpty())edge+=" AND e.left_id IN (SELECT entry FROM reader_scope)";
        String scope=scoped?" AND c.rowid IN (SELECT entry FROM reader_scope)":"";
        String prefix=cjk?("WITH "+(scoped?READING_SCOPE+", ":"")):matchedColumns(false,scoped)+", ";
        return prefix+"reader_passages AS ("+
            "SELECT c.rowid AS chapter_row,"+
            (cjk?literalExcerpt():"substr(snippet(book_text,'','','…',preferred.field,36),1,512)")+
            " AS passage,0 AS boundary FROM book_text JOIN chapters c ON book_text.docid=c.rowid JOIN books b ON c.sha=b.sha"+
            (cjk?"":" JOIN preferred ON preferred.chapter_row=c.rowid")+
            (cjk?" WHERE (c.rowid IN (SELECT docid FROM book_cjk WHERE book_cjk MATCH ?"+
                (scoped?" AND docid IN (SELECT entry FROM reader_scope)":"")+") OR c.cjk_ready=0 OR c.cjk_full=0) "+
                "AND (instr(book_text.body,?)>0 OR ("+READER_TITLE+" AND instr(c.title,?)>0))":
                " WHERE book_text MATCH ?"+READER_FIELD)+
            scope+edge+") ";
    }
    public List<Hit> searchPage(String phrase,int offset,int limit,String order,String literalName,Long minimum,Long maximum){
        if(!order.equals("Relevance")&&(!com.openlocal.office.core.FgDirectoryOrder.ORDERS.contains(order)||order.equals("Folder order")))
            throw new IllegalArgumentException("Unsupported book-text search order");
        if(literalName==null||literalName.length()>256||literalName.indexOf(0)>=0||minimum!=null&&minimum<0||maximum!=null&&maximum<0||
            minimum!=null&&maximum!=null&&minimum>maximum)throw new IllegalArgumentException("Invalid book-text metadata filter");
        if(limit<1||limit>100||offset<0)throw new IllegalArgumentException("Invalid search page");
        String sanitized=phrase==null?"":phrase.trim();
        if(sanitized.isEmpty()||sanitized.length()>NexusPlainBoundary.LIMIT)return Collections.emptyList();
        String escaped="\""+sanitized.replace("\"","\"\"")+"\"";
        ArrayList<Hit> found=new ArrayList<>();
        DB helper=new DB(app);
        boolean cjk=NexusCjkTerms.contains(sanitized);
        boolean metadata=!order.equals("Relevance")||!literalName.isEmpty()||minimum!=null||maximum!=null;
        ArrayList<String> args=new ArrayList<>(cjk?Arrays.asList(sanitized,sanitized,NexusCjkTerms.query(sanitized),sanitized,sanitized):Arrays.asList(escaped,escaped,escaped));
        // Default search, sort and size filters all use the indexed copy.
        // A missing bound row is not permission to open a different one.
        // For older indexes without a row, keep an unambiguous original
        // name or the sole remaining location. Explicit filename filters
        // can still find a different named copy and bind its displayed row.
        String selection=literalName.isEmpty()?
            "COALESCE(b.source_location,(SELECT CASE WHEN COUNT(*)=1 THEN MIN(other.id) "+
            "WHEN SUM(other.display_name=b.title)=1 THEN MIN(CASE WHEN other.display_name=b.title THEN other.id END) END "+
            "FROM registry.locations other WHERE other.sha256=c.sha))":
            "(SELECT COALESCE(MIN(CASE WHEN other.id=b.source_location THEN other.id END),MIN(other.id)) "+
            "FROM registry.locations other WHERE other.sha256=c.sha AND instr(nexus_fold_name(other.display_name),?)>0)";
        String sql=passageQuery(sanitized,cjk,args)+"SELECT c.sha,l.display_name,c.chapter,m.passage,m.boundary,l.id "+
            "FROM reader_passages m JOIN chapters c ON c.rowid=m.chapter_row JOIN books b ON c.sha=b.sha"+
            " JOIN registry.locations l ON l.sha256=c.sha AND l.id="+selection+
            (metadata?" JOIN registry.originals o ON o.sha256=c.sha":"")+
            " WHERE c.chapter>=0 AND (b.chapter_count<=0 OR c.chapter<b.chapter_count)"+
            " AND (c.source_method<>'native_projection_v1' OR (l.id=b.source_location AND EXISTS("+
            "SELECT 1 FROM native_document_index d WHERE d.sha=c.sha AND d.location=l.id AND d.ready=1 "+
            "AND (d.profile NOT IN ('native_projection_v1:grid_xlsx','native_projection_v1:grid_csv','native_projection_v1:grid_xls') OR "+
            "EXISTS(SELECT 1 FROM native_grid_locations g WHERE g.sha=c.sha AND g.chapter=c.chapter)))))";
        if(!literalName.isEmpty())args.add(com.openlocal.office.core.FgFilenameSearch.fold(literalName));
        if(minimum!=null){sql+=" AND o.byte_length>=CAST(? AS INTEGER)";args.add(minimum.toString());}
        if(maximum!=null){sql+=" AND o.byte_length<=CAST(? AS INTEGER)";args.add(maximum.toString());}
        sql+=" ORDER BY "+(order.equals("Relevance")?"b.updated DESC,c.sha":
            com.openlocal.office.core.FgDirectoryOrder.files(order,"l.display_name","o.byte_length","NULL","c.sha"))+",c.chapter LIMIT ? OFFSET ?";
        args.add(Integer.toString(limit));args.add(Integer.toString(offset));
        try{
            SQLiteDatabase indexed=helper.getReadableDatabase();
            // A dedicated read-only connection avoids changing the live
            // index writer's WAL mode when attaching registry metadata.
            SQLiteDatabase db=SQLiteDatabase.openDatabase(indexed.getPath(),null,SQLiteDatabase.OPEN_READONLY);
            try{
                if(!literalName.isEmpty())
                    db.setCustomScalarFunction("nexus_fold_name",com.openlocal.office.core.FgFilenameSearch::fold);
                db.execSQL("ATTACH DATABASE ? AS registry",new Object[]{new NexusRegistry(app).searchDatabase().toURI().toASCIIString()+"?mode=ro"});
                try(Cursor c=db.rawQuery(sql,args.toArray(new String[0]))){
                    while(c.moveToNext())found.add(new Hit(c.getString(0),c.getString(1),c.getString(3),c.getInt(2),c.getInt(4)!=0,c.getLong(5)));
                }
            }finally{db.close();}
        }finally{helper.close();}
        return found;
    }
    /** Same body/title precedence, phrase, CJK and cross-page semantics
     * as Library. Bind the *open* original and section range before paging
     * instead of filtering the first page of a whole-Library search. */
    List<Hit> inside(NexusRegistry.Item selected,String query,int first,int until,boolean reverse,
                     int limit,android.os.CancellationSignal signal){
        signal.throwIfCanceled();
        DB helper=new DB(app);
        try{return inside(helper.getReadableDatabase(),selected,query,first,until,reverse,limit,signal);}
        finally{helper.close();}
    }
    static List<Hit> inside(SQLiteDatabase db,NexusRegistry.Item selected,String query,int first,int until,
                            boolean reverse,int limit,android.os.CancellationSignal signal){
        if(selected.locationId<1||!privateTextSupported(selected)||query==null||query.isBlank()||
                query.length()>NexusPlainBoundary.LIMIT||query.indexOf(0)>=0||
                first<0||until<=first||limit<1||limit>100)throw new IllegalArgumentException("Invalid reader search");
        signal.throwIfCanceled();
        String profile=NexusDocumentTextIndex.profile(selected.mime,selected.displayName);
        NexusDocumentTextIndex.Binding authority=NexusDocumentTextIndex.binding(db,selected.sha256);
        if(profile==null?authority!=null:!NexusDocumentTextIndex.same(authority,selected,profile)||!authority.ready())
            return new ArrayList<>();
        boolean cjk=NexusCjkTerms.contains(query);
        String quoted="\""+query.replace("\"","\"\"")+"\"";
        ArrayList<String> args=new ArrayList<>(Arrays.asList(selected.sha256,Integer.toString(first),Integer.toString(until)));
        args.addAll(cjk?Arrays.asList(query,query,NexusCjkTerms.query(query),query,query):Arrays.asList(quoted,quoted,quoted));
        String sql=passageQuery(query,cjk,args,true)+"SELECT c.chapter,m.passage,m.boundary FROM reader_passages m "+
            "JOIN chapters c ON c.rowid=m.chapter_row JOIN books b ON c.sha=b.sha WHERE c.sha=? "+
            "AND (b.chapter_count<=0 OR c.chapter<b.chapter_count) "+
            (NexusSpreadsheetTextIndex.grid(profile)?"AND EXISTS(SELECT 1 FROM native_grid_locations g WHERE g.sha=c.sha AND g.chapter=c.chapter) ":"")+
            "ORDER BY c.chapter "+(reverse?"DESC":"ASC")+" LIMIT ?";
        args.add(selected.sha256);args.add(Integer.toString(limit));
        ArrayList<Hit> rows=new ArrayList<>();
        try(Cursor c=db.rawQuery(sql,args.toArray(new String[0]),signal)){
            while(c.moveToNext()){
                signal.throwIfCanceled();
                rows.add(new Hit(selected.sha256,selected.displayName,c.getString(1),c.getInt(0),c.getInt(2)!=0,selected.locationId));
            }
        }
        return rows;
    }
}
