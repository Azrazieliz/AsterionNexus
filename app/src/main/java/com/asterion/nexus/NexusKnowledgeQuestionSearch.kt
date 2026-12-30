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
    data class Cursor(val score:Int,val source:String,val path:String,val shown:Long,val scope:String)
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
    private fun tokenStream(text:String):Sequence<String>{
        val split=text.replace(Regex("([a-z0-9])([A-Z])"),"$1 $2")
        val normalized=Normalizer.normalize(split,Normalizer.Form.NFKD).replace(Regex("\\p{M}+"),"").lowercase(Locale.ROOT)
        return tokensRegex.findAll(normalized).map{it.value}.filter{it.length>1}
    }
    fun tokens(text:String):List<String> = tokenStream(text).toList()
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
    /** Retain only the query vocabulary and matching bits; even a very
     * long field is read in its entirety, without allocating its token set. */
    private class Matcher(query:List<String>){
        private val count=query.size
        private val terms=HashMap<String,MutableList<Int>>().apply{
            for((i,term)in query.withIndex())for(word in expansion(term))getOrPut(word){ArrayList()}.add(i)
        }
        private fun hits(text:String,check:()->Unit):BooleanArray{
            val found=BooleanArray(count)
            if(count==0)return found
            var remaining=count
            for(word in tokenStream(text)){
                check()
                fun mark(key:String){
                    terms[key]?.forEach{i->if(!found[i]){found[i]=true;remaining--}}
                }
                mark(word)
                if(word.length>4&&word.endsWith("s"))mark(word.dropLast(1))
                if(remaining==0)break // all requested terms are known present
            }
            return found
        }
        fun explicitlyNames(field:String,check:()->Unit)=hits(field,check).any{it}
        fun match(field:String,value:String,check:()->Unit):Int{
            if(count==0)return 0
            val names=hits(field,check);val body=hits(value,check)
            var hits=0;var score=0
            for(i in names.indices)if(names[i]||body[i]){
                hits++;score+=(if(names[i])4 else 0)+(if(body[i])2 else 0)
            }
            return if(hits==0)0 else hits*100+score
        }
    }
    fun match(query:List<String>,field:String,value:String):Int = Matcher(query).match(field,value){}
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
    class Collector(question:String,private val capacity:Int=25,private val check:()->Unit={},private val after:Cursor?=null,private val scope:String="scan",
                    private val writeMatch:((Fact)->Unit)?=null){
        init{require(capacity>0&&(after==null||after.scope==scope))}
        private val matcher=Matcher(terms(question))
        private val order=compareBy<Fact>{it.score}.thenByDescending{it.source}.thenByDescending{it.path}
        private val best=PriorityQueue(order)
        private val seen=hashSetOf<String>()
        var matched=0L;private set
        private var eligible=0L
        private val boundary=after?.let{Fact("","",it.source,it.path,it.score)}
        private fun offer(label:String,value:String,source:String,path:String,using:Matcher=matcher,exact:Boolean=false){
            check()
            val score=if(exact)Int.MAX_VALUE else using.match(label,value,check)
            if(score==0)return
            if(writeMatch!=null){writeMatch.invoke(Fact(label,value,source,path,score));return}
            val key=source+"#"+path
            if(key in seen)return
            matched=Math.incrementExact(matched)
            val entry=Fact(label,value,source,path,score)
            if(boundary!=null&&order.compare(entry,boundary)>=0)return
            eligible=Math.incrementExact(eligible)
            if(best.size>=capacity&&order.compare(entry,best.peek())<=0)return
            if(best.size>=capacity){val removed=best.remove();seen.remove(removed.source+"#"+removed.path)}
            best.add(entry);seen.add(key)
        }
        fun fact(label:String,value:String,source:String,path:String)=offer(label,value,source,path)
        fun exactFact(label:String,value:String,source:String,path:String)=offer(label,value,source,path,exact=true)
        fun field(source:String,path:String,label:String,value:Any?)=walk(value,label,path,source,matcher,emptySet())
        fun record(record:JSONObject,kind:String="objects",specificQuestion:String?=null,exclude:Set<String> = emptySet()){
            val id=record.optString("id",record.optString("object",record.optString("canonicalId")))
            if(id.isBlank())return
            // Preserve record type and actual local semantic label, not a
            // generic profile prefix that would match every question.
            val head=name(record)?:kind.trimEnd('s')
            val payload=record.opt("payload")?:record
            val path=if(payload===record)"" else "/payload"
            walk(payload,head,path,id,specificQuestion?.let{Matcher(terms(it))}?:matcher,exclude)
        }
        private data class Visit(val value:Any?,val label:String,val path:String)
        private fun walk(value:Any?,label:String,path:String,id:String,using:Matcher,exclude:Set<String>){
            // Lazy DFS retains a single iterator per active ancestor, not a
            // queue of all children or an arbitrary nesting-depth cutoff.
            val pending=java.util.ArrayDeque<Iterator<Visit>>()
            pending.addLast(listOf(Visit(value,label,path)).iterator())
            while(pending.isNotEmpty()){
                check()
                val next=pending.peekLast()
                if(!next.hasNext()){pending.removeLast();continue}
                val item=next.next()
                if(item.path in exclude)continue
                when(val node=item.value){
                    null,JSONObject.NULL->Unit
                    is JSONObject->{
                        val own=name(node)
                        val context=if(own!=null&&!item.label.endsWith(own))"${item.label} · $own" else item.label
                        val children=sequence{
                            for(key in node.keys()){
                                check()
                                if(!descriptiveKey(key)&&!using.explicitlyNames(title(key),check))continue
                                val heading=if(key in setOf("data","value","content","payload"))context else "$context · "+title(key)
                                yield(Visit(node.opt(key),heading,item.path+"/"+keyPath(key)))
                            }
                        }
                        pending.addLast(children.iterator())
                    }
                    is JSONArray->{
                        val size=node.length()
                        if(size==0)continue
                        // A presentation grouping of short string lists is
                        // not a functional search ceiling. Larger lists
                        // are searched item by item at their exact address.
                        if(size<=64&&(0 until size).all{check();node.opt(it) is String}){
                            val text=(0 until size).mapNotNull{plain(node.opt(it))}.joinToString(", ")
                            if(text.isNotBlank())offer(item.label,text,id,item.path,using)
                        }else if(size>8&&(0 until size).all{check();node.opt(it) is Number}){
                            // Numerical vectors are not prose. If a field
                            // is explicitly asked about, report the actual
                            // stored array element count, not invented values
                            // or a sampled claim about its contents.
                            val field=item.path.substringAfterLast('/').replace("~1","/").replace("~0","~")
                            if(using.explicitlyNames(title(field),check))
                                offer(item.label+" · stored element count",size.toString(),id,item.path,using)
                            continue
                        }else{
                            pending.addLast((0 until size).asSequence().map{i->
                                Visit(node.opt(i),item.label,item.path+"/"+i)
                            }.iterator())
                        }
                    }
                    else->plain(node)?.let{offer(item.label,it,id,item.path,using)}
                }
            }
        }
        fun facts():List<Fact> =best.toList().sortedWith(order.reversed())
        fun next():Cursor?{
            if(eligible<=best.size)return null
            val last=best.peek()?:return null
            val shown=Math.addExact(after?.shown?:0L,best.size.toLong())
            return Cursor(last.score,last.source,last.path,shown,scope)
        }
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
