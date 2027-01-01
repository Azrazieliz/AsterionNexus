package com.asterion.nexus

import org.json.JSONObject

/** Full navigation snapshot; never includes session secrets or file bytes. */
internal data class NexusNavigationFrame(
    val section:String,val category:String,val query:String,val cloud:Boolean,
    val account:String,val search:Boolean,val focus:String?=null,
    val registered:NexusRegisteredView=NexusRegisteredView()
){
    /** Historical virtual group destinations are retired, never translated
     * into a folder, a query, or a different provider. */
    fun withoutRetiredCollection():NexusNavigationFrame=
        if(retiredGalleryRoute(section))copy(section="Library",query="",search=false,focus=null,registered=NexusRegisteredView())
        else if(section=="Search")copy(section="Modules",search=true,focus=null,registered=NexusRegisteredView())
        else if(retiredDownloadRoute(section))
            copy(section=NexusDownloadRoutes.active(section),query="",search=false,focus=null)
        else if(NexusAstraNavigation.visibleRoute(section)!=section)copy(section=NexusAstraNavigation.visibleRoute(section),query="",search=false,focus=null)
        else if(NexusAutomationNavigation.migrated(section)!=section)
            copy(section=NexusAutomationNavigation.migrated(section),query="",search=false,focus=null)
        else if(section in NexusAutomationNavigation.sections && (query.isNotEmpty()||search||focus!=null))
            copy(query="",search=false,focus=null)
        else this
    fun encode():String=JSONObject().put("section",section).put("category",category)
        .put("query",query).put("cloud",cloud).put("account",account).put("search",search)
        .apply{
            checkedFocus(section,focus)?.let{put("focus",it)}
            if(section=="Library:DeviceFolders"&&registered.active)put("registered",registered.encode())
        }.toString()
    /** Popping within a destination must not leave the popped page selected.
     * Crossing a boundary, however, must remember the exact page being left. */
    fun returnTarget(previous:NexusNavigationFrame?,rememberLeaving:(NexusNavigationFrame)->Unit):NexusNavigationFrame?{
        val current=withoutRetiredCollection()
        val target=previous?.withoutRetiredCollection()?:if(current.section=="Library")return null
            else current.copy(section="Library",query="",search=false,focus=null)
        if(destination(current.section)!=destination(target.section))rememberLeaving(current)
        return target
    }

    /** One Back entry for Show all, not one per cleared filter. A sort
     * changes order, not membership, so leave the chosen order in place. */
    fun clearPhoneFilters():NexusNavigationFrame{
        if(section!="Library:DeviceFolders")return this
        return copy(category="All",query="",search=false,focus=null,
            registered=NexusRegisteredView(order=registered.order))
    }

    enum class FolderBack { CLOSE_SEARCH, UP, DEFER }

    companion object{
        // A pasted document is not a folder query. Refuse it as a whole,
        // never search for an unintended prefix or persist invalid XML text.
        const val QUERY_CHARACTERS=4096
        fun validQuery(value:String):Boolean{
            if(value.length>2*QUERY_CHARACTERS)return false
            var characters=0
            var i=0
            while(i<value.length){
                val code=value.codePointAt(i)
                characters++
                if((code<32&&code!=9&&code!=10&&code!=13)||code in 0xD800..0xDFFF||
                    code==0xFFFE||code==0xFFFF||characters>QUERY_CHARACTERS)return false
                i+=Character.charCount(code)
            }
            return true
        }

        // Android shares a limited Binder buffer with other activity state.
        // Large trails already live in private navigation preferences. A second
        // window writing those preferences must not substitute a different trail.
        const val INLINE_TRAIL_CHARS=16*1024
        fun savedTrail(inline:String?,digest:String?,stored:String):List<NexusNavigationFrame> = when{
            inline!=null->decodeTrail(inline)
            digest!=null&&NexusCorpusProtocol.digest(stored)!=digest->emptyList()
            else->decodeTrail(stored)
        }

        // These are view selectors, never a provider request, a signed URL
        // or authority to (re)start a transfer. Unknown selectors are dropped.
        private val website=Regex("[0-9a-f]{64}")
        private val job=Regex("job:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val indexedWebsite=Regex("Indexed sources:[A-Z]{1,20}")
        fun websiteSection(section:String):Boolean=
            section.startsWith("Acquire:")||indexedWebsite.matches(section)
        fun checkedFocus(section:String,value:String?):String?{
            if(value==null||value.length>64)return null
            return when{
                websiteSection(section) -> value.takeIf(website::matches)
                section=="Transfers" -> value.takeIf{it in NexusDownloadBoardPolicy.filters ||
                    NexusNoticeSource.forFilter(it)!=null || job.matches(it)}
                else -> null
            }
        }
        fun downloadTarget(id:String?,history:Boolean,source:NexusNoticeSource?):String = when{
            id!=null -> checkedFocus("Transfers","job:"+id)?:"Board"
            history -> "All"
            else -> source?.filter?:"Board"
        }
        fun selectedJob(focus:String?):String?=focus?.takeIf(job::matches)?.removePrefix("job:")


        // A visible empty search field still owns Back. Handle hidden legacy
        // text too, so no undismissable filter survives in a physical folder.
        fun folderBack(searchVisible:Boolean,query:String,hasParent:Boolean):FolderBack=when{
            searchVisible||query.isNotBlank()->FolderBack.CLOSE_SEARCH
            hasParent->FolderBack.UP
            else->FolderBack.DEFER
        }

        fun retiredCollection(section:String)=section=="Collections"||section=="Core:Collections"
        fun retiredGalleryRoute(section:String)=retiredCollection(section)||section in setOf("Home","Library:Series","Library:RetainedSearch","Library:Search",NEXUS_HOME_SHELVES)
        private fun retiredDownloadRoute(section:String)=section in setOf("Transfers","Creators","Indexed sources",
            "Acquire:Sources","Acquire:Creators","Acquire:Artwork","Acquire:Video")
        fun activeSection(section:String)=when{
            retiredGalleryRoute(section)->"Library"
            section=="Search"->"Modules"
            retiredDownloadRoute(section)->NexusDownloadRoutes.active(section)
            NexusAstraNavigation.visibleRoute(section)!=section->NexusAstraNavigation.visibleRoute(section)
            else->NexusAutomationNavigation.migrated(section)
        }
        fun resumeDestination(requested:NexusNavigationFrame,saved:NexusNavigationFrame?):NexusNavigationFrame=
            (saved?.takeIf{destination(it.section)==destination(requested.section)}?:requested).withoutRetiredCollection()

        /** Explicit shortcuts choose a screen. Only a destination switch resumes
         * its inner screen. Folders keeps Library's scope, not an old query. */
        fun explicitRoute(previous:NexusNavigationFrame,requestedRoute:String,saved:NexusNavigationFrame?):NexusNavigationFrame{
            val route=activeSection(requestedRoute)
            if(requestedRoute=="Search"){
                val download=sequenceOf(previous,saved).filterNotNull()
                    .firstOrNull{destination(it.section)=="Downloading"}
                    ?.withoutRetiredCollection()
                    ?:previous.copy(section="Modules",query="",search=false,registered=NexusRegisteredView())
                return download.copy(search=true, query=if(download.search)download.query else "",focus=null)
            }
            if(route=="Library"){
                val scope=saved?.takeIf{it.cloud&&destination(it.section)=="Library"}?:previous
                return scope.copy(section="Library",query="",search=false,focus=null).withoutRetiredCollection()
            }
            val target=saved?.takeIf{it.section==route}?:previous.copy(section=route)
            // TeraBox's previous media category can otherwise make a
            // new local file disappear from the explicit phone shortcut.
            if(route=="Library:DeviceFolders")return target.clearPhoneFilters()
            if(destination(previous.section)=="Downloading"&&destination(route)=="Downloading"&&previous.search)
                return target.copy(query=previous.query,search=true,focus=null)

            // An explicit choice opens that screen, not an earlier folder
            // search. Destination switching and Back restore complete frames.
            return target.copy(query="",search=false,focus=null)
        }

        // Primary Library resumes the existing TeraBox browser, never a
        // contextual device/files search, collection or specialist screen.
        private val libraryBrowsers=setOf("Library","CoreGallery")
        fun isLibraryBrowser(frame:NexusNavigationFrame):Boolean=frame.cloud&&frame.section in libraryBrowsers

        fun primaryLibrary(current:NexusNavigationFrame,saved:NexusNavigationFrame?,legacy:NexusNavigationFrame?):NexusNavigationFrame=
            sequenceOf(current,saved,legacy).filterNotNull().firstOrNull(::isLibraryBrowser)
                ?:NexusNavigationFrame("Library","All","",true,"",false)

        // Do not mark the last top-level choice as the currently visible screen.
        fun libraryChoice(section:String):String?=when(section){
            "Home","Library:Series","Library","CoreGallery"->"Gallery"
            else->null
        }

        fun visibleChoice(section:String):String?=when{
            destination(section)=="Library"->libraryChoice(section)
            section.startsWith("Astra:")->section.substringAfter(":").takeIf{it in NexusAstraNavigation.creative}
            section=="Review:files"->"Review"
            // The Modules section is the actual directory, not every
            // nested module/website or retired transfer history. Do not
            // attach a checkmark to a different currently open inner screen.
            section in NexusAutomationNavigation.sections || section in setOf("Modules","Suggestions")->section
            else->null
        }

        fun localTabSwitch(from:String,to:String):Boolean=
            (from in NexusAutomationNavigation.sections&&to in NexusAutomationNavigation.sections)||
                (from in setOf("Modules","Suggestions")&&to in setOf("Modules","Suggestions"))||NexusAstraNavigation.localTab(from,to)

        // Closing the contextual search restores the previous browse trail,
        // never reopens an abandoned query when stepping Back through scopes.
        fun clearDownloadSearch(frame:NexusNavigationFrame):NexusNavigationFrame=
            if(destination(frame.section)=="Downloading")frame.withoutRetiredCollection().copy(query="",search=false)
            else frame

        fun destination(section:String):String=when{
            section in setOf("Astra:E08","Astra:K07")->"Organising"
            section.startsWith("Astra:")->"Astra"
            section in NexusAutomationNavigation.sections || section in setOf("Organize","Intelligence","Taxonomy","Review:files","Review:details","Review:rating","EpisodeAssembly","Asterion Bridges","Preferences","Preference suggestions","Autonomy","In action")->"Organising"
            section in setOf("Modules","Search","Suggestions","Transfers","Creators","Indexed sources")||
                section.startsWith("Indexed sources:")||section.startsWith("Acquire:")||section.startsWith("Download:")->"Downloading"
            section.startsWith("Core:")->if(section.substringAfter(":") in setOf("LibraryBrowser","FolderBrowser","Search","AdvancedSearch","SemanticSearch","CharacterPage","SeriesPage","ImageViewer","Collections"))"Library" else "Organising"
            else->"Library"
        }

        /** Aggregate scope remains aggregate; an explicit account must follow the selected real folder. */
        fun folderAccount(current:String,target:String):String=if(current.isEmpty())current else target

        /** Migration and persistence must retain only the selected system's
         * trail. Switching systems is a restoration, not a Back entry. */
        fun destinationTrail(section:String,frames:List<NexusNavigationFrame>):List<NexusNavigationFrame>{
            val owner=destination(section)
            return frames.map(NexusNavigationFrame::withoutRetiredCollection)
                .filter{destination(it.section)==owner}
        }

        fun encodeTrail(frames:List<NexusNavigationFrame>):String=
            org.json.JSONArray(frames.takeLast(40).map{it.encode()}).toString()
        fun decodeTrail(raw:String):List<NexusNavigationFrame> = runCatching{
            val rows=org.json.JSONArray(raw)
            ((rows.length()-40).coerceAtLeast(0) until rows.length()).mapNotNull{decode(rows.optString(it))}
        }.getOrDefault(emptyList())
        fun decode(raw:String):NexusNavigationFrame?=runCatching{
            val row=JSONObject(raw)
            val section=row.getString("section")
            val query=row.optString("query","")
            if(!validQuery(query))return null
            NexusNavigationFrame(section,row.optString("category","All"),
                query,row.optBoolean("cloud",true),row.optString("account",""),
                row.optBoolean("search",false),checkedFocus(section,row.optString("focus")),
                NexusRegisteredView.decode(row.optString("registered","").takeIf{section=="Library:DeviceFolders"})).withoutRetiredCollection()
        }.getOrNull()
    }
}
