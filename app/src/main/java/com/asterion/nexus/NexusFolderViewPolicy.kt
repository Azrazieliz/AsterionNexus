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
        val known=if(existing is Set<*>)existing else existing.toHashSet()
        val page=HashSet<String>()
        if(incoming.any{it in known||!page.add(it)})throw java.io.IOException("Folder changed during paging; refresh the folder")
    }
    /** Retrying page N must not stop after successfully refreshing N-1.
     * Replay the retained prefix in order and include the failed frontier;
     * a real earlier end still terminates the replacement read. */
    fun refreshDepth(loaded:Int,failed:Int?):Int{
        require(loaded>0)
        return if(failed!=null&&failed>loaded&&failed-loaded==1)failed else loaded
    }
    /** Provider windows contain unfiltered physical children. A partial
     * window, failed page or order-specific SQLite keyset cannot be retargeted. */
    fun reusableProviderWindow(scopes:List<String>,next:Map<String,Int>,indexed:Set<String>,failed:Boolean):Boolean=
        !failed&&indexed.isEmpty()&&scopes.isNotEmpty()&&next.keys==scopes.toSet()&&scopes.all{next[it]==0}

    fun <T> ordered(rows:List<T>,order:String,complete:Boolean,name:(T)->String,modified:(T)->Long,
                    size:(T)->Long,key:(T)->String,folder:(T)->Boolean):List<T>{
        if(!complete||order==orders.first())return rows
        // Match the retained SQLite keyset's ASCII NOCASE and bytewise
        // stable tie-breaks, including names outside the ASCII range.
        return rows.map{it to NexusSearchOrder.Value(name(it),size(it),modified(it),folder(it),key(it))}
            .sortedWith{a,b->NexusSearchOrder.compare(order,a.second,b.second)}.map{it.first}
    }
}
