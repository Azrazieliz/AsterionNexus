package com.asterion.nexus

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import com.openlocal.office.core.FgDirectoryOrder
import com.openlocal.office.core.FgFilenameSearch
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine

/** One viewport's temporary directory observation, never a source registration,
 * authorization, alternate Library or copy of the originals. Rows are identified
 * by SAF document id, and pass through the same revision checks when opened. */
internal class NexusDeviceFolderSpool(
    private val context:Context,private val tree:Uri,private val folder:String,private val physicalPath:String,
    private val epoch:String
) {
    data class View(val query:String,val filter:NexusFolderMetadataFilter,val order:String){
        init { require(order in NexusFolderViewPolicy.orders) }
        val sorted get()=order!="Folder order"
    }
    data class Window(val rows:List<DeviceChild>,val span:NexusDeviceSpan,val seen:Int,
                      val layout:NexusFolderPolicy.PhysicalLayout,val hasFiles:Boolean)
    data class Images(val rows:List<DeviceChild>,val before:Int,val more:Boolean)
    data class Selection(val rows:List<DeviceChild>,val missing:Int)
    class SelectionTooLarge:IOException("Select a smaller set or narrow the folder filter.")
    data class Queue(val token:String,val chosen:NexusFileOpen.PlaybackItem)
    private val gate=Mutex()
    @Volatile private var retired=false
    private var dbFile:File?=null
    private var database:SQLiteDatabase?=null
    private var seen=0
    private var complete=false
    private var hasFiles=false
    private var layout=NexusFolderPolicy.PhysicalLayout.MIXED
    private var active:View?=null
    private var projected=0
    private var matching=0

    private fun checkOwner(signal:CancellationSignal){
        signal.throwIfCanceled()
        if(retired||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
        val grant=NexusSourceRegistry(context).connections()[tree]
        if(grant!=epoch||!NexusDeviceOrganization.hasRead(context,tree))
            throw SecurityException("Folder access changed. Reopen the connected folder.")
    }

    // A single composition may have a Gallery seek, edge paging and an action
    // competing. Queue by cancellable ownership, not a waiting thread per call.
    private suspend fun <T> read(action:(SQLiteDatabase,CancellationSignal)->T):T=gate.withLock{
        withContext(Dispatchers.IO){
            suspendCancellableCoroutine { continuation->
                val signal=CancellationSignal()
                continuation.invokeOnCancellation{signal.cancel()}
                continuation.resumeWith(runCatching{
                    checkOwner(signal)
                    val result=action(database?:open(),signal)
                    checkOwner(signal)
                    result
                })
            }
        }
    }
    private fun open():SQLiteDatabase{
        val file=freshFile(context.cacheDir)
        var opened:SQLiteDatabase?=null
        try{
            val db=SQLiteDatabase.openOrCreateDatabase(file,null)
            opened=db
            db.disableWriteAheadLogging()
            db.execSQL("CREATE TABLE docs(n INTEGER PRIMARY KEY,id TEXT NOT NULL UNIQUE,name TEXT NOT NULL,folded TEXT NOT NULL,mime TEXT NOT NULL,size INTEGER NOT NULL,modified INTEGER NOT NULL,folder INTEGER NOT NULL,path TEXT NOT NULL,version TEXT NOT NULL UNIQUE,image TEXT UNIQUE,kind TEXT NOT NULL)")
            db.execSQL("CREATE TABLE shown(ord INTEGER PRIMARY KEY,src INTEGER NOT NULL UNIQUE,kind TEXT NOT NULL)")
            db.execSQL("CREATE INDEX media ON shown(kind,ord)")
            dbFile=file
            database=db
            return db
        }catch(e:Throwable){
            try{opened?.close()}finally{discard(file)}
            throw e
        }
    }
    fun retire(){
        retired=true
        // Never block Compose disposal on a remote document provider.
        disposal.launch{
            gate.withLock{
                try{database?.close()}finally{dbFile?.let{discard(it)}}
            }
        }
    }
    private fun allowGrowth(db:SQLiteDatabase){
        val file=requireNotNull(dbFile)
        val room=NexusPhoneBudget.spendable(file)/4
        if(room<db.pageSize*4)throw IOException("Folder view needs temporary storage. Free space and retry.")
        db.setMaximumSize(file.length()+room)
    }

    private fun more(db:SQLiteDatabase,signal:CancellationSignal){
        checkOwner(signal)
        val page=deviceChildren(context,tree,folder,seen,signal)
        if(page.rows.isEmpty()&&page.more)throw IOException("Folder page did not advance. Refresh the folder.")
        val through=Math.addExact(seen,page.rows.size)
        val files=page.rows.filterNot{it.folder}.map{physicalPath+"/"+it.name to it.resolved}
        val observed=NexusFolderPolicy.physicalLayout(physicalPath,files,page.rows.size-files.size)
        checkOwner(signal)
        allowGrowth(db)
        db.beginTransaction()
        try{
            db.compileStatement("INSERT INTO docs VALUES(?,?,?,?,?,?,?,?,?,?,?,?)").use{write->
                page.rows.forEachIndexed{index,row->
                    signal.throwIfCanceled()
                    write.clearBindings()
                    write.bindLong(1,seen.toLong()+index+1)
                    write.bindString(2,row.id);write.bindString(3,row.name)
                    write.bindString(4,NexusDeviceSpan.fold(row.name));write.bindString(5,row.mime)
                    write.bindLong(6,row.size);write.bindLong(7,row.modified)
                    write.bindLong(8,if(row.folder)1L else 0L)
                    write.bindString(9,row.uri.toString());write.bindString(10,row.version)
                    row.imageKey?.let{write.bindString(11,it)}?:write.bindNull(11)
                    write.bindString(12,if(row.folder)"" else row.resolved.substringBefore('/'))
                    write.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        }catch(changed:SQLiteConstraintException){
            throw IOException("Folder changed during paging. Refresh the folder.",changed)
        }finally{db.endTransaction()}
        layout=NexusFolderPolicy.stableLayout(layout.takeIf{hasFiles},observed,files.isNotEmpty())
        hasFiles=hasFiles||files.isNotEmpty()
        seen=through
        complete=!page.more
    }

    /** A sort is global or it isn't a sort. Only metadata passes through
     * the provider window. Ordered, filtered ordinals are dense, so every
     * subsequent lookup uses a range or identity rather than deep OFFSET. */
    private fun project(db:SQLiteDatabase,signal:CancellationSignal,view:View,progress:(Int)->Unit={}){
        if(view.sorted)while(!complete){
            more(db,signal)
            if(complete||seen%(NexusDeviceSpan.PAGE*8)==0)progress(seen)
        }
        val restart=view!=active
        if(!restart&&projected==seen)return
        val where=arrayListOf("n>?")
        val args=arrayListOf<Any>(if(restart)0 else projected)
        val bindings=arrayListOf<String>()
        if(view.query.isNotBlank())where+=FgFilenameSearch.Field.DEVICE_FOLDER.match(view.query,bindings)
        // The separate metadata name is an explicit literal, not a token query.
        if(view.filter.name.isNotEmpty())where+=FgFilenameSearch.Field.DEVICE_FOLDER.literal(view.filter.name,bindings)
        args.addAll(bindings)
        view.filter.minimum?.let{where+="(folder=1 OR size>=?)";args+=it}
        view.filter.maximum?.let{where+="(folder=1 OR (size>=0 AND size<=?))";args+=it}
        val order=if(view.sorted)FgDirectoryOrder.orderBy(view.order) else "n"
        signal.throwIfCanceled()
        allowGrowth(db)
        db.beginTransaction()
        val count:Int
        try{
            if(restart)db.execSQL("DELETE FROM shown")
            db.execSQL("INSERT INTO shown(src,kind) SELECT n,kind FROM docs WHERE "+
                where.joinToString(" AND ")+" ORDER BY "+order,args.toTypedArray())
            count=db.scalar("SELECT coalesce(max(ord),0) FROM shown")
            signal.throwIfCanceled()
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        projected=seen
        active=view
        matching=count
    }
    private fun SQLiteDatabase.scalar(sql:String,vararg args:String):Int=
        rawQuery(sql,arrayOf(*args)).use{if(it.moveToFirst())it.getInt(0) else 0}

    private fun Cursor.child():DeviceChild{
        val id=getString(0)
        return DeviceChild(id,getString(1),getString(2),getLong(3),getLong(4),
            DocumentsContract.buildDocumentUriUsingTree(tree,id),getString(5),getString(6))
    }
    private fun SQLiteDatabase.rows(signal:CancellationSignal,where:String,vararg args:String):List<DeviceChild> =
        rawQuery(SELECT+where,arrayOf(*args),signal).use{c->
            buildList{while(c.moveToNext()){signal.throwIfCanceled();add(c.child())}}
        }

    suspend fun window(view:View,target:Int,progress:(Int)->Unit):Window=read{db,signal->
        project(db,signal,view,progress)
        while(matching<target&&!complete){
            more(db,signal)
            project(db,signal,view)
            if(complete||seen%(NexusDeviceSpan.PAGE*8)==0)progress(seen)
        }
        val span=NexusDeviceSpan.cover(target,matching,complete)
        val rows=db.rows(signal,"ord>? AND ord<=? ORDER BY ord",span.before.toString(),span.through.toString())
        check(rows.size==span.through-span.before)
        Window(rows,span,seen,layout,hasFiles)
    }

    private fun selectionRoom():Long{
        val runtime=Runtime.getRuntime()
        return (runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0L)/6L
    }

    /** An explicit all-loaded operation retains version keys, not a copy
     * of all document metadata. It never enrolls unexposed matching rows. */
    suspend fun addLoaded(view:View,through:Int,prior:List<String>):List<String> = read{db,signal->
        project(db,signal,view)
        require(through in 1..matching)
        var room=selectionRoom()-prior.size*96L
        if(room<through*96L)throw SelectionTooLarge()
        val selected=prior.toMutableSet()
        db.rawQuery("SELECT d.version FROM shown s JOIN docs d ON s.src=d.n WHERE ord<=? ORDER BY ord",
            arrayOf(through.toString()),signal).use{c->
            check(c.count==through)
            while(c.moveToNext()){
                signal.throwIfCanceled()
                val key=c.getString(0)
                room-=160L+key.length*4L
                if(room<0)throw SelectionTooLarge()
                selected+=key
            }
        }
        selected.toList()
    }

    /** Resolve the exact selection, including off-screen pages, only on
     * explicit action. A changed grant, filter or version is not a match. */
    suspend fun selected(view:View,versions:List<String>):Selection = read{db,signal->
        require(versions.isNotEmpty())
        var scope=selectionRoom()-versions.sumOf{1024L+it.length*16L}
        if(scope<0L)throw SelectionTooLarge()
        val needed=versions.toMutableSet()
        require(needed.size==versions.size)
        val found=HashMap<String,DeviceChild>()
        project(db,signal,view)
        fun collect(){
            needed.toList().chunked(160).forEach{batch->
                db.rows(signal,"d.version IN ("+batch.joinToString(","){"?"}+")",*batch.toTypedArray()).forEach{
                    // Version tokens are compact even when provider IDs and
                    // names are very long. Also budget for the resolved rows.
                    scope-=8L*(it.id.length+it.name.length+it.mime.length+it.uri.toString().length)
                    if(scope<0L)throw SelectionTooLarge()
                    needed.remove(it.version);found[it.version]=it
                }
            }
        }
        collect()
        if(needed.any(NexusDeviceChoice::recoverable)){
            // Cold restoration may precede the original viewport.
            while(!complete)more(db,signal)
            project(db,signal,view)
            collect()
        }
        Selection(versions.mapNotNull{found[it]},needed.size)
    }

    /** Seek by the selected original, not a stale numerical index. A weak
     * identity is usable only inside the observation that generated it. */
    suspend fun images(view:View,anchor:String):Images=read{db,signal->
        project(db,signal,view)
        fun locate()=db.scalar("SELECT ord FROM docs d JOIN shown s ON d.n=s.src WHERE d.image=?",anchor)
        var index=locate()
        if(index==0&&anchor.startsWith("display:"))return@read Images(emptyList(),0,false)
        while(index==0&&!complete){
            more(db,signal);project(db,signal,view);index=locate()
        }
        if(index==0)return@read Images(emptyList(),0,false)
        val key=index.toString()
        val earlier=db.rows(signal,"s.kind='image' AND ord<? ORDER BY ord DESC LIMIT 48",key).asReversed()
        val before=db.scalar("SELECT count(*) FROM shown WHERE kind='image' AND ord<?",key)-earlier.size
        val tail=db.rows(signal,"s.kind='image' AND ord>=? ORDER BY ord LIMIT 50",key)
        // Don't walk a giant mixed directory just to open a visible image.
        Images(earlier+tail.take(49),before,tail.size>49||!complete)
    }

    suspend fun nextImages(view:View,anchor:String):Unit=read{db,signal->
        project(db,signal,view)
        val index=db.scalar("SELECT ord FROM docs d JOIN shown s ON d.n=s.src WHERE d.image=?",anchor)
        if(index!=0)while(!complete&&db.scalar("SELECT count(*) FROM shown WHERE kind='image' AND ord>?",index.toString())<5){
            more(db,signal);project(db,signal,view)
        }
    }

    /** Hand a cursor-backed list to the existing streamed private queue.
     * The selected item and every preceding exposed page stay in order,
     * without serialising the entire playlist into an Android Intent. */
    suspend fun playback(view:View,through:Int,chosen:DeviceChild):Queue=read{db,signal->
        val kind=chosen.resolved.substringBefore('/')
        require(kind=="audio"||kind=="video")
        project(db,signal,view)
        val ord=db.scalar("SELECT ord FROM docs d JOIN shown s ON d.n=s.src WHERE d.version=? AND s.kind=?",chosen.version,kind)
        check(ord in 1..minOf(through,matching))
        val index=db.scalar("SELECT count(*) FROM shown WHERE kind=? AND ord<?",kind,ord.toString())
        val selected=chosen.playback()
        val token=db.rawQuery(SELECT+"s.kind=? AND ord<=? ORDER BY ord",arrayOf(kind,through.toString()),signal).use{c->
            val queue=object:AbstractList<NexusFileOpen.PlaybackItem>(){
                override val size=c.count
                override fun get(index:Int):NexusFileOpen.PlaybackItem{
                    signal.throwIfCanceled()
                    check(c.moveToPosition(index))
                    return c.child().playback()
                }
            }
            check(queue[index]==selected)
            NexusPlaybackQueueStore.writeSnapshot(context,queue,index,null)
        }
        Queue(token,selected)
    }

    private companion object {
        const val SELECT="SELECT d.id,d.name,d.mime,d.size,d.modified,d.image,d.version FROM shown s JOIN docs d ON s.src=d.n WHERE "
        val disposal=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+Dispatchers.IO)
        val openFiles=mutableSetOf<File>()
        @Synchronized fun freshFile(cache:File):File{
            val dir=File(cache,"nexus-device-folder-windows")
            if(!dir.isDirectory&&!dir.mkdirs())throw IOException("Folder cache unavailable.")
            // Clean process-death leftovers only from this dedicated cache.
            dir.listFiles()?.filter{it.name.startsWith("view-")&&it.extension=="db"&&it !in openFiles}
                ?.forEach{SQLiteDatabase.deleteDatabase(it)}
            if(NexusPhoneBudget.spendable(dir)<=0)throw IOException("Free temporary storage to browse this folder.")
            return File.createTempFile("view-",".db",dir).also{openFiles.add(it)}
        }
        @Synchronized fun discard(file:File){
            openFiles.remove(file)
            SQLiteDatabase.deleteDatabase(file)
        }
    }
}
