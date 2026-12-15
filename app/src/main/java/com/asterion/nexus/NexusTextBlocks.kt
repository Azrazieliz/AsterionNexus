package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/**
 * Sparse, revision-bound index into the original UTF-8 bytes. No decoded
 * copy of the book is persisted here. A whole-source digest is required
 * before the first range is admitted; each later read checks its own digest.
 * The block sizes govern working memory and preemption, not document size.
 */
internal object NexusTextBlocks {
    private const val BLOCK_BYTES=64*1024
    private const val LINES_PER_BLOCK=256
    data class Block(val first:Int,val after:Int,val start:Long,val end:Long,
                     val startChar:Long,val endChar:Long,val hash:String,val split:Boolean){
        init{
            require(first>=0 && after>first && after-first<=LINES_PER_BLOCK &&
                start>=0 && end>start && end-start<=BLOCK_BYTES &&
                startChar>=0 && endChar>startChar && endChar-startChar<=end-start &&
                hash.matches(Regex("[0-9a-f]{64}")))
        }
        val key get()="utf8-block/1:"+start+":"+end+":"+hash
    }
    data class Position(val bytes:Long,val chars:Long){
        init{ require(bytes>=0 && chars>=0 && bytes>=chars) }
        fun after(text:String)=Position(Math.addExact(bytes,text.toByteArray(Charsets.UTF_8).size.toLong()),
            Math.addExact(chars,text.length.toLong()))
    }
    data class Span(val origin:Position,val sourceEnd:Position,val draft:Position,val draftEnd:Position)

    fun install(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE text_scans(run TEXT PRIMARY KEY,source_sha TEXT NOT NULL,
            length INTEGER NOT NULL,total INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE text_blocks(run TEXT NOT NULL,first_part INTEGER NOT NULL,
            after_part INTEGER NOT NULL,start_byte INTEGER NOT NULL,end_byte INTEGER NOT NULL,
            start_char INTEGER NOT NULL,end_char INTEGER NOT NULL,hash TEXT NOT NULL,split INTEGER NOT NULL,
            draft_bytes INTEGER,draft_chars INTEGER,PRIMARY KEY(run,first_part),UNIQUE(run,after_part))""")
        db.execSQL("""CREATE TABLE prose_text_offsets(run TEXT NOT NULL, part INTEGER NOT NULL,
            source_first INTEGER NOT NULL,source_after INTEGER NOT NULL,source_char INTEGER NOT NULL,source_end INTEGER NOT NULL,
            draft_first INTEGER NOT NULL,draft_after INTEGER NOT NULL,draft_char INTEGER NOT NULL,draft_end INTEGER NOT NULL,
            PRIMARY KEY(run,part))""")
        db.execSQL("CREATE INDEX prose_text_source_at ON prose_text_offsets(run,source_end)")
        db.execSQL("CREATE INDEX prose_text_draft_at ON prose_text_offsets(run,draft_end)")
    }

    private fun checkStop(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
    }

    private fun decode(bytes:ByteArray,length:Int)=Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes,0,length)).toString()
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun digest(bytes:ByteArray,size:Int):String {
        val md=MessageDigest.getInstance("SHA-256");md.update(bytes,0,size)
        return hex(md.digest())
    }

    /** Keep the existing paragraph boundaries, including CRLF. A final LF
     * does not invent an additional empty source paragraph. */
    fun lines(text:String):Sequence<String> = sequence {
        var at=0
        while(at<text.length){
            val next=text.indexOf('\n',at)
            val end=if(next<0)text.length else next+1
            yield(text.substring(at,end))
            at=end
        }
    }

    private fun cut(data:ByteArray,count:Int):Int {
        var last=0;var lines=0
        for(i in 0 until minOf(count,BLOCK_BYTES)){
            if(data[i].toInt()==10){
                last=i+1
                if(++lines==LINES_PER_BLOCK)return last
            }
        }
        if(count<=BLOCK_BYTES)return count
        if(last>0)return last
        // A single unbroken paragraph is larger than a worker range.
        // Prefer a sentence boundary, then any safe code point. Never
        // split a UTF-8 continuation or the two bytes of a CRLF pair.
        var end=BLOCK_BYTES
        while(end>0 && (data[end].toInt() and 0xc0)==0x80)end--
        if(end>0 && data[end-1].toInt()==13 && data[end].toInt()==10)end--
        for(i in end downTo maxOf(3,end*3/4)){
            val lastByte=data[i-1].toInt() and 255
            if(lastByte==32||lastByte==63||lastByte==33||lastByte==13||lastByte==9 ||
                (data[i-3].toInt() and 255)==0xe3 && (data[i-2].toInt() and 255)==0x80 && lastByte==0x82 ||
                (data[i-3].toInt() and 255)==0xef && (data[i-2].toInt() and 255)==0xbc && (lastByte==0x81||lastByte==0x9f))return i
        }
        require(end>0){"Malformed UTF-8 text"}
        return end
    }

    fun scan(input:InputStream,bytes:Long,source:String,stop:()->Boolean,
             terms:Map<String,String> = emptyMap(),emit:(Block)->Unit):Int {
        require(bytes>0)
        val full=MessageDigest.getInstance("SHA-256")
        // A text block is also a translation boundary. Observe at least one
        // whole approved spelling beyond a prospective hard cut (plus an
        // incomplete UTF-8 scalar). Never charge or hash that lookahead twice.
        val lookahead=terms.keys.maxOfOrNull { name->
            require(name.length in 1..512)
            name.toByteArray(Charsets.UTF_8).size
        } ?: 0
        val data=ByteArray(BLOCK_BYTES+if(lookahead==0)1 else lookahead+4)
        var held=0;var eof=false;var position=0L;var chars=0L;var first=0
        var split=false
        while(true){
            checkStop(stop)
            while(!eof && held<data.size){
                val n=input.read(data,held,data.size-held)
                if(n<0){eof=true;break}
                check(n>0 && n<=bytes-position-held){"The text original changed."}
                held+=n
                if(held<data.size)checkStop(stop)
            }
            if(held==0)break
            var size=cut(data,held)
            var decoded=decode(data,size)
            if(lookahead>0 && size<held && !decoded.endsWith('\n') && !decoded.endsWith('\r')){
                var through=held
                if(!eof){
                    through--
                    while(through>size && (data[through].toInt() and 0xc0)==0x80)through--
                }
                check(through>=size)
                val observed=decode(data,through)
                val boundary=decoded.length
                NexusLorePolicy.occurrences(observed,terms){first,after,_->
                    if(first<boundary && boundary<after){
                        check(first>0)
                        decoded=observed.substring(0,first)
                        size=decoded.toByteArray(Charsets.UTF_8).size
                    }
                }
            }
            val end=Math.addExact(position,size.toLong())
            val after=Math.addExact(first,lines(decoded).count())
            val endChar=Math.addExact(chars,decoded.length.toLong())
            // Only unchanged physical paragraph ordinals may consume prior
            // paragraph corrections. Split continuations use byte identities.
            if(end<bytes&&!decoded.endsWith('\n'))split=true
            val block=Block(first,after,position,end,chars,endChar,digest(data,size),split)
            full.update(data,0,size)
            emit(block)
            data.copyInto(data,0,size,held)
            held-=size
            first=after;position=end;chars=endChar
        }
        check(position==bytes && hex(full.digest())==source){"Could not verify all text source bytes."}
        return first
    }

    fun read(input:InputStream,block:Block,stop:()->Boolean):String {
        var skip=block.start
        while(skip>0){
            checkStop(stop)
            val n=input.skip(skip)
            if(n==0L){check(input.read()>=0){"Missing text range."};skip--}
            else{check(n in 1..skip);skip-=n}
        }
        val data=ByteArray((block.end-block.start).toInt())
        var at=0
        while(at<data.size){
            checkStop(stop)
            val n=input.read(data,at,data.size-at)
            check(n>0){"Text range was truncated."}
            at+=n
        }
        check(digest(data,data.size)==block.hash){"The exact source paragraph range changed."}
        val text=decode(data,data.size)
        check(text.length.toLong()==block.endChar-block.startChar && lines(text).count()==block.after-block.first)
        return text
    }

    class Index(private val db:SQLiteDatabase,val run:String) {
        fun prepare(item:NexusRegistry.Item,open:()->InputStream,stop:()->Boolean,
                    terms:Map<String,String> = emptyMap()):Int {
            db.rawQuery("SELECT total FROM text_scans WHERE run=? AND source_sha=? AND length=?",
                arrayOf(run,item.sha256,item.length.toString())).use { row->
                if(row.moveToFirst())return row.getInt(0).also{check(it>0)}
            }
            checkStop(stop)
            clear(db,run)
            val batch=ArrayList<Block>(64)
            fun flush(){
                if(batch.isEmpty())return
                checkStop(stop)
                db.beginTransactionNonExclusive()
                try{
                    db.compileStatement("""INSERT INTO text_blocks(run,first_part,after_part,start_byte,end_byte,
                            start_char,end_char,hash,split) VALUES(?,?,?,?,?,?,?,?,?)""").use { insert->
                        for(b in batch){
                            insert.bindString(1,run);insert.bindLong(2,b.first.toLong());insert.bindLong(3,b.after.toLong())
                            insert.bindLong(4,b.start);insert.bindLong(5,b.end);insert.bindLong(6,b.startChar)
                            insert.bindLong(7,b.endChar);insert.bindString(8,b.hash);insert.bindLong(9,if(b.split)1L else 0L)
                            insert.executeInsert()
                        }
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                batch.clear()
            }
            val total=open().use{input->
                scan(input,item.length,item.sha256,stop,terms){ block->
                    batch.add(block)
                    if(batch.size==64)flush()
                }
            }
            flush()
            checkStop(stop)
            // No visible plan until the full stream matches the registry.
            db.execSQL("INSERT INTO text_scans(run,source_sha,length,total) VALUES(?,?,?,?)",
                arrayOf(run,item.sha256,item.length,total))
            return total
        }

        fun block(first:Int):Block=db.rawQuery("""SELECT after_part,start_byte,end_byte,start_char,end_char,hash,split
            FROM text_blocks WHERE run=? AND first_part=?""",arrayOf(run,first.toString())).use { row->
            check(row.moveToFirst()){"Missing exact source range. Reopen the original."}
            Block(first,row.getInt(0),row.getLong(1),row.getLong(2),row.getLong(3),row.getLong(4),row.getString(5),row.getInt(6)==1)
        }
        fun outputAt(first:Int):Position? {
            if(first==0)return Position(0,0)
            return db.rawQuery("""SELECT draft_bytes,draft_chars FROM text_blocks WHERE run=? AND after_part=?""",
                arrayOf(run,first.toString())).use{row->
                    if(!row.moveToFirst()||row.isNull(0)||row.isNull(1))null else Position(row.getLong(0),row.getLong(1))
                }
        }
        fun seal(block:Block,at:Position) {
            val old=outputAt(block.after)
            check(old==null||old==at){"The retained draft range changed. No mixed draft was created."}
            db.execSQL("UPDATE text_blocks SET draft_bytes=?,draft_chars=? WHERE run=? AND first_part=? AND hash=?",
                arrayOf(at.bytes,at.chars,run,block.first,block.hash))
            check(outputAt(block.after)==at)
        }
    }

    fun clear(db:SQLiteDatabase,run:String) {
        db.delete("text_scans","run=?",arrayOf(run))
        db.delete("text_blocks","run=?",arrayOf(run))
    }
}
