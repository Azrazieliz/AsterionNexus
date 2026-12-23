package com.asterion.videoflow

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** Native HTTP lane for *direct* media files. yt-dlp still resolves webpage
 * players and manifests; this lane only streams real original response bytes.
 * No external shell, browser wrapper, guessed progress, or secret cross-host
 * cookie forwarding. Distinct VideoDb leases allow two independent processes
 * to run this lane concurrently.
 */
internal object NativeMediaDownloader {
    private val supported=Regex("""(?i)\.(?:mp4|m4v|mkv|webm|mov|ts)/?$""")
    internal const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 17; Mobile) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
    fun isDirectMediaUrl(url:String):Boolean {
        val uri=runCatching{URI(url)}.getOrNull()?:return false
        return uri.scheme in setOf("https","http") && uri.host!=null &&
            uri.userInfo==null && supported.containsMatchIn(uri.path.orEmpty())
    }

    // Generic binary headers are legal for an already identified original.
    // The verified-MP4 path must still check its MP4 header below; a generic
    // MIME alone never promotes a page, manifest or arbitrary signed link.
    internal fun acceptsMime(header:String?,verifiedMp4:Boolean):Boolean {
        val mime=header.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        val binary=mime in setOf("application/octet-stream","binary/octet-stream","application/mp4")
        return if(verifiedMp4)binary || mime=="video/mp4" || mime=="video/x-m4v"
            else binary || mime=="application/x-matroska" || mime.startsWith("video/")
    }

    /** Direct, concrete video files are ordinary HTTP transfers regardless
     * of the source category. Hentai watch pages still use their own extractor.
     */
    fun isNativeEligible(sourceUrl:String,mediaUrl:String,verifiedMp4:Boolean=false):Boolean =
        !SiteSpecificOriginalSources.isHosterPage(mediaUrl) &&
        (if(verifiedMp4)
            FreePornVideosOriginalSource.firstPartyFormat(sourceUrl,mediaUrl) ||
                BubblecumSelectedOriginalSource.verifiedMedia(sourceUrl,mediaUrl) ||
                PimpBunnySelectedOriginalSource.verifiedMedia(sourceUrl,mediaUrl) ||
                NotFansSelectedOriginalSource.verifiedDownload(sourceUrl,mediaUrl) ||
                Rule34VideoOriginalSource.firstPartyDownload(sourceUrl,mediaUrl) ||
                ThreeDHentaiSignedOriginal.firstPartyFormat(sourceUrl,mediaUrl) ||
                StreamtapeSelectedOriginal.isSelectedArticleMedia(
                    sourceUrl,mediaUrl) ||
                (FullPornerOriginalSource.selectedPage(sourceUrl) &&
                    FullPornerOriginalSource.verifiedMediaHost(mediaUrl))
         else isDirectMediaUrl(mediaUrl)) && runCatching{
            val uri=URI(sourceUrl)
            uri.scheme in setOf("http","https") && uri.host!=null
        }.getOrDefault(false)

    /** RFC 9110 partial response must cover the entire remaining resource.
     * A publisher can respond 206 to a request without Range, or supply a
     * partial preview. Neither response is a complete saved original.
     */
    internal data class FullRange(val start:Long,val end:Long,val total:Long)
    internal fun completeRange(value:String,offset:Long):FullRange? {
        val match=Regex("""bytes\s+([0-9]+)-([0-9]+)/([0-9]+)""",
            RegexOption.IGNORE_CASE).matchEntire(value.trim())?:return null
        val start=match.groupValues[1].toLongOrNull()?:return null
        val end=match.groupValues[2].toLongOrNull()?:return null
        val total=match.groupValues[3].toLongOrNull()?:return null
        if(offset<0L || total<=0L || start!=offset || end<start ||
            end!=total-1L)return null
        return FullRange(start,end,total)
    }

    /** Accept a contiguous response chunk, including a server-limited 206.
     * Publication still requires every byte through total-1. */
    internal fun contiguousRange(value:String,offset:Long):FullRange? {
        val match=Regex("""bytes\s+([0-9]+)-([0-9]+)/([0-9]+)""",
            RegexOption.IGNORE_CASE).matchEntire(value.trim())?:return null
        val start=match.groupValues[1].toLongOrNull()?:return null
        val end=match.groupValues[2].toLongOrNull()?:return null
        val total=match.groupValues[3].toLongOrNull()?:return null
        if(offset<0L || total<=0L || start!=offset || end<start ||
            end>=total)return null
        return FullRange(start,end,total)
    }

    private class ChangedOverlap:IOException("Media resume source changed; discarded mismatched partial")

    /** A verified prefix is already on disk. Check only the additional
     * bytes, leaving the phone reserve intact even on a chunked stream. */
    internal fun requireDirectSpace(usable:Long,remaining:Long,reclaimable:Long=0L){
        if(usable<=0L||remaining<0L||reclaimable<0L)
            throw IOException("Insufficient temporary original storage")
        val projected=usable+minOf(reclaimable,Long.MAX_VALUE-usable)
        if(remaining>com.asterion.nexus.NexusPhoneBudget.spendableFrom(projected))
            throw IOException("Insufficient temporary original storage")
    }

    // A server can ignore Range, send a 200 and then stall, close the
    // socket or supply a challenge page as video. Read from that very
    // response before replacing any verified prefix. Small declared bodies
    // must reach their exact end. This is not a video or completion proof.
    private const val START_WINDOW=131_072
    private fun replacementStart(input:java.io.InputStream,expected:Long?,active:()->Unit):Long{
        val limit=if(expected!=null&&expected<=START_WINDOW)expected.toInt()+1 else START_WINDOW
        val bytes=ByteArray(limit)
        input.mark(limit+1)
        var used=0
        while(used<limit){
            active()
            val count=input.read(bytes,used,limit-used)
            if(count<0)break
            if(count==0)throw IOException("Replacement video did not advance")
            used+=count
        }
        active()
        if(used<12||expected!=null&&used.toLong()!=minOf(expected,START_WINDOW.toLong()))
            throw IOException("Incomplete replacement video response")
        val prefix=String(bytes,0,minOf(used,128),Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        if(prefix.startsWith("<!doctype",true)||prefix.startsWith("<html",true)||prefix.startsWith("<?xml",true)||
            prefix.startsWith("{\"")||prefix.startsWith("[{")||prefix.startsWith("#EXTM3U",true))
            throw IOException("Replacement returned a page or playlist instead of video")
        input.reset()
        return used.toLong()
    }

    /** java.net.URI.resolve("?ticket=...") can drop the final path
     * segment. A signed redirect must update only the raw query and leave
     * the publisher-selected path and its percent escapes byte-for-byte. */
    private fun redirected(current:String,location:String):String{
        val link=location.trim().substringBefore('#')
        if(link.isEmpty())throw IOException("Media redirect has no target")
        return if(link.startsWith('?'))current.substringBefore('#').substringBefore('?')+link
            else URI(current).resolve(link).toString()
    }

    fun download(address:String,referer:String?,directory:File,
                 cookieHeader:String?=null,filenameStem:String="video",
                 proxy:java.net.Proxy?=null,progress:(Int)->Unit={},
                 cancelled:()->Boolean={false},verifiedMp4:Boolean=false,
                 connection:((String)->HttpURLConnection)?=null,
                 durableDirect:Boolean=false,
                 watch:DirectRequestWatch?=null,
                 measured:((received:Long,expected:Long?)->Unit)?=null):File {
        require(if(verifiedMp4)address.startsWith("https://") &&
            runCatching{val uri=URI(address)
                uri.userInfo==null && uri.port==-1 &&
                (uri.host.orEmpty().lowercase().removePrefix("www.")==
                    "freepornvideos.xxx" ||
                    BubblecumSelectedOriginalSource.isPublisherFormat(address) ||
                    PimpBunnySelectedOriginalSource.isPublisherFormat(address) ||
                    NotFansSelectedOriginalSource.isPublisherFormat(address) ||
                    Rule34VideoOriginalSource.isPublisherMediaUrl(address) ||
                    ThreeDHentaiSignedOriginal.isSignedMediaUrl(address) ||
                    StreamtapeSelectedOriginal.isSignedDirect(address) ||
                    FullPornerOriginalSource.verifiedMediaHost(address))
            }.getOrDefault(false)
            else isDirectMediaUrl(address) &&
                !SiteSpecificOriginalSources.isHosterPage(address)){
            "Not a verified first-party direct original media URL"
        }
        require(directory.isDirectory && directory.canWrite()){
            "Native transfer staging directory is unavailable"
        }
        // Confirmed 17 Nov on an exact selected 93,610,328-byte original:
        // one long connection stalled; 8 lanes caused HTTP 503; exactly two
        // verified 4MiB Range lanes completed in 227.6 seconds. This
        // provider-only path keeps SHA/overlap ledger receipts on restart.
        if(verifiedMp4 && FullPornerOriginalSource.verifiedMediaHost(address))
            return FullPornerParallelOriginal.download(address,referer,directory,
                filenameStem,proxy,progress,cancelled,connection)
        val ext=if(verifiedMp4)"mp4" else
            URI(address).path.trimEnd('/').substringAfterLast('.')
                .lowercase(Locale.ROOT)
        val stem=filenameStem.replace(
            Regex("""[\\/:*?"<>|\p{Cntrl}]"""),"_")
            .trim().take(140).ifBlank{"video"}
        val destination=File(directory,"$stem.$ext")
        val partial=File(directory,"native_original.$ext.part")
        val validator=File(directory,"native_original.$ext.etag")
        val origin=File(directory,"native_original.$ext.origin")
        val originHash=MessageDigest.getInstance("SHA-256")
            .digest(address.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val receipt=File(directory,"$stem.$ext.receipt")
        fun requireLiveRequest(){
            if((durableDirect||watch!=null)&&(cancelled()||Thread.currentThread().isInterrupted))
                throw java.util.concurrent.CancellationException("Direct request stopped")
        }
        fun finishDurable():File{
            requireLiveRequest()
            NativeMediaReceipt.write(partial,receipt,cancelled)
            requireLiveRequest()
            java.nio.file.Files.move(partial.toPath(),destination.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            measured?.invoke(destination.length(),destination.length())
            validator.delete()
            return destination
        }
        requireLiveRequest()
        // A prior APK could leave a nonempty but truncated/corrupt staged
        // destination. Existence alone is NEVER a completion proof.
        // A SHA/length receipt proves the staged file's integrity, not
        // which candidate supplied it. Bind final-file reuse to the exact
        // selected source URL as well, or another scene may be returned.
        val matchesExistingSource=if(durableDirect)
            NativeMediaReceipt.matchesRetainedSource(origin,originHash)
        else runCatching{origin.isFile&&origin.readText().trim()==originHash}.getOrDefault(false)
        if(matchesExistingSource&&
            (if(durableDirect)NativeMediaReceipt.matchesRetained(destination,receipt,cancelled)
            else NativeMediaReceipt.matches(destination,receipt,cancelled))){
            measured?.invoke(destination.length(),destination.length())
            return destination
        }
        if(durableDirect&&matchesExistingSource&&NativeMediaReceipt.promote(partial,destination,receipt,cancelled)){
            measured?.invoke(destination.length(),destination.length())
            return destination
        }
        // Never write a new origin while an earlier candidate still has a
        // valid receipt in this same directory. An interrupted replacement
        // could otherwise make candidate A's bytes look like candidate B.
        requireLiveRequest()
        java.nio.file.Files.deleteIfExists(receipt.toPath())
        // Native candidates of one video can share this staging directory.
        // Never resume another candidate's bytes (nor a pre-upgrade partial
        // without an origin binding) merely because the extension matches.
        val matchesOrigin=if(durableDirect)matchesExistingSource else runCatching {
            origin.isFile && origin.readText().trim()==originHash
        }.getOrDefault(false)
        if(partial.isFile && partial.length()>0L && !matchesOrigin){
            partial.delete()
            validator.delete()
            origin.delete()
        }
        val journal=if(durableDirect)DirectRangeJournal(partial,originHash) else null
        journal?.recover(cancelled)
        // If the previous response finished but the process died while
        // hashing the original, finish its same proven bytes locally.
        if(matchesOrigin&&journal?.completed==true)return finishDurable()
        var current=address
        var restarted=false
        // A rejected range requires one byte-zero retry, not deletion. The
        // last digest-checked prefix remains recoverable if that retry itself
        // is interrupted, denied, empty, or a publisher challenge response.
        var forceFresh=false
        var redirects=0
        var continuationTotal:Long?=null
        while(true){
            if(cancelled())throw java.util.concurrent.CancellationException(
                "Native transfer paused")
            val uri=URI(current)
            require(uri.scheme in setOf("https","http") &&
                uri.host!=null && uri.userInfo==null){
                "Native media redirect is not HTTP(S)"
            }
            val originalHost=URI(address).host
            val sameHost=originalHost.equals(uri.host,ignoreCase=true)
            if(durableDirect && uri.scheme!="https")throw IOException("Insecure media redirect")
            val revision=journal?.revision
            // Do not disclose a CDN's validator to the front door or another
            // redirect destination, even when both use the same hostname.
            val sameTarget=revision==null || revision.target==DirectRangeJournal.digest(current)
            val offset=if(sameTarget&&!forceFresh)partial.length().coerceAtLeast(0L) else 0L
            // Many publisher CDNs omit ETag. Compare the tail of the saved
            // file with an overlapping ranged response before appending.
            // This safely resumes a timed-out response without guessing media
            // identity, and never uses stale bytes from another URL.
            val ifRange=if(durableDirect)revision?.tag.orEmpty() else runCatching {
                if(validator.isFile)validator.readText().trim() else ""
            }.getOrDefault("")
            // Even an ETag cannot prove that a buggy CDN honored If-Range.
            // Compare the final 64 saved bytes for EVERY resume, including
            // ETag responses, so a changed source never becomes a mixed MP4.
            val overlap=if(offset>0L) minOf(offset,64L).toInt() else 0
            val requestStart=offset-overlap
            val conn=connection?.invoke(current)?:((if(proxy==null)URL(current).openConnection()
                else URL(current).openConnection(proxy)) as HttpURLConnection)
            conn.instanceFollowRedirects=false
            conn.connectTimeout=15_000
            conn.readTimeout=30_000
            conn.setRequestProperty("Accept","video/*,application/octet-stream;q=0.9")
            conn.setRequestProperty("Accept-Encoding","identity")
            conn.setRequestProperty("User-Agent",USER_AGENT)
            if(!referer.isNullOrBlank() && URI(referer).scheme in setOf("http","https"))
                conn.setRequestProperty("Referer",referer)
            if(sameHost && !cookieHeader.isNullOrBlank())
                conn.setRequestProperty("Cookie",cookieHeader)
            if(offset>0L){
                conn.setRequestProperty("Range","bytes=$requestStart-")
                if(ifRange.isNotBlank())conn.setRequestProperty("If-Range",ifRange)
            }
            var request:java.io.Closeable?=null
            try{
                request=watch?.invoke{conn.disconnect()}
                requireLiveRequest()
                val status=conn.responseCode
                requireLiveRequest()
                if(status in 300..399){
                    if(redirects++>=5)throw IOException("Too many media redirects")
                    val location=conn.getHeaderField("Location")
                        ?:throw IOException("Media redirect has no Location")
                    current=redirected(current,location)
                    continue
                }
                if(status==401 || status==403)
                    throw IOException("Native media HTTP $status; provider account access required")
                if(status==429)throw IOException(
                    "Native media HTTP 429; retry after "+
                        (conn.getHeaderField("Retry-After")?:"server cooldown"))
                if((status==412||status==416) && journal!=null && offset>0 && !restarted){
                    forceFresh=true
                    continuationTotal=null
                    restarted=true
                    continue
                }
                if(status !in setOf(200,206))
                    throw IOException("Native media HTTP $status")
                if(!acceptsMime(conn.contentType,verifiedMp4)){
                    if(verifiedMp4)throw IOException("Verified original did not serve media bytes")
                    throw IOException("Media URL returned another response instead of a video file")
                }
                val contentRange=conn.getHeaderField("Content-Range").orEmpty()
                // Some CDNs cap a 206 response to one contiguous chunk.
                // Demand the next exact offset until the TOTAL is received.
                // A preview, repeated chunk or a 200 ignoring Range is not complete.
                val fullRange=if(status==206)
                    contiguousRange(contentRange,requestStart)
                        ?:throw IOException(
                            "Media provider returned an incomplete or mismatched byte range")
                    else null
                val etag=conn.getHeaderField("ETag")?.trim().orEmpty()
                if(journal!=null){
                    val encoding=conn.contentEncoding.orEmpty()
                    if(encoding.isNotBlank() && !encoding.equals("identity",true))
                        throw IOException("Encoded response cannot be checked against original ranges")
                    if(status==200 && contentRange.isNotBlank())
                        throw IOException("Full response declared a partial media range")
                    if(fullRange!=null){
                        val extent=fullRange.end-fullRange.start+1L
                        if(conn.contentLengthLong>=0 && conn.contentLengthLong!=extent)
                            throw IOException("Inconsistent original range length")
                        if(offset>0 && revision?.admits(current,etag,fullRange.total)!=true){
                            requireLiveRequest()
                            if(restarted)throw IOException("Media revision changed while resuming")
                            forceFresh=true
                            restarted=true
                            continuationTotal=null
                            continue
                        }
                        if(fullRange.end<fullRange.total-1L && !DirectRangeJournal.strong(etag))
                            throw IOException("Partial media has no advancing verified revision")
                    }
                }
                if(journal==null && continuationTotal!=null &&
                    (fullRange==null || fullRange.total!=continuationTotal))
                    throw IOException("Media source changed or ignored continued byte range")
                // A provider can cap a response at the overlap itself. Keep
                // the saved prefix, but never repeatedly ask for that span.
                if(fullRange!=null && fullRange.end<fullRange.total-1L && fullRange.end<offset)
                    throw IOException("Media provider did not advance beyond the saved range")
                val append=status==206 && offset>0L
                val advertised=fullRange?.total?:conn.contentLengthLong.takeIf{it>=0L}
                if(journal!=null&&advertised!=null){
                    // Reject an impossible replacement before invalidating
                    // the earlier confirmed prefix. Recheck after truncation.
                    if(append)requireDirectSpace(directory.usableSpace,advertised-offset)
                    else requireDirectSpace(directory.usableSpace,advertised,if(revision!=null)partial.length()else 0L)
                }
                requireLiveRequest()
                if(!append&&journal==null){
                    partial.delete()
                    validator.delete()
                }
                if(!matchesOrigin || !origin.isFile)origin.outputStream().use{proof->
                    proof.write(originHash.toByteArray(Charsets.US_ASCII))
                    if(durableDirect)proof.fd.sync()
                }
                // Misconfigured hosters sometimes reply 206 even though the
                // If-Range validator no longer matches. Fail closed and
                // preserve the ability to restart instead of corrupting
                // downloaded bytes (the entire payload may have changed).
                if(append && ifRange.isNotBlank() &&
                    etag.isNotBlank() && etag!=ifRange){
                    partial.delete()
                    validator.delete()
                    origin.delete()
                    throw IOException(
                        "Media resume ETag changed; discarded mismatched partial")
                }
                if(journal==null && etag.isNotBlank())validator.writeText(etag)
                else validator.delete()
                val expected=fullRange?.let{it.end-it.start+1L}
                    ?:conn.contentLengthLong.takeIf{it>=0L}
                val base=if(append)offset else 0L
                val whole=fullRange?.total?:expected?.plus(base)
                var written=0L
                var consumed=0L
                var room=0L
                val replacing=revision!=null&&!append
                val stream=if(replacing)conn.inputStream.buffered(START_WINDOW+1)else conn.inputStream
                stream.use{input->
                    if(!append&&journal!=null){
                        val needed=if(replacing){
                            val observed=replacementStart(input,expected,::requireLiveRequest)
                            whole?:observed
                        }else null
                        journal.begin(current,etag,whole?.takeIf{it>0}){
                            requireLiveRequest()
                            if(needed!=null)requireDirectSpace(directory.usableSpace,needed,partial.length())
                        }
                        // A capped first response can now continue using the
                        // replacement's own exact effective target and tag.
                        forceFresh=false
                    }
                    if(append && overlap>0) {
                        // Revalidate actual publisher bytes before appending.
                        // An MP4 with the same size can still be a different
                        // video after an expiring CDN redirect or player change.
                        val previous=ByteArray(overlap)
                        java.io.RandomAccessFile(partial,"r").use {
                            it.seek(requestStart)
                            it.readFully(previous)
                        }
                        val received=ByteArray(overlap)
                        var read=0
                        while(read<overlap){
                            val n=input.read(received,read,overlap-read)
                            if(n<0)throw DirectTransferInterruption.IncompleteBody()
                            if(n>0)read+=n
                        }
                        requireLiveRequest()
                        if(!previous.contentEquals(received)){
                            journal?.discard()
                            partial.delete()
                            validator.delete()
                            origin.delete()
                            throw ChangedOverlap()
                        }
                        consumed=overlap.toLong()
                    }
                    // Report accepted bytes, not wire bytes. A repeated range's
                    // overlap is proof, never additional payload.
                    measured?.invoke(base,whole)
                    (journal?.output(append)?:FileOutputStream(partial,append).buffered(131_072)).use{output->
                        val buffer=ByteArray(131_072)
                        while(true){
                            if(cancelled() || Thread.currentThread().isInterrupted)
                                throw java.util.concurrent.CancellationException(
                                    "Native transfer paused")
                            val n=input.read(buffer)
                            if(n<0)break
                            if(n==0)continue
                            if(expected!=null && n>expected-consumed)
                                throw IOException("Original response exceeds the declared range")
                            if(journal!=null){
                                // Re-read the live allowance at least once
                                // per journal block, not on every socket read.
                                if(n>room){
                                    val available=directory.usableSpace
                                    requireDirectSpace(available,whole?.minus(base+written)?:n.toLong())
                                    room=minOf(4L*1024*1024,com.asterion.nexus.NexusPhoneBudget.spendableFrom(available))
                                }
                                room-=n
                            }
                            output.write(buffer,0,n)
                            written+=n
                            consumed+=n
                            measured?.invoke(base+written,whole)
                            if(whole!=null && whole>0L)
                                progress(((base+written).toDouble()*95.0/whole)
                                    .toInt().coerceIn(1,95))
                        }
                        output.flush()
                    }
                }
                requireLiveRequest()
                if(expected!=null && consumed!=expected){
                    if(consumed<expected)throw DirectTransferInterruption.IncompleteBody()
                    throw IOException("Original response exceeds the declared range")
                }
                if(fullRange!=null && partial.length()!=fullRange.end+1L)
                    throw IOException("Incomplete HTTP 206 chunk: "+
                        partial.length()+" of "+(fullRange.end+1L)+" bytes")
                if(partial.length()<=0L)
                    throw IOException("Native provider supplied zero original bytes")
                if(fullRange!=null && fullRange.end<fullRange.total-1L){
                    continuationTotal=fullRange.total
                    continue
                }
                if(fullRange!=null && partial.length()!=fullRange.total)
                    throw IOException("Incomplete original: "+
                        partial.length()+" of "+fullRange.total+" bytes")
                if(verifiedMp4){
                    val magic=ByteArray(12)
                    val read=partial.inputStream().use{it.read(magic)}
                    if(read<12 || !String(magic,4,4,
                            Charsets.US_ASCII).equals("ftyp"))
                        throw IOException(
                            "Selected provider returned non-MP4 or invalid first media bytes")
                }
                if(durableDirect){
                    // Seal transport EOF only after the response, extent,
                    // overlap, and media checks above. This is not a final
                    // receipt; it permits rehashing the proven part locally.
                    FileOutputStream(partial,true).use{it.fd.sync()}
                    journal?.markComplete(::requireLiveRequest)
                    return finishDurable()
                }else{
                    if(destination.exists() && !destination.delete())
                        throw IOException("Cannot replace staged media file")
                    check(partial.renameTo(destination)){
                        "Cannot finalize downloaded native original media"
                    }
                    NativeMediaReceipt.write(destination,receipt)
                }
                measured?.invoke(destination.length(),destination.length())
                validator.delete()
                // Keep only this SHA-256 source binding (never a private URL)
                // so a future candidate cannot reuse another scene's file.
                return destination
            }catch(changed:ChangedOverlap){
                // Even a supposedly strong ETag may be served for different
                // bytes. Discarded above. Allow one clean request under the
                // same authorized job, never append and never loop.
                if(journal==null || restarted)throw changed
                restarted=true
                continuationTotal=null
                measured?.invoke(0L,null)
            }finally{
                request?.close()
                conn.disconnect()
            }
        }
    }
}
