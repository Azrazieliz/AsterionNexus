package com.asterion.nexus

import java.util.Locale

/** Contextual file filtering never alters or flattens the physical tree.
 * An explicit global folder order is admitted only after the actual direct
 * children have been enumerated (retained keysets or provider pages). */
internal object NexusFolderViewPolicy {
    val filters=listOf("All","Images","Videos","Books","Audio","Documents","Other")
    val orders=listOf("Folder order","Name A–Z","Name Z–A","Newest first","Oldest first","Largest first","Smallest first")
    fun accepts(filter:String,path:String,mime:String,folder:Boolean):Boolean {
        if(folder||filter=="All")return true
        val type=mime.lowercase(Locale.ROOT)
        val ext=path.substringAfterLast('.',"").lowercase(Locale.ROOT)
        val book=NexusFolderPolicy.visible("Books",path,type,false)
        val document=type.startsWith("text/")||type.contains("pdf")||
            type.contains("officedocument")||type.contains("msword")||
            type.contains("ms-excel")||type.contains("ms-powerpoint")||
            type.contains("opendocument")||ext in setOf("pdf","txt","doc","docx","xls","xlsx","ppt","pptx","rtf","odt","ods","odp","html","htm","md")
        return when(filter){
            "Images"->type.startsWith("image/")
            "Videos"->type.startsWith("video/")
            "Books"->book
            "Audio"->type.startsWith("audio/")
            "Documents"->document
            "Other"->!type.startsWith("image/")&&!type.startsWith("video/")&&!type.startsWith("audio/")&&!book&&!document
            else->true
        }
    }
    /** An overlapping offset page is evidence of a changing directory, not
     * proof that the omitted entries are absent. Keep the prior window. */
    fun requireDisjoint(existing:Collection<String>,incoming:List<String>){
        val keys=existing.toHashSet()
        if(incoming.any{!keys.add(it)})throw java.io.IOException("Folder changed during paging; refresh the folder")
    }
    fun <T> ordered(rows:List<T>,order:String,complete:Boolean,name:(T)->String,modified:(T)->Long,
                    size:(T)->Long,key:(T)->String,folder:(T)->Boolean):List<T>{
        if(!complete||order==orders.first())return rows
        return rows.sortedWith(Comparator{a,b->
            val dirs=folder(b).compareTo(folder(a))
            if(dirs!=0)dirs else {
                val n=name(a).lowercase(Locale.ROOT).compareTo(name(b).lowercase(Locale.ROOT))
                fun metric(x:Long,y:Long,descending:Boolean,known:(Long)->Boolean):Int{
                    val validA=known(x);val validB=known(y)
                    return if(validA!=validB)validB.compareTo(validA)
                    else if(!validA)0 else if(descending)y.compareTo(x)else x.compareTo(y)
                }
                val primary=when(order){
                    "Name Z–A"->-n
                    "Newest first"->metric(modified(a),modified(b),true){it>0}
                    "Oldest first"->metric(modified(a),modified(b),false){it>0}
                    "Largest first"->if(folder(a))n else metric(size(a),size(b),true){it>=0}
                    "Smallest first"->if(folder(a))n else metric(size(a),size(b),false){it>=0}
                    else->n
                }
                if(primary!=0)primary else if(n!=0)n else key(a).compareTo(key(b))
            }
        })
    }
}
