package com.asterion.nexus

import java.util.Locale

/** Remote directories are authoritative; no global file-type flattening.
 * A folder must remain reachable even if its contents are not media for this tab. */
internal object NexusFolderPolicy {
    private val comicFolders = setOf("manga", "manhwa", "manwha", "manhua", "comics", "webtoons", "graphic novels", "doujin", "douhjin", "doujinshi", "douhjinshi")
    private val bookFolders = comicFolders + setOf("books", "ebooks", "novels", "light novels", "web novels", "literature")
    private val artFolders = setOf("art", "artwork", "artworks", "illustrations", "gallery", "pixiv", "cosplay", "photography", "fan art")
    private val videoFolders = setOf("video", "videos", "anime", "films", "movies", "episodes", "tv shows")
    private val bookExt = setOf("epub", "cbz", "cbr", "mobi", "azw", "azw3", "fb2")
    private val proseExt = setOf("pdf", "txt", "docx", "rtf", "odt", "html", "htm")
    private val separator = Regex("[\\s_-]+")

    private fun normalized(name: String) = name.lowercase(Locale.ROOT).trim().replace(separator, " ").trim()
    fun directChild(parent:String,child:String):Boolean{
        val prefix=if(parent=="/")"/" else parent.trimEnd('/')+"/"
        if(!child.startsWith(prefix))return false
        val rest=child.substring(prefix.length)
        return rest.isNotBlank()&&!rest.contains('/')&&rest!="."&&rest!=".."
    }
    fun visible(category:String,path:String,mime:String,folder:Boolean):Boolean{
        if(folder||category=="Assets"||category=="Assets/Files")return true
        val names = path.split('/').filter(String::isNotBlank)
        val parents = names.dropLast(1).map(::normalized)
        val name = names.lastOrNull().orEmpty()
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when(category){
            "Gallery","Images" -> mime.startsWith("image/")
            "Books" -> mime == "application/epub+zip" || ext in bookExt ||
                ext in proseExt && parents.any { it in bookFolders } ||
                ext == "zip" && (parents.any { it in comicFolders } ||
                    parents.any { it in bookFolders }&&parents.any{it=="illustrated"||it=="illustrated books"})
            "Videos"->mime.startsWith("video/")
            "Audio"->mime.startsWith("audio/")
            else->true
        }
    }

    /** Only an established artwork/illustration hierarchy can expose
     * virtual Series. Images alone never establish an illustration context;
     * excluded ancestor categories take precedence over a nested folder name. */
    fun seriesEligible(path:String,@Suppress("UNUSED_PARAMETER") hasImages:Boolean):Boolean{
        val illustrations=setOf("art","artwork","artworks","illustrations","illustration","pixiv","fan art")
        val unrelated=bookFolders+videoFolders+setOf("cosplay","cosplays","photography","photos","photographs",
            "hentai","porn","pornography","3d assets","3d models","assets","character cards","koikatsu","music","audio","sound","games")
        val parents=path.split('/').filter(String::isNotBlank).map(::normalized)
        return parents.any{it in illustrations}&&parents.none{it in unrelated}
    }

    /** A nested title/chapter directory inherits its library context.
     * This never changes the actual cloud name or location. */
    fun bookLocation(path:String):Boolean =
        path.split('/').filter(String::isNotBlank).any{normalized(it) in bookFolders}

    /** All is a browsing scope, not a forced generic layout. A homogeneous
     * book shelf opens as a deck automatically; mixed folders remain usable
     * as ordinary files. Explicit filters and layout overrides take priority. */
    fun useBookDeck(category:String,path:String,fileCount:Int,bookCount:Int,folderCount:Int):Boolean{
        if(category!="All"&&category!="Books")return false
        if(fileCount>0)return fileCount==bookCount
        return folderCount>0&&bookLocation(path)
    }

    /** Technical files are operations-first, not image placeholders. A
     * media shelf retains its own gallery/reader/video presentation. */
    fun technicalFile(path:String,mime:String):Boolean{
        val ext=path.substringAfterLast('.',"").lowercase(Locale.ROOT)
        return !mime.startsWith("image/")&&!mime.startsWith("video/")&&
            !mime.startsWith("audio/")&&ext !in bookExt&&ext !in setOf("pdf","cbz","cbr")
    }
    fun compactFiles(category:String,technicalCount:Int,total:Int):Boolean=
        category in setOf("Assets","Assets/Files","Audio")||
            category=="All"&&total>0&&technicalCount==total

    enum class PhysicalLayout { BOOKS, VIDEOS, COMPACT, MIXED }
    /** Presentation follows the real directory contents; no file is removed. */
    fun physicalLayout(path:String,files:List<Pair<String,String>>,folderCount:Int):PhysicalLayout{
        val count=files.size
        val books=files.count{(name,mime)->visible("Books",name,mime,false)}
        if(useBookDeck("All",path,count,books,folderCount))return PhysicalLayout.BOOKS
        if(count>0&&files.all{it.second.startsWith("video/")})return PhysicalLayout.VIDEOS
        if(count>0&&files.all{(name,mime)->mime.startsWith("audio/")||technicalFile(name,mime)})
            return PhysicalLayout.COMPACT
        return PhysicalLayout.MIXED
    }

    /** A search or a transient empty refresh must not reclassify a folder.
     * Newly observed heterogeneous contents remain visible in mixed layout.
     * Once mixed, avoid a second automatic layout jump during this visit. */
    fun stableLayout(previous:PhysicalLayout?,observed:PhysicalLayout,hasFiles:Boolean):PhysicalLayout{
        if(previous==null)return observed
        if(!hasFiles)return previous
        return if(previous==observed)previous else PhysicalLayout.MIXED
    }

    /** Resolve the retained folder before choosing clients. A revoked account
     * is still the requested account, never an implicit all-account grant. */
    data class BrowseScope(val owner:String,val path:String,val available:Boolean)
    fun browseScope(requestedAccount:String,retainedOwner:String,retainedPath:String,
                    authorized:Set<String>):BrowseScope{
        val owner=requestedAccount.ifBlank{retainedOwner}
        val safePath=retainedPath=="/" || retainedPath.startsWith("/") &&
            retainedPath.length<=4096 && retainedPath.split('/').drop(1).all{
                it.isNotBlank()&&it!="."&&it!=".."&&'\\' !in it&&it.none(Char::isISOControl)
            }
        val path=if(owner.isNotBlank()&&owner==retainedOwner&&safePath)retainedPath else "/"
        return BrowseScope(owner,path,owner.isBlank()||owner in authorized)
    }
    fun parentScope(requestedAccount:String,current:BrowseScope):BrowseScope{
        val parent=current.path.substringBeforeLast('/').ifBlank{"/"}
        val owner=if(parent=="/")requestedAccount else current.owner
        return BrowseScope(owner,parent,current.available||owner.isBlank())
    }

    fun preferredFolder(category: String, path: String): Boolean {
        val folder = normalized(path.substringAfterLast('/'))
        return when (category) {
            "Gallery" -> folder in artFolders
            "Books" -> folder in bookFolders
            "Videos" -> folder in videoFolders
            else -> false
        }
    }
}
