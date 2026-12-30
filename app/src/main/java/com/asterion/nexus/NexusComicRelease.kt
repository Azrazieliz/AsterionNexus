package com.asterion.nexus

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Rebuild a new image-only container from accepted, locally rendered PNGs.
 * The editable review archive is never itself a release or an upload source. */
internal object NexusComicRelease {
    const val KIND="nexus-comic-release"
    const val MIME="application/vnd.comicbook+zip"
    private val digest=Regex("[0-9a-f]{64}")
    internal const val APPROVED="""SELECT t.source_sha,t.source_location,t.draft_location,t.revision,
               j.language,j.mime,j.total,c.id,c.proof,c.letters
        FROM translation_locations t JOIN jobs j ON j.sha=t.source_sha AND j.output=t.draft
            AND j.model=t.revision AND j.source_location=t.source_location
        JOIN comic_acceptance c ON c.source_sha=t.source_sha AND c.draft_sha=t.draft
            AND c.revision=t.revision AND c.source_location=t.source_location
            AND c.draft_location=t.draft_location
        WHERE t.draft=? AND j.language IN ('ja','ko','zh') AND j.run_token IS NULL
            AND c.page=-1 AND c.kind='accepted' AND c.letters>0
            AND c.id=(SELECT MAX(id) FROM comic_acceptance WHERE draft_sha=t.draft)
            AND (${NexusTranslationQueue.REVIEW_DECISION})='lettering' LIMIT 2"""

    private data class Approved(val draft:String,val draftLocation:Long,val sourceLocation:Long,
            val book:NexusComicArchiveReport.Summary,val mime:String,val language:String,
            val event:Long,val sequence:String) {
        // A withdrawal followed by acceptance of identical pixels is a
        // different publication decision. Old queue rows cannot inherit it.
        val identity="comic-release-v1:"+NexusOriginalStore.sourceKey(listOf(
            draft,draftLocation,book.source,sourceLocation,book.revision,language,
            book.count,book.replaced,event,sequence).joinToString("\u0000"))
    }

    private fun current(app:Context,registry:NexusRegistry,sha:String):Approved {
        val a=NexusTranslationQueue.DB(app).use{h->
            val db=h.readableDatabase
            db.rawQuery(APPROVED,arrayOf(sha)).use{r->
                check(r.moveToFirst()){"Review and accept the current lettering first."}
                val book=NexusComicArchiveReport.Summary(r.getString(0),r.getString(3),r.getInt(6),r.getInt(9),0)
                val value=Approved(sha,r.getLong(2),r.getLong(1),book,r.getString(5),r.getString(4),
                    r.getLong(7),r.getString(8))
                check(!r.moveToNext() && value.event>0 && digest.matches(value.sequence))
                val order=NexusComicDialogueHistory.epoch(db,book.source,value.language)
                check(if(order>0)book.revision.endsWith(":owner-order-v1:$order")
                    else !book.revision.contains(":owner-order-v1:"))
                value
            }
        }
        val source=checkNotNull(registry.findLocation(a.sourceLocation,a.book.source))
        check(source.mime==a.mime && NexusComicEdition.supports(source.mime) && source.sha256!=sha)
        val policy=NexusLoreStore(app).snapshot(source.sha256).policy
        check(a.book.revision.contains(":lore-v1:$policy:comic-page-dialogue-v7:review:")){
            "The glossary changed. Review the current edition."
        }
        val draft=checkNotNull(registry.findSourceIdentity("nexus-translation","device",
            a.book.source+":"+a.book.revision+":draft-v2"))
        check(draft.sha256==sha && draft.locationId==a.draftLocation && draft.mime==MIME &&
            registry.translationSourceMatches(sha,source.sha256,a.book.revision))
        return a
    }

    /** Metadata only. The sender separately verifies the retained local
     * bytes. Follow the exact release edge, not any other matching SHA. */
    fun requireCurrent(app:Context,registry:NexusRegistry,item:NexusRegistry.Item):NexusRegistry.Item {
        check(item.sourceKind==KIND && item.accountKey=="device" && item.length>0)
        // The independent technical release is a separate authority with
        // exact source and current correction fences; it never creates a
        // personal signature or review decision.
        NexusTranslationReadingReadiness.readyComic(app,item)?.let{return it}
        check((item.mime==MIME && item.displayName.endsWith(".cbz"))||
            (item.mime=="application/zip"&&item.displayName.endsWith(".zip")))
        val sha=registry.retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("""SELECT c.source_sha FROM locations l
                JOIN content_relations c ON c.output_sha=l.sha256 AND c.operation=l.origin_key
                WHERE l.id=? AND l.sha256=? AND l.source_kind='nexus-comic-release'
                  AND l.account_key='device' AND c.kind='translated_from' AND c.source_sha<>l.sha256
                  AND NOT EXISTS(SELECT 1 FROM locations r WHERE r.origin_key=l.origin_key
                        AND r.source_kind=l.source_kind AND r.id<>l.id) LIMIT 2""",
                arrayOf(item.locationId.toString(),item.sha256)).use{
                check(it.moveToFirst())
                val value=it.getString(0)
                check(!it.moveToNext())
                value
            }
        }
        val a=current(app,registry,sha)
        check(registry.findSourceIdentity(KIND,"device",a.identity)?.locationId==item.locationId &&
            registry.translationSourceMatches(item.sha256,sha,a.identity)){
            "This copy belongs to an earlier review. Prepare the accepted edition again."
        }
        return checkNotNull(registry.findLocation(a.draftLocation,sha))
    }

    private fun active(stop:()->Boolean) {
        if(stop() || Thread.currentThread().isInterrupted)throw InterruptedIOException("CBZ preparation stopped")
    }

    internal data class Seal(val bytes:Long,val sha:String)
    private class Counted(private val target:OutputStream?):OutputStream(){
        var bytes=0L
        override fun write(b:Int){target?.write(b);bytes++}
        override fun write(b:ByteArray,off:Int,len:Int){target?.write(b,off,len);bytes=Math.addExact(bytes,len.toLong())}
        override fun flush(){target?.flush()}
        override fun close(){target?.close()}
    }
    private fun name(page:Int,count:Int)=(page+1).toString().padStart(maxOf(5,count.toString().length),'0')+".png"

    /** A null output is a deterministic replay to a digest sink, only to
     * recover after death between atomic adoption and Registry commit. */
    internal fun project(raw:ZipFile,expected:NexusComicArchiveReport.Summary,sequence:String,
                         output:OutputStream?,stop:()->Boolean):Seal {
        check(expected.replaced>0 && expected.unresolved==0 && expected.count>0 &&
            raw.size().toLong()==expected.count*2L+1)
        val chain=NexusComicAcceptance.Sequence()
        val measured=Counted(output)
        val hash=MessageDigest.getInstance("SHA-256")
        ZipOutputStream(BufferedOutputStream(DigestOutputStream(measured,hash),65536)).use{zip->
            val report=NexusComicArchiveReport.read(raw,stop){row->
                active(stop)
                check(row.number<expected.count)
                val original=checkNotNull(raw.getEntry(String.format(Locale.ROOT,"%05d.png",row.number+1)))
                check(!original.isDirectory && original.method==ZipEntry.STORED &&
                    original.size in 1L..NexusComicResources.PAGE_BYTES && original.size==original.compressedSize)
                // New name, fixed time, no comments, extras, source names,
                // review index, per-page reports, or original dialogue.
                zip.putNextEntry(NexusDraftHandoff.entry(name(row.number,expected.count)).apply{
                    method=ZipEntry.STORED;size=original.size;compressedSize=original.size;crc=original.crc
                })
                raw.getInputStream(original).use{
                    NexusTranslationCheckpoint.verifyAndCopy(row.number,it,zip,original.size,row.image,stop)
                }
                zip.closeEntry()
                chain.add(row.number,row.receipt)
            }
            check(report==expected && chain.finish()==sequence){"Accepted lettering evidence changed."}
        }
        active(stop)
        return Seal(measured.bytes,hash.digest().joinToString(""){"%02x".format(it.toInt() and 255)})
    }

    internal fun readback(raw:ZipFile,clean:ZipFile,expected:NexusComicArchiveReport.Summary,stop:()->Boolean){
        check(clean.size()==expected.count && clean.comment.isNullOrEmpty())
        val entries=clean.entries()
        val report=NexusComicArchiveReport.read(raw,stop){row->
            val page=entries.nextElement()
            check(page.name==name(row.number,expected.count) && page.method==ZipEntry.STORED &&
                page.comment.isNullOrEmpty() && page.size in 1L..NexusComicResources.PAGE_BYTES)
            check(clean.getInputStream(page).use{NexusTranslationCheckpoint.sha(it,stop)}==row.image)
        }
        check(report==expected && !entries.hasMoreElements()){"Image-only CBZ readback failed."}
    }

    fun prepare(app:Context,s:NexusComicAcceptance.Scope,state:NexusComicAcceptance.Status,
                stop:()->Boolean):NexusRegistry.Item{
        active(stop)
        check(state.accepted && state.current && state.volumeBlock==null &&
            NexusComicAcceptance.inspect(app,s)==state){"Review changed. Open the latest lettering."}
        val registry=NexusRegistry(app)
        // The owner may personally accept a previously independently
        // certified clean release. Keep the same edition rather than
        // generate a second identical archive and Library location.
        NexusTranslationReadingReadiness.existingComic(app,s.draft)?.let{return it}
        val a=current(app,registry,s.draft)
        check(a.book==s.book && a.sourceLocation==s.originalLocation && a.draftLocation==s.draftLocation &&
            a.sequence==s.sequence && a.event==state.decisionEpoch && a.language==s.language)
        val draft=checkNotNull(registry.findLocation(a.draftLocation,s.draft))
        val area=File(app.noBackupFilesDir.canonicalFile,"nexus-comic-releases")
        val work=File(area,NexusOriginalStore.sourceKey(a.identity))
        check(work.canonicalFile==work.absoluteFile && (work.mkdirs()||work.isDirectory))
        // Preserve the exact encoding/name of a historical release during
        // repair; every newly issued reading edition is an ordinary ZIP.
        val known=registry.findSourceIdentity(KIND,"device",a.identity)
        val extension=if(known?.mime==MIME)".cbz" else ".zip"
        val output=File(work,"edition"+extension)
        val marker=File(work,"checked")
        val lock=File(work,"release.lock")
        check(listOf(output,marker,lock).all{it.canonicalFile==it.absoluteFile})
        return RandomAccessFile(lock,"rw").channel.use{channel->
            checkNotNull(channel.tryLock()){"This edition is already being prepared."}.use{
                val existing=registry.findSourceIdentity(KIND,"device",a.identity)
                if(existing!=null && (registry.localPresent(existing)||registry.recordedEvictionReadSurvivor(existing)!=null)){
                    requireCurrent(app,registry,existing)
                    if(registry.localPresent(existing))
                        check(NexusOriginalStore.matches(registry.original(existing),existing.length,existing.sha256){active(stop)})
                    // A certified cloud-only clean edition remains the exact
                    // same result. Never recreate its released local archive.
                    return existing
                }
                val raw=runCatching{registry.original(draft)}.getOrNull()
                    ?:error("Restore the selected review draft on this phone first.")
                NexusComicResources.directory(app,s.book.count)
                check(NexusOriginalStore.matches(raw,draft.length,draft.sha256){active(stop)}){
                    "The review archive changed. Restore it from the Library."
                }
                val recovering=marker.isFile && !output.exists()
                if(!recovering && marker.exists())check(marker.delete())
                try {
                    val seal=ZipFile(raw).use{zip->
                        if(recovering)project(zip,s.book,s.sequence,null,stop)
                        else {
                            val proof=FileOutputStream(output).use{out->
                                project(zip,s.book,s.sequence,NexusDraftHandoff.limited(out,work,stop),stop)
                            }
                            check(output.length()==proof.bytes)
                            ZipFile(output).use{clean->readback(zip,clean,s.book,stop)}
                            proof
                        }
                    }
                    active(stop)
                    check(seal.sha!=draft.sha256 && seal.sha!=s.source && current(app,registry,s.draft)==a)
                    val stem=draft.displayName.substringBeforeLast('.').removeSuffix(" — English lettering review draft")
                        .replace('/','_').replace('\\','_').take(220).trim().ifEmpty{"Book"}
                    if(!recovering)check(marker.createNewFile())
                    val released=registry.adoptComicRelease(draft,a.identity,stem+" — English"+extension,seal.bytes,seal.sha){stop()}
                    check(released.sha256==seal.sha && released.length==seal.bytes)
                    requireCurrent(app,registry,released)
                    marker.delete()
                    active(stop)
                    released
                }finally{
                    // This is private, reproducible scratch only. A moved
                    // archive, the review draft and earlier copies survive.
                    if(output.exists() && output.delete())marker.delete()
                }
            }
        }
    }
}
