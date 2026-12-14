package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Explicit upper bound on a targeted edit, in parent final-pixel space.
 * Frames and pixel intervals are zero-based and half-open. */
internal data class E04Repair(
    val width:Int,val height:Int,val first:Int,val until:Int,
    val left:Int=0,val top:Int=0,val right:Int=width,val bottom:Int=height,
    val threshold:Int?=null
){
    fun check(frames:Int,w:Int=width,h:Int=height){
        require(width==w&&height==h&&w>0&&h>0&&w.toLong()*h<=Int.MAX_VALUE/4){"Match the exact parent pixel grid"}
        require(first>=0&&until.toLong() in (first.toLong()+1)..frames.toLong()){"Choose a nonempty frame interval inside the shot"}
        require(left>=0&&top>=0&&right in 1..width&&bottom in 1..height&&right>left&&bottom>top){
            "Select a nonempty rectangle inside the parent image"
        }
        require(threshold==null||threshold in 1..255)
        require(first>0||until<frames||left>0||top>0||right<width||bottom<height||threshold!=null){
            "Narrow the area or time, or use the whole-shot edit instead"
        }
    }
    fun json()=JSONObject().put("width",width).put("height",height).put("first",first).put("until",until)
        .put("left",left).put("top",top).put("right",right).put("bottom",bottom).put("threshold",threshold)
    fun needsMask(frame:Int)=threshold!=null&&frame>=first&&frame<until
    companion object{
        fun read(row:JSONObject)=E04Repair(row.getInt("width"),row.getInt("height"),row.getInt("first"),row.getInt("until"),
            row.getInt("left"),row.getInt("top"),row.getInt("right"),row.getInt("bottom"),
            if(row.has("threshold"))row.getInt("threshold")else null).also{require(NexusCorpusProtocol.same(row,it.json()))}
    }
}

/** Host-side authority enforcement, not a second renderer. E04 creates
 * both the proposed pixels and optional narrowing mask. The unmodified
 * parent is the sole byte source for all protected samples. */
internal class NexusAnimationRepair(val scope:E04Repair,private val frames:Int){
    private val p=NexusCorpusProtocol
    private val before=MessageDigest.getInstance("SHA-256")
    private val after=MessageDigest.getInstance("SHA-256")
    private val proposals=MessageDigest.getInstance("SHA-256")
    private val selected=MessageDigest.getInstance("SHA-256")
    private val predictions=MessageDigest.getInstance("SHA-256")
    private var editable=0L
    private var changed=0L
    private var cursor=0
    private val area=Math.multiplyExact(scope.width,scope.height)
    init{scope.check(frames)}

    fun enforce(frame:Int,original:ByteArray,proposal:ByteArray,mask:ByteArray?,check:()->Unit){
        require(cursor==frame&&cursor in 0 until frames&&original!==proposal)
        require(original.size==area*4&&proposal.size==original.size&&scope.needsMask(frame)==(mask!=null))
        if(mask!=null){require(mask.size==area);predictions.update(mask)}
        proposals.update(proposal)
        val active=frame in scope.first until scope.until
        var start=0
        fun preserve(end:Int){
            if(start<end){
                before.update(original,start,end-start)
                original.copyInto(proposal,start,start,end)
                after.update(proposal,start,end-start)
            }
        }
        val allowed=ByteArray(scope.width)
        for(y in 0 until scope.height){
            check()
            val acceptRow=active&&y in scope.top until scope.bottom
            for(x in 0 until scope.width){
                val i=y*scope.width+x
                val grant=acceptRow&&x in scope.left until scope.right&&
                    (mask==null||(mask[i].toInt() and 255)>=checkNotNull(scope.threshold))
                allowed[x]=if(grant)1 else 0
                if(grant){
                    val at=4*i
                    preserve(at)
                    editable++
                    if(original[at]!=proposal[at]||original[at+1]!=proposal[at+1]||
                       original[at+2]!=proposal[at+2]||original[at+3]!=proposal[at+3])changed++
                    start=at+4
                }
            }
            selected.update(allowed)
        }
        preserve(original.size)
        cursor++
    }
    fun evidence(parent:String):JSONObject{
        require(cursor==frames&&p.sha.matches(parent))
        val saved=p.hex(before.digest())
        require(saved==p.hex(after.digest())){"A protected pixel changed"}
        require(editable>0){"No pixels met the chosen repair scope. The parent is unchanged."}
        require(changed>0){"No permitted pixel changed. The parent is unchanged."}
        val retained=area.toLong()*frames-editable
        require(retained>0){"The scope protected no pixels. Narrow it, or explicitly revise the whole shot."}
        return scope.json().put("parentSha256",parent).put("candidateSha256",p.hex(proposals.digest()))
            .put("maskSha256",p.hex(selected.digest())).put("retainedSha256",saved)
            .put("protected",retained).put("editable",editable).put("changed",changed)
            .apply{if(scope.threshold!=null)put("probabilitySha256",p.hex(predictions.digest()))}
    }
    companion object{
        /** Never include a raw frame, probability image, pathname or
         * selector cache key in a shared receipt. */
        fun summary(row:JSONObject,frames:Int):JSONObject{
            val p=NexusCorpusProtocol
            val allowed=JSONObject()
            for(k in listOf("width","height","first","until","left","top","right","bottom","threshold"))
                if(row.has(k))allowed.put(k,row.getInt(k))
            val scope=E04Repair.read(allowed);scope.check(frames)
            val n=row.getLong("editable")
            val locked=row.getLong("protected")
            val changed=row.getLong("changed")
            require(locked>0&&n>0&&Math.addExact(locked,n)==scope.width.toLong()*scope.height*frames&&changed in 1..n)
            val upper=(scope.right-scope.left).toLong()*(scope.bottom-scope.top)*(scope.until-scope.first)
            require(if(scope.threshold==null)n==upper else n<=upper)
            allowed.put("editable",n).put("protected",locked).put("changed",changed)
            val hashes=listOf("parentSha256","candidateSha256","maskSha256","retainedSha256")
            for(k in if(scope.threshold==null)hashes else hashes+"probabilitySha256"){
                val digest=row.getString(k);require(p.sha.matches(digest));allowed.put(k,digest)
            }
            require(p.same(row,allowed))
            return allowed
        }

        /** Recover only an exact frame + edition + direction + section.
         * A threshold edit reuses the prediction, never the previous grant. */
        fun localize(base:File,shot:E04Shot,frame:Int,original:ByteArray,script:JSONObject?,
                     invoke:(JSONObject)->JSONObject):ByteArray{
            val seq=NexusAnimationSequence
            val p=NexusCorpusProtocol
            val size=original.size/4
            val key=seq.sha(original)
            val q=JSONObject().put("mode","localize").put("instruction",shot.instruction).put("imageSha256",key)
                .put("writing",script?.let{p.copy(it).put("offset",frame)})
            val id=p.digest(q.put("schema","nexus.e04-localize/1").put("producer",base.name))
            val store=NexusAnimationTakes
            val cache=File(store.directory(base,"edit-masks"),id)
            require(cache.canonicalFile==cache)
            if(cache.exists()){
                require(cache.isFile&&cache.length()==size+64L)
                val bytes=cache.readBytes()
                val mask=bytes.copyOfRange(64,bytes.size)
                require(String(bytes,0,64,Charsets.US_ASCII)==p.digest(id+seq.sha(mask)))
                return mask
            }
            val out=invoke(q.put("image",seq.hex(original)))
            require(out.getString("imageSha256")==key)
            val bytes=seq.unpack(out.getString("probability"),size)
            val digest=seq.sha(bytes)
            require(digest==out.getString("maskSha256"))
            store.write(cache,p.utf8(p.digest(id+digest))+bytes)
            return bytes
        }
    }
}
