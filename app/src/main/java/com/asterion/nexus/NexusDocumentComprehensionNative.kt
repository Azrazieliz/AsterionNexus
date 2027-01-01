package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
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

    @JvmStatic fun rank(context: Context, question: String, candidates: List<NexusDocumentComprehensionCore.Anchor>,
                        signal: CancellationSignal, memory: Long): NexusDocumentComprehensionCore.ContextEvidence {
        if(candidates.isEmpty()||memory<=0)return NexusDocumentComprehensionCore.ContextEvidence.empty()
        signal.throwIfCanceled()
        // Reuse E07's existing local distributional reading. Only the exact
        // retained source clauses compete; contextual resemblance is not a
        // synonym, identity, contradiction or entailment assertion.
        val local = if(question.isBlank())emptyMap() else NexusWritingContextualRecall.evidence(question,
            candidates.asSequence().mapIndexed{ i,a->NexusWritingContextualRecall.Source(i,a.source()) },memory/4){signal.throwIfCanceled()}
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
        }}catch(unavailable:Exception){signal.throwIfCanceled();return NexusDocumentComprehensionCore.ContextEvidence.empty()}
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
                        val localSupport=local[i]?.values?.maxOrNull()?.coerceIn(0.0,1.0)?:0.0
                        scores[candidates[i]]=(contrast+.15*localSupport).coerceAtMost(1.0)
                    }
                }
                NexusDocumentComprehensionCore.ContextEvidence(scores,semantic.toList())
            }
        }
    }
}
