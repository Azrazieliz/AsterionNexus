package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import java.util.PriorityQueue

/** Local evidence retrieval, not text generation. Every answer is an exact
 * leaf from a signed semantic record, with its record and field address.
 * Scores order retrieval results; they are not truth/confidence scores. */
internal object NexusKnowledgeQuestionSearch {
    data class Fact(val label:String,val value:String,val source:String,val path:String,val score:Int=0)
    private val stop=setOf("a","an","the","is","are","of","to","in","on","for","with","and","or","it","its",
        "this","that","what","which","where","when","why","how","does","do","did","can","could","would","should",
        "tell","me","about","please","show","give","find","get","has","have","had","be","was","were","known",
        "est","les","des","une","un","le","la","de","du","quel","quelle","quels","quelles","quoi","comment")
    private val equivalents=listOf(setOf("color","colour","couleur"),setOf("species","race","espece"),
        setOf("ability","abilities","power","powers","skill","skills","capacite"),
        setOf("name","alias","aliases","nom"),setOf("duration","length","duree"),
        setOf("motion","movement","mouvement"),setOf("voice","vocal","voix"),
        setOf("procedure","method","methodology","methode"),setOf("relationship","relation","relationships","relations"),
        setOf("clothing","outfit","costume","attire"),setOf("hair","cheveux"),setOf("eye","eyes","yeux"))
    // Mechanical payloads are not prose; this is a search projection, not a
    // change to what the file may retain or how its executable can use it.
    private val technical=setOf("sha256","digest","object","id","namespace","revision","manifestchunk","schema",
        "base64","bytes","rgba","raster","pixels","tensor","optimizer","encoded","embedding",
        "embeddings","samples","indices","vertices","triangles","normals","uvs","bytecode","closure","program","signature")
    private val tokensRegex=Regex("[\\p{L}\\p{N}]+")
    fun tokens(text:String):List<String>{
        val split=text.replace(Regex("([a-z0-9])([A-Z])"),"$1 $2")
        val normalized=Normalizer.normalize(split,Normalizer.Form.NFKD).replace(Regex("\\p{M}+"),"").lowercase(Locale.ROOT)
        return tokensRegex.findAll(normalized).map{it.value}.filter{it.length>1}.toList()
    }
    fun terms(question:String):List<String>{
        val all=tokens(question).filterNot{it in stop}.distinct()
        val specific=all.filterNot{it in setOf("character","knowledge","file","theme","artist","methodology","style","motion")}
        return specific.ifEmpty{all}
    }
    private fun expansion(term:String):Set<String>{
        val synonyms=equivalents.firstOrNull{term in it}.orEmpty()
        val stem=if(term.length>4&&term.endsWith("s"))term.dropLast(1) else term
        return synonyms+term+stem
    }
    fun match(query:List<String>,field:String,value:String):Int{
        if(query.isEmpty())return 0
        val names=tokens(field).toSet();val body=tokens(value).take(10000).toSet()
        var hits=0;var score=0
        for(term in query){
            val related=expansion(term)
            fun has(words:Set<String>)=words.any{w->w in related||(w.length>4&&w.endsWith("s")&&w.dropLast(1) in related)}
            val inName=has(names);val inValue=has(body)
            if(inName||inValue){hits++;score+=(if(inName)4 else 0)+(if(inValue)2 else 0)}
        }
        // A multiword question should prefer evidence matching several terms.
        // Partial results remain labelled as related evidence in the UI.
        return if(hits==0)0 else hits*100+score
    }
    private fun title(key:String)=key.replace(Regex("([a-z0-9])([A-Z])"),"$1 $2").replace('_',' ').replace('-',' ')
    private fun keyPath(key:String)=key.replace("~","~0").replace("/","~1")
    private fun descriptiveKey(key:String)=key.lowercase(Locale.ROOT) !in technical
    private fun plain(value:Any?):String?=when(value){
        is String->value.takeIf{it.isNotBlank()&&!it.matches(Regex("(?i)[0-9a-f]{48,}"))}
        is Number,is Boolean->value.toString()
        else->null
    }
    private fun name(node:JSONObject):String?=listOf("title","name","label","canonicalName","canonicalForm","role","kind","type").firstNotNullOfOrNull{
        (node.opt(it) as? String)?.takeIf{v->v.isNotBlank()&&v.length<=200&&!v.matches(Regex("(?i)[0-9a-f]{48,}"))}
    }
    /** Keep the best visible passages while scanning any number of pages;
     * long numerical media arrays are not turned into fictitious answers. */
    class Collector(question:String,private val capacity:Int=25){
        private val query=terms(question)
        private val order=compareBy<Fact>{it.score}.thenByDescending{it.source}.thenByDescending{it.path}
        private val best=PriorityQueue(order)
        private val seen=hashSetOf<String>()
        var matched=0;private set
        private fun offer(label:String,value:String,source:String,path:String){
            val score=match(query,label,value)
            if(score==0)return
            val key=source+"#"+path
            if(key in seen)return
            matched++
            val entry=Fact(label,value,source,path,score)
            if(best.size>=capacity&&order.compare(entry,best.peek())<=0)return
            if(best.size>=capacity){val removed=best.remove();seen.remove(removed.source+"#"+removed.path)}
            best.add(entry);seen.add(key)
        }
        fun fact(label:String,value:String,source:String,path:String)=offer(label,value,source,path)
        fun field(source:String,path:String,label:String,value:Any?)=walk(value,label,path,source,0)
        fun record(record:JSONObject,kind:String="objects"){
            val id=record.optString("id",record.optString("object",record.optString("canonicalId")))
            if(id.isBlank())return
            // Preserve record type and actual local semantic label, not a
            // generic profile prefix that would match every question.
            val head=name(record)?:kind.trimEnd('s')
            val payload=record.opt("payload")?:record
            val path=if(payload===record)"" else "/payload"
            walk(payload,head,path,id,0)
        }
        private fun walk(value:Any?,label:String,path:String,id:String,depth:Int){
            if(depth>32||value==null||value==JSONObject.NULL)return
            when(value){
                is JSONObject->{
                    val own=name(value)
                    val context=if(own!=null&&!label.endsWith(own))"$label · $own" else label
                    for(key in value.keys()){
                        if(!descriptiveKey(key))continue
                        val field=value.opt(key)
                        val heading=if(key in setOf("data","value","content","payload"))context else "$context · "+title(key)
                        walk(field,heading,path+"/"+keyPath(key),id,depth+1)
                    }
                }
                is JSONArray->{
                    // Lists of words are useful as a single answer (e.g.
                    // abilities). Numeric arrays are usually raw measurements;
                    // named scalar measurements remain available individually.
                    if(value.length()==0)return
                    val literals=(0 until value.length()).take(65).map{value.opt(it)}
                    if(value.length()<=64&&literals.all{it is String}){
                        val text=literals.mapNotNull(::plain).joinToString(", ")
                        if(text.isNotBlank())offer(label,text,id,path)
                    }else if(literals.all{it is Number}&&value.length()>8)return
                    else for(i in 0 until value.length())walk(value.opt(i),label,path+"/"+i,id,depth+1)
                }
                else->plain(value)?.let{offer(label,it,id,path)}
            }
        }
        fun facts():List<Fact> =best.toList().sortedWith(order.reversed())
    }
    /** Preserve the original spacing and language for the signed catalog's
     * exact alias index; removing conversational words is only a lookup aid. */
    /** Counts are not ordinary term matches: the entire request must name
     * the catalog family, otherwise its total is not the requested answer. */
    fun countQuestion(question:String)=Regex("(?i)\\b(how many|count|number of|combien)\\b").containsMatchIn(question)
    fun unqualifiedCount(question:String,familyLabels:List<String>):Boolean{
        val clean=question.trim().trimEnd('?', '.', '!', ' ')
        val body=clean.replace(Regex("(?i)^(how many|count(?: the)?|(?:what is )?(?:the )?number of|combien (?:de|d['’]))\\s+"),"")
        if(body==clean)return false
        // Only explicit, whole-catalog wording is removable, never arbitrary
        // prepositional clauses, negations, or descriptive attributes.
        val family=body.replace(Regex("(?i)\\s+(?:are there|are recorded|are stored|exist|does (?:this|the) catalog contain)$"),"")
            .replace(Regex("(?i)\\s+(?:in (?:this|the) catalog|in K07|in this file)$"),"")
            .replace(Regex("(?i)\\s+(?:are there|are recorded|are stored|exist)$"),"")
        val actual=tokens(family)
        return actual.isNotEmpty()&&familyLabels.any{label->
            val expected=tokens(label)
            expected.size==actual.size&&expected.zip(actual).all{(a,b)->a==b||a+"s"==b||b+"s"==a}
        }
    }
    fun catalogCountQualifier(question:String):String?{
        if(!countQuestion(question))return null
        val clean=question.trim().trimEnd('?', '.', '!', ' ')
        return Regex("(?i)\\b(?:in|from|for|belonging to)\\s+(.+)$").find(clean)?.groupValues?.get(1)?.trim()
            ?.takeUnless{it.equals("this catalog",true)||it.equals("the catalog",true)||it.equals("K07",true)||it.equals("this file",true)}
    }
    fun catalogSubject(question:String):String?{
        val clean=question.trimEnd('?', '.', '!', ' ')
        val withoutLead=clean.replace(Regex("(?i)^(what|which|who|where) (is|are|was) (the )?"),"")
        return Regex("(?i)^(.+?)[’']s\\s+.+$").find(withoutLead)?.groupValues?.get(1)?.trim()?.takeIf{it.isNotEmpty()}
            ?:Regex("(?i)^what series is (.+?) from$").find(clean)?.groupValues?.get(1)?.trim()
    }
    fun catalogNames(question:String):List<String>{
        val clean=question.trim().trimEnd('?', '.', '!', ' ')
        val quoted=Regex("[\"“]([^\"”]+)[\"”]").findAll(clean).map{it.groupValues[1].trim()}.toList()
        val trimmed=clean.replace(Regex("(?i)^(who|what|which|where) (is|are|was) (the )?"),"")
            .replace(Regex("(?i)^(tell me about|show me|look up|find|define|search for|what do you know about)\\s+"),"")
            .replace(Regex("(?i)^(character|series|tag|species|franchise)\\s+"),"")
        return (quoted+listOfNotNull(catalogSubject(question),catalogCountQualifier(question))+listOf(trimmed,clean)).map{it.trim().trimEnd('?')}.filter{it.isNotBlank()}.distinct()
    }
}
