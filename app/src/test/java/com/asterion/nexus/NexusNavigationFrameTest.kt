package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNavigationFrameTest {
    @Test fun sharedWorkOpensExactInspectionWithoutRegisteringAWebsiteRoute(){
        val id="a".repeat(64)
        val route="Download:Books|work:"+id
        assertEquals(id,NexusDownloadRoutes.workId(route))
        assertEquals("Download:Books",NexusDownloadRoutes.active(route))
        assertNull(NexusDownloadRoutes.sourceId(route))
        assertNull(NexusDownloadRoutes.workId("Download:Books|"+id))
        assertEquals("Downloading",NexusNavigationFrame.destination(route))
        val root=NexusNavigationFrame("Modules","All","",true,"",false)
        val inspected=NexusNavigationFrame.explicitRoute(root,route,null)
        assertEquals(route,inspected.section)
        assertEquals(root,inspected.returnTarget(root){fail("Inspection remains within Download")})
    }
    @Test fun retiredCollectionsAlwaysReturnToOriginalLibraryWithoutGroupQuery(){
        val library=NexusNavigationFrame("Library","Books","",true,"owner",false)
        for(route in listOf("Collections","Core:Collections","Home","Home:Shelves","Library:Series","Library:RetainedSearch","Library:Search")){
            val stale=library.copy(section=route,query="old virtual group",search=true,focus="legacy")
            assertEquals(library,stale.withoutRetiredCollection())
            assertEquals(library,NexusNavigationFrame.decode(stale.encode()))
            assertEquals(library,NexusNavigationFrame.resumeDestination(library,stale))
            assertEquals(library,NexusNavigationFrame.explicitRoute(library,route,stale))
            assertEquals(library,library.returnTarget(stale){})
        }
        // Preference suggestions now live inside operational Review rather than
        // resurrecting the retired separate collection screen.
        assertEquals("Review",NexusNavigationFrame.activeSection("Preference suggestions"))
    }
    @Test fun privateAndExternalQueriesNeverResumeEachOthersDestination(){
        val privateSearch=NexusNavigationFrame("Library:Search","All","private title",true,"primary",true)
        val external=NexusNavigationFrame("Search","All","",true,"",false)
        assertEquals("Library",NexusNavigationFrame.destination(privateSearch.section))
        assertEquals("Downloading",NexusNavigationFrame.destination(external.section))
        assertEquals(external.copy(section="Modules",search=true),NexusNavigationFrame.resumeDestination(external,privateSearch))
        assertEquals(privateSearch.copy(section="Library",query="",search=false),NexusNavigationFrame.resumeDestination(privateSearch,external))
    }
    @org.junit.Test fun directDestinationSwitchRestoresTheWholeInnerContext(){
        val requested=NexusNavigationFrame("Modules","All","",true,"",false)
        val saved=NexusNavigationFrame("Acquire:Pixiv","Images","artist",true,"owner",true)
        assertEquals(saved,NexusNavigationFrame.resumeDestination(requested,saved))
        val library=NexusNavigationFrame("Library:RetainedSearch","Books","Tea",true,"owner",true)
        assertEquals(library.copy(section="Library",query="",search=false),NexusNavigationFrame.resumeDestination(library.copy(section="Library",query=""),library))
        assertEquals(requested,NexusNavigationFrame.resumeDestination(requested,library))
        assertEquals("Astra",NexusNavigationFrame.destination("Astra:Writer"))
    }
    @Test fun downloadSearchIsInPlaceAndChangesScopeWithoutExposingPrivateQueries(){
        val gallery=NexusNavigationFrame("Library","Books","private title",true,"primary",true)
        val root=NexusNavigationFrame("Modules","All","",true,"",false)
        val legacy=root.copy(section="Search",query="marmaladestar",search=true)
        assertEquals(root.copy(query="marmaladestar",search=true),NexusNavigationFrame.decode(legacy.encode()))
        assertEquals("Modules",NexusNavigationFrame.activeSection("Search"))
        assertNull(NexusNavigationFrame.visibleChoice("Search"))
        val site=root.copy(section="Download:Artworks|"+"8".repeat(64))
        assertEquals(site.copy(search=true),NexusNavigationFrame.explicitRoute(site,"Search",null))
        assertEquals(site.copy(search=true),NexusNavigationFrame.explicitRoute(gallery,"Search",site))
        val searching=site.copy(search=true,query="マーマレード")
        assertEquals(searching,NexusNavigationFrame.explicitRoute(searching,"Search",null))
        val next=searching.copy(section="Download:Books")
        assertEquals(next,NexusNavigationFrame.explicitRoute(searching,next.section,null))
        assertEquals(root.copy(search=true,query=searching.query),NexusNavigationFrame.explicitRoute(next,"Modules",null))
        assertEquals(searching,NexusNavigationFrame.resumeDestination(root,searching))
        assertEquals(site,NexusNavigationFrame.clearDownloadSearch(searching))
        assertEquals(gallery,NexusNavigationFrame.clearDownloadSearch(gallery))
        assertEquals(root,NexusNavigationFrame.explicitRoute(gallery,"Modules",root))
        assertEquals(gallery.copy(section="Modules",query="",search=true,registered=NexusRegisteredView()),
            NexusNavigationFrame.explicitRoute(gallery,"Search",null))
    }

    @Test fun downloadRootChoicesAreTabsButSiteAndModuleRemainActualBackOwners(){
        assertTrue(NexusNavigationFrame.localTabSwitch("Modules","Suggestions"))
        assertTrue(NexusNavigationFrame.localTabSwitch("Suggestions","Modules"))
        assertFalse(NexusNavigationFrame.localTabSwitch("Modules","Download:Books"))
        assertFalse(NexusNavigationFrame.localTabSwitch("Download:Books","Download:Books|"+"8".repeat(64)))
        assertFalse(NexusNavigationFrame.localTabSwitch("Download:Books","Download:Audio"))
    }

    @Test fun galleryOpensFoldersButDestinationSwitchRestoresTheInnerScreen(){
        val review=NexusNavigationFrame("Review","All","review",true,"earlier",true)
        for(route in listOf("Library","CoreGallery","Library:DeviceFolders","Library:RetainedSearch","Library:Search")){
            val saved=NexusNavigationFrame(route,"Books","private title",true,"chosen",true)
            val requested=review.copy(section="Library")
            assertEquals(saved.copy(section="Library",query="",search=false),
                NexusNavigationFrame.explicitRoute(review,"Library",saved))
            assertEquals(saved.withoutRetiredCollection(),NexusNavigationFrame.resumeDestination(requested,saved))
        }
        assertEquals(review.copy(section="Library",query="",search=false),
            NexusNavigationFrame.explicitRoute(review,"Library",review.copy(section="Search",account="other")))
    }

    @Test fun primaryLibraryResumesOnlyAnExactTeraboxBrowser(){
        val home=NexusNavigationFrame("Home","All","",true,"",false)
        val browser=NexusNavigationFrame("Library","Books","retained title",true,"account-two",true)
        val saved=NexusNavigationFrame.decode(browser.encode())
        for(section in listOf("Home","Home:Shelves","Collections","EpisodeAssembly","Core:AdvancedSearch",
            "Astra:Executables","Transfers","Library:DeviceFolders","Library:Search","Library:RetainedSearch")){
            val other=home.copy(section=section,query="private contextual name",account="unrelated",search=true)
            assertFalse(NexusNavigationFrame.isLibraryBrowser(other))
            assertEquals(browser,NexusNavigationFrame.primaryLibrary(other,saved,other))
            assertEquals(browser,NexusNavigationFrame.primaryLibrary(other,other,saved))
            assertEquals(home.copy(section="Library"),NexusNavigationFrame.primaryLibrary(other,other,null))
        }
        val fresh=browser.copy(section="CoreGallery",query="new exact text",account="account-three")
        assertEquals(fresh,NexusNavigationFrame.primaryLibrary(fresh,saved,null))
        assertEquals(home.copy(section="Library"),NexusNavigationFrame.primaryLibrary(home,browser.copy(cloud=false),null))
    }

    @Test fun explicitPhoneShortcutClearsForeignFiltersButBackAndDestinationSwitchResume(){
        val cloud=NexusNavigationFrame("Library","Videos","remote term",true,"selected",true)
        val phone=cloud.copy(section="Library:DeviceFolders",category="Books",query="private term",
            registered=NexusRegisteredView("Largest first",NexusFolderMetadataFilter("leaf",2L,12L)))
        val all=phone.copy(category="All",query="",search=false,registered=NexusRegisteredView("Largest first"))
        assertEquals(all,NexusNavigationFrame.explicitRoute(cloud,phone.section,phone))
        assertEquals(all,phone.clearPhoneFilters())
        assertEquals(cloud,cloud.clearPhoneFilters())
        assertEquals(cloud.copy(section=phone.section,category="All",query="",search=false),
            NexusNavigationFrame.explicitRoute(cloud,phone.section,null))
        assertEquals(phone,NexusNavigationFrame.resumeDestination(cloud,phone))
        assertEquals(phone,all.returnTarget(phone){fail("Still in Library")})
        assertNull(NexusDeviceTrail.read(NexusDeviceTrail.rootRequest))
    }

    @Test fun foldersNeverAdoptLegacyOrForeignScopeOrInventAnActiveChoice(){
        val now=NexusNavigationFrame("Library:DeviceFolders","Images","q",true,"chosen",true)
        val requested=now.copy(section="Library",query="",search=false)
        assertEquals(requested,NexusNavigationFrame.explicitRoute(now,"Library",null))
        assertEquals(requested,NexusNavigationFrame.explicitRoute(now,"Library",now.copy(cloud=false,account="")))
        val aggregate=requested.copy(account="")
        assertEquals(aggregate,NexusNavigationFrame.explicitRoute(now,"Library",aggregate))
        assertEquals("Gallery",NexusNavigationFrame.libraryChoice("CoreGallery"))
        assertEquals("Gallery",NexusNavigationFrame.libraryChoice("Library"))
        assertEquals("Gallery",NexusNavigationFrame.libraryChoice("Home"))
        for(route in listOf("Library:DeviceFolders","Library:RetainedSearch","Library:Search","Collections"))
            assertNull(NexusNavigationFrame.libraryChoice(route))
    }

    @Test fun crossDestinationBackRemembersTheChangedInnerFrameOnly(){
        val folders=NexusNavigationFrame("Library","Books","private title",true,"second account",true)
        val module=folders.copy(section="Download:Books",query="",search=false)
        val retained=mutableMapOf<String,NexusNavigationFrame>()
        fun remember(frame:NexusNavigationFrame){retained[NexusNavigationFrame.destination(frame.section)]=frame}
        assertEquals(module,folders.returnTarget(module,::remember))
        assertEquals(folders,NexusNavigationFrame.resumeDestination(folders.copy(section="Home"),retained["Library"]))
        assertEquals(folders.copy(query="",search=false),NexusNavigationFrame.explicitRoute(module,"Library",retained["Library"]))
        retained.clear()
        val home=folders.copy(section="Library",query="",search=false)
        assertEquals(home,folders.returnTarget(home,::remember))
        assertNull(home.returnTarget(null,::remember))
        assertTrue(retained.isEmpty())
        assertEquals(home,module.returnTarget(null,::remember))
        assertEquals(module,retained["Downloading"])
    }

    @Test fun automationDoesNotCarryPrivateSearchAndBackReturnsToTheExactFolder(){
        val folder=NexusNavigationFrame("Library","Books","private title",true,"second account",true)
        val notice=folder.copy(section="Activity",query="",search=false)
        for(stale in listOf(null,folder.copy(section="Activity"))){
            val next=NexusNavigationFrame.explicitRoute(folder,"Activity",stale)
            assertEquals(notice,next)
            assertEquals(folder,next.returnTarget(folder){assertEquals(notice,it)})
        }
    }

    @Test fun nestedAndRootFoldersCloseSearchBeforeChangingPhysicalScope(){
        for(hasParent in listOf(false,true)){
            for(text in listOf("","  ","needle")){
                assertEquals(NexusNavigationFrame.FolderBack.CLOSE_SEARCH,
                    NexusNavigationFrame.folderBack(true,text,hasParent))
            }
            assertEquals(NexusNavigationFrame.FolderBack.CLOSE_SEARCH,
                NexusNavigationFrame.folderBack(false,"hidden filter",hasParent))
        }
        assertEquals(NexusNavigationFrame.FolderBack.UP,NexusNavigationFrame.folderBack(false,"",true))
        assertEquals(NexusNavigationFrame.FolderBack.DEFER,NexusNavigationFrame.folderBack(false,"",false))
    }

    @Test fun specialistScreensDoNotShowAStaleCheckedDestination(){
        val website="Download:Books|"+"1".repeat(64)
        for(screen in listOf("Core:AdvancedSearch","Library:DeviceFolders","Collections","Acquire:Pixiv",
            "Core:PluginManager","Indexed sources:site","Download:Books",website,"Core:ReviewQueue","Transfers","Creators","Astra:Art","Astra:Executables"))
            assertNull(screen,NexusNavigationFrame.visibleChoice(screen))
        for((screen,label) in mapOf("Library" to "Gallery","Review:files" to "Review","Modules" to "Modules",
            "Activity" to "Activity","Astra:E01" to "E01"))
            assertEquals(screen,label,NexusNavigationFrame.visibleChoice(screen))
        for(route in listOf("Transfers","Creators","Indexed sources","Acquire:Sources","Acquire:Creators","Acquire:Artwork","Acquire:Video")){
            assertEquals("Modules",NexusNavigationFrame.activeSection(route))
            assertEquals("Modules",NexusNavigationFrame.visibleChoice(NexusNavigationFrame.activeSection(route)))
        }
    }

    @Test fun coldRelaunchRetainsAccountsFiltersAndSearchInOrder() {
        val frames = listOf(
            NexusNavigationFrame("Library", "Books", "", true, "account-one", false),
            NexusNavigationFrame("Library", "Images", "nami", true, "account-two", true),
            NexusNavigationFrame("Review", "Images", "", false, "account-two", false))
        assertEquals(frames, NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(frames)))
    }

    @Test fun destinationHistoryRetainsCurrentModuleAndWebsiteWhileRetiringTheTransferBoard(){
        val key="1".repeat(64)
        val id="c557679a-fd39-4d1d-9d2d-d8051736aff6"
        val module=NexusNavigationFrame("Download:Books","All","",true,"",false)
        val website=module.copy(section="Download:Books|"+key)
        val directory=module.copy(section="Modules")
        val frames=listOf(directory,module,website)
        assertEquals(frames,NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(frames)))
        assertEquals(website,NexusNavigationFrame.resumeDestination(directory,website))
        assertEquals(module,NexusNavigationFrame.explicitRoute(website,module.section,website))
        assertEquals(module,website.returnTarget(module){fail("Not a destination change")})
        assertNull(website.returnTarget(null){}?.focus)

        // Historical board/receipt IDs remain safe to parse for migration,
        // never resurrect the retired board, share a selector or start work.
        val board=module.copy(section="Transfers",focus="Board")
        val job=board.copy(focus=NexusNavigationFrame.downloadTarget(id,false,null))
        val legacy=(NexusNoticeSource.entries.map{it.filter}+NexusDownloadBoardPolicy.filters)
            .map{board.copy(focus=it)}+job
        assertEquals(List(legacy.size){directory},NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(legacy)))
        assertEquals(directory,NexusNavigationFrame.resumeDestination(directory,job))
        assertEquals(directory,NexusNavigationFrame.explicitRoute(website,"Transfers",job))
        assertEquals(directory,website.returnTarget(job){fail("Not a destination change")})
        val remembered=mutableListOf<NexusNavigationFrame>()
        assertEquals(module.copy(section="Library"),job.returnTarget(null){remembered.add(it)})
        assertEquals(listOf(directory),remembered)
        assertEquals(id,NexusNavigationFrame.selectedJob(job.focus))
        assertNull(NexusNavigationFrame.selectedJob(key))
        assertNull(NexusNavigationFrame.checkedFocus("Transfers",key))
        assertNull(NexusNavigationFrame.checkedFocus(website.section,job.focus))
        assertNull(NexusNavigationFrame.checkedFocus("Home",key))
        for(value in listOf("https://example.test/series?q=private","source:unknown","job:0000","Selected job")){
            assertNull(NexusNavigationFrame.checkedFocus("Transfers",value))
            assertNull(NexusNavigationFrame.checkedFocus(website.section,value))
            assertFalse(website.copy(focus=value).encode().contains(value))
        }
    }

    @Test fun boundedTrailAndMalformedStateDoNotBreakLaunch() {
        val frames = (0 until 70).map { NexusNavigationFrame("Library", "Images", "query-$it", true, "account", true) }
        assertEquals(frames.takeLast(40), NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(frames)))
        assertTrue(NexusNavigationFrame.decodeTrail("not json").isEmpty())
        val mixed = org.json.JSONArray().put("broken").put(frames.last().encode()).toString()
        assertEquals(listOf(frames.last()), NexusNavigationFrame.decodeTrail(mixed))
    }

    @Test fun registeredSortAndBoundsStayInDeviceHistoryOnly(){
        val filter=NexusFolderMetadataFilter("１００%_a",0L,Long.MAX_VALUE)
        val view=NexusRegisteredView("Largest first",filter)
        val device=NexusNavigationFrame("Library:DeviceFolders","Asterion","notes",true,"primary",true,registered=view)
        assertEquals(device,NexusNavigationFrame.decode(device.encode()))
        assertEquals(NexusRegisteredView(),NexusNavigationFrame.decode(device.copy(section="Search").encode())?.registered)
        assertEquals(NexusRegisteredView(),NexusRegisteredView.decode("""{"order":"Newest first","name":"wrong"}"""))
        assertEquals(NexusRegisteredView(),NexusRegisteredView.decode("""{"order":"Relevance","name":"","min":42,"max":2}"""))
    }

    @Test fun restoreLongFolderSearchHistoryOnlyFromItsExactPrivateSnapshot(){
        val frames=List(40){index->NexusNavigationFrame("Library","Images","🎞".repeat(4096),true,"account-$index",true)}
        val stored=NexusNavigationFrame.encodeTrail(frames)
        assertTrue(stored.length>NexusNavigationFrame.INLINE_TRAIL_CHARS)
        val digest=NexusCorpusProtocol.digest(stored)
        val shorter=NexusNavigationFrame.encodeTrail(frames.take(1))
        assertEquals(frames,NexusNavigationFrame.savedTrail(null,digest,stored))
        assertTrue(NexusNavigationFrame.savedTrail(null,digest,shorter).isEmpty())
        assertEquals(frames.take(1),NexusNavigationFrame.savedTrail(shorter,null,stored))
        assertEquals(frames,NexusNavigationFrame.savedTrail(null,null,stored))
    }

    @Test fun pastedDocumentsAndInvalidPrivateFiltersAreNeverTruncatedToOtherSearches(){
        val term="🎞".repeat(4096)
        assertTrue(NexusNavigationFrame.validQuery(term))
        for(text in listOf(term+"x","a\u0000b","a\uD800","\uDC00b")){
            assertFalse(NexusNavigationFrame.validQuery(text))
        }
        val old=NexusNavigationFrame("Library","Books",term+"x",true,"mine",true)
        assertNull(NexusNavigationFrame.decode(old.encode()))
    }
    @Test fun galleryAndOtherSystemHistoriesNeverBecomeCrossSystemBackEntries(){
        val gallery=NexusNavigationFrame("Library","All","snow",true,"owner",true)
        val automation=gallery.copy(section="Activity",query="",search=false)
        val astra=gallery.copy(section="Astra:Knowledge",query="",search=false)
        val download=gallery.copy(section="Modules",query="",search=false)
        val nested=download.copy(section="Download:Books")
        val history=listOf(gallery,automation,download,astra,nested)
        assertEquals(listOf(gallery),NexusNavigationFrame.destinationTrail("Library",history))
        assertEquals(listOf(automation),NexusNavigationFrame.destinationTrail("Activity",history))
        assertEquals(listOf(astra),NexusNavigationFrame.destinationTrail("Astra:Executables",history))
        assertEquals(listOf(download,nested),NexusNavigationFrame.destinationTrail("Modules",history))
        assertEquals(listOf(download,nested),NexusNavigationFrame.destinationTrail("Modules",
            NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(history))))
    }
}
