package com.ailm.android.runtime

/** Conservative qualification groups for exact reviewed source locations.
 * One object may have several revisions; byte-identical originals may also
 * meet across locations. Co-locate all linked originals in the same split.
 * These are observed-source groups, not claims about artistic authorship. */
internal object CoreE08SourceGroups {
    fun group(rows:Sequence<Pair<String,String>>):Map<String,String>{
        val parent=HashMap<String,String>()
        val firstAt=HashMap<String,String>()
        fun root(value:String):String{
            var node=value
            while(parent[node]!=node){node=checkNotNull(parent[node])}
            var cursor=value
            while(cursor!=node){val next=checkNotNull(parent[cursor]);parent[cursor]=node;cursor=next}
            return node
        }
        for((bytes,location) in rows){
            require(bytes.matches(Regex("[a-f0-9]{64}"))&&location.isNotBlank())
            parent.putIfAbsent(bytes,bytes)
            val previous=firstAt.putIfAbsent(location,bytes)?:continue
            val a=root(bytes);val b=root(previous)
            if(a!=b){if(a<b)parent[b]=a else parent[a]=b}
        }
        return parent.keys.associateWith(::root)
    }
}
