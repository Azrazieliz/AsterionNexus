package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.security.MessageDigest
import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import java.io.File

/** Host observes exact selected K01 source projections and an actual parent
 * crop. Learned feature extraction and reference intervention live in Files. */
internal object NexusArtworkIdentityReference {
    const val OVERLAP="asterion.artwork-k01-projected-overlap-support/1"
    const val SCHEMA="asterion.artwork-k01-latent-reference-plan/2"
    const val FEEDBACK_PLAN="asterion.artwork-k01-latent-reference-plan/3"
    const val FEEDBACK="asterion.artwork-k01-reference-observation/1"
    private val p=NexusCorpusProtocol
    private fun bytes(hex:String):ByteArray{
        require(hex.length%2==0&&hex.all{it in '0'..'9'||it in 'a'..'f'})
        return ByteArray(hex.length/2){i->((hex[i*2].digitToInt(16)*16)+hex[i*2+1].digitToInt(16)).toByte()}
    }
    private fun sha(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun source(identity:String,pin:JSONObject,observations:JSONObject):JSONObject?{
        require(pin.getString("profile")=="K01"&&identity.isNotBlank()&&observations.getString("schema")=="asterion.character-regions/1")
        val originals=observations.getJSONArray("originals")
        if(originals.length()<2)return null
        // The signed study's first original remains its exact canonical
        // resource, never an externally looked-up or reconstructed image.
        require(originals.getJSONObject(0).getString("canonicalResourceSha256")==originals.getJSONObject(0).getString("sha256"))
        val detail=(0 until originals.length()).all{originals.getJSONObject(it).optString("detailRgba").length==64*64*8}
        val side=if(detail)64 else 32;val key=if(detail)"detailRgba" else "rgba"
        val views=JSONArray();val sourceIds=mutableSetOf<String>();val projections=mutableSetOf<String>()
        for(i in 0 until originals.length()){
            val row=originals.getJSONObject(i);val original=row.getString("sha256");val encoded=row.getString(key)
            require(p.sha.matches(original)&&encoded.length==side*side*8)
            val raw=bytes(encoded);val projection=sha(raw)
            // Same-origin or identical projections are not independent views.
            if(!sourceIds.add(original)||!projections.add(projection))continue
            views.put(JSONObject().put("originalSha256",original).put("projectionSha256",projection).put("width",side).put("height",side).put("rgba",encoded))
        }
        return if(views.length()<2)null else JSONObject().put("identity",identity).put("knowledgePin",p.copy(pin)).put("side",side).put("views",views)
    }
    const val ORIGINAL_PROJECTION="asterion.k01-native-original-projection/1"
    /** Actual acquired head and transport admission, not a study-sized
     * fixed grid. The source decoder output is NCHW JSON; price a complete
     * binary64 scalar with its delimiter before materializing anything. */
    fun originalSide(w:Int,h:Int,wireBytes:Long,headerBytes:Long,sourceCount:Int,decoderBytes:Long):Int{
        if(w<=0||h<=0||sourceCount<2||wireBytes<=headerBytes||decoderBytes<=0)return 0
        val requestPixels=(wireBytes-headerBytes)/(8L*(sourceCount.toLong()+1))
        val responsePixels=minOf(decoderBytes,wireBytes)/128L
        val pixels=minOf(requestPixels,responsePixels,w.toLong()*h)
        var side=minOf(w,h,kotlin.math.sqrt(pixels.toDouble()).toInt())
        while(side>0&&side.toLong()*side>pixels)side--
        return side
    }
    @Synchronized fun originalSource(c:Context,row:JSONObject,identity:String,pin:JSONObject,observations:JSONObject,legacy:JSONObject?,
                       grid:NexusCanvasCapacity.Grid,wireBytes:Long,context:JSONObject,rules:JSONArray,seed:String,signal:CancellationSignal):JSONObject?{
        val originals=observations.getJSONArray("originals")
        if(originals.length()<2)return legacy
        require(originals.getJSONObject(0).getString("canonicalResourceSha256")==originals.getJSONObject(0).getString("sha256"))
        val ids=(0 until originals.length()).map{originals.getJSONObject(it).getString("sha256")}.toSet()
        require(ids.all{p.sha.matches(it)})
        val header=context.toString().toByteArray(Charsets.UTF_8).size.toLong()+rules.toString().toByteArray(Charsets.UTF_8).size.toLong()+
            pin.toString().toByteArray(Charsets.UTF_8).size+16384L+ids.size*1024L
        val output=NexusKnowledgeFiles.admission(c,NexusKnowledgeFiles.binding(row)).resources.getLong("output_bytes")
        val side=originalSide(grid.w,grid.h,wireBytes,header,ids.size,output)
        if(side<2||side<=(legacy?.getInt("side")?:0))return legacy
        val dir=File(c.noBackupFilesDir,"nexus-artwork-original-reference");require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val sourceKey=p.digest(JSONObject().put("schema",ORIGINAL_PROJECTION).put("pin",pin).put("identity",identity).put("side",side)
            .put("originals",JSONArray(ids.sorted())).put("policy","signed-custody-full-normalized-lanczos3"))
        val stored=AtomicFile(File(dir,"$sourceKey.signed"))
        val routeKey=p.digest("$sourceKey/$seed");val route=AtomicFile(File(dir,"route-$routeKey.signed"))
        fun verify(value:JSONObject):JSONObject{
            require(value.getString("identity")==identity&&p.same(value.getJSONObject("knowledgePin"),pin)&&value.getInt("side")==side&&value.getString("sourcePolicy")==ORIGINAL_PROJECTION)
            val views=value.getJSONArray("views");require(views.length()>=2)
            val seen=hashSetOf<String>();val projections=hashSetOf<String>()
            for(i in 0 until views.length()){
                val v=views.getJSONObject(i);val original=v.getString("originalSha256");val projection=v.getString("projectionSha256");val custody=v.getJSONObject("originalCustody")
                require(original in ids&&seen.add(original)&&projections.add(projection)&&p.sha.matches(projection)&&v.getInt("width")==side&&v.getInt("height")==side&&
                    v.getString("rgba").length==side*side*8&&sha(bytes(v.getString("rgba")))==projection&&custody.getString("schema")==ORIGINAL_PROJECTION&&
                    custody.getString("selectedRevision")==pin.getString("revision")&&custody.getString("namespace")==pin.getString("namespace")&&
                    custody.getString("projectionSha256")==projection&&custody.getString("filter")=="lanczos3"&&custody.getBoolean("fullOriginalSourceWindow")&&
                    custody.getLong("sourceBytes")>0&&custody.getString("sourceRole") in setOf("signed-canonical","signed-original-reference-custody"))
            }
            return value
        }
        val chosen=NexusPhoneReview.load(route)
        if(chosen?.optString("sourceKey")==sourceKey&&chosen.optString("state")=="historical-study-fallback")return legacy
        val cached=NexusPhoneReview.load(stored)
        if(cached!=null){
            require(cached.getString("sourceKey")==sourceKey)
            return verify(cached.getJSONObject("source"))
        }
        // One independent projection bank per exact signed source/grid. A
        // temporary fallback is explicit and frozen for this work seed,
        // not an irrevocable decision for later independent creations.
        val available=NexusPhoneBudget.spendable(dir)
        fun fallback():JSONObject?{
            if(available>=32768L)NexusPhoneReview.save(route,JSONObject().put("sourceKey",sourceKey).put("state","historical-study-fallback"))
            return legacy
        }
        if(available<side.toLong()*side*8L*ids.size*2+65536L)return fallback()
        val views=try{NexusGeometryReferenceViews.artworkOriginals(c,row,ids,side,signal)}catch(e:Exception){
            signal.throwIfCanceled();val why=e.message.orEmpty()
            if(!(e is NexusResidentBudget.MemoryPressure||listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE","E_UNSUPPORTED").any{why.contains(it)}))throw e
            return fallback()
        }
        if(views.length()<2)return fallback()
        val exact=verify(JSONObject().put("identity",identity).put("knowledgePin",p.copy(pin)).put("side",side).put("sourcePolicy",ORIGINAL_PROJECTION).put("views",views))
        if(exact.toString().toByteArray(Charsets.UTF_8).size.toLong()+header+side.toLong()*side*8>wireBytes)return fallback()
        NexusPhoneReview.save(stored,JSONObject().put("sourceKey",sourceKey).put("source",exact))
        return exact
    }
    fun manifest(references:JSONArray)=JSONArray((0 until references.length()).map{i->
        val row=p.copy(references.getJSONObject(i));val views=row.getJSONArray("views")
        for(j in 0 until views.length())views.getJSONObject(j).remove("rgba")
        row
    })
    data class Subject(val id:String,val box:List<Double>)
    /** Match the native authored subject bounds contract. No positional
     * inference, order-based ownership, or automatic face localization. */
    fun subjects(construction:JSONObject):List<Subject>?{
        val actual=authoredSubjects(construction)
        return actual.takeIf{it.isNotEmpty()&&it.size==construction.optJSONArray("characters")?.length()}
    }
    /** Partial arrangement remains useful: an absent/ambiguous aperture is
     * not ownership evidence, nor grounds to discard other authored regions. */
    fun authoredSubjects(construction:JSONObject):List<Subject>{
        val chars=construction.optJSONArray("characters")?:return emptyList()
        val scene=construction.optJSONObject("scene")?:return emptyList()
        val ids=(0 until chars.length()).map{chars.getJSONObject(it).getString("id")}
        if(ids.any(String::isBlank)||ids.toSet().size!=ids.size)return emptyList()
        val output=mutableListOf<Subject>()
        for(id in ids){
            val matches=linkedSetOf<List<Double>>();val pending=ArrayDeque<Any>();pending.add(scene)
            while(pending.isNotEmpty())when(val value=pending.removeLast()){
                is JSONObject->{
                    if(listOf("characterIdentity","character","subject","identity").any{value.opt(it)==id}){
                        value.optJSONArray("bounds")?.takeIf{it.length()==4}?.let{bounds->
                            val box=(0..3).map{bounds.optDouble(it,Double.NaN)}
                            if(box.all{it.isFinite()&&it in 0.0..1.0}&&box[0]<box[2]&&box[1]<box[3])matches.add(box)
                        }
                    }
                    value.keys().asSequence().filter{it!="artworkObservation"}.forEach{key->value.opt(key)?.let{pending.add(it)}}
                }
                is JSONArray->for(j in 0 until value.length())value.opt(j)?.let{pending.add(it)}
            }
            if(matches.size==1)output.add(Subject(id,matches.single()))
        }
        return output
    }
    private fun inside(box:List<Double>,x:Double,y:Double)=x>=box[0]&&x<box[2]&&y>=box[1]&&y<box[3]
    fun parent(file:RandomAccessFile,w:Int,h:Int,subject:Subject,all:List<Subject>,side:Int,rasterSha:String,cancel:()->Unit):JSONObject?=parent(file,w,h,subject,all,side,rasterSha,cancel,false)
    fun parent(file:RandomAccessFile,w:Int,h:Int,subject:Subject,all:List<Subject>,side:Int,rasterSha:String,cancel:()->Unit,allowOverlap:Boolean):JSONObject?{
        val a=subject.box;val spanW=a[2]-a[0];val spanH=a[3]-a[1]
        require(p.sha.matches(rasterSha)&&side>0&&w>0&&h>0)
        val rgba=NexusCanvasProjection.projectRegion(file,w,h,a[0]*w,a[1]*h,spanW*w,spanH*h,side,side,w,h,true,cancel)
        var visible=0
        for(y in 0 until side){cancel();for(x in 0 until side){
            val gx=a[0]+(x+0.5)*spanW/side;val gy=a[1]+(y+0.5)*spanH/side;val at=(y*side+x)*4
            val sx=(gx*w-0.5).coerceIn(0.0,w-1.0);val sy=(gy*h-0.5).coerceIn(0.0,h-1.0)
            val xs=if(sx==sx.toInt().toDouble())listOf(sx.toInt())else listOf(sx.toInt(),minOf(w-1,sx.toInt()+1))
            val ys=if(sy==sy.toInt().toDouble())listOf(sy.toInt())else listOf(sy.toInt(),minOf(h-1,sy.toInt()+1))
            // All actual source interpolation taps must remain in the
            // uniquely authored aperture. Never mix a competing subject
            // into this parent's reference moment through a crop edge.
            if(xs.any{ix->ys.any{iy->val px=(ix+0.5)/w;val py=(iy+0.5)/h;
                    !inside(a,px,py)||(!allowOverlap||!all.any{it.id!=subject.id&&inside(it.box,gx,gy)})&&all.any{it.id!=subject.id&&inside(it.box,px,py)}}})rgba.fill(0,at,at+4)
            if((rgba[at+3].toInt() and 255)>0)visible++
        }}
        if(visible==0)return null
        return JSONObject().put("parentRasterSha256",rasterSha).put("projectionSha256",sha(rgba)).put("width",side).put("height",side).put("rgba",p.hex(rgba)).also{if(allowOverlap)it.put("overlapCandidate",OVERLAP)}
    }
    fun verifyPlan(plan:JSONObject,source:JSONObject,subject:Subject,parentSha:String,revision:String,head:String){
        require(plan.getString("schema") in setOf(SCHEMA,FEEDBACK_PLAN)&&plan.getString("identity")==subject.id&&plan.getString("identity")==source.getString("identity")&&
            plan.getString("parentRasterSha256")==parentSha&&plan.getString("producerRevision")==revision&&plan.getString("artworkHead")==head&&
            !plan.getBoolean("identityEstablished")&&p.sha.matches(plan.getString("digest"))&&p.same(plan.getJSONObject("knowledge"),source.getJSONObject("knowledgePin")))
        val bounds=plan.getJSONArray("bounds");require(bounds.length()==4&&(0..3).all{bounds.getDouble(it)==subject.box[it]})
        val observed=plan.getJSONArray("referenceViews");val expected=source.getJSONArray("views");require(observed.length()==expected.length())
        for(i in 0 until observed.length()){
            for(key in listOf("originalSha256","projectionSha256"))require(observed.getJSONObject(i).getString(key)==expected.getJSONObject(i).getString(key))
            for(key in listOf("width","height"))require(observed.getJSONObject(i).getInt(key)==expected.getJSONObject(i).getInt(key))
            expected.getJSONObject(i).optJSONObject("originalCustody")?.let{require(p.same(it,observed.getJSONObject(i).getJSONObject("originalCustody")))}
        }
        val delta=plan.getJSONArray("delta");require(delta.length()>0&&(0 until delta.length()).all{delta.getDouble(it).isFinite()})
        if(plan.getString("schema")==FEEDBACK_PLAN){
            require(plan.getDouble("parentSupport").let{it.isFinite()&&it>0.0&&it<=1.0})
            val rows=plan.getJSONArray("envelope");var previous=-1
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val channel=row.getInt("channel")
                val low=row.getDouble("low");val high=row.getDouble("high");val scale=row.getDouble("scale");val confidence=row.getDouble("confidence")
                require(channel>previous&&channel<delta.length()&&listOf(low,high,scale,confidence).all{it.isFinite()}&&low<=high&&scale>0&&high-low<scale&&confidence>0&&confidence<=1);previous=channel
            }
        }
        val local=plan.getJSONObject("local")
        require(local.getString("schema")=="asterion.artwork-k01-local-latent-consensus/1"&&!local.getBoolean("claimsNamedPart")&&!local.getBoolean("claimsIdentity"))
        fun grid(raw:JSONArray):Long{require(raw.length()==2&&raw.getLong(0)>0&&raw.getLong(1)>0);return Math.multiplyExact(raw.getLong(0),raw.getLong(1))}
        val extent=grid(local.getJSONArray("grid"));val reference=local.getJSONArray("referenceGrids")
        require(reference.length()==expected.length()&&(0 until reference.length()).all{reference.getJSONArray(it).toString()==local.getJSONArray("grid").toString()})
        val cells=local.getJSONArray("cells");val status=local.getString("status");require(status=="measured"||status=="resource-deferred"&&cells.length()==0);var last=-1L
        for(i in 0 until cells.length()){
            val row=cells.getJSONObject(i);val index=row.getLong("index");val direction=row.getJSONArray("delta")
            require(index>last&&index<extent&&direction.length()==delta.length()&&(0 until direction.length()).all{direction.getDouble(it).isFinite()}&&(0 until direction.length()).any{direction.getDouble(it)!=0.0});last=index
            val witnesses=row.getJSONArray("witnesses");val distinct=mutableSetOf<Int>();require(witnesses.length()>=2)
            for(j in 0 until witnesses.length()){val pair=witnesses.getJSONArray(j);val v=pair.getInt(0);val cell=pair.getLong(1);require(pair.length()==2&&v in 0 until reference.length()&&distinct.add(v)&&cell>=0&&cell<grid(reference.getJSONArray(v)))}
        }
        local.optJSONObject("recovery")?.let{recovery->
            val perspective=recovery.getString("schema")=="asterion.artwork-k01-local-perspective-recovery/1"
            require((perspective||recovery.getString("schema")=="asterion.artwork-k01-local-affine-recovery/1")&&recovery.getString("status") in setOf("measured","resource-deferred"))
            if(perspective)require(recovery.getString("perspectiveStatus") in setOf("measured","resource-deferred"))
            if(recovery.has("curvedStatus"))require(perspective&&recovery.getString("curvedStatus") in setOf("measured","resource-deferred"))
            val witnesses=recovery.getJSONArray("witnesses");if(recovery.getString("status")=="resource-deferred")require(witnesses.length()==0)
            val incidence=mutableSetOf<Triple<Long,Int,Long>>()
            for(table in listOfNotNull(cells,local.optJSONObject("assessment")?.optJSONArray("cells"))){
                for(i in 0 until table.length()){val row=table.getJSONObject(i);val entries=row.getJSONArray("witnesses")
                    for(j in 0 until entries.length()){val pair=entries.getJSONArray(j);incidence.add(Triple(row.getLong("index"),pair.getInt(0),pair.getLong(1)))}}
            }
            val seen=mutableSetOf<Pair<Long,Int>>()
            val width=local.getJSONArray("grid").getLong(0)
            for(i in 0 until witnesses.length()){
                val row=witnesses.getJSONObject(i);val index=row.getLong("index");val view=row.getInt("view");val cell=row.getLong("cell")
                val residual=row.getDouble("heldOutResidualCells");val anchors=row.getJSONArray("anchors")
                val projective=perspective&&row.getString("model")=="projective"
                val curved=perspective&&row.getString("model")=="curved";val chart=projective||curved
                if(perspective)require(row.getString("model") in setOf("affine","projective","curved")&&(!projective||recovery.getString("perspectiveStatus")=="measured")&&(!curved||recovery.getString("curvedStatus")=="measured"))
                require(index in 0L until extent&&view in 0 until reference.length()&&cell in 0L until extent&&seen.add(index to view)&&
                    Triple(index,view,cell) in incidence&&residual.isFinite()&&residual in 0.0..1.000000000001&&anchors.length()>=(if(curved)7 else if(projective)5 else 4))
                val parents=mutableSetOf<Long>();val sources=mutableSetOf<Long>();val sectors=mutableSetOf<Pair<Int,Int>>()
                if(chart)require(anchors.length()<=8)
                for(a in 0 until anchors.length()){
                    val pair=anchors.getJSONArray(a);val x=pair.getLong(0);val y=pair.getLong(1)
                    if(chart)require(sectors.add((x%width).compareTo(index%width) to (x/width).compareTo(index/width)))
                    require(pair.length()==2&&x in 0L until extent&&y in 0L until extent&&x!=index&&y!=cell&&parents.add(x)&&sources.add(y)&&
                        (chart||kotlin.math.abs(x%width-index%width)<=1&&kotlin.math.abs(x/width-index/width)<=1))
                }
            }
        }
    }
    const val ACQUISITION="asterion.artwork-k01-reference-acquisition/1"
    const val FINE="asterion.artwork-current-parent-local-detail/1"
    fun hasLocalDirection(plan:JSONObject)=plan.optString("schema")==FEEDBACK_PLAN&&plan.optJSONObject("local")?.optString("status")=="measured"&&
        plan.optJSONObject("local")?.optJSONArray("cells")?.length()?.let{it>0}==true
    fun verifyAcquisition(plan:JSONObject,source:JSONObject,actual:JSONObject):JSONObject{
        val views=source.getJSONArray("views").length();val reused=actual.getBoolean("actualRetainedReferenceReuse")
        require(actual.getString("schema")==ACQUISITION&&p.sha.matches(actual.getString("bankKey"))&&actual.getInt("actualIndependentViews")==views&&
            actual.getInt("sourceEncoderCallsThisRun")==if(reused)0 else views)
        require(actual.getInt("currentParentEncoderCalls")==1&&actual.getString("parentRasterSha256")==plan.getString("parentRasterSha256")&&
            (actual.optLong("sourceEncoderAttemptedInvocations",actual.getLong("sourceEncoderCallsThisRun"))>=actual.getLong("sourceEncoderCallsThisRun"))&&
            actual.optLong("parentEncoderAttemptedInvocations",1)>=1)
        return actual
    }
    fun hasAssessment(plan:JSONObject)=plan.optString("schema")==FEEDBACK_PLAN&&(plan.optJSONArray("envelope")?.length()?.let{it>0}==true||plan.optJSONObject("local")?.optJSONObject("assessment")?.optJSONArray("cells")?.length()?.let{it>0}==true)
    fun verifyOverlap(crop:JSONObject,proof:JSONObject):String{
        val rgba=bytes(crop.getString("rgba"));val mask=bytes(proof.getString("mask"));val overlap=bytes(proof.getString("overlapMask"))
        require(proof.getString("schema")==OVERLAP&&proof.optJSONObject("themeAuthority")!=null&&proof.getString("projectionSha256")==crop.getString("projectionSha256")&&
            proof.getJSONArray("grid").toString()==JSONArray(listOf(crop.getInt("width"),crop.getInt("height"))).toString()&&
            mask.size==rgba.size/4&&overlap.size==mask.size&&overlap.indices.all{overlap[it]>=0.toByte()&&overlap[it]<=mask[it]}&&sha(overlap)==proof.getString("overlapMaskSha256")&&
            proof.getLong("connectedOverlapPixels")==overlap.count{it==1.toByte()}.toLong()&&mask.all{it==0.toByte()||it==1.toByte()}&&sha(mask)==proof.getString("maskSha256")&&
            p.sha.matches(proof.getString("swatchesSha256"))&&!proof.getBoolean("claimsIdentity")&&
            Math.addExact(proof.getLong("exclusivePixels"),proof.getLong("connectedOverlapPixels"))==mask.count{it==1.toByte()}.toLong())
        val support=sha(ByteArray(mask.size){if(mask[it]==1.toByte())rgba[it*4+3]else 0})
        require(support==proof.getString("supportSha256"));return support
    }
    fun verifyAssessment(plan:JSONObject,crop:JSONObject,actual:JSONObject):JSONObject{
        val raw=bytes(crop.getString("rgba"));require(raw.size%4==0)
        val supportSha=if(plan.has("overlapSupport")){val proof=actual.getJSONObject("overlapSupport");require(proof.getString("swatchesSha256")==plan.getJSONObject("overlapSupport").getString("swatchesSha256")&&p.same(proof.getJSONObject("themeAuthority"),plan.getJSONObject("overlapSupport").getJSONObject("themeAuthority")));verifyOverlap(crop,proof)}else sha(ByteArray(raw.size/4){raw[it*4+3]})
        require(actual.getString("supportSha256")==supportSha&&actual.getString("schema")==FEEDBACK&&actual.getString("planDigest")==plan.getString("digest")&&
            actual.getString("identity")==plan.getString("identity")&&p.same(actual.getJSONObject("knowledge"),plan.getJSONObject("knowledge"))&&
            actual.getString("producerRevision")==plan.getString("producerRevision")&&actual.getString("artworkHead")==plan.getString("artworkHead")&&
            actual.getString("rasterSha256")==crop.getString("parentRasterSha256")&&actual.getString("projectionSha256")==crop.getString("projectionSha256")&&
            actual.getString("artisticAcceptance")=="unreviewed"&&!actual.getBoolean("identityEstablished")&&
            actual.getInt("stableChannels")==plan.getJSONArray("envelope").length()&&actual.getDouble("support") in 0.0..1.0&&
            (if(actual.getInt("stableChannels")==0)actual.isNull("normalizedObservedDistance")else actual.getDouble("normalizedObservedDistance").let{it.isFinite()&&it>=0.0}))
        plan.optJSONObject("local")?.optJSONObject("assessment")?.let{expected->
            val observed=actual.getJSONObject("localObservedAppearance")
            require(observed.getString("schema")==expected.getString("schema")&&observed.getInt("sourceCells")==expected.getJSONArray("cells").length()&&
                !observed.getBoolean("claimsIdentity")&&!observed.getBoolean("claimsNamedPart"))
            val cells=expected.getJSONArray("cells");val byIndex=(0 until cells.length()).map{cells.getJSONObject(it)}.associateBy{it.getInt("index")}
            val measured=observed.getJSONArray("cells");var previous=-1
            for(i in 0 until measured.length()){
                val row=measured.getJSONObject(i);val index=row.getInt("index");val source=checkNotNull(byIndex[index])
                require(index>previous&&row.getInt("channel")==source.getInt("channel")&&row.getDouble("confidence")==source.getDouble("confidence")&&
                    row.getDouble("support") in 0.0..1.0&&row.getDouble("support")>0&&row.getDouble("distance").let{it.isFinite()&&it>=0})
                previous=index
            }
        }
        return actual
    }
    /** Signed reference distance only adjudicates comparative observed
     * appearance. Missing/changed visible support cannot buy an apparent
     * improvement, and incompatible subjects or encoder editions do not
     * generate scores. No absolute identity/quality predicate. */
    fun compareFeedback(a:JSONArray?,b:JSONArray?):Int?{
        if(a==null||b==null||a.length()==0||a.length()!=b.length())return null
        val byPlan=(0 until b.length()).map(b::getJSONObject).associateBy{it.getString("planDigest")}
        var gain=false;var loss=false
        val seen=mutableSetOf<String>()
        for(i in 0 until a.length()){
            val row=a.getJSONObject(i);val digest=row.getString("planDigest")
            if(!seen.add(digest))return null
            val other=byPlan[digest]?:return null
            if(row.getString("identity")!=other.getString("identity")||row.getInt("stableChannels")!=other.getInt("stableChannels")||
                row.getString("supportSha256")!=other.getString("supportSha256"))return null
            if(row.isNull("normalizedObservedDistance")!=other.isNull("normalizedObservedDistance"))return null
            if(!row.isNull("normalizedObservedDistance")){val x=row.getDouble("normalizedObservedDistance");val y=other.getDouble("normalizedObservedDistance");if(x+1e-8<y)gain=true else if(y+1e-8<x)loss=true}
            val local=row.optJSONObject("localObservedAppearance");val prior=other.optJSONObject("localObservedAppearance")
            if((local==null)!=(prior==null))return null
            if(local!=null&&prior!=null){
                if(local.getInt("sourceCells")!=prior.getInt("sourceCells"))return null
                val left=local.getJSONArray("cells");val right=prior.getJSONArray("cells")
                if(left.length()!=right.length())return null
                for(j in 0 until left.length()){
                    val u=left.getJSONObject(j);val v=right.getJSONObject(j)
                    if(u.getInt("index")!=v.getInt("index")||u.getInt("channel")!=v.getInt("channel")||
                        u.getDouble("support")!=v.getDouble("support")||u.getDouble("confidence")!=v.getDouble("confidence"))return null
                    val d=u.getDouble("distance");val e=v.getDouble("distance")
                    if(d+1e-8<e)gain=true else if(e+1e-8<d)loss=true
                }
            }
        }
        return when{gain&&!loss->-1;loss&&!gain->1;!gain&&!loss->0;else->null}
    }
    fun hasDirection(plan:JSONObject)=plan.getJSONArray("delta").let{row->(0 until row.length()).any{row.getDouble(it)!=0.0}}||
        plan.getJSONObject("local").getJSONArray("cells").length()>0
    fun verifyApplied(plans:JSONArray,parentSha:String,actual:JSONObject){
        require(actual.getString("schema")=="asterion.artwork-k01-latent-reference-applied/2"&&!actual.getBoolean("namedPartEstablished")&&actual.getString("parentRasterSha256")==parentSha&&!actual.getBoolean("identityEstablished"))
        val digests=actual.getJSONArray("planDigests");require(digests.length()==plans.length()&&(0 until plans.length()).all{digests.getString(it)==plans.getJSONObject(it).getString("digest")})
        require(actual.getLong("changedLatentCells")>=0&&actual.getLong("changedLatentCodes")>=0&&actual.getLong("localChangedCells")>=0&&actual.getLong("localChangedCodes")>=0)
    }
}
