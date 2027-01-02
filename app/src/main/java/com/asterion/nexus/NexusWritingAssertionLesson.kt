package com.asterion.nexus

import org.json.JSONObject

/** Reversible, independently checkable proposition exercises from literal
 * source assertions. This is grammar-grounded supervision, not a learned
 * interpretation of an author's world or an asserted canonical fact. The
 * original bytes remain the only source witness; counterfactual premises
 * are explicitly conditional exercises. Other scripts and ambiguous forms
 * remain eligible for the existing source-order lesson. */
internal object NexusWritingAssertionLesson {
    data class Assertion(val subject:String,val verb:String,val predicate:String,val negative:Boolean){
        fun literal(negative:Boolean=this.negative,subject:String=this.subject)=
            "$subject $verb "+(if(negative)"not " else "")+"$predicate."
    }
    data class Contrast(val premise:String,val entailed:String,val contradicted:String,val unknown:String){
        fun fields(label:Int)=listOf(premise,listOf(entailed,contradicted,unknown)[label],listOf("entailed","contradicted","unknown")[label])
    }
    private val operators=listOf(" is "," are "," was "," were ")
    private val scope=setOf("if","unless","whether","suppose","perhaps","may","might","could","should","would","before","after","until","while","although","because","that","but","and","or","only","all","every","no","never","either","neither")
    private val pronouns=setOf("i","you","he","she","it","we","they","this","that","these","those","someone","something","anyone","anything","everyone","everything","nobody","nothing","former","latter","same")
    private fun asciiLower(value:String)=value.map{if(it in 'A'..'Z')it.lowercaseChar()else it}.joinToString("")
    private fun words(value:String)=asciiLower(value).split(' ').filter(String::isNotEmpty)
    fun parse(source:String):Assertion? {
        if(!source.endsWith('.')||source.length<5)return null
        val body=source.dropLast(1)
        // Require an explicit unquoted standalone clause and one finite
        // relation. Do not construct labels for scope, clauses or aliases
        // that cannot be established from the shown literal alone.
        if(body!=body.trim()||body.contains("  ")||body.any{it in ".,;:?!\"'“”‘’()[]{}<>\\/|\n\r\t"})return null
        if(words(body).any{it in scope})return null
        val matches=operators.flatMap{operator->Regex(Regex.escape(operator)).findAll(body).map{it.range.first to operator}.toList()}
        if(matches.size!=1)return null
        val (at,operator)=matches.single();val subject=body.substring(0,at);var predicate=body.substring(at+operator.length)
        if(subject.isBlank()||predicate.isBlank()||subject.none{it in 'A'..'Z'||it in 'a'..'z'}||words(subject).any{it in pronouns||it=="not"})return null
        val negative=predicate.startsWith("not ");if(negative)predicate=predicate.substring(4)
        if(predicate.isBlank()||words(predicate).any{it=="not"})return null
        val result=Assertion(subject,operator.trim(),predicate,negative)
        return result.takeIf{it.literal()==source}
    }
    private data class Candidate(val source:String,val assertion:Assertion)
    private fun original(row:JSONObject)=row.getJSONObject("source").getString("originalSha256")
    /** Distinct literal source works establish the second subject candidate.
     * Each admitted group shares its exact shown premise and predicate;
     * assertion and negation are reversed on alternate groups independently
     * of label, so the mere presence of “not” cannot name a truth class. */
    fun groups(rows:List<JSONObject>,crossScene:Boolean):Map<Int,Contrast>{
        val pool=rows.flatMap{row->listOfNotNull(parse(row.getString("first")),parse(row.getString("second"))).map{Candidate(original(row),it)}}
            .distinctBy{Triple(it.source,it.assertion.verb,asciiLower(it.assertion.subject))}.groupBy{it.assertion.verb}
        val groups=linkedMapOf<Int,Contrast>()
        for(i in rows.indices){
            val row=rows[i];val earlier=if(crossScene)NexusWritingNarrativeLesson.earlierScene(rows,i)else null
            val a=earlier?.getString("second")?:row.getString("first");val z=if(earlier!=null)row.getString("first")else row.getString("second")
            for(assertion in listOfNotNull(parse(a),parse(z))){
                val other=pool[assertion.verb].orEmpty().firstOrNull{candidate->candidate.source!=original(row)&&
                    !asciiLower(assertion.literal()).contains(asciiLower(candidate.assertion.subject))&&
                    !asciiLower(candidate.assertion.subject).contains(asciiLower(assertion.subject))}?:continue
                val shownNegative=groups.size%2==1
                val shown=assertion.literal(shownNegative)
                groups[i]=Contrast("Assume only this source-bound assertion for the exercise: $shown",shown,
                    assertion.literal(!shownNegative),assertion.literal(shownNegative,other.assertion.subject))
                break
            }
        }
        // Two distinct explicit polarity premises avoid a one-sided lexical
        // shortcut. This is evidence availability, not a training-size cap.
        return if(groups.size>=2&&groups.keys.map{original(rows[it])}.distinct().size>=2)groups else emptyMap()
    }
}
