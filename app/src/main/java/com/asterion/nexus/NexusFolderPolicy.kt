package com.asterion.nexus

import java.util.Locale

/** Remote directories are authoritative; no global file-type flattening.
 * A folder must remain reachable even if its contents are not media for this tab. */
internal object NexusFolderPolicy {
    private val technical=setOf("kk","koikatsu","koikatsu party","koikatsu sunshine","mods","userdata","cards","chara","textures","plugins","bepinex","translation","translations","config","assets","games","game","resources","readme","scripts")
    private val bookExt=setOf("epub","cbz","cbr","mobi","azw","azw3","fb2")
    private fun parts(path:String)=path.split('/').filter{it.isNotBlank()}.map{it.lowercase(Locale.ROOT)}
    fun directChild(parent:String,child:String):Boolean{
        val prefix=if(parent=="/")"/" else parent.trimEnd('/')+"/"
        if(!child.startsWith(prefix))return false
        val rest=child.substring(prefix.length)
        return rest.isNotBlank()&&!rest.contains('/')&&rest!="."&&rest!=".."
    }
    fun visible(category:String,path:String,mime:String,folder:Boolean):Boolean{
        if(folder||category=="Assets"||category=="Assets/Files")return true
        val parts=parts(path)
        val name=parts.lastOrNull().orEmpty()
        if(parts.dropLast(1).any{it in technical||it.startsWith("koikatsu")})return false
        return when(category){
            "Gallery"->mime.startsWith("image/")&&!name.startsWith("_")&&!name.contains("thumbnail")
            "Books"->name.substringAfterLast('.', "") in bookExt||
                (name.endsWith(".pdf")&&parts.dropLast(1).any{it in setOf("books","novels","manga","manhwa","manhua","comics","light novels")})
            "Videos"->mime.startsWith("video/")
            else->true
        }
    }
}
