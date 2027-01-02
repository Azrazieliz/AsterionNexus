package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.zip.ZipFile

class NexusDownloadV11SpecialistTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun illustratedBookIsOneOrderedArchiveWithExactReusableMembers(){
        val png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jf5sAAAAASUVORK5CYII=")
        fun member(id:String,chapter:Int,page:Int)=NexusDownloadV11Contract.Member(id,"https://example.invalid/"+id,
            "$id.png","image/png",bytes=png.size.toLong(),
            metadata=JSONObject().put("chapterOrdinal",chapter).put("pageOrdinal",page).toString())
        val members=listOf(member("third",2,1),member("second",1,2),member("first",1,1))
        val root=folder.newFolder()
        val files=members.associate{it.id to File(root,it.name).apply{writeBytes(png)}}
        val work=NexusDownloadV11Contract.Work("work","source","Books","Original fixture","book-id","edition",
            members,true,metadata=JSONObject().put("bookFormat","illustrated").toString())
        val output=NexusDownloadV11Specialist.assembleBook(work,files,root){false}.single()
        assertEquals("Original fixture.zip",output.name)
        assertEquals(setOf("first","second","third"),output.memberIds.toSet())
        ZipFile(output.file).use{archive->
            assertEquals(listOf("000001/000001.png","000001/000002.png","000002/000001.png"),
                archive.entries().toList().map{it.name})
            val member=JSONObject(output.metadata).getJSONObject("archiveMembers").getJSONObject("third")
            assertEquals("000002/000001.png",member.getString("path"))
            assertArrayEquals(png,archive.getInputStream(archive.getEntry(member.getString("path"))).readBytes())
            assertEquals(png.size.toLong(),member.getLong("bytes"))
        }
        val incomplete=work.copy(members=members.filter{it.id!="first"})
        assertThrows(IllegalArgumentException::class.java){
            NexusDownloadV11Specialist.assembleBook(incomplete,files,root){false}
        }
    }
    @Test fun physicalComicVolumesKeepChapterBoundariesAndNaturalPageOrder(){
        val png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jf5sAAAAASUVORK5CYII=")
        val root=folder.newFolder()
        fun volume(id:String,ordinal:Int,paths:List<String>):Pair<NexusDownloadV11Contract.Member,File>{
            val file=File(root,id+".zip")
            java.util.zip.ZipOutputStream(file.outputStream()).use{zip->
                paths.forEach{path->zip.putNextEntry(java.util.zip.ZipEntry(path));zip.write(png);zip.closeEntry()}
            }
            return NexusDownloadV11Contract.Member(id,"https://example.invalid/"+id,file.name,"application/zip",
                metadata=JSONObject().put("volumeOrdinal",ordinal).toString()) to file
        }
        val a=volume("one",1,listOf("Chapter 10/1.png","Chapter 2/10.png","Chapter 2/2.png"))
        val b=volume("two",2,listOf("Chapter 12/1.png","Chapter 11/1.png"))
        val work=NexusDownloadV11Contract.Work("work","source","Books","Original fixture","book-id","edition",
            listOf(b.first,a.first),true,metadata=JSONObject().put("bookFormat","illustrated").toString())
        val result=NexusDownloadV11Specialist.assembleBook(work,mapOf(a.first.id to a.second,b.first.id to b.second),root){false}.single()
        ZipFile(result.file).use{archive->
            assertEquals(listOf("000001/000001/000001.png","000001/000001/000002.png","000001/000002/000001.png",
                "000002/000001/000001.png","000002/000002/000001.png"),archive.entries().toList().map{it.name})
            archive.entries().toList().forEach{entry->assertArrayEquals(png,archive.getInputStream(entry).readBytes())}
        }
        assertTrue(a.second.isFile);assertTrue(b.second.isFile)
    }
    @Test fun packagePathsCannotEscapeOrCollideWithParentSegments(){
        assertEquals("game/textures/a.png",NexusDownloadV11Specialist.path("game/textures/a.png"))
        for(path in listOf("../a","/a","game/../a","game//a","C:/secret","game\\a"))
            assertThrows(IllegalArgumentException::class.java){NexusDownloadV11Specialist.path(path)}
    }
    @Test fun chapterBodyKeepsTextAndExplicitImageReferencesInOrder(){
        val source="https://publisher.invalid/title/chapter-1"
        val html="""<html lang="en"><nav>Navigation</nav><div id="article"><p>First line.</p>
            <figure><img data-original="/images/one.webp" src="/thumbnail.webp"/><figcaption>Caption</figcaption></figure>
            <p>Second line.</p><img src="two.png"/><p>Last line.</p><aside>Advertisement</aside></div></html>"""
        val body=NexusDownloadV11WrittenChapter.body(org.jsoup.Jsoup.parse(html,source))
        assertEquals(listOf("First line.","Second line.","Last line."),body.select("p").map{it.text()})
        assertEquals(listOf("https://publisher.invalid/images/one.webp","https://publisher.invalid/title/two.png"),
            body.select("img").map{NexusDownloadV11WrittenChapter.imageAddress(it,source)})
        assertTrue(body.text().contains("Caption"))
        assertFalse(body.text().contains("Advertisement"))
        val unsafe=org.jsoup.Jsoup.parse("<img src='javascript:alert(1)'>",source).selectFirst("img")!!
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11WrittenChapter.imageAddress(unsafe,source)}
    }
    @Test fun relatedAcquisitionRequiresAnExplicitBoundTypedRelationship(){
        val parent="https://publisher.invalid/book"
        fun link(relation:String,type:String,url:String,from:String=parent)=JSONObject()
            .put("relation",relation).put("types",org.json.JSONArray(listOf(type))).put("url",url)
            .put("sourceWorkUrl",from).put("title",relation)
        val rows=org.json.JSONArray(listOf(
            link("sequel","Book","https://publisher.invalid/next"),
            link("adaptation","VideoGame","https://game.invalid/title"),
            link("citation","Book","https://publisher.invalid/unrelated"),
            link("relatedLink","Book","https://publisher.invalid/other"),
            link("adaptation","MusicRecording","https://publisher.invalid/soundtrack"),
            link("prequel","Book","https://publisher.invalid/unbound","https://other.invalid/source")))
        val work=NexusDownloadV11Contract.Work("work","source","Books","Original fixture","book-id","edition",
            emptyList(),true,metadata=JSONObject().put("workUrl",parent).put("related",rows).toString())
        val actual=NexusDownloadV11Specialist.relatedTargets(work)
        assertEquals(listOf("https://publisher.invalid/next","https://game.invalid/title"),actual.map{it.address})
        assertEquals(listOf("Books","Games"),actual.map{it.module})
    }
    @Test fun deterministicChapterBytesRecoverFromVerifiedCombinedBookMembers(){
        val root=folder.newFolder()
        val chapter=File(root,"chapter.epub")
        val prefix="volumes/00001/"
        val names=listOf("mimetype","OEBPS/chapter.xhtml","OEBPS/assets/000001.png")
        val data=listOf("application/epub+zip".toByteArray(),
            "<p>Original fixture.</p>".toByteArray(),byteArrayOf(1,2,3,4,5))
        java.util.zip.ZipOutputStream(chapter.outputStream().buffered()).use{zip->
            for(i in names.indices){
                zip.putNextEntry(java.util.zip.ZipEntry(names[i]).apply{
                    time=0L
                    if(i==0){method=java.util.zip.ZipEntry.STORED;size=data[i].size.toLong();compressedSize=size
                        crc=java.util.zip.CRC32().apply{update(data[i])}.value}
                });zip.write(data[i]);zip.closeEntry()
            }
        }
        val roster=ZipFile(chapter).use{zip->org.json.JSONArray(zip.entries().toList().map{entry->
            JSONObject().put("name",entry.name).put("method",entry.method).put("bytes",entry.size).put("crc",entry.crc)
        })}
        val combined=File(root,"combined.epub")
        java.util.zip.ZipOutputStream(combined.outputStream().buffered()).use{zip->
            zip.setLevel(0)
            for(i in names.indices){zip.putNextEntry(java.util.zip.ZipEntry(prefix+names[i]));zip.write(data[i]);zip.closeEntry()}
        }
        val expected=JSONObject().put("kind","chapter-epub-v1").put("prefix",prefix).put("entries",roster).put("bytes",chapter.length())
        val restored=File(root,"recovered.epub")
        assertTrue(NexusDownloadV11Specialist.restoreArchiveMember(combined,expected,restored){false})
        assertArrayEquals(chapter.readBytes(),restored.readBytes())
    }
    @Test fun stableBookEditionIgnoresGrowingRosterAndSeparatesDeclaredVariants(){
        val source=NexusDownloadV11Contract.Source("publisher","https://publisher.invalid","Publisher","Books")
        val facts=JSONObject().put("bookKind","light novel").put("language","en").put("translationEdition","official English")
        val old=NexusDownloadV11Contract.Work("old-roster","publisher","Books","Original fixture","raw-title","version-1",
            emptyList(),true,metadata=facts.toString())
        val newer=old.copy(id="new-roster",edition="version-2",members=listOf(NexusDownloadV11Contract.Member(
            "new","https://publisher.invalid/book/chapter-2","chapter-2.epub")))
        val address="https://publisher.invalid/book/title"
        val a=NexusDownloadV11Specialist.stableBookTitle(old,source,address,"written")
        val b=NexusDownloadV11Specialist.stableBookTitle(newer,source,address+"/","written")
        assertEquals(a.id,b.id);assertEquals(a.identity,b.identity);assertEquals(a.edition,b.edition)
        fun variant(key:String,value:String)=NexusDownloadV11Specialist.stableBookTitle(old.copy(
            metadata=JSONObject(facts.toString()).put(key,value).toString()),source,address,"written")
        assertNotEquals(a.id,variant("translationEdition","different translator").id)
        assertNotEquals(a.id,variant("language","ja").id)
        assertNotEquals(a.identity,variant("bookKind","web novel").identity)
    }
    @Test fun bepisOriginalExtentUsesExplicitByteEvidenceNotThumbnailOrGuess(){
        val fixture="""{"data":{"cards":[
            {"id":1,"cardType":"KK","originalBytes":12000000,"thumbnailSizeBytes":40},
            {"id":2,"cardType":"KK","size":20,"thumbnailSizeBytes":1},
            {"id":3,"cardType":"KK","originalBytes":10,"fileSizeBytes":11},
            {"id":4,"cardType":"KK","fileSizeBytes":8192}
        ]}}"""
        val cards=com.azrael.pixivdumpsync.KoikatsuCards.parseBepis(fixture)
        assertEquals(12000000L,cards[0].originalBytes)
        assertNull(cards[1].originalBytes)
        assertNull(cards[2].originalBytes)
        assertEquals(8192L,cards[3].originalBytes)
    }
    @Test fun gameUpdateRequiresExactSelectedEditionAndVerifiedBaseOriginals(){
        val source=NexusDownloadV11Contract.Source("publisher","https://publisher.invalid","Publisher","Games")
        val digest="a".repeat(64)
        val baseFile=NexusDownloadV11Contract.Member("base-slot","https://publisher.invalid/base","base.zip",sha256=digest,
            metadata=JSONObject().put("memberKey","original-base").put("version","1").toString())
        val base=NexusDownloadV11Contract.Work("base","publisher","Games","Title","publisher:base","1",
            listOf(baseFile),true,metadata=JSONObject().put("publisherIdentity","game-123").put("platform","Android").toString())
        val patch=NexusDownloadV11Contract.Member("patch-slot","https://publisher.invalid/patch","patch.zip",sha256=digest,
            metadata=JSONObject().put("memberKey","patch-file").put("version","2").toString())
        val meta=JSONObject().put("releaseRole","patch").put("platform","Android")
            .put("compatibleBase",JSONObject().put("identity","game-123").put("edition","1").put("platform","Android"))
            .put("dependencies",org.json.JSONArray(listOf(
                JSONObject().put("baseMemberId","original-base").put("sha256",digest).put("version","1"),
                JSONObject().put("memberId","patch-file").put("sha256",digest).put("version","2"))))
        val update=NexusDownloadV11Specialist.packageInventory(source,base.copy(id="patch",identity="publisher:patch",edition="2",
            members=listOf(patch),metadata=meta.toString()))
        assertEquals("publisher:patch",update.identity)
        assertTrue(JSONObject(update.metadata).getBoolean("compatibleUpdate"))
        assertEquals("patch-slot",JSONObject(update.metadata).getJSONArray("resolvedDependencies").getJSONObject(1).getString("memberId"))
        assertTrue(NexusDownloadV11Specialist.matchesOwnedBase(update,base,mapOf("base-slot" to digest)))
        assertFalse(NexusDownloadV11Specialist.matchesOwnedBase(update,base.copy(edition="2"),mapOf("base-slot" to digest)))
        assertFalse(NexusDownloadV11Specialist.matchesOwnedBase(update,base,mapOf("base-slot" to "b".repeat(64))))
        assertFalse(NexusDownloadV11Specialist.matchesOwnedBase(update,base.copy(sourceId="other"),mapOf("base-slot" to digest)))
        assertFalse(NexusDownloadV11Specialist.matchesOwnedBase(update,base,emptyMap()))
    }
    @Test fun selectedGameSequelIsTypedRecommendationNotCompatibleUpdate(){
        val url="https://publisher.invalid/game/one"
        val sequel="https://publisher.invalid/game/two"
        val relation=JSONObject().put("relation","sequel").put("sourceWorkUrl",url)
            .put("url",sequel).put("title","Fictional Title II").put("types",org.json.JSONArray(listOf("VideoGame")))
        val base=NexusDownloadV11Contract.Work("game","publisher","Games","Fictional Title",url,"android",emptyList(),true,
            JSONObject().put("workUrl",url).put("related",org.json.JSONArray(listOf(relation))).toString())
        val result=NexusDownloadV11Specialist.relatedTargets(base).single()
        assertEquals("Games",result.module)
        assertEquals(sequel,result.address)
        assertEquals("sequel",result.relation)
        assertFalse(NexusDownloadV11Specialist.gameUpdate(base.copy(id="sequel",identity=sequel)))
    }
    @Test fun crossSiteDlcRequiresGlobalIdentityExactVersionAndVerifiedBaseDependency(){
        val hash="a".repeat(64)
        val global="https://publisher.invalid/games/fictional-title"
        val source=NexusDownloadV11Contract.Source("mirror","https://mirror.invalid","Mirror","Games")
        val original=NexusDownloadV11Contract.Member("source-local-slot","https://publisher.invalid/base","base.zip",sha256=hash,
            metadata=JSONObject().put("version","1.2").toString())
        val base=NexusDownloadV11Contract.Work("base","original-publisher","Games","Fictional Title",global,"standard",
            listOf(original),true,metadata=JSONObject().put("platform","Android").put("releaseVersion","1.2").toString())
        val patch=NexusDownloadV11Contract.Member("dlc","https://mirror.invalid/dlc","dlc.zip",sha256="b".repeat(64))
        val meta=JSONObject().put("releaseRole","dlc").put("platform","android")
            .put("compatibleBase",JSONObject().put("identity",global).put("edition","standard").put("platform","Android").put("version","1.2"))
            .put("dependencies",org.json.JSONArray(listOf(JSONObject().put("baseMemberId","different-site-slot")
                .put("sha256",hash).put("version","1.2"))))
        val update=NexusDownloadV11Specialist.packageInventory(source,base.copy(id="dlc",sourceId="mirror",identity="mirror:dlc",edition="dlc",
            members=listOf(patch),metadata=meta.toString()))
        assertTrue(update.completeInventory)
        assertTrue(NexusDownloadV11Specialist.matchesOwnedBase(update,base,mapOf(original.id to hash)))
        assertFalse(NexusDownloadV11Specialist.matchesOwnedBase(update,base.copy(metadata=JSONObject(base.metadata).put("releaseVersion","1.3").toString()),mapOf(original.id to hash)))
        assertFalse(NexusDownloadV11Specialist.matchesOwnedBase(update,base.copy(identity="https://publisher.invalid/games/sequel"),mapOf(original.id to hash)))
        assertFalse(NexusDownloadV11Specialist.matchesOwnedBase(update,base,mapOf(original.id to "c".repeat(64))))
        val sequel=base.copy(id="sequel",sourceId="mirror",identity="https://publisher.invalid/games/sequel")
        assertFalse(NexusDownloadV11Specialist.matchesOwnedBase(sequel,base,mapOf(original.id to hash)))
    }
    @Test fun emptyAssetHistoryDoesNotAuthorizeCatalogueDespiteLargeWorkspace(){
        assertFalse(NexusAssetStoragePolicy.comprehensive(100,null,0,10_000_000_000L))
        assertTrue(NexusAssetStoragePolicy.comprehensive(0,null,0,0))
        assertTrue(NexusAssetStoragePolicy.comprehensive(100,150,500,1))
        assertFalse(NexusAssetStoragePolicy.comprehensive(151,150,100_000,10_000))
    }
    @Test fun exactExternalDependencyIsAnOrdinaryRequiredPackageMember(){
        val source=NexusDownloadV11Contract.Source("publisher","https://publisher.invalid","Publisher","3D Assets")
        val hash="a".repeat(64)
        val texture=JSONObject().put("identifier","cloth").put("resourceIdentity","publisher:cloth")
            .put("url","https://cdn.invalid/cloth.png").put("version","2").put("sha256",hash)
            .put("relativePath","textures/cloth.png").put("bytes",2048).put("requiredRelativePath",false)
        val member=NexusDownloadV11Contract.Member("model","https://publisher.invalid/model.zip","model.zip")
        val data=JSONObject().put("workUrl","https://publisher.invalid/model").put("dependencies",org.json.JSONArray(listOf(texture)))
        val base=NexusDownloadV11Contract.Work("work","publisher","3D Assets","Model","model","edition",listOf(member),true,data.toString())
        fun normalize(dep:JSONObject)=NexusDownloadV11Specialist.packageInventory(source,
            base.copy(metadata=JSONObject(data.toString()).put("dependencies",org.json.JSONArray(listOf(dep))).toString()))
        val actual=normalize(texture)
        assertTrue(actual.completeInventory)
        val dependency=actual.members.last()
        assertEquals("exact-package-dependency",dependency.method)
        assertEquals("textures/cloth.png",dependency.relativePath)
        assertEquals("https://cdn.invalid/cloth.png",dependency.url)
        assertEquals(hash,dependency.sha256)
        assertEquals(2048L,dependency.bytes)
        assertEquals(dependency.id,normalize(texture).members.last().id)
        assertNotNull(NexusDownloadV11SharedResource.proof(actual,dependency))
        val malformed=normalize(JSONObject(texture.toString()).put("compatibility","unknown schema"))
        assertTrue(malformed.completeInventory) // ordinary exact acquisition still works
        assertEquals("unknown schema",JSONObject(malformed.members.last().metadata).getString("compatibility"))
        assertNull(NexusDownloadV11SharedResource.proof(malformed,malformed.members.last()))
        val required=normalize(JSONObject(texture.toString()).put("requiredRelativePath",true))
        assertNull(NexusDownloadV11SharedResource.proof(required,required.members.last()))
        assertFalse(normalize(JSONObject(texture.toString()).put("url","http://cdn.invalid/cloth.png")).completeInventory)
        assertFalse(normalize(JSONObject(texture.toString()).put("relativePath","../cloth.png")).completeInventory)
        assertFalse(normalize(JSONObject(texture.toString()).put("url","https://cdn.invalid/cloth.png?token=secret")).completeInventory)
        assertFalse(normalize(JSONObject(texture.toString()).put("version","")).completeInventory)
        assertFalse(normalize(JSONObject(texture.toString()).put("sha256","")).completeInventory)
    }
    @Test fun crossPublisherVolumeNeedsExactEditionAndTranslationWitnesses(){
        val parent=JSONObject().put("language","en").put("bookEdition","edition-12").put("translationEdition","translation-3")
        val declared=JSONObject(parent.toString()).put("identifier","volume-4").put("position","4.0")
        val actual=JSONObject(parent.toString()).put("publisherIdentity","volume-4").put("volumeNumber","4")
        assertTrue(NexusDownloadV11Specialist.crossSourceVolumeMatches(parent,declared,actual))
        assertFalse(NexusDownloadV11Specialist.crossSourceVolumeMatches(parent,declared,JSONObject(actual.toString()).put("translationEdition","other")))
        assertFalse(NexusDownloadV11Specialist.crossSourceVolumeMatches(parent,declared,JSONObject(actual.toString()).put("volumeNumber","5")))
        assertFalse(NexusDownloadV11Specialist.crossSourceVolumeMatches(parent,declared,JSONObject(actual.toString()).put("publisherIdentity","")))
        assertFalse(NexusDownloadV11Specialist.crossSourceVolumeMatches(JSONObject(parent.toString()).put("translationEdition",""),declared,actual))
    }
    @Test fun incrementalIllustratedBookStreamsVerifiedPriorLeafWithoutExtractingSourceFile(){
        val png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jf5sAAAAASUVORK5CYII=")
        fun member(id:String,chapter:Int)=NexusDownloadV11Contract.Member(id,"https://publisher.invalid/"+id,
            "$id.png","image/png",bytes=png.size.toLong(),
            metadata=JSONObject().put("chapterOrdinal",chapter).put("pageOrdinal",1).toString())
        val first=member("old",1);val second=member("new",2)
        val work=NexusDownloadV11Contract.Work("w","s","Books","Fixture","identity","edition",listOf(first,second),true,
            JSONObject().put("bookFormat","illustrated").toString())
        val dir=folder.newFolder()
        val oldInput=File(dir,"first.png").apply{writeBytes(png)}
        val original=NexusDownloadV11Specialist.assembleBook(work.copy(members=listOf(first)),mapOf(first.id to oldInput),dir){false}.single()
        val prior=File(dir,"prior.zip");assertTrue(original.file.renameTo(prior));assertTrue(oldInput.delete())
        val meta=JSONObject(original.metadata).getJSONObject("archiveMembers").getJSONObject(first.id)
        val retained=checkNotNull(NexusDownloadV11Specialist.retainedPage(work,first,prior,meta))
        val newInput=File(dir,"second.png").apply{writeBytes(png)}
        val combined=NexusDownloadV11Specialist.assembleBook(work,mapOf(second.id to newInput),dir,{false},mapOf(first.id to retained)).single()
        assertTrue(!oldInput.exists())
        ZipFile(combined.file).use{archive->
            assertEquals(listOf("000001/000001.png","000002/000001.png"),archive.entries().toList().map{it.name})
            assertArrayEquals(png,archive.getInputStream(archive.getEntry("000001/000001.png")).readBytes())
            assertEquals(java.util.zip.ZipEntry.STORED,archive.getEntry("000001/000001.png").method)
        }
        val invalid=retained.copy(sha256="b".repeat(64))
        assertThrows(IllegalArgumentException::class.java){
            NexusDownloadV11Specialist.assembleBook(work,mapOf(second.id to newInput),dir,{false},mapOf(first.id to invalid))
        }
    }
    @Test fun independentlyDiscoveredRelatedBookNeedsActualTypedReverseLink(){
        val originUrl="https://publisher.invalid/original"
        val targetUrl="https://another.invalid/sequel"
        val origin=NexusDownloadV11Contract.Work("origin","s","Books","Original","original-id","edition",
            emptyList(),true,JSONObject().put("workUrl",originUrl).toString())
        val actual=JSONObject().put("workUrl",targetUrl)
            .put("selectedBookIdentity",JSONObject().put("schema","nexus.selected-book-identity/1").put("workUrl",targetUrl))
            .put("related",org.json.JSONArray().put(JSONObject().put("relation","prequel").put("sourceWorkUrl",targetUrl)
                .put("url",originUrl).put("types",org.json.JSONArray().put("Book"))))
        val candidate=origin.copy(id="sequel",identity="sequel-id",title="Sequel",metadata=actual.toString())
        val relation=checkNotNull(NexusDownloadV11Specialist.reverseBookTarget(origin,candidate))
        assertEquals("sequel",relation.relation);assertEquals(targetUrl,relation.address)
        assertTrue(relation.evidence.has("independentReverse"))
        assertNull(NexusDownloadV11Specialist.reverseBookTarget(origin,candidate.copy(metadata=JSONObject(actual.toString()).apply{
            getJSONArray("related").getJSONObject(0).put("url","https://publisher.invalid/namesake")
        }.toString())))
        assertNull(NexusDownloadV11Specialist.reverseBookTarget(origin,candidate.copy(metadata=JSONObject(actual.toString()).apply{
            getJSONArray("related").getJSONObject(0).put("relation","citation")
        }.toString())))
    }
    @Test fun audioRecordingsAreIndependentEvenWhenReleaseContainsAudiobook(){
        val source=NexusDownloadV11Contract.Source("s","https://fixture.invalid","Fixture","Audio")
        fun track(id:String,kind:String)=NexusDownloadV11Contract.Member(id,"https://fixture.invalid/$id.mp3","$id.mp3","audio/mpeg",
            metadata=JSONObject().put("audioKind",kind).toString())
        val work=NexusDownloadV11Contract.Work("w","s","Audio","Release","identity","edition",
            listOf(track("spoken","Audio-Book"),track("song","music")),true,explicit=true)
        val ordinary=NexusDownloadV11Specialist.recordings(source,work).single()
        assertEquals(listOf("https://fixture.invalid/song.mp3"),ordinary.members.map{it.url})
        assertFalse(ordinary.explicit) // selecting the parent must not select a whole album
        assertEquals(false,JSONObject(ordinary.metadata).getBoolean("albumCompletionRequired"))
        assertTrue(NexusDownloadV11Specialist.recordings(source,work.copy(metadata=JSONObject().put("audioKind","AudioBook").toString())).isEmpty())
    }
    @Test fun exactIndividualRecordingCanProceedBeforeAlbumCatalogueCompletes(){
        val source=NexusDownloadV11Contract.Source("s","https://fixture.invalid","Fixture","Audio")
        val verified=NexusDownloadV11Contract.Member("single","https://fixture.invalid/work.mp3","work.mp3","audio/mpeg",
            bytes=100L,metadata=JSONObject().put("recordingId","recording-1").put("recordingIdentityEvidence","publisher-declared")
                .put("audioCreditScope","recording").put("audioKind","music").toString())
        val unresolved=verified.copy(id="other",url="https://fixture.invalid/unknown.mp3",metadata="{}")
        val work=NexusDownloadV11Contract.Work("w","s","Audio","Release","identity","edition",listOf(verified,unresolved),false)
        val results=NexusDownloadV11Specialist.recordings(source,work)
        assertTrue(results.single{it.identity=="recording-1"}.completeInventory)
        assertFalse(results.single{it.identity!="recording-1"}.completeInventory)
    }
}
