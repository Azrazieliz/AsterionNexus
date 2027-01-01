package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.nexus.NexusPhoneBudget
import com.asterion.videoflow.NetworkRoute
import com.asterion.videoflow.NativeMediaDownloader
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.URI

/** A complete selected descriptor may contain ordinary HTTPS web seeds.
 * Those transports do not use peer discovery, DHT, trackers, proxies or a
 * libtorrent session. Under a TCP-only protected Control route, acquire the
 * actual original through the exact current authenticated network and verify
 * each selected piece against the descriptor before advancing durable work. */
internal object TorrentHttpsWebSeed {
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Torrent web seed paused")}
    private fun redirected(current:String,location:String):String{
        val raw=location.trim().substringBefore('#');require(raw.isNotEmpty())
        val next=if(raw.startsWith('?'))current.substringBefore('?')+raw else URI(current).resolve(raw).toString()
        val target=URI(next)
        require(target.scheme.equals("https",true)&&target.host!=null&&target.rawUserInfo==null&&target.port in setOf(-1,443))
        return next
    }
    fun retrieve(c:Context,authority:BencodedTorrentManifest.WebSeedAuthority,stage:File,stop:()->Boolean):File{
        require(stage.canonicalFile==stage)
        val parent=checkNotNull(stage.parentFile);require(parent.isDirectory||parent.mkdirs()||parent.isDirectory)
        var failure:Exception?=null
        for(url in authority.urls){
            active(stop)
            try{
                val route=NetworkRoute.bindSystemAcquisition(c,url,url)
                RandomAccessFile(stage,"rw").use{out->
                    var verified=authority.verifiedPrefix(out){active(stop)}
                    var written=verified
                    require(NexusPhoneBudget.spendable(parent)>=authority.member.size-written){"Insufficient private work space for selected web seed"}
                    var address=url;val redirects=HashSet<String>()
                    while(written<authority.member.size){
                        active(stop);route.checkCurrent();val before=written
                        // Every socket (DNS, redirects and response body) is
                        // the existing protected anonymous Android client.
                        val headers=mapOf("Accept-Encoding" to "identity","Accept" to "application/octet-stream,*/*;q=0.8","Range" to "bytes=$written-")
                        route.renderedResource(address,headers).use responseUse@{response->
                            if(response.code in 300..399){
                                require(redirects.add(address)&&redirects.size<=16){"Web seed redirect loop"}
                                address=redirected(address,response.header("Location")?:throw IOException("Web seed redirect missing locator"))
                                return@responseUse
                            }
                            redirects.clear()
                            val body=response.body?:throw IOException("Web seed body absent")
                            require(response.header("Content-Encoding").orEmpty().let{it.isEmpty()||it.equals("identity",true)})
                            val expected=when(response.code){
                                206->{val r=NativeMediaDownloader.contiguousRange(response.header("Content-Range").orEmpty(),written)?:throw IOException("Invalid web seed range")
                                    require(r.total==authority.member.size);r.end-r.start+1L}
                                200->{require(response.header("Content-Range").isNullOrEmpty());authority.member.size}
                                else->throw IOException("Web seed HTTP ${response.code}")
                            }
                            require(body.contentLength()<0L||body.contentLength()==expected){"Web seed extent differs from manifest"}
                            val buffer=ByteArray(128*1024)
                            body.byteStream().use{input->
                                var remaining=expected
                                if(response.code==200&&written>0L){
                                    // Non-resumable source: keep the previously
                                    // verified prefix on disk and consume only
                                    // the missing suffix from this response.
                                    var skip=written
                                    while(skip>0){active(stop);route.checkCurrent();val n=input.read(buffer,0,minOf(skip,buffer.size.toLong()).toInt());if(n<=0)throw IOException("Web seed full response ended before resume position");skip-=n;remaining-=n}
                                }
                                out.seek(written)
                                while(remaining>0L){
                                    active(stop);route.checkCurrent()
                                    val n=input.read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt());if(n<=0)throw IOException("Web seed response interrupted")
                                    out.write(buffer,0,n);written=Math.addExact(written,n.toLong());remaining-=n
                                    require(written<=authority.member.size)
                                    while(verified<written){
                                        val next=minOf(authority.member.size,Math.addExact(verified,authority.pieceLength))
                                        if(written<next)break
                                        try{authority.verifyPiece(out,Math.toIntExact(verified/authority.pieceLength)){active(stop);route.checkCurrent()}}
                                        catch(e:Exception){out.setLength(verified);out.fd.sync();throw e}
                                        verified=next;out.fd.sync()
                                    }
                                    out.seek(written)
                                }
                                require(input.read()==-1){"Web seed response exceeds exact declared range"}
                            }
                        }
                        if(written==before&&redirects.isEmpty())throw IOException("Web seed made no progress")
                    }
                    require(verified==authority.member.size&&out.length()==verified){"Web seed member not completely verified"}
                    route.checkCurrent();out.fd.sync();return stage
                }
            }catch(e:Exception){
                active(stop)
                if(com.asterion.nexus.NexusDownloadRecovery.requirement(e)!=null)throw e
                failure=e
            }
        }
        throw IOException("No protected HTTPS web seed supplied the exact selected member",failure)
    }
}
