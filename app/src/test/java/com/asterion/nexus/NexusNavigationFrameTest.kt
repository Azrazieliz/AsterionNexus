package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNavigationFrameTest {
    @Test fun privateAndExternalQueriesNeverResumeEachOthersDestination(){
        val privateSearch=NexusNavigationFrame("Library:Search","All","private title",true,"primary",true)
        val external=NexusNavigationFrame("Search","All","",true,"",false)
        assertEquals("Library",NexusNavigationFrame.destination(privateSearch.section))
        assertEquals("Downloading",NexusNavigationFrame.destination(external.section))
        assertEquals(external,NexusNavigationFrame.resumeDestination(external,privateSearch))
        assertEquals(privateSearch,NexusNavigationFrame.resumeDestination(privateSearch,external))
    }
    @org.junit.Test fun directDestinationSwitchRestoresTheWholeInnerContext(){
        val requested=NexusNavigationFrame("Modules","All","",true,"",false)
        val saved=NexusNavigationFrame("Acquire:Pixiv","Images","artist",true,"owner",true)
        assertEquals(saved,NexusNavigationFrame.resumeDestination(requested,saved))
        val library=NexusNavigationFrame("Library:RetainedSearch","Books","Tea",true,"owner",true)
        assertEquals(library,NexusNavigationFrame.resumeDestination(library.copy(section="Library",query=""),library))
        assertEquals(requested,NexusNavigationFrame.resumeDestination(requested,library))
        assertEquals("Astra",NexusNavigationFrame.destination("Astra:Writer"))
    }
    @Test fun galleryOpensFoldersButDestinationSwitchRestoresTheInnerScreen(){
        val review=NexusNavigationFrame("Review","All","review",true,"earlier",true)
        for(route in listOf("Library","CoreGallery","Library:DeviceFolders","Library:RetainedSearch","Library:Search")){
            val saved=NexusNavigationFrame(route,"Books","private title",true,"chosen",true)
            val requested=review.copy(section="Library")
            assertEquals(saved.copy(section="Library",query="",search=false),
                NexusNavigationFrame.explicitRoute(review,"Library",saved))
            assertEquals(saved,NexusNavigationFrame.resumeDestination(requested,saved))
        }
        assertEquals(review.copy(section="Library",query="",search=false),
            NexusNavigationFrame.explicitRoute(review,"Library",review.copy(section="Search",account="other")))
    }

    @Test fun foldersNeverAdoptLegacyOrForeignScopeOrInventAnActiveChoice(){
        val now=NexusNavigationFrame("Library:DeviceFolders","Images","q",true,"chosen",true)
        val requested=now.copy(section="Library",query="",search=false)
        assertEquals(requested,NexusNavigationFrame.explicitRoute(now,"Library",null))
        assertEquals(requested,NexusNavigationFrame.explicitRoute(now,"Library",now.copy(cloud=false,account="")))
        val aggregate=requested.copy(account="")
        assertEquals(aggregate,NexusNavigationFrame.explicitRoute(now,"Library",aggregate))
        assertEquals("Folders",NexusNavigationFrame.libraryChoice("CoreGallery"))
        assertEquals("Folders",NexusNavigationFrame.libraryChoice("Library"))
        assertEquals("Home",NexusNavigationFrame.libraryChoice("Home"))
        for(route in listOf("Library:DeviceFolders","Library:RetainedSearch","Library:Search","Collections"))
            assertNull(NexusNavigationFrame.libraryChoice(route))
    }

    @Test fun crossDestinationBackRemembersTheChangedInnerFrameOnly(){
        val folders=NexusNavigationFrame("Library","Books","private title",true,"second account",true)
        val transfers=folders.copy(section="Transfers",query="",search=false)
        val retained=mutableMapOf<String,NexusNavigationFrame>()
        fun remember(frame:NexusNavigationFrame){retained[NexusNavigationFrame.destination(frame.section)]=frame}
        assertEquals(transfers,folders.returnTarget(transfers,::remember))
        assertEquals(folders,NexusNavigationFrame.resumeDestination(folders.copy(section="Home"),retained["Library"]))
        assertEquals(folders.copy(query="",search=false),NexusNavigationFrame.explicitRoute(transfers,"Library",retained["Library"]))
        retained.clear()
        val home=folders.copy(section="Home",query="",search=false)
        assertEquals(home,folders.returnTarget(home,::remember))
        assertNull(home.returnTarget(null,::remember))
        assertTrue(retained.isEmpty())
        assertEquals(home,transfers.returnTarget(null,::remember))
        assertEquals(transfers,retained["Downloading"])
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
        for(screen in listOf("Core:AdvancedSearch","Library:DeviceFolders","Collections","Acquire:Pixiv",
            "Core:PluginManager","Indexed sources:site"))
            assertNull(NexusNavigationFrame.visibleChoice(screen))
        for((screen,label) in mapOf("Library" to "Folders","Review:files" to "Review","Creators" to "Modules",
            "Activity" to "Activity","Transfers" to "Transfers","Astra:Art" to "Art"))
            assertEquals(label,NexusNavigationFrame.visibleChoice(screen))
    }

    @Test fun coldRelaunchRetainsAccountsFiltersAndSearchInOrder() {
        val frames = listOf(
            NexusNavigationFrame("Library", "Books", "", true, "account-one", false),
            NexusNavigationFrame("Library", "Images", "nami", true, "account-two", true),
            NexusNavigationFrame("Review", "Images", "", false, "account-two", false))
        assertEquals(frames, NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(frames)))
    }

    @Test fun boundedTrailAndMalformedStateDoNotBreakLaunch() {
        val frames = (0 until 70).map { NexusNavigationFrame("Library", "Images", "query-$it", true, "account", true) }
        assertEquals(frames.takeLast(40), NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(frames)))
        assertTrue(NexusNavigationFrame.decodeTrail("not json").isEmpty())
        val mixed = org.json.JSONArray().put("broken").put(frames.last().encode()).toString()
        assertEquals(listOf(frames.last()), NexusNavigationFrame.decodeTrail(mixed))
    }
}
