package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** On-demand Library navigation, independent of durable corpus scans.
 * Tokens identify actual source rows and page boundaries, not permissions
 * to change files. The existing Nexus library grant is always re-evaluated. */
internal object NexusLiveLibrary{
    private val P=NexusCorpusProtocol
    private val FLAGS=Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
    @Synchronized private fun secret(c:Context):String{
        val prefs=c.getSharedPreferences("nexus_live_library_v1",Context.MODE_PRIVATE)
        prefs.getString("secret",null)?.let{return it}
        val key=UUID.randomUUID().toString()+UUID.randomUUID().toString()
        check(prefs.edit().putString("secret",key).commit())
        return key
    }
    private fun sign(c:Context,j:JSONObject):String{
        val raw=Base64.encodeToString(P.utf8(P.canonical(j)),FLAGS)
        P.require(raw.length<=32768,"RESOURCE","Library locator exceeds bounded metadata extent")
        return raw+"."+P.signature(secret(c),raw)
    }
    private fun decode(c:Context,token:String,kind:String):JSONObject{
        P.require(token.length<=32833,"SCHEMA","Library locator extent exceeded")
        val raw=token.substringBeforeLast('.',"")
        P.require(raw.isNotEmpty()&&P.equalSecret(token.substringAfterLast('.'),P.signature(secret(c),raw)),
            "PERMISSION","Library locator was altered")
        val j=JSONObject(String(Base64.decode(raw,FLAGS),Charsets.UTF_8))
        P.require(j.getString("kind")==kind,"SCHEMA","Unexpected Library locator kind")
        return j
    }
    private fun scope(c:Context,p:NexusPartnerBridge.Partner,id:String)=NexusCorpusConsent.requireScope(c,p,id)
    private fun folderToken(c:Context,s:NexusCorpusConsent.Scope,path:String)=sign(c,
        JSONObject().put("kind","folder").put("collectionId",s.id).put("path",path)
            .put("connectionEpoch",s.connectionEpoch))
    private fun fileToken(c:Context,s:NexusCorpusConsent.Scope,e:NexusCorpusInventory.Entry)=sign(c,
        JSONObject().put("kind","asset").put("collectionId",s.id).put("connectionEpoch",s.connectionEpoch)
            .put("assetId",e.id).put("fsId",e.fsId).put("path",e.path).put("bytes",e.bytes)
            .put("md5",e.md5).put("mime",e.mime).put("sourceRevision",e.revision)
            .put("displayName",e.name).put("modified",e.modified))
    private fun observed(c:Context,p:NexusPartnerBridge.Partner,token:String,expires:Long=System.currentTimeMillis()+P.LEASE):NexusCorpusInventory.Observed{
        val j=decode(c,token,"asset");val s=scope(c,p,j.getString("collectionId"))
        NexusCorpusConsent.requireConnection(s,j.optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION))
        P.require(s.kind in setOf("terabox","device-tree"),"SCHEMA","Expected provider original")
        val e=NexusCorpusInventory.Entry(0,j.getString("assetId"),j.getLong("fsId"),j.getString("path"),
            j.getLong("bytes"),j.getString("md5"),j.getString("mime"),j.getString("sourceRevision"),
            j.getString("displayName"),j.getLong("modified"))
        return NexusCorpusInventory.Observed("",e,s,minOf(expires,s.expires))
    }
    private fun cursor(c:Context,s:NexusCorpusConsent.Scope,path:String,page:Int,offset:Int,boundary:String,ceiling:Long=0,after:Long=0)=sign(c,
        JSONObject().put("kind","cursor").put("collectionId",s.id).put("path",path)
            .put("connectionEpoch",s.connectionEpoch).put("page",page).put("offset",offset).put("boundary",boundary)
            .put("ceiling",ceiling).put("after",after))
    private data class Child(val folder:Boolean,val path:String,val row:JSONObject)
    private data class Listing(val children:List<Child>,val more:Boolean,val fingerprint:String)
    private fun listing(c:Context,s:NexusCorpusConsent.Scope,path:String,page:Int):Listing{
        val out=ArrayList<Child>()
        val fingerprint=JSONArray()
        fun addFolder(id:String,name:String){
            out.add(Child(true,id,JSONObject().put("kind","folder").put("displayName",name)
                .put("folderToken",folderToken(c,s,id))))
        }
        fun addFile(e:NexusCorpusInventory.Entry){
            out.add(Child(false,e.path,NexusCorpusInventory.asset(e,s).put("kind","file")
                .put("assetToken",fileToken(c,s,e))))
        }
        val more=if(s.kind=="terabox"){
            P.require(path=="/"||P.inside(s.root,P.root(path)),"PERMISSION","Folder is outside Library")
            val client=FgTeraboxClient.forScope(c,s.account)
            client.requireScope(s.account);val rows=client.listPage(path,page)
            client.requireScope(s.account)
            val limit=FgTeraboxClient.pageSize()
            P.require(rows.length()<=limit,"INTEGRITY","Oversized provider page")
            val seen=hashSetOf<String>()
            for(i in 0 until rows.length()){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                val j=rows.getJSONObject(i);val child=P.root(j.getString("path"))
                P.require(P.inside(s.root,child)&&NexusFolderPolicy.directChild(path,child)&&seen.add(child),
                    "INTEGRITY","Provider returned an inconsistent folder page")
                val name=j.optString("server_filename",child.substringAfterLast('/'))
                val id=FgCloudRevision.number(j,"fs_id",-1L)
                val bytes=FgCloudRevision.number(j,"size",-1L)
                val modified=FgCloudRevision.number(j,"server_mtime",-1L)
                val md5=NexusCloudObservation.checksum(j)
                val type=FgCloudRevision.number(j,"isdir",-1L)
                P.require(type==0L||type==1L,"INTEGRITY","Provider entry type missing")
                val isFolder=type==1L
                fingerprint.put(JSONArray().put(child).put(name).put(id).put(bytes).put(modified).put(md5).put(isFolder))
                if(isFolder)addFolder(child,name)else{
                    P.require(id>0&&bytes>=0,"INTEGRITY","Provider original identity missing")
                    val assetId="terabox:"+P.digest(s.account)+":"+id
                    val rev=P.digest(assetId+":"+bytes+":"+md5+":"+modified+":"+child)
                    addFile(NexusCorpusInventory.Entry(0,assetId,id,child,bytes,md5,
                        NexusRegistry.canonicalComicMime(name,FgTeraboxClient.mime(name)),rev,name,modified))
                }
            }
            rows.length()==limit
        }else{
            val rows=NexusCorpusDevice.children(c,s.root,path,page,100){Thread.currentThread().isInterrupted}
            val seen=hashSetOf<String>()
            for(e in rows.entries){
                P.require(seen.add(e.id),"INTEGRITY","Device provider repeated a document")
                fingerprint.put(JSONArray().put(e.id).put(e.name).put(e.bytes).put(e.modified).put(e.mime))
                if(e.directory)addFolder(e.id,e.name)else addFile(NexusCorpusInventory.Entry(0,
                    NexusCorpusDevice.assetId(s.root,e.id),0L,e.id,e.bytes,"",e.mime,
                    NexusCorpusDevice.revision(s.root,e),e.name,e.modified))
            }
            rows.more
        }
        return Listing(out,more,P.digest(P.canonical(fingerprint)))
    }
    /** Size the actual serialized payload, including the signed continuation.
     * The provider reserves its outer contract envelope separately. */
    internal fun pagePayload(collectionId:String,rows:JSONArray,next:String?,consistency:String):JSONObject=
        JSONObject().put("collectionId",collectionId).put("entries",rows)
            .put("next",next?:JSONObject.NULL).put("complete",next==null).put("consistency",consistency)
    internal fun fitsPage(collectionId:String,rows:JSONArray,next:String?,consistency:String,budget:Int):Boolean=
        P.utf8(pagePayload(collectionId,rows,next,consistency).toString()).size<=budget

    fun children(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject,budget:Int):JSONObject{
        val s=scope(c,p,P.text(b,"collectionId",64))
        val limit=P.integer(b,"limit",1,100).toInt()
        val previous=if(b.isNull("cursor"))null else decode(c,P.text(b,"cursor",32833),"cursor")
        val root=when(s.kind){"terabox"->s.root;"device-tree"->NexusCorpusDevice.root(c,s.root);"registry-all"->"*";else->throw NexusCorpusProtocol.Denied("UNSUPPORTED","Use an inherited Library source")}
        val path=if(b.isNull("folderToken"))root else decode(c,P.text(b,"folderToken",32833),"folder").let{
            P.require(it.getString("collectionId")==s.id,"PERMISSION","Folder belongs to another Library source")
            NexusCorpusConsent.requireConnection(s,it.optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION))
            it.getString("path")
        }
        if(previous!=null){
            P.require(previous.getString("collectionId")==s.id&&previous.getString("path")==path,
                "CURSOR","Continuation belongs to another folder")
            NexusCorpusConsent.requireConnection(s,previous.optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION))
        }
        if(s.kind=="registry-all"){
            P.require(path==root,"CURSOR","Registered originals have no nested folders")
            return registered(c,s,path,previous,limit,budget)
        }
        val page=previous?.getInt("page")?:1;val offset=previous?.getInt("offset")?:0
        P.require(page in 1..100000&&offset in 0..256,"CURSOR","Invalid Library page")
        if(page>1&&offset==0){
            val earlier=listing(c,s,path,page-1)
            P.require(earlier.fingerprint==previous?.getString("boundary"),"STALE","Folder changed; refresh its listing")
        }
        val current=listing(c,s,path,page)
        if(offset>0)P.require(current.fingerprint==previous?.getString("boundary"),"STALE","Folder changed; refresh its listing")
        if(page>1&&offset==0&&current.children.isNotEmpty())
            P.require(current.fingerprint!=previous?.getString("boundary"),"STALE","Provider repeated its previous page")
        P.require(offset<=current.children.size,"CURSOR","Offset outside observed page")
        val rows=JSONArray()
        val consistency="live-observed-folder"
        fun nextAt(position:Int):String?=when{
            position<current.children.size->cursor(c,s,path,page,position,current.fingerprint)
            current.more->cursor(c,s,path,page+1,0,current.fingerprint)
            else->null
        }
        var position=offset
        while(position<current.children.size&&rows.length()<limit){
            rows.put(current.children[position].row)
            if(!fitsPage(s.id,rows,nextAt(position+1),consistency,budget)){
                rows.remove(rows.length()-1)
                break
            }
            position++
        }
        P.require(position>offset||position==current.children.size,"RESOURCE","One Library record exceeds page budget")
        val next=nextAt(position)
        NexusCorpusConsent.requireConnection(scope(c,p,s.id),s.connectionEpoch)
        P.require(fitsPage(s.id,rows,next,consistency,budget),"RESOURCE","Library continuation exceeds page budget")
        return pagePayload(s.id,rows,next,consistency)
    }
    private fun registered(c:Context,s:NexusCorpusConsent.Scope,path:String,previous:JSONObject?,limit:Int,budget:Int):JSONObject{
        val rows=JSONArray()
        val consistency="registered-location-high-water"
        var after=previous?.getLong("after")?:0L
        val registry=NexusRegistry(c)
        var more=false
        var ceiling=0L
        registry.corpusReadDatabase().use{db->
            ceiling=previous?.getLong("ceiling")?:db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null).use{it.moveToFirst();it.getLong(0)}
            P.require(after in 0..ceiling,"CURSOR","Invalid registered Library continuation")
            db.rawQuery("SELECT l.id,l.sha256,l.display_name,l.source_kind,o.byte_length,o.mime,f.score,f.updated_at,o.verified_at "+
                "FROM locations l JOIN originals o ON o.sha256=l.sha256 LEFT JOIN file_ratings f ON f.sha256=l.sha256 "+
                "WHERE l.id>? AND l.id<=? AND l.source_kind<>'cloud-verified' "+
                "AND NOT EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256) ORDER BY l.id LIMIT ?",
                arrayOf(after.toString(),ceiling.toString(),(limit+1).toString())).use{r->
                while(r.moveToNext()){
                    if(rows.length()==limit){more=true;break}
                    val id=r.getLong(0);val sha=r.getString(1);val name=r.getString(2)
                    val mime=NexusRegistry.canonicalComicMime(name,r.getString(5))
                    val bytes=r.getLong(4)
                    val token=registeredToken(c,s,id,sha,bytes)
                    val row=NexusRegisteredSource.pin(s.id,id,sha,bytes,name,mime,r.getString(3))
                        .put("kind","file").put("assetToken",token).put("verifiedAtEpochMs",r.getLong(8))
                        .put("ratingStatus",if(!NexusRegistry.signedRatings(db)||r.isNull(6))"unrated-or-artwork-rating-not-yet-resolved" else "saved-content-rating")
                        .put("ratingScale",com.ailm.android.runtime.PersonalRating.SCHEMA).put("savedContentRating",if(!NexusRegistry.signedRatings(db)||r.isNull(6))JSONObject.NULL else r.getInt(6))
                    val continuation=if(r.isLast)null else cursor(c,s,path,1,0,"",ceiling,id)
                    rows.put(row)
                    if(!fitsPage(s.id,rows,continuation,consistency,budget)){
                        rows.remove(rows.length()-1);more=true;break
                    }
                    after=id
                }
            }
        }
        P.require(!more||rows.length()>0,"RESOURCE","One registered Library record exceeds page budget")
        val next=if(more)cursor(c,s,path,1,0,"",ceiling,after) else null
        P.require(fitsPage(s.id,rows,next,consistency,budget),"RESOURCE","Library continuation exceeds page budget")
        return pagePayload(s.id,rows,next,consistency)
    }
    private fun registeredItem(c:Context,p:NexusPartnerBridge.Partner,token:String):NexusRegistry.Item{
        val j=decode(c,token,"registered")
        P.require(scope(c,p,j.getString("collectionId")).kind=="registry-all","PERMISSION","Expected registered Library source")
        val registry=NexusRegistry(c)
        val item=registry.corpusFindLocation(j.getLong("location"),j.getString("sha"))
        P.require(item!=null,
            "UNAVAILABLE","Registered original no longer belongs to Library")
        val actual=item!!
        NexusRegisteredSource.checkToken(j,actual.locationId,actual.sha256,actual.length)
        return actual
    }
    private fun registeredToken(c:Context,s:NexusCorpusConsent.Scope,id:Long,sha:String,bytes:Long)=sign(c,
        JSONObject().put("kind","registered").put("collectionId",s.id).put("location",id).put("sha",sha)
            .put("sourceRevision",NexusRegisteredSource.revision(id,sha,bytes)))
    private fun locatorKind(c:Context,token:String):String{
        P.require(token.length<=32833,"SCHEMA","Library locator extent exceeded")
        val raw=token.substringBeforeLast('.',"")
        P.require(raw.isNotEmpty()&&P.equalSecret(token.substringAfterLast('.'),P.signature(secret(c),raw)),
            "PERMISSION","Library locator was altered")
        return JSONObject(String(Base64.decode(raw,FLAGS),Charsets.UTF_8)).getString("kind")
    }
    private fun isRegistered(c:Context,token:String)=locatorKind(c,token)=="registered"
    private fun retainedAssetRequest(c:Context,token:String):JSONObject{
        val j=decode(c,token,"retained-asset")
        return JSONObject().put("inventoryId",j.getString("inventoryId"))
            .put("assetId",j.getString("assetId")).put("sourceRevision",j.getString("sourceRevision"))
    }
    /** Literal/indexed candidate selection for native Asterion mechanisms.
     * The opaque continuation authenticates the exact retained observation
     * vector and filter. No catalogue refresh, original read or hash occurs. */
    fun retainedSearch(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject,budget:Int):JSONObject{
        P.require(p.pkg==c.packageName,"PERMISSION","Retained Library query is same-app only")
        val filter=NexusRetainedLibraryQuery.parseFilter(b.getJSONObject("filter"))
        val limit=P.integer(b,"limit",1,100).toInt()
        val previous=if(b.isNull("cursor"))null else decode(c,P.text(b,"cursor",32833),"retained-search")
        val pin=if(previous==null){
            P.require(b.isNull("queryDigest"),"SCHEMA","A first retained query has no prior digest")
            NexusRetainedLibraryQuery.open(c,filter)
        }else{
            val decoded=NexusRetainedLibraryQuery.decodePin(previous.getJSONObject("pin"))
            P.require(decoded.filter==filter&&decoded.digest==P.text(b,"queryDigest",64),
                "CURSOR","Continuation belongs to another retained query")
            decoded
        }
        P.require(pin.sources.size<=256,"RESOURCE","Retained native query source extent; select a bounded source view")
        val position=previous?.let{NexusRetainedLibraryQuery.Cursor(pin.digest,it.getInt("source"),it.getLong("ordinal"))}
        val page=NexusRetainedLibraryQuery.page(c,pin,position,limit)
        val eligible=pin.sources.filter{filter.collection.isEmpty()||it.collection==filter.collection}
        val completePopulation=eligible.all{it.state=="READY"}
        val rows=JSONArray()
        fun continuation(next:NexusRetainedLibraryQuery.Cursor?):String?=next?.let{
            sign(c,JSONObject().put("kind","retained-search").put("pin",NexusRetainedLibraryQuery.encodePin(pin))
                .put("source",it.source).put("ordinal",it.nextOrdinal))
        }
        fun payload(next:String?):JSONObject=JSONObject().put("queryDigest",pin.digest).put("filter",filter.json())
            .put("sourceCount",eligible.size).put("completeSourceCount",eligible.count{it.state=="READY"})
            .put("populationComplete",completePopulation).put("entries",rows)
            .put("next",next?:JSONObject.NULL).put("complete",next==null)
            .put("consistency","retained-observed-population").put("semanticRelevanceComputed",false)
        var next=continuation(page.next)
        for((index,row) in page.rows.withIndex()){
            val e=row.entry
            val token=sign(c,JSONObject().put("kind","retained-asset").put("inventoryId",row.source.inventory)
                .put("assetId",e.id).put("sourceRevision",e.revision))
            rows.put(JSONObject().put("collectionId",row.source.collection).put("assetId",e.id)
                .put("assetToken",token).put("contentPin",e.revision).put("mime",e.mime)
                .put("displayName",e.name.ifBlank{e.path}).put("originalBytes",if(e.bytes<0)JSONObject.NULL else e.bytes))
            val following=page.rows.getOrNull(index+1)
            val candidate=if(following!=null)continuation(NexusRetainedLibraryQuery.Cursor(pin.digest,
                pin.sources.indexOf(following.source),following.entry.ordinal)) else continuation(page.next)
            if(P.utf8(payload(candidate).toString()).size>budget){
                rows.remove(rows.length()-1)
                P.require(rows.length()>0,"RESOURCE","One retained Library candidate exceeds the reply budget")
                next=continuation(NexusRetainedLibraryQuery.Cursor(pin.digest,pin.sources.indexOf(row.source),e.ordinal))
                break
            }
            next=candidate
        }
        val result=payload(next)
        P.require(P.utf8(result.toString()).size<=budget,"RESOURCE","Retained Library continuation exceeds the reply budget")
        return result
    }
    fun registeredOriginal(c:Context,p:NexusPartnerBridge.Partner,s:NexusCorpusConsent.Scope,item:NexusRegistry.Item):JSONObject{
        P.require(s.kind=="registry-all","PERMISSION","Expected registered Library source")
        val token=registeredToken(c,s,item.locationId,item.sha256,item.length)
        return original(c,p,JSONObject().put("assetToken",token))
    }
    fun original(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val token=P.text(b,"assetToken",32833)
        if(locatorKind(c,token)=="retained-asset")return NexusCorpusInventory.original(c,p,retainedAssetRequest(c,token))
        val requestedExpiry=System.currentTimeMillis()+P.LEASE
        val registered=isRegistered(c,token)
        val selected=if(registered)null else observed(c,p,token,requestedExpiry)
        val expires=selected?.expires?:minOf(requestedExpiry,
            scope(c,p,decode(c,token,"registered").getString("collectionId")).expires)
        val row=if(registered){
            val item=registeredItem(c,p,token)
            val locator=decode(c,token,"registered")
            NexusRegisteredSource.pin(locator.getString("collectionId"),item.locationId,item.sha256,item.length,
                item.displayName,item.mime,item.sourceKind,!locator.has("sourceRevision"))
        }else{
            val entry=checkNotNull(selected);NexusObservedLibrary.check(c,entry)
            NexusCorpusInventory.asset(entry.entry,entry.scope)
        }
        P.require(expires>System.currentTimeMillis(),"EXPIRED","Renew original read handle")
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".corpus").appendPath("live")
            .appendPath(token).appendPath(expires.toString())
            .appendPath(P.signature(secret(c),"read:"+token+":"+expires)).build()
        return JSONObject().put("original",row.put("uri",uri.toString()).put("readOnly",true).put("expiresAtEpochMs",expires))
    }
    private fun readToken(c:Context,uri:Uri):Pair<String,Long>{
        P.require(uri.scheme=="content"&&uri.authority==c.packageName+".corpus"&&uri.query==null&&uri.fragment==null&&
            uri.pathSegments.size==4&&uri.pathSegments[0]=="live","PERMISSION","Invalid Library read descriptor")
        val token=uri.pathSegments[1]
        val expires=uri.pathSegments[2].toLongOrNull()?:-1L
        P.require(token.length<=32833&&P.equalSecret(uri.pathSegments[3],P.signature(secret(c),"read:"+token+":"+expires)),
            "PERMISSION","Library read descriptor was altered")
        P.require(expires>System.currentTimeMillis(),"EXPIRED","Renew Library read handle")
        return token to expires
    }
    fun resolveProvider(c:Context,p:NexusPartnerBridge.Partner,uri:Uri):NexusCorpusInventory.Observed{
        val (token,expires)=readToken(c,uri)
        return observed(c,p,token,expires)
    }
    fun registeredForRead(c:Context,p:NexusPartnerBridge.Partner,uri:Uri):NexusRegistry.Item?{
        val (token,_)=readToken(c,uri)
        return if(isRegistered(c,token))registeredItem(c,p,token) else null
    }
    fun metadata(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val token=P.text(b,"assetToken",32833)
        if(locatorKind(c,token)=="retained-asset")return NexusCorpusInventory.metadata(c,p,retainedAssetRequest(c,token)
            .put("resolveContentRating",b.optBoolean("resolveContentRating",false)))
        if(!isRegistered(c,token))return JSONObject().put("asset",
            NexusObservedLibrary.metadata(c,observed(c,p,token),b.optBoolean("resolveContentRating",false)))
        val item=registeredItem(c,p,token)
        val locator=decode(c,token,"registered")
        val metadata=NexusObservedLibrary.registeredMetadata(c,item,locator.getString("collectionId"),!locator.has("sourceRevision"))
        registeredItem(c,p,token)
        return JSONObject().put("asset",metadata)
    }
}
