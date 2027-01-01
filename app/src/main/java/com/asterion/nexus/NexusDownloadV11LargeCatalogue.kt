package com.asterion.nexus

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import com.azrael.galleryflow.AdaptiveCatalogueResources
import java.util.UUID
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import javax.xml.parsers.SAXParserFactory

/** Oversized, well-formed XHTML catalogues can be inspected with bounded
 * element state rather than a complete DOM. Only actual semantic links under
 * a unique main scope or a directly page-bound typed roster are emitted; arbitrary graphs or learned CSS are not
 * represented as on-disk completeness. The spool is metadata, not media. */
internal object NexusDownloadV11LargeCatalogue {
    class Captured(val receipt:JSONObject):IOException("Streamed scoped catalogue")
    private val roots=setOf("main")
    private val omitted=setOf("header","footer","aside","nav","template","noscript")
    private val excludedClasses=setOf("related","recommendations","recommended","advertisement","ads","carousel","preview","trailer","teaser","slider")
    private val mediaTypes=setOf("ImageObject","VideoObject","AudioObject","MediaObject","DigitalDocument","ListItem","Book")
    private val challenge=listOf("verify you are human","checking your browser before accessing","enable javascript and cookies to continue","just a moment","attention required")
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Catalogue paused")}
    private fun exact(at:String,raw:String?):String?=raw?.takeUnless{it.isBlank()||'#' in it}?.let{AdaptiveProviderUrl.resolve(at,it)}
        ?.takeIf{GalleryListing.retainable(it)&&AdaptiveProviderUrl.samePublisher(at,it)}
    private fun root(c:Context)=File(c.cacheDir,"nexus-v11-scoped-catalogue").apply{mkdirs()}
    private fun file(c:Context,binding:String,token:String):File{
        require(binding.matches(Regex("[a-f0-9]{64}"))&&token.matches(Regex("[a-f0-9-]{36}")))
        return File(root(c),binding+"-"+token+".rows")
    }
    private fun manifest(c:Context,binding:String)=File(root(c),binding+".json")
    private data class Frame(val name:String,val main:Boolean,val excluded:Boolean,val typed:Boolean,
                             val link:String?,val title:StringBuilder?,val explicitTitle:String?,val control:Boolean)
    /** SAX emits character data incrementally, but a single pathological
     * markup token can still allocate before callbacks. Check the actual
     * markup span against live memory, not a permanent source-size cap. */
    private fun guardMarkup(source:File,encoding:NexusCatalogueEncoding.Source,stop:()->Boolean){
        encoding.reader(source).use{input->
            val buffer=CharArray(32*1024);var token=0L;var quote='\u0000'
            while(true){
                active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)continue
                for(i in 0 until n){
                    val value=buffer[i]
                    require(value!='\u0000'){"Malformed catalogue character"}
                    if(token==0L){if(value=='<')token=1L;continue}
                    token=Math.addExact(token,1L)
                    if(quote!='\u0000'){if(value==quote)quote='\u0000'}
                    else if(value=='\"'||value=='\'')quote=value
                    else if(value=='>')token=0L
                    if(token%32768L==0L)AdaptiveCatalogueResources.check(Math.multiplyExact(token,2L),0)
                }
                if(token>0L)AdaptiveCatalogueResources.check(Math.multiplyExact(token,2L),0)
            }
        }
    }
    private data class TypedRoster(val count:Long,val next:String?,val unclosedInventory:Boolean)
    /** A direct JSON-LD ItemList with exact current page authority. Rows
     * are emitted to a private per-list file before scope is known, then
     * admitted only after the actual root closes and identity is verified.
     * Graph pointers and unrelated/unscoped lists remain unresolved. */
    private fun typedRoster(script:File,stage:File,address:String,stop:()->Boolean):TypedRoster?{
        // A single huge JSON scalar is also a real memory requirement.
        // Count actual quoted token extent and nesting while streaming.
        script.inputStream().buffered().use{input->
            val buffer=ByteArray(64*1024);var quoted=false;var escaped=false;var extent=0L;var depth=0L
            while(true){
                active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)continue
                for(i in 0 until n){
                    val v=buffer[i].toInt() and 255
                    if(quoted){
                        extent=Math.addExact(extent,1L)
                        if(escaped)escaped=false else if(v==92)escaped=true else if(v==34){quoted=false;extent=0L}
                        if(extent>0L&&extent%65536L==0L)AdaptiveCatalogueResources.check(extent,depth)
                    }else when(v){
                        34->{quoted=true;extent=0L}
                        123,91->{depth=Math.addExact(depth,1L);AdaptiveCatalogueResources.check(0L,depth)}
                        125,93->{depth--;require(depth>=0L)}
                    }
                }
                AdaptiveCatalogueResources.check(extent,depth)
            }
            require(!quoted&&depth==0L)
        }
        var count=0L;var declared:Long?=null;var list=false;var page:String?=null
        var owner:String?=null;var next:String?=null;var graph=false;var items=false
        fun types(reader:JsonReader):Set<String>{
            val result=linkedSetOf<String>()
            fun one(){require(reader.peek()==JsonToken.STRING);result+=reader.nextString().substringAfterLast('/').substringAfterLast('#')}
            if(reader.peek()==JsonToken.BEGIN_ARRAY){reader.beginArray();while(reader.hasNext()){one();AdaptiveCatalogueResources.check(0L,result.size.toLong())};reader.endArray()}
            else one()
            return result
        }
        fun string(reader:JsonReader):String?{
            if(reader.peek()==JsonToken.STRING)return reader.nextString()
            if(reader.peek()==JsonToken.NULL){reader.nextNull();return null}
            throw IOException("Unqualified structured catalogue scalar")
        }
        fun locator(reader:JsonReader):String?{
            if(reader.peek()!=JsonToken.BEGIN_OBJECT)return string(reader)
            var found:String?=null;val keys=hashSetOf<String>();reader.beginObject()
            while(reader.hasNext()){
                val key=reader.nextName();require(keys.add(key));AdaptiveCatalogueResources.check(0L,keys.size.toLong())
                if(key in setOf("url","@id")){val value=string(reader);if(found!=null&&value!=null&&found!=value)throw IOException("Conflicting structured locator");if(value!=null)found=value}
                else reader.skipValue()
            }
            reader.endObject();return found
        }
        fun item(reader:JsonReader,nested:Boolean=false):JSONObject{
            if(reader.peek()==JsonToken.STRING)return JSONObject().put("url",reader.nextString())
            require(reader.peek()==JsonToken.BEGIN_OBJECT)
            val keys=hashSetOf<String>();val own=JSONObject();var child:JSONObject?=null;var declaredTypes=emptySet<String>()
            reader.beginObject()
            while(reader.hasNext()){
                active(stop);val key=reader.nextName();require(keys.add(key));AdaptiveCatalogueResources.check(0L,keys.size.toLong())
                when(key){
                    "@type"->declaredTypes=types(reader)
                    "url","@id","name","identifier","thumbnailUrl"->string(reader)?.let{own.put(key,it)}
                    "item"->{require(!nested);child=item(reader,true)}
                    else->reader.skipValue()
                }
            }
            reader.endObject()
            if(child!=null){
                require("ListItem" in declaredTypes||declaredTypes.isEmpty())
                val target=checkNotNull(child)
                val ownUrl=own.optString("url").takeIf{it.isNotBlank()}
                val targetUrl=target.optString("url").takeIf{it.isNotBlank()}?:target.optString("@id").takeIf{it.isNotBlank()}
                require(ownUrl==null||targetUrl==null||exact(address,ownUrl)==exact(address,targetUrl))
                for(key in listOf("url","name","identifier","thumbnailUrl"))if(!target.has(key)&&own.has(key))target.put(key,own.get(key))
                return target
            }
            require(declaredTypes.isEmpty()||declaredTypes.any{it in mediaTypes})
            return own
        }
        FileOutputStream(stage).use{out->
            JsonReader(script.reader(Charsets.UTF_8).buffered()).use{reader->
                reader.isLenient=false
                require(reader.peek()==JsonToken.BEGIN_OBJECT);reader.beginObject();val rootKeys=hashSetOf<String>()
                while(reader.hasNext()){
                    active(stop);val key=reader.nextName();require(rootKeys.add(key));AdaptiveCatalogueResources.check(0L,rootKeys.size.toLong())
                    when(key){
                        "@type"->list="ItemList" in types(reader)
                        "url"->page=locator(reader)
                        "mainEntityOfPage"->owner=locator(reader)
                        "nextPage"->next=locator(reader)
                        "@graph"->{graph=true;reader.skipValue()}
                        "numberOfItems"->{require(reader.peek()==JsonToken.NUMBER||reader.peek()==JsonToken.STRING);declared=reader.nextString().toLong();require(checkNotNull(declared)>=0L)}
                        "itemListElement"->{
                            require(reader.peek()==JsonToken.BEGIN_ARRAY);reader.beginArray();items=true
                            while(reader.hasNext()){
                                active(stop);val value=item(reader)
                                val url=exact(address,value.optString("url").ifBlank{value.optString("@id")})
                                require(url!=null&&!AdaptiveProviderUrl.sameSelection(address,url)){"Unresolved selected catalogue item"}
                                val row=JSONObject().put("url",url)
                                    .put("title",value.optString("name").ifBlank{java.net.URI(url).path.substringAfterLast('/')})
                                value.optString("identifier").takeIf{it.isNotBlank()}?.let{row.put("id",it)}
                                exact(address,value.optString("thumbnailUrl"))?.let{row.put("cover",it)}
                                val bytes=(row.toString()+"\n").toByteArray(Charsets.UTF_8)
                                require(bytes.size.toLong()<=stage.parentFile!!.usableSpace)
                                out.write(bytes);count=Math.addExact(count,1L)
                            }
                            reader.endArray()
                        }
                        else->reader.skipValue()
                    }
                }
                reader.endObject();require(reader.peek()==JsonToken.END_DOCUMENT)
                val at=page?.let{exact(address,it)}
                if(!list||graph||!items||at==null||!AdaptiveProviderUrl.sameSelection(address,at)||
                    "mainEntityOfPage" in rootKeys&&owner?.let{exact(address,it)}?.let{AdaptiveProviderUrl.sameSelection(address,it)}!=true||
                    declared!=null&&checkNotNull(declared)<count)return null
                out.fd.sync()
            }
        }
        return TypedRoster(count,next,declared!=null&&checkNotNull(declared)>count&&next==null)
    }
    fun capture(c:Context,binding:String,address:String,source:File,charset:String?,actual:String,stop:()->Boolean):Nothing{
        require(binding.matches(Regex("[a-f0-9]{64}"))&&AdaptiveProviderUrl.sameSelection(address,actual))
        val encoding=NexusCatalogueEncoding.resolve(source,charset){active(stop)}
        guardMarkup(source,encoding,stop)
        val directory=root(c);val tmp=File.createTempFile("scoped-",".part",directory)
        try{
            var count=0L;var mainCount=0;var next:String?=null;var conflicting=false;var unknown=false
            var hasMore=false;var explicitEnd=false;var baseChanged=false;var denied=false
            var rootElement=false;var typedCount=0L;var selectedLists=0
            var scriptFile:File?=null;var scriptWriter:java.io.Writer?=null
            FileOutputStream(tmp).use{out->
                val stack=ArrayList<Frame>();val tail=StringBuilder()
                fun observeNext(raw:String?){
                    val candidate=exact(address,raw)
                    val previous=next
                    if(candidate==null||previous!=null&&!AdaptiveProviderUrl.sameSelection(previous,candidate))conflicting=true
                    else next=candidate
                }
                val handler=object:DefaultHandler2(){
                    override fun startDTD(name:String?,publicId:String?,systemId:String?){throw SAXException("Catalogue DTD declarations are not admitted")}
                    override fun startElement(uri:String?,local:String?,qName:String?,a:Attributes){
                        active(stop)
                        AdaptiveCatalogueResources.check(0L,stack.size.toLong()+1L)
                        val name=(local?.takeIf{it.isNotBlank()}?:qName.orEmpty()).lowercase()
                        if(stack.isEmpty()){require(!rootElement&&name=="html");rootElement=true}
                        fun attr(key:String)=a.getValue(key)?.trim().orEmpty()
                        val parent=stack.lastOrNull()
                        val isMain=name in roots||attr("role")=="main"
                        if(isMain)mainCount++
                        val main=isMain||parent?.main==true
                        val classes=attr("class").split(Regex("\\s+")).toSet()
                        val hidden=a.getIndex("hidden")>=0||attr("aria-hidden")=="true"||classes.any{it in excludedClasses}
                        val excluded=hidden||name in omitted||parent?.excluded==true
                        val type=attr("itemtype").split(Regex("\\s+")).map{it.substringAfterLast('/').substringAfterLast('#')}
                        val typed=type.any{it in mediaTypes}||parent?.typed==true
                        if(name=="base"&&attr("href").isNotEmpty())baseChanged=true
                        if(name=="script"){
                            if(!excluded&&attr("type").equals("application/ld+json",true)){
                                require(scriptWriter==null)
                                val stage=File.createTempFile("typed-",".json",directory);scriptFile=stage;scriptWriter=stage.writer(Charsets.UTF_8).buffered()
                            }else unknown=true
                        }else require(scriptWriter==null){"Nested markup in typed script is not admitted"}
                        if(main&&!excluded&&attr("data-has-more").lowercase() in setOf("true","1"))hasMore=true
                        if(isMain&&!excluded&&attr("data-has-more").lowercase() in setOf("false","0"))explicitEnd=true
                        val rel=attr("rel").split(Regex("\\s+")).map{it.lowercase()}
                        val disabled=a.getIndex("disabled")>=0||attr("aria-disabled")=="true"
                        val control=("next" in rel||attr("data-next-url").isNotEmpty())&&!hidden&&!disabled
                        if(control&&(main&&!excluded||name=="link"&&parent?.name=="head"))
                            observeNext(attr("data-next-url").ifBlank{attr("href")})
                        else if(control)unknown=true
                        val href=if(main&&!excluded&&name=="a"&&("bookmark" in rel||typed&&attr("itemprop") in setOf("url","mainEntityOfPage")))
                            exact(address,attr("href"))?.takeUnless{AdaptiveProviderUrl.sameSelection(address,it)}else null
                        stack+=Frame(name,main,excluded,typed,href,href?.let{StringBuilder()},attr("title").takeIf{it.isNotBlank()},control)
                    }
                    override fun characters(ch:CharArray,start:Int,length:Int){
                        active(stop)
                        scriptWriter?.let{writer->writer.write(ch,start,length);return}
                        AdaptiveCatalogueResources.check(length.toLong()*2L,0)
                        val raw=String(ch,start,length)
                        // A rolling challenge witness does not accumulate body prose.
                        tail.append(raw.lowercase())
                        if(challenge.any{tail.contains(it)})denied=true
                        if(tail.length>4096)tail.delete(0,tail.length-4096)
                        var retained=0L
                        for(row in stack){
                            retained=Math.addExact(retained,(row.explicitTitle?.length?:0).toLong())
                            row.title?.let{title->retained=Math.addExact(retained,Math.addExact(title.length.toLong(),length.toLong()))}
                        }
                        AdaptiveCatalogueResources.check(Math.multiplyExact(retained,2L),stack.size.toLong())
                        for(row in stack)row.title?.append(raw)
                    }
                    override fun endElement(uri:String?,local:String?,qName:String?){
                        active(stop)
                        val row=stack.removeAt(stack.lastIndex)
                        if(row.name=="script"&&scriptWriter!=null){
                            val script=checkNotNull(scriptFile);scriptWriter?.close();scriptWriter=null;scriptFile=null
                            val parsed=File.createTempFile("typed-",".rows",directory)
                            try{
                                val roster=try{typedRoster(script,parsed,address,stop)}catch(e:Exception){active(stop);null}
                                if(roster==null)unknown=true else {
                                    parsed.inputStream().buffered().use{input->val buffer=ByteArray(64*1024);while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n>0)out.write(buffer,0,n)}}
                                    count=Math.addExact(count,roster.count);typedCount=Math.addExact(typedCount,roster.count)
                                    selectedLists++;if(selectedLists>1||roster.unclosedInventory)unknown=true
                                    roster.next?.let(::observeNext)
                                }
                            }finally{script.delete();parsed.delete()}
                            return
                        }
                        val address=row.link?:return
                        val title=row.explicitTitle?:row.title?.toString()?.trim().orEmpty()
                        val value=JSONObject().put("url",address).put("title",title.ifBlank{java.net.URI(address).path.substringAfterLast('/')})
                        val bytes=(value.toString()+"\n").toByteArray(Charsets.UTF_8)
                        if(bytes.size.toLong()>tmp.parentFile!!.usableSpace)throw IOException("Catalogue metadata staging space exhausted")
                        out.write(bytes);count=Math.addExact(count,1L)
                    }
                    override fun resolveEntity(publicId:String?,systemId:String?):InputSource=throw SAXException("External catalogue declarations are not admitted")
                }
                val factory=SAXParserFactory.newInstance().apply{
                    isNamespaceAware=true
                    runCatching{setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)}
                    setFeature("http://xml.org/sax/features/external-general-entities",false)
                    setFeature("http://xml.org/sax/features/external-parameter-entities",false)
                }
                try{encoding.reader(source).use{input->
                    val parsed=InputSource(input)
                    val reader=factory.newSAXParser().xmlReader
                    reader.setProperty("http://xml.org/sax/properties/lexical-handler",handler)
                    reader.contentHandler=handler;reader.entityResolver=handler;reader.errorHandler=handler
                    reader.parse(parsed)
                }}finally{scriptWriter?.close();scriptFile?.delete()}
                require(stack.isEmpty()&&rootElement&&(mainCount==1||mainCount==0&&typedCount>0L)&&!denied&&!baseChanged&&count>0L){
                    "Oversized catalogue has no unique verified main listing or requires browser access"
                }
                out.fd.sync()
            }
            // No completion inferred from an absent link or unsupported
            // metadata. A positive actual publisher end is separate.
            val token=UUID.randomUUID().toString()
            val metadata=JSONObject().put("token",token).put("address",address).put("bytes",tmp.length()).put("count",count)
                .put("next",next?:JSONObject.NULL).put("conflicting",conflicting||explicitEnd&&next!=null)
                .put("terminal",explicitEnd&&!hasMore&&next==null&&!unknown&&!conflicting)
                .put("uncertain",unknown||hasMore&&next==null).put("capturedAt",System.currentTimeMillis())
            val previous=runCatching{JSONObject(android.util.AtomicFile(manifest(c,binding)).readFully().toString(Charsets.UTF_8)).getString("token")}.getOrNull()
            val target=file(c,binding,token)
            // Atomic metadata replacement after exact EOF and complete parse.
            if(!tmp.renameTo(target))throw IOException("Cannot commit scoped catalogue rows")
            metadata.put("stamp",target.lastModified())
            val atomic=android.util.AtomicFile(manifest(c,binding));val descriptor=atomic.startWrite()
            try{descriptor.write(metadata.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(descriptor)}
            catch(t:Throwable){atomic.failWrite(descriptor);throw t}
            previous?.takeUnless{it==token}?.let{runCatching{file(c,binding,it).delete()}}
            throw Captured(metadata)
        }finally{tmp.delete()}
    }
    fun retained(c:Context,binding:String,address:String):JSONObject?{
        return runCatching{JSONObject(android.util.AtomicFile(manifest(c,binding)).readFully().toString(Charsets.UTF_8))}.getOrNull()
            ?.takeIf{row->runCatching{val rows=file(c,binding,row.getString("token"))
                row.optString("address")==address&&rows.isFile&&rows.length()==row.optLong("bytes")&&rows.lastModified()==row.optLong("stamp")}.getOrDefault(false)}
    }
    data class Slice(val rows:List<JSONObject>,val offset:Long,val end:Boolean)
    fun slice(c:Context,binding:String,receipt:JSONObject,offset:Long,stop:()->Boolean):Slice{
        val rows=file(c,binding,receipt.getString("token"));require(offset in 0L..receipt.getLong("bytes"))
        require(rows.length()==receipt.getLong("bytes")&&rows.lastModified()==receipt.getLong("stamp"))
        RandomAccessFile(rows,"r").use{input->
            input.seek(offset);val result=ArrayList<JSONObject>();var retainedBytes=0L
            repeat(128){
                active(stop)
                val start=input.filePointer
                try{
                    val line=NexusCatalogueRows.read(input,retainedBytes){active(stop)}?:return Slice(result,input.filePointer,true)
                    retainedBytes=Math.addExact(retainedBytes,line.bytes.toLong())
                    result+=JSONObject(line.text)
                }catch(resource:com.azrael.galleryflow.AdapterException){
                    // A row that does not currently fit never advances the
                    // committed cursor. Earlier complete rows remain usable.
                    input.seek(start)
                    if(result.isEmpty())throw resource
                    return Slice(result,start,false)
                }
            }
            return Slice(result,input.filePointer,input.filePointer==input.length())
        }
    }
}
