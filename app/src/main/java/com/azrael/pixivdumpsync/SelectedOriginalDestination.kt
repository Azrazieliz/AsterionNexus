package com.azrael.pixivdumpsync

import com.azrael.galleryflow.AdaptiveFileFormat
import com.azrael.galleryflow.AdaptiveProviderUrl
import java.util.Locale

/** Content family determines the destination, not the current screen.
 * A file name is a routing hint until the saved payload is verified. For
 * ambiguous packages retain the explicitly selected specialist category. */
internal object SelectedOriginalDestination {
    private val assetAreas=setOf("ASSETS","KOIKATSU","STUDIO","MMD","LIVE2D","ANIMATION")
    private val imageAreas=setOf("ARTWORK","PIXIV","X","COSPLAY","REFERENCE","STUDY")
    private val videoAreas=setOf("VIDEOS","ADULT","HENTAI")
    private val archiveAreas=assetAreas+setOf("BOOKS","COMICS","GAMES","MODS","AUDIO","VOICE")
    fun exactFilename(url:String):String?{
        if(AdaptiveProviderActions.isMediaDescription(url))return null
        val parsed=AdaptiveProviderUrl.parse(url)?:return null
        return parsed.pathSegments.lastOrNull()?.takeIf{TeraBoxRemoteOriginals.hasKnownFileExtension(it)}
    }
    /** A catalogue label can rename an original, not change its named format.
     * Extensionless routes keep their reviewed names and all payload checks. */
    fun filenameForSelection(address:String,reported:String?,fallback:String):String{
        val candidate=reported?.takeIf{it.isNotBlank()}
        val exact=exactFilename(address)?:return candidate?:fallback
        fun suffix(name:String):String {
            val value=name.lowercase(Locale.ROOT)
            return listOf("model3.json","motion3.json","physics3.json").firstOrNull{value.endsWith("."+it)}
                ?:value.substringAfterLast('.',missingDelimiterValue="").let{if(it=="jpeg")"jpg" else it}
        }
        return candidate?.takeIf{suffix(it)==suffix(exact)}?:exact
    }

    fun areaForName(filename:String,requested:String):String?{
        val area=requested.uppercase(Locale.ROOT)
        val name=filename.lowercase(Locale.ROOT)
        val ext=name.substringAfterLast('.',"")
        val typed=AdaptiveFileFormat.fromName(name)
        return when{
            ext=="torrent"->area.takeIf{it in setOf("BOOKS","VIDEOS","GAMES","ASSETS","KOIKATSU")}?: "GAMES"
            typed==AdaptiveFileFormat.PDF->area.takeIf{it in setOf("BOOKS","COMICS")}?: "BOOKS"
            typed?.area=="ASSETS"->area.takeIf{it in assetAreas}?:"ASSETS"
            typed?.area=="AUDIO"->area.takeIf{it=="VOICE"}?:"AUDIO"
            typed?.area=="GAMES"->area.takeIf{it=="MODS"}?:"GAMES"
            typed!=null->typed.area
            ext in setOf("png","jpg","jpeg","webp","avif","gif")->area.takeIf{it in imageAreas}?:"ARTWORK"
            ext in setOf("mp4","m4v","webm","mkv","mov","avi")->area.takeIf{it in videoAreas}?:"VIDEOS"
            ext in setOf("pmx","pmd","vmd","vpd")->area.takeIf{it in assetAreas}?:"MMD"
            ext=="vrm"->area.takeIf{it in assetAreas}?:"ASSETS"
            ext in setOf("moc3","psd","kra","clip","unitypackage")||
                listOf(".model3.json",".motion3.json",".physics3.json").any{name.endsWith(it)}->
                area.takeIf{it in assetAreas}?:"ASSETS"
            ext in setOf("pak","xp3","rpa","rpy")->area.takeIf{it=="MODS"}?:"GAMES"
            ext in setOf("zip","rar","7z")->area.takeIf{it in archiveAreas}
            else->null
        }
    }
    fun areaForUrl(url:String,requested:String):String?=
        exactFilename(url)?.let{areaForName(it,requested)}
}
