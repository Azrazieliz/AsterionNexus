package com.asterion.nexus;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.openlocal.office.core.FgFilenameSearch;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import com.asterion.nexus.NexusRegistry.RemoteLocation;

/** An offline approval belongs to a remote object, not every copy of a digest.
 * A local download is not an independent cloud publication/readback proof. */
final class NexusOfflinePins {
    private static final String COLUMNS="account,fs_id,path,bytes,remote_md5,sha256,pinned,verified_at";
    private NexusOfflinePins(){}

    static boolean same(RemoteLocation a,RemoteLocation b){
        return a==b || (a!=null && b!=null && a.account.equals(b.account) && a.fsId==b.fsId &&
            a.path.equals(b.path) && a.length==b.length && a.md5.equals(b.md5) &&
            a.sha256.equals(b.sha256) && a.pinned==b.pinned && a.verifiedAt==b.verifiedAt);
    }

    static String origin(String account,long id){
        return NexusOriginalStore.sourceKey("terabox:"+account+":"+id);
    }

    static final class Approval {
        final String account,path,md5;
        final long fsId;
        final RemoteLocation prior;
        final NexusRegistry.Item restoring;
        final BooleanSupplier stopped;

        Approval(String account,long fsId,String path,String md5,RemoteLocation prior,NexusRegistry.Item restoring,BooleanSupplier stopped){
            this.account=account;this.fsId=fsId;this.path=path;this.md5=md5;this.prior=prior;this.stopped=stopped;
            this.restoring=restoring;
        }

        // Called in the SAME transaction as local registration. In particular,
        // never revive a pin removed by the owner while a transfer was active.
        void record(SQLiteDatabase db,NexusOriginalStore.VerifiedFile bytes)throws IOException{
            RemoteLocation current;
            try(Cursor c=db.rawQuery("SELECT "+COLUMNS+" FROM remote_locations WHERE account=? AND fs_id=?",
                    new String[]{account,Long.toString(fsId)})){
                current=c.moveToFirst()?new RemoteLocation(c):null;
            }
            if(!same(prior,current) || (current!=null &&
                    (!current.sha256.equals(bytes.sha256)||current.length!=bytes.length||
                     (!current.md5.isEmpty()&&!md5.isEmpty()&&!current.md5.equals(md5)))))
                throw new IOException("The selected offline copy changed. Choose it again.");
            if(restoring!=null)try(Cursor c=db.rawQuery("SELECT 1 FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
                    "WHERE l.id=? AND l.sha256=? AND l.source_kind=? AND l.account_key=? AND o.byte_length=?",
                    new String[]{Long.toString(restoring.locationId),bytes.sha256,restoring.sourceKind,
                        restoring.accountKey,Long.toString(bytes.length)})){
                if(!c.moveToFirst()||!bytes.sha256.equals(restoring.sha256)||bytes.length!=restoring.length)
                    throw new IOException("Selected original changed during offline recovery");
            }
            try(Cursor c=db.rawQuery("SELECT 1 FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
                    "WHERE l.sha256=? AND l.source_kind='terabox' AND l.account_key=? AND l.origin_key=? AND o.byte_length=?",
                    new String[]{bytes.sha256,account,origin(account,fsId),Long.toString(bytes.length)})){
                if(!c.moveToFirst())throw new IOException("Could not register the selected offline copy");
            }
            long stamp=System.currentTimeMillis();
            if(current!=null)stamp=Math.max(stamp,Math.addExact(current.verifiedAt,1));
            ContentValues row=new ContentValues();
            row.put("account",account);row.put("fs_id",fsId);row.put("path",path);row.put("bytes",bytes.length);
            row.put("remote_md5",md5.isEmpty()&&current!=null?current.md5:md5);
            row.put("sha256",bytes.sha256);row.put("pinned",1);row.put("verified_at",stamp);
            if(stopped.getAsBoolean())throw new InterruptedIOException("Offline pin stopped");
            if(db.insertWithOnConflict("remote_locations",null,row,SQLiteDatabase.CONFLICT_REPLACE)<0)
                throw new IOException("Could not retain the selected offline copy");
        }
    }

    static RemoteLocation exactDownload(SQLiteDatabase db,NexusRegistry.Item item){
        if(item==null||!"terabox".equals(item.sourceKind))return null;
        try(Cursor c=db.rawQuery("SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at,l.origin_key "+
            "FROM locations l JOIN remote_locations r ON r.account=l.account_key AND r.sha256=l.sha256 "+
            "WHERE l.id=? AND l.sha256=? AND l.account_key=? AND l.source_kind='terabox' AND r.bytes=? AND r.pinned=1",
            new String[]{Long.toString(item.locationId),item.sha256,item.accountKey,Long.toString(item.length)})){
            while(c.moveToNext()){
                RemoteLocation row=new RemoteLocation(c);
                if(origin(row.account,row.fsId).equals(c.getString(8)))return row;
            }
            return null;
        }
    }

    static boolean unpin(SQLiteDatabase db,RemoteLocation chosen){
        if(chosen==null||!chosen.pinned)return false;
        ContentValues update=new ContentValues();
        update.put("pinned",0);
        return db.update("remote_locations",update,"account=? AND fs_id=? AND pinned=1 AND path=? "+
                "AND bytes=? AND remote_md5=? AND sha256=? AND verified_at=?",
                new String[]{chosen.account,Long.toString(chosen.fsId),chosen.path,Long.toString(chosen.length),
                    chosen.md5,chosen.sha256,Long.toString(chosen.verifiedAt)})==1;
    }

    static final class Page {
        final List<RemoteLocation> rows;
        final boolean previous,next;
        Page(List<RemoteLocation> rows,boolean previous,boolean next){
            this.rows=rows;this.previous=previous;this.next=next;
        }
    }
    static Page page(SQLiteDatabase db,String query,RemoteLocation edge,boolean before,int size){
        if(size<1||size>200||(edge==null&&before))throw new IllegalArgumentException("Invalid offline page");
        List<String> args=new ArrayList<>();
        String where="pinned=1";
        if(!query.isBlank()){
            where+=" AND instr(nexus_fold_name(path),?)>0";
            args.add(FgFilenameSearch.fold(query.trim()));
        }
        if(edge!=null){
            String key=before?"<":">",time=before?">":"<";
            where+=" AND (verified_at"+time+"? OR (verified_at=? AND (account"+key+"? OR (account=? AND fs_id"+key+"?))))";
            args.add(Long.toString(edge.verifiedAt));args.add(Long.toString(edge.verifiedAt));
            args.add(edge.account);args.add(edge.account);args.add(Long.toString(edge.fsId));
        }
        String order=before?"verified_at ASC,account DESC,fs_id DESC":"verified_at DESC,account ASC,fs_id ASC";
        args.add(Integer.toString(size+1));
        List<RemoteLocation> rows=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT "+COLUMNS+" FROM remote_locations WHERE "+where+" ORDER BY "+order+" LIMIT ?",
                args.toArray(new String[0]))){
            while(c.moveToNext())rows.add(new RemoteLocation(c));
        }
        boolean more=rows.size()>size;
        if(more)rows.remove(size);
        if(before)Collections.reverse(rows);
        return new Page(rows,before?more:edge!=null,before?edge!=null:more);
    }
}
