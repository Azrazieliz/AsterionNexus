package com.azrael.pixivdumpsync

import java.io.Closeable
import java.io.InputStream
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
internal object TorrentWebSeedTransfer {
    interface Response:Closeable{
        val code:Int
        fun header(name:String):String?
        fun length():Long
        fun stream():InputStream
    }
    interface Route{
        fun checkCurrent()
        fun open(address:String,offset:Long):Response
        fun openBounded(address:String,offset:Long,endInclusive:Long):Response=open(address,offset)
    }
    private fun range(header:String,start:Long,total:Long):Long{
        val m=Regex("""bytes\s+([0-9]+)-([0-9]+)/([0-9]+)""",RegexOption.IGNORE_CASE).matchEntire(header.trim())
            ?:throw IOException("Invalid web seed range")
        val a=m.groupValues[1].toLongOrNull()?:throw IOException("Invalid web seed range start")
        val z=m.groupValues[2].toLongOrNull()?:throw IOException("Invalid web seed range end")
        val size=m.groupValues[3].toLongOrNull()?:throw IOException("Invalid web seed range extent")
        require(a==start&&size==total&&z>=a&&z<size)
        return z-a+1L
    }
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Torrent web seed paused")}
    private fun redirected(current:String,location:String):String{
        val raw=location.trim().substringBefore('#');require(raw.isNotEmpty())
        val next=if(raw.startsWith('?'))current.substringBefore('?')+raw else URI(current).resolve(raw).toString()
        val target=URI(next)
        require(target.scheme.equals("https",true)&&target.host!=null&&target.rawUserInfo==null&&target.port in setOf(-1,443))
        return next
    }
    /** The witness contains only bytes needed to validate a selected v1
     * boundary piece. No other member is published or entered into ownership.
     * The witness stays private until the exact selected-file proof commits. */
    fun witnessFile(stage:File)=File(stage.parentFile,stage.name+".boundary")
    private fun prepareWitness(authority:BencodedTorrentManifest.WebSeedAuthority,destination:File,stop:()->Boolean,
                               spendable:(File)->Long,terminal:(Exception)->Boolean,bind:(String)->Route,check:()->Unit){
        if(authority.witnessExtent==0L)return
        require(destination.canonicalFile==destination)
        if(destination.isFile&&destination.length()==authority.witnessExtent)return
        val partial=File(destination.parentFile,destination.name+".tmp")
        require(partial.canonicalFile==partial)
        require(spendable(checkNotNull(destination.parentFile))>=authority.witnessExtent)
        RandomAccessFile(partial,"rw").use{out->
            out.setLength(0)
            val buffer=ByteArray(128*1024)
            for(fragment in authority.boundaries){
                active(stop);check();out.seek(fragment.witnessOffset)
                if(fragment.padding){
                    buffer.fill(0);var left=fragment.extent
                    while(left>0){active(stop);check();val n=minOf(left,buffer.size.toLong()).toInt();out.write(buffer,0,n);left-=n}
                    continue
                }
                var received=false;var failure:Exception?=null
                for(url in fragment.urls){
                    try{
                        val route=bind(url);var address=url;val seen=HashSet<String>()
                        var cursor=fragment.offset;val finish=Math.addExact(cursor,fragment.extent)
                        out.seek(fragment.witnessOffset)
                        while(cursor<finish){
                            active(stop);check();route.checkCurrent();val before=cursor
                            route.openBounded(address,cursor,finish-1L).use responseUse@{response->
                                if(response.code in 300..399){
                                    require(seen.add(address)&&seen.size<=16)
                                    address=redirected(address,response.header("Location")?:throw IOException("Boundary seed redirect missing locator"))
                                    return@responseUse
                                }
                                seen.clear()
                                require(response.header("Content-Encoding").orEmpty().let{it.isEmpty()||it.equals("identity",true)})
                                val responseBytes=when(response.code){
                                    206->range(response.header("Content-Range").orEmpty(),cursor,fragment.fileSize)
                                    200->{require(response.header("Content-Range").isNullOrEmpty());fragment.fileSize}
                                    else->throw IOException("Boundary seed HTTP ${response.code}")
                                }
                                require(response.length()<0||response.length()==responseBytes)
                                response.stream().use{input->
                                    var skip=if(response.code==200)cursor else 0L
                                    while(skip>0){active(stop);check();route.checkCurrent();val n=input.read(buffer,0,minOf(skip,buffer.size.toLong()).toInt());if(n<=0)throw IOException("Boundary seed cannot seek");skip-=n}
                                    var left=minOf(finish-cursor,responseBytes-(if(response.code==200)cursor else 0L))
                                    while(left>0){active(stop);check();route.checkCurrent();val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt());if(n<=0)throw IOException("Boundary seed interrupted");out.write(buffer,0,n);cursor+=n;left-=n}
                                }
                            }
                            if(cursor==before&&seen.isEmpty())throw IOException("Boundary seed made no progress")
                        }
                        received=true;break
                    }catch(e:Exception){active(stop);if(terminal(e))throw e;failure=e}
                }
                if(!received)throw IOException("Required neighbour-piece fragment unavailable",failure)
            }
            require(out.length()==authority.witnessExtent);out.fd.sync()
        }
        check()
        java.nio.file.Files.move(partial.toPath(),destination.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
    fun retrieve(authority:BencodedTorrentManifest.WebSeedAuthority,stage:File,stop:()->Boolean,spendable:(File)->Long,
                 terminal:(Exception)->Boolean,bind:(String)->Route):File{
        require(stage.canonicalFile==stage)
        val parent=checkNotNull(stage.parentFile);require(parent.isDirectory||parent.mkdirs()||parent.isDirectory)
        var failure:Exception?=null
        for(url in authority.urls){
            active(stop)
            try{
                val route=bind(url)
                val side=witnessFile(stage)
                prepareWitness(authority,side,stop,spendable,terminal,bind,route::checkCurrent)
                side.takeIf{authority.witnessExtent>0L}?.let{RandomAccessFile(it,"r")}.use{witness->
                RandomAccessFile(stage,"rw").use{out->
                    var verified=authority.verifiedPrefix(out,witness){active(stop);route.checkCurrent()}
                    var written=verified
                    require(spendable(parent)>=authority.member.size-written){"Insufficient private work space for selected web seed"}
                    var address=url;val redirects=HashSet<String>()
                    while(written<authority.member.size){
                        active(stop);route.checkCurrent();val before=written
                        // Every socket (DNS, redirects and response body) is
                        // the existing protected anonymous Android client.
                        route.open(address,written).use responseUse@{response->
                            if(response.code in 300..399){
                                require(redirects.add(address)&&redirects.size<=16){"Web seed redirect loop"}
                                address=redirected(address,response.header("Location")?:throw IOException("Web seed redirect missing locator"))
                                return@responseUse
                            }
                            redirects.clear()
                            require(response.header("Content-Encoding").orEmpty().let{it.isEmpty()||it.equals("identity",true)})
                            val expected=when(response.code){
                                206->range(response.header("Content-Range").orEmpty(),written,authority.member.size)
                                200->{require(response.header("Content-Range").isNullOrEmpty());authority.member.size}
                                else->throw IOException("Web seed HTTP ${response.code}")
                            }
                            require(response.length()<0L||response.length()==expected){"Web seed extent differs from manifest"}
                            val buffer=ByteArray(128*1024)
                            response.stream().use{input->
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
                                        val index=authority.nextIndex(verified)
                                        val next=authority.pieceEnd(index)
                                        if(written<next)break
                                        try{authority.verifyPiece(out,index,witness){active(stop);route.checkCurrent()}}
                                        catch(e:Exception){out.setLength(verified);out.fd.sync()
                                            if(e is IllegalArgumentException&&authority.witnessExtent>0L&&(index==0||index==authority.pieces-1))side.delete()
                                            throw e}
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
                }
            }catch(e:Exception){
                active(stop)
                if(terminal(e))throw e
                failure=e
            }
        }
        throw IOException("No protected HTTPS web seed supplied the exact selected member",failure)
    }
}
