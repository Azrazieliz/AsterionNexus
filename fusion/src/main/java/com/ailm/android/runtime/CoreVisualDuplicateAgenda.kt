package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase

/** A transformed pair is independent unresolved work. One inaccessible or
 * unconfirmed pair must never stop discovery of other peers of either
 * original. The exact source revisions remain the only work identity. */
internal class CoreVisualDuplicateAgenda(private val db:SQLiteDatabase) {
    data class PairWork(val image:Int,val sha:String,val peer:Int,val peerSha:String)
    init {
        db.execSQL("""CREATE TABLE IF NOT EXISTS core_visual_cleanup_pairs(
            image INTEGER NOT NULL,sha TEXT NOT NULL,peer INTEGER NOT NULL,peer_sha TEXT NOT NULL,
            attempts INTEGER NOT NULL,retry_at INTEGER NOT NULL,PRIMARY KEY(image,peer))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_visual_cleanup_pair_due ON core_visual_cleanup_pairs(retry_at,image,peer)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_visual_cleanup_turn(slot INTEGER PRIMARY KEY CHECK(slot=1),prefer_retry INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO core_visual_cleanup_turn VALUES(1,1)")
    }
    private fun pair(a:Int,sha:String,b:Int,other:String)=if(a<b)PairWork(a,sha,b,other)else PairWork(b,other,a,sha)
    private fun args(p:PairWork)=arrayOf(p.image.toString(),p.sha,p.peer.toString(),p.peerSha)
    fun contains(a:Int,sha:String,b:Int,other:String)=db.rawQuery(
        "SELECT 1 FROM core_visual_cleanup_pairs WHERE image=? AND sha=? AND peer=? AND peer_sha=?",args(pair(a,sha,b,other))).use{it.moveToFirst()}
    fun defer(a:Int,sha:String,b:Int,other:String,now:Long):Long{
        val p=pair(a,sha,b,other)
        val old=db.rawQuery("SELECT attempts FROM core_visual_cleanup_pairs WHERE image=? AND sha=? AND peer=? AND peer_sha=?",args(p))
            .use{if(it.moveToFirst())it.getLong(0)else 0L}
        val attempts=(old+1).coerceAtMost(Long.MAX_VALUE-1)
        val delay=(15*60_000L shl (attempts-1).coerceIn(0,7).toInt()).coerceAtMost(24*60*60_000L)
        val due=now.coerceAtMost(Long.MAX_VALUE-delay)+delay
        db.execSQL("INSERT OR REPLACE INTO core_visual_cleanup_pairs VALUES(?,?,?,?,?,?)",
            arrayOf(p.image,p.sha,p.peer,p.peerSha,attempts,due))
        return due
    }
    fun clear(p:PairWork){db.delete("core_visual_cleanup_pairs","image=? AND sha=? AND peer=? AND peer_sha=?",args(p))}
    fun due(now:Long):PairWork?=db.rawQuery("SELECT image,sha,peer,peer_sha FROM core_visual_cleanup_pairs WHERE retry_at<=? ORDER BY retry_at,image,peer LIMIT 1",
        arrayOf(now.toString())).use{if(it.moveToFirst())PairWork(it.getInt(0),it.getString(1),it.getInt(2),it.getString(3))else null}
    fun earliest():Long?=db.rawQuery("SELECT MIN(retry_at) FROM core_visual_cleanup_pairs",null)
        .use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
    fun preferRetry()=db.rawQuery("SELECT prefer_retry FROM core_visual_cleanup_turn WHERE slot=1",null).use{it.moveToFirst()&&it.getInt(0)!=0}
    fun turn(retry:Boolean){db.execSQL("UPDATE core_visual_cleanup_turn SET prefer_retry=? WHERE slot=1",arrayOf(if(retry)1 else 0))}
}
