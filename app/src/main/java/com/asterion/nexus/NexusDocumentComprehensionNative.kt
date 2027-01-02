package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import org.asterion.runtime.NativePackage
import java.util.function.Consumer
import kotlin.math.sqrt

/** Acquired E07 document reading. Reuse the current signed Writer's actual
 * encoder and parser. Every returned semantic claim is independently bound
 * to Unicode scalar offsets and exact source text before presentation. The
 * machine's predicate, polarity, commitment and argument roles are retained
 * as unconfirmed interpretations, never canonical facts or training labels. */
internal object NexusDocumentComprehensionNative {
    private val p = NexusCorpusProtocol
    private val hash=Regex("[0-9a-f]{64}")

    /** Strict consent-free receipt readback: this reflects a locally opened
     * authorized reading operation, and does not issue preferences, Knowledge
     * writes or another independent semantic acceptance. Historical editions
     * without the opt-in claim payload cannot manufacture an observation. */
    internal fun claims(namespace:String,revision:String,source:NexusDocumentComprehensionCore.Anchor,row:JSONObject):List<NexusDocumentComprehensionCore.NativeClaim>{
        val literal=source.source();val digest=p.digest(literal)
        require(row.getString("schema")=="asterion.personal-literary-observation/1"&&row.getString("namespace")==namespace&&
            row.getString("revision")==revision&&row.getString("literalSha256")==digest&&
            row.opt("independentAcceptance")==false&&row.opt("canonicalWrite")==false)
        val parser=row.getString("parserProgramDigest");require(hash.matches(parser))
        if(!row.has("literalObservationPolicy"))return emptyList() // older exact producer: profile only
        require(row.getString("literalObservationPolicy")=="source-bound-acquired-consensus/1")
        if(row.isNull("literalObservation")){
            require(row.getString("state")=="unresolved"&&row.getLong("claimCount")==0L);return emptyList()
        }
        val observed=row.getJSONObject("literalObservation")
        require(observed.getString("schema")=="asterion.writing-narrative-observation/1"&&
            observed.getString("literalSha256")==digest&&observed.getString("parserProgramDigest")==parser&&
            observed.opt("independentAcceptance")==false&&observed.opt("canonicalWrite")==false&&row.getString("state")=="observed")
        fun integer(value:Any):Long=when(value){is Int->value.toLong();is Long->value;else->error("Nonexact acquired integer")}
        fun string(value:Any):String=value as? String?:error("Nontext acquired semantic field")
        fun optionalBoolean(obj:JSONObject,key:String):Boolean=if(obj.has(key))obj.get(key) as? Boolean?:error("Nonboolean acquired boundary status") else false
        val claims=observed.getJSONArray("claims");require(claims.length()>0&&claims.length().toLong()==integer(row.get("claimCount")))
        val scalars=literal.codePointCount(0,literal.length)
        val local=optionalBoolean(observed,"crossWindowSemanticContinuityUnverified")||optionalBoolean(row,"crossWindowSemanticContinuityUnverified")
        return List(claims.length()){i->
            val claim=claims.getJSONObject(i);val span=claim.getJSONArray("span");require(span.length()==2)
            val start=Math.toIntExact(integer(span.get(0)));val end=Math.toIntExact(integer(span.get(1)));require(start>=0&&end>start&&end<=scalars)
            val exact=literal.substring(literal.offsetByCodePoints(0,start),literal.offsetByCodePoints(0,end))
            require(p.digest(exact)==claim.getString("spanSha256"))
            val commitment=string(claim.get("commitment"));val speaker=if(claim.isNull("speaker"))null else string(claim.get("speaker"))
            val atom=claim.getJSONObject("atom");require(atom.length()==4&&atom.get("negative") is Boolean)
            val arguments=atom.getJSONArray("arguments")
            val values=List(arguments.length()){j->
                val arg=arguments.getJSONObject(j);require(arg.length()==2)
                val role=string(arg.get("type"))
                when{
                    arg.has("entity")->NexusDocumentComprehensionCore.NativeArgument(role,"entity",string(arg.get("entity")).also{require(it.isNotBlank())})
                    arg.has("claim")->NexusDocumentComprehensionCore.NativeArgument(role,"claim",string(arg.get("claim")).also{require(hash.matches(it))})
                    arg.has("literal")->{
                        val value=arg.get("literal");require(value !is JSONObject&&value !is org.json.JSONArray)
                        NexusDocumentComprehensionCore.NativeArgument(role,"literal",p.canonical(value))
                    }
                    else->error("Unknown acquired argument form")
                }
            }
            val witness=NexusDocumentComprehensionCore.Anchor(source.section(),source.title(),exact,
                Math.addExact(source.startCodePoint(),start.toLong()),Math.addExact(source.startCodePoint(),end.toLong()),source.coverage())
            NexusDocumentComprehensionCore.NativeClaim(witness,parser,string(atom.get("predicate")),string(atom.get("scope")),
                atom.getBoolean("negative"),commitment,speaker,values,local)
        }.also{require(it.distinct().size==it.size)}
    }

    /** Exact source-window admission, independent of model plausibility.
     * Local parser agreement cannot recover the missing other half of a
     * forced source boundary. Keep interior observations as locally scoped
     * interpretations; abstain on claims touching an unproved forced edge. */
    internal fun windowClaims(window:NexusDocumentComprehensionCore.SourceWindow,exact:List<NexusDocumentComprehensionCore.NativeClaim>):List<NexusDocumentComprehensionCore.NativeClaim>{
        val anchor=window.anchor()
        return exact.filterNot{claim->!window.leftBoundary()&&claim.anchor().startCodePoint()==anchor.startCodePoint()||!window.rightBoundary()&&claim.anchor().endCodePoint()==anchor.endCodePoint()}.map{claim->
            if(window.leftBoundary()&&window.rightBoundary())claim else NexusDocumentComprehensionCore.NativeClaim(claim.anchor(),claim.parser(),claim.predicate(),claim.scope(),claim.negative(),claim.commitment(),claim.speaker(),claim.arguments(),true)
        }
    }

    /** Read progressively from the actual opened document. A batch closes
     * its signed native session and phone reservation before source decoding
     * continues. Source validation failures propagate, while native pressure
     * leaves a truthful partial coverage receipt and still scans all source
     * text. No private analysis or inferred claims are persisted as training. */
    @JvmStatic fun progressive(context:Context,question:String,source:NexusDocumentComprehensionCore.Scan,
                              projection:Consumer<NexusDocumentComprehensionCore.Evidence>,signal:CancellationSignal,memory:Long):NexusDocumentComprehensionCore.ContextEvidence{
        signal.throwIfCanceled()
        val local=NexusDocumentLiteralRecall(question,memory/4)
        val accumulated=NexusDocumentComprehensionCore.ProgressiveEvidence(question,memory-memory/4)
        fun result(windows:Long,points:Long,readable:Long):NexusDocumentComprehensionCore.ContextEvidence{
            val native=accumulated.finish(windows,points,readable)
            if(question.isBlank())return native
            val observed=local.finish{signal.throwIfCanceled()}
            return native.withLocal(observed.ranks,NexusDocumentComprehensionCore.LocalCoverage(observed.eligiblePoints,observed.retainedPoints,observed.limitation))
        }
        val pin=try{NexusControlAssetWork.general(context,"E07").also{
            require(it.profile=="E07"&&it.kind=="integrated");NexusIntegratedExecutables.retained(context,it)
        }}catch(unavailable:Exception){signal.throwIfCanceled();null}
        val aperture=if(pin==null)null else try{NexusIntegratedExecutables.writingWindow(context).first}catch(unavailable:Exception){signal.throwIfCanceled();null}
        if(pin==null||aperture==null||aperture<=4){
            // No acquired E07 source aperture: don't allocate a fictional
            // native window or claim an encoder observation. The literal
            // projection remains fully usable.
            var points=0L;var readable=0L
            source.scan{row->signal.throwIfCanceled();projection.accept(row);local.accept(row);val n=row.anchor().endCodePoint()-row.anchor().startCodePoint();points=Math.addExact(points,n);if(!row.anchor().source().isBlank())readable=Math.addExact(readable,n)}
            accumulated.limited("Current signed E07 edition or request aperture unavailable")
            return result(0,points,readable)
        }
        val actualScalars=maxOf(1,(aperture-4)/4)
        var parserEnabled=true;var encoderEnabled=question.isNotBlank();var nativeBlocked=false
        var query:NexusLiteraryContextRepresentation.Window?=null
        fun capacityFailure(e:Exception):Boolean{
            val message=e.message.orEmpty()
            return message.contains("E_BUDGET")||message.contains("E_RESOURCE")||message.contains("E_CAPACITY")
        }
        fun unsupported(e:Exception):Boolean{
            val message=e.message.orEmpty()
            return message.contains("E_UNSUPPORTED")||message.contains("E_INCOMPLETE")||message.contains("unknown method",true)
        }
        fun split(anchor:NexusDocumentComprehensionCore.Anchor):Pair<NexusDocumentComprehensionCore.Anchor,NexusDocumentComprehensionCore.Anchor>{
            val points=Math.toIntExact(anchor.endCodePoint()-anchor.startCodePoint());require(points>=2)
            val half=points/2;val boundary=anchor.source().offsetByCodePoints(0,half);val absolute=anchor.startCodePoint()+half
            return NexusDocumentComprehensionCore.Anchor(anchor.section(),anchor.title(),anchor.source().substring(0,boundary),anchor.startCodePoint(),absolute,anchor.coverage()) to
                NexusDocumentComprehensionCore.Anchor(anchor.section(),anchor.title(),anchor.source().substring(boundary),absolute,anchor.endCodePoint(),anchor.coverage())
        }
        fun vector(native:NativePackage,literal:String):NexusLiteraryContextRepresentation.Window?{
            signal.throwIfCanceled();if(literal.isBlank())return null
            val digest=p.digest(literal)
            val request=JSONObject().put("method","nativeWritingRepresentation").put("expected",pin.revision)
                .put("literal",literal).put("literalSha256",digest)
            val raw=JSONObject(native.request(request.toString()))
            return NexusLiteraryContextRepresentation.window(pin,digest,raw).takeIf{it.usable}
        }
        fun similarity(a:DoubleArray,b:DoubleArray):Double?{
            if(a.size!=b.size)return null
            var aa=0.0;var bb=0.0;var ab=0.0
            for(i in a.indices){aa+=a[i]*a[i];bb+=b[i]*b[i];ab+=a[i]*b[i]}
            if(aa<=1e-20||bb<=1e-20)return null
            return (ab/sqrt(aa*bb)).coerceIn(-1.0,1.0).takeIf(Double::isFinite)
        }
        fun parser(native:NativePackage,window:NexusDocumentComprehensionCore.SourceWindow){
            if(!parserEnabled)return;NexusPhoneBudget.ready(context,signal)
            val anchor=window.anchor()
            val literal=anchor.source()
            val request=JSONObject().put("method","nativeLiteraryObservation").put("expected",pin.revision)
                .put("literal",literal).put("literalSha256",p.digest(literal)).put("retainLiteralClaims",true)
            val row=try{JSONObject(native.request(request.toString()))}catch(failure:Exception){
                signal.throwIfCanceled()
                if(capacityFailure(failure)&&anchor.endCodePoint()-anchor.startCodePoint()>1){
                    val (first,last)=split(anchor);parser(native,NexusDocumentComprehensionCore.SourceWindow(first,window.leftBoundary(),false));parser(native,NexusDocumentComprehensionCore.SourceWindow(last,false,window.rightBoundary()));return
                }
                if(unsupported(failure)){parserEnabled=false;accumulated.limited("Acquired E07 edition does not support literal claim observation")}
                else if(capacityFailure(failure)){parserEnabled=false;accumulated.limited("Native parser cannot admit even a single scalar under its current grant")}
                else accumulated.limited("One or more acquired parser windows could not be verified")
                return
            }
            // A historical edition may return a distribution profile but
            // without the signed opt-in claim readback it is not statement
            // observation coverage. Avoid retrying that older method on every
            // source window.
            if(!row.has("literalObservationPolicy")){parserEnabled=false;accumulated.limited("Acquired E07 edition exposes only the literary distribution profile");return}
            val exact=try{claims(pin.namespace,pin.revision,anchor,row)}catch(invalid:Exception){signal.throwIfCanceled();accumulated.limited("Acquired parser receipt failed exact source validation");return}
            // The application's capacity subdivision may cut a clause; even
            // individually complete parser readbacks cannot establish claim
            // continuity across those newly introduced boundaries.
            accumulated.parserRead(anchor,windowClaims(window,exact),exact.size.toLong())
        }
        fun encode(native:NativePackage,anchor:NexusDocumentComprehensionCore.Anchor){
            val expected=query?:return;if(!encoderEnabled)return;NexusPhoneBudget.ready(context,signal)
            val observed=try{vector(native,anchor.source())}catch(failure:Exception){
                signal.throwIfCanceled()
                if(capacityFailure(failure)&&anchor.endCodePoint()-anchor.startCodePoint()>1){val (first,last)=split(anchor);encode(native,first);encode(native,last);return}
                if(unsupported(failure)){encoderEnabled=false;accumulated.limited("Acquired E07 edition does not support contextual encoding")}
                else if(capacityFailure(failure)){encoderEnabled=false;accumulated.limited("Native encoder cannot admit even a single scalar under its current grant")}
                else accumulated.limited("One or more acquired encoder windows could not be verified")
                null
            }?:return
            if(observed.closure!=expected.closure||observed.width!=expected.width){encoderEnabled=false;accumulated.limited("Acquired encoder closure or width changed");return}
            val natural=similarity(expected.content,observed.content)?:return
            val transition=similarity(expected.transition,observed.transition)
            accumulated.encoderRead(anchor,(if(transition==null)natural else .8*natural+.2*transition).coerceIn(-1.0,1.0))
        }
        fun batch(rows:List<NexusDocumentComprehensionCore.SourceWindow>){
            if(nativeBlocked||(!parserEnabled&&!encoderEnabled))return
            try{
                NexusPhoneBudget.exclusive(context,signal){
                    NexusVisualKnowledge.read(context,pin,signal){native->
                        if(encoderEnabled&&query==null){
                            query=try{vector(native,question)}catch(failure:Exception){signal.throwIfCanceled();null}
                            if(query==null){encoderEnabled=false;accumulated.limited("Exact question representation unavailable for the current acquired encoder")}
                        }
                        for(window in rows){signal.throwIfCanceled();parser(native,window);encode(native,window.anchor())}
                    }
                }
            }catch(unavailable:Exception){
                signal.throwIfCanceled();nativeBlocked=true
                accumulated.limited(if(unavailable is NexusPhoneBudget.NotReady)unavailable.reason.explanation else "Signed E07 session or resident phone resource grant became unavailable")
            }
        }
        // Both limits derive from current runtime grants rather than the
        // response's brief/detailed/comprehensive display selection.
        val windows=NexusDocumentComprehensionCore.ProgressiveWindows(actualScalars,maxOf(1024L,memory/8),::batch)
        source.scan{row->signal.throwIfCanceled();projection.accept(row);local.accept(row);windows.accept(row.anchor())}
        windows.finish();signal.throwIfCanceled()
        return result(windows.windows,windows.sourcePoints,windows.readablePoints)
    }

    @JvmStatic fun rank(context: Context, question: String, candidates: List<NexusDocumentComprehensionCore.Anchor>,
                        signal: CancellationSignal, memory: Long): NexusDocumentComprehensionCore.ContextEvidence {
        if(candidates.isEmpty()||memory<=0)return NexusDocumentComprehensionCore.ContextEvidence.empty()
        signal.throwIfCanceled()
        // Reuse E07's existing local distributional reading. Only the exact
        // retained source clauses compete; contextual resemblance is not a
        // synonym, identity, contradiction or entailment assertion.
        val sourceLocal=NexusDocumentLiteralRecall(question,memory/4)
        candidates.forEach{sourceLocal.accept(NexusDocumentComprehensionCore.Evidence(it,null))}
        val local=sourceLocal.finish{signal.throwIfCanceled()}
        fun withLocal(native:NexusDocumentComprehensionCore.ContextEvidence):NexusDocumentComprehensionCore.ContextEvidence=
            if(question.isBlank())native else native.withLocal(local.ranks,NexusDocumentComprehensionCore.LocalCoverage(local.eligiblePoints,local.retainedPoints,local.limitation))
        val scores = linkedMapOf<NexusDocumentComprehensionCore.Anchor,Double>()
        fun similarity(a:DoubleArray,b:DoubleArray):Double?{
            if(a.size!=b.size)return null
            var aa=0.0;var bb=0.0;var ab=0.0
            for(i in a.indices){aa+=a[i]*a[i];bb+=b[i]*b[i];ab+=a[i]*b[i]}
            if(aa<=1e-20||bb<=1e-20)return null
            return (ab/sqrt(aa*bb)).coerceIn(-1.0,1.0).takeIf(Double::isFinite)
        }
        // If E07 has not acquired an active edition, do not mislabel local
        // contextual resemblance as actual trained model evidence.
        val pin=try{NexusControlAssetWork.general(context,"E07").also{
            require(it.profile=="E07"&&it.kind=="integrated");NexusIntegratedExecutables.retained(context,it)
        }}catch(unavailable:Exception){signal.throwIfCanceled();return withLocal(NexusDocumentComprehensionCore.ContextEvidence.empty())}
        return NexusPhoneBudget.exclusive(context,signal){
            NexusVisualKnowledge.read(context,pin,signal){native->
                fun vector(literal:String):NexusLiteraryContextRepresentation.Window?{
                    signal.throwIfCanceled();if(literal.isBlank())return null
                    val digest=p.digest(literal)
                    val request=JSONObject().put("method","nativeWritingRepresentation").put("expected",pin.revision)
                        .put("literal",literal).put("literalSha256",digest)
                    val raw=JSONObject(native.request(request.toString()))
                    return NexusLiteraryContextRepresentation.window(pin,digest,raw).takeIf{it.usable}
                }
                val query=if(question.isBlank())null else try{vector(question)}catch(unavailable:Exception){signal.throwIfCanceled();null}
                val ranked=mutableListOf<Pair<Int,Double>>()
                val semantic=linkedSetOf<NexusDocumentComprehensionCore.NativeClaim>();var remaining=memory/3
                for((i,anchor) in candidates.withIndex()){
                    signal.throwIfCanceled()
                    if(anchor.source().isBlank())continue
                    // The native observer uses complete, source-bound
                    // consensus and forced-window bridge validation. Do not
                    // substitute an Android language engine or manual facts.
                    val literal=anchor.source()
                    val request=JSONObject().put("method","nativeLiteraryObservation").put("expected",pin.revision)
                        .put("literal",literal).put("literalSha256",p.digest(literal)).put("retainLiteralClaims",true)
                    val read=try{claims(pin.namespace,pin.revision,anchor,JSONObject(native.request(request.toString())))}catch(unavailable:Exception){signal.throwIfCanceled();emptyList()}
                    for(claim in read){
                        val size=768L+2L*(claim.anchor().source().length+claim.predicate().length+claim.scope().length+(claim.speaker()?.length?:0))+
                            claim.arguments().sumOf{128L+2L*(it.role().length+it.value().length)}
                        if(size<=remaining&&semantic.add(claim))remaining-=size
                    }
                    if(query==null)continue
                    val observed=try{vector(literal)}catch(unavailable:Exception){signal.throwIfCanceled();null}?:continue
                    if(observed.closure!=query.closure||observed.width!=query.width)continue
                    val natural=similarity(query.content,observed.content)?:continue
                    val transition=similarity(query.transition,observed.transition)
                    val combined=if(transition==null)natural else .8*natural+.2*transition
                    ranked+=i to combined
                }
                if(ranked.size>=2){
                    val sorted=ranked.map{it.second}.sorted();val k=sorted.size/2
                    val median=if(sorted.size%2==0)(sorted[k-1]+sorted[k])/2 else sorted[k]
                    if(sorted.last()-median>1e-9)for((i,v) in ranked){
                        if(v<=0||v<=median)continue
                        val contrast=((v-median)/(1-median).coerceAtLeast(1e-9)).coerceIn(0.0,1.0)
                        scores[candidates[i]]=contrast
                    }
                }
                withLocal(NexusDocumentComprehensionCore.ContextEvidence(scores,semantic.toList()))
            }
        }
    }
}
