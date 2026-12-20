package com.asterion.nexus

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import com.openlocal.office.core.FgFilenameSearch
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.function.LongConsumer

/** An INDEXED result and its renderer's own receipt outlive WorkManager.
 * Names, SHA-only links and a fresh timeline never establish this pairing. */
internal object NexusSavedEpisodes {
    data class Saved(val item:NexusRegistry.Item,val origin:String) {
        val encoded get()=item.sourceKind=="nexus-video-edit"
        val selection get()=item.registeredSelectionKey()+"/"+origin
    }

    private const val COLUMNS="l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length,l.origin_key"
    private fun Cursor.saved()=Saved(NexusRegistry.Item(getLong(0),getString(1),getString(2),
        getString(3),getString(4),getString(5),getLong(6)),getString(7))

    /** A restored screen chooses one previously displayed result, never the
     * first row on the restored search page or another location of its SHA. */
    fun selected(db:SQLiteDatabase,witness:String):Saved?{
        val mark=witness.substringBeforeLast('/')
        val origin=witness.substringAfterLast('/')
        require(NexusAssemblyRequest.HEX.matches(origin))
        val id=NexusRegistry.Item.selectionLocation(mark)
        val args=ArrayList<String>()
        val eligibility=NexusMediaEditionUpload.videoSelection(args,false)
        args.add(id.toString());args.add(origin)
        return db.rawQuery("""SELECT $COLUMNS $eligibility AND l.id=? AND l.origin_key=? LIMIT 1""",
            args.toTypedArray()).use{c->
            if(c.moveToFirst())c.saved().takeIf{it.selection==witness} else null
        }
    }

    fun page(db:SQLiteDatabase,query:String,anchor:Long,limit:Int):List<Saved>{
        require(query.length<=256 && '\u0000' !in query && anchor!=Long.MIN_VALUE && limit in 1..51)
        val args=ArrayList<String>()
        // The editor can finish with one original even if it started with many.
        val selection=NexusMediaEditionUpload.videoSelection(args,false)
        val search=FgFilenameSearch.Field.REGISTERED.match(query,args)
        val cursor=if(anchor==0L)"" else {
            args.add(kotlin.math.abs(anchor).toString())
            if(anchor<0)"AND l.id>?" else "AND l.id<?"
        }
        val direction=if(anchor<0)"ASC" else "DESC"
        args.add(limit.toString())
        return db.rawQuery("""SELECT $COLUMNS $selection AND $search $cursor
            ORDER BY l.id $direction LIMIT ?""",args.toTypedArray()).use{c->
            buildList{while(c.moveToNext())add(c.saved())}
        }
    }

    private fun cancelled(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Video check cancelled")
    }

    /** Both registries store a digest of the issuing identity. A timeline
     * also hashes its edit list before that digest. Consult only the private
     * filenames for this second lookup, never open unrelated receipts. */
    internal fun receipt(dir:File,saved:Saved):File{
        require(NexusAssemblyRequest.HEX.matches(saved.origin) && dir.canonicalFile==dir)
        if(!saved.encoded)return File(dir,saved.origin+".json")
        Files.newDirectoryStream(dir.toPath(),"*.json").use{entries->
            for(path in entries){
                cancelled()
                val id=path.fileName.toString().removeSuffix(".json")
                if(NexusAssemblyRequest.HEX.matches(id) &&
                    NexusOriginalStore.sourceKey("video-edl-v2:"+id)==saved.origin)return path.toFile()
            }
        }
        error("No retained timeline receipt")
    }

    /** Same ordered version-2 specification as NexusVideoExport. Never
     * accept a receipt copied from a different trim or language choice. */
    internal fun editId(row:JSONObject):String{
        require(row.getInt("version")==2)
        val spec=JSONObject()
        for(key in listOf("version","title","clips","width","height","bitrate","hevc","mute",
            "omit_other_tracks","duration_ms"))spec.put(key,row.get(key))
        for(key in listOf("required_audio_channels","required_audio_rate","review_evidence","source_locations"))
            if(row.has(key))spec.put(key,row.get(key))
        return NexusOriginalStore.sourceKey(spec.toString())
    }

    data class Details(val spans:List<NexusEpisodeJoinReview.Interval>,
                       val pins:Map<String,Pair<Long,String>>)

    internal fun details(row:JSONObject,id:String,saved:Saved):Details {
        val output=saved.item
        require(row.getString("state")=="INDEXED" && NexusAssemblyRequest.HEX.matches(id))
        val proof=NexusMediaOutputProof.read(row)
        require(proof.sha256()==output.sha256 && proof.bytes()==output.length && output.locationId>0)
        val spans=if(saved.encoded)NexusEpisodeJoinReview.savedEdit(row,id,saved.origin)
            else NexusEpisodeJoinReview.intervals(row,false)
        val ids=spans.map{it.sha}.distinct()
        require(ids.size in 1..100 && (saved.encoded || ids.size>=2) && output.sha256 !in ids)
        val locations=row.getJSONArray("source_locations")
        require(locations.length()==ids.size)
        val pins=LinkedHashMap<String,Pair<Long,String>>()
        for(i in ids.indices){
            val pin=locations.getJSONObject(i)
            val sha=pin.getString("sha256")
            require(sha in ids && pin.getLong("bytes")>0 && pin.getString("source").isNotBlank() &&
                NexusAssemblyRequest.HEX.matches(pin.getString("accountDigest")))
            require(pins.put(sha,pin.getLong("location") to NexusCorpusProtocol.canonical(pin))==null)
        }
        val order=ids.map{pins.getValue(it).first}
        require(order.distinct().size==ids.size)
        NexusEpisodeJoinReview.requireLocations(row,ids,order,saved.encoded)
        if(!saved.encoded){
            require(row.getString("validation")=="exact-packet-equality/1" &&
                row.getString("policy")=="exact_repeated_edges_only" && row.getString("project_id")==id &&
                id==saved.origin && NexusOriginalStore.sourceKey(
                    NexusEpisodeAssembly.identity(row.getString("title"),ids,locations))==id)
        }
        return Details(spans,pins)
    }

    internal fun present(app:Context,registry:NexusRegistry,sha:String,pin:Pair<Long,String>):NexusRegistry.Item?{
        val item=registry.findLocation(pin.first,sha)?:return null
        if(!item.mime.startsWith("video/"))return null
        val remote=registry.exactVerifiedCloudLocation(item)
        if(item.sourceKind=="cloud-verified"){
            if(remote==null || !FgTeraboxClient.scopeActive(app,remote.account))return null
        }else if(!registry.localPresent(item))return null
        if(NexusCorpusProtocol.canonical(NexusVideoExport.locationPin(item,remote))!=pin.second)return null
        return item
    }

    internal fun current(db:SQLiteDatabase,saved:Saved,ids:Set<String>){
        val item=saved.item
        check(NexusMediaEditionUpload.indexedVideo(db,item))
        check(db.rawQuery("SELECT 1 FROM locations WHERE id=? AND sha256=? AND origin_key=?",
            arrayOf(item.locationId.toString(),item.sha256,saved.origin)).use{it.moveToFirst()})
        val kind=if(saved.encoded)"timeline-export" else "exact-packet-assembly"
        // The exporter links by distinct source, not by clip count.
        val relation=if(saved.encoded && ids.size==1)"derived_from" else "assembled_from"
        val args=listOf(item.sha256,NexusOriginalStore.sourceKey(kind),relation)+ids
        val count=db.rawQuery("""SELECT count(DISTINCT source_sha) FROM content_relations
            WHERE output_sha=? AND operation=? AND kind=?
            AND source_sha IN (${ids.joinToString(","){"?"}})""",args.toTypedArray()).use{
            check(it.moveToFirst());it.getInt(0)
        }
        check(count==ids.size)
    }

    private fun bytes(file:File):ByteArray {
        require(file.canonicalFile==file && Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))
        // Do not let AtomicFile.openRead remove a concurrent writer's .new.
        return file.inputStream().use{input->
            val size=input.channel.size()
            require(size in 1L..NexusEpisodeProofReceipt.MAX_REVIEW_CHARS*8L)
            val data=ByteArray(size.toInt())
            java.io.DataInputStream(input).readFully(data)
            check(input.read()==-1)
            data
        }
    }

    /** Process-local guard only. It never grants a TeraBox upload; the
     * picker independently verifies custody and reads the bytes again. */
    internal class Checked(val saved:Saved,val review:NexusEpisodeJoinReview.Review,
            private val pins:Map<String,Pair<Long,String>>,private val receipt:File,
            private val digest:String,private val stamp:NexusPrivateFileStamp) {
        fun recheck(app:Context,target:NexusRegistry.Item,justVerified:Boolean=false) {
            cancelled()
            val registry=NexusRegistry(app)
            check(NexusAssemblyRequest.digest(bytes(receipt))==digest)
            registry.retainedResultIndex().use{current(it.readableDatabase,saved,pins.keys)}
            val output=registry.original(saved.item)
            check(stamp==NexusPrivateFileStamp(Os.lstat(output.path)))
            if(!justVerified && !stamp.reusable(System.currentTimeMillis()/1000L)){
                check(NexusOriginalStore.matches(output,saved.item.length,saved.item.sha256))
                check(stamp==NexusPrivateFileStamp(Os.lstat(registry.original(saved.item).path)))
                registry.retainedResultIndex().use{current(it.readableDatabase,saved,pins.keys)}
            }
            if(target.locationId!=saved.item.locationId){
                val live=checkNotNull(present(app,registry,target.sha256,pins.getValue(target.sha256)))
                check(live.locationId==target.locationId && live.displayName==target.displayName)
            }else check(target.sha256==saved.item.sha256)
            cancelled()
        }
    }

    fun verify(app:Context,saved:Saved,progress:LongConsumer):Checked{
        val registry=NexusRegistry(app)
        val file=receipt(File(app.filesDir,if(saved.encoded)"nexus-video-projects" else "nexus-assemblies"),saved)
        val raw=bytes(file)
        val parsed=details(JSONObject(raw.toString(Charsets.UTF_8)),file.nameWithoutExtension,saved)
        registry.retainedResultIndex().use{current(it.readableDatabase,saved,parsed.pins.keys)}
        val output=registry.original(saved.item)
        val stamp=NexusPrivateFileStamp(Os.lstat(output.path))
        check(NexusOriginalStore.matches(output,saved.item.length,saved.item.sha256,progress))
        val sources=parsed.pins.mapValues{(sha,pin)->
            cancelled()
            present(app,registry,sha,pin)
        }
        val review=NexusEpisodeJoinReview.Review(saved.item,parsed.spans,sources,saved.encoded,parsed.pins)
        return Checked(saved,review,parsed.pins,file,NexusAssemblyRequest.digest(raw),stamp).also{
            it.recheck(app,saved.item,justVerified=true)
        }
    }
}
