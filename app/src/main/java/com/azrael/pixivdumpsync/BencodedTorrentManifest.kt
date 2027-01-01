package com.azrael.pixivdumpsync

import java.nio.charset.StandardCharsets

/**
 * Bounded, pure-JVM metadata inspection. Showing files in an existing .torrent
 * MUST NOT initialize libtorrent JNI on the owner's phone.
 *
 * V1 identity uses the exact raw info SHA-1; BEP52 uses its full
 * SHA-256, with independently reconciled file tree and piece layers.
 */
internal object BencodedTorrentManifest {
    data class Entry(val path:String,val size:Long,val padding:Boolean=false,val piecesRoot:String?=null)
    data class Manifest(val name:String,val files:List<Entry>,val infoHashHex:String,val infoSha256:String,
        val v1:String?,val v2:String?,val completeDescriptor:Boolean=true){
        fun matches(hash:String)=hash==v1||hash==v2
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    private fun dictionary(value:Any?,reason:String)=value as? Map<*,*>?:throw IllegalArgumentException(reason)
    private fun length(row:Map<*,*>):Long=(row["length"] as? Long?:error("Missing torrent file size")).also{require(it>=0)}
    private fun attrs(row:Map<*,*>):String=partOrEmpty(row["attr"]).also{require('l' !in it&&row["symlink path"]==null){"Symbolic link torrent entries are not supported"}}
    private fun v1Files(info:Map<*,*>,name:String):List<Entry>{
        val multi=info["files"] as? List<*>
        if(multi==null)return listOf(Entry(name,length(info), 'p' in attrs(info)))
        require(info["length"]==null&&multi.isNotEmpty()){"Invalid v1 file roster"}
        return multi.map{item->
            val row=dictionary(item,"Invalid torrent file entry")
            val path=(row["path.utf-8"]?:row["path"]) as? List<*>?:error("Missing torrent path")
            require(path.isNotEmpty())
            Entry((listOf(name)+path.map(::part)).joinToString("/"),length(row),'p' in attrs(row))
        }
    }
    private fun v2Files(info:Map<*,*>):List<Entry>{
        val tree=dictionary(info["file tree"],"Missing BEP52 file tree")
        val entries=ArrayList<Entry>()
        val path=ArrayList<String>()
        val stack=java.util.ArrayDeque<Iterator<Map.Entry<*,*>>>()
        fun descend(node:Map<*,*>):Boolean{
            require(node.isNotEmpty()){"Empty BEP52 file tree"}
            if(node.containsKey("")){
                require(path.isNotEmpty()&&node.size==1){"File/directory path collision"}
                val row=dictionary(node[""],"Invalid BEP52 file properties")
                require('p' !in attrs(row)){"Unexpected padding in BEP52 file tree"}
                val size=length(row);val hash=row["pieces root"] as? ByteArray
                require(if(size==0L)hash==null else hash?.size==32){"Missing or invalid BEP52 file root"}
                entries+=Entry(path.joinToString("/"),size,false,hash?.let(::hex));return false
            }
            stack.addLast(node.entries.iterator());return true
        }
        descend(tree)
        while(stack.isNotEmpty()){
            val iterator=stack.peekLast()
            if(!iterator.hasNext()){
                stack.removeLast()
                if(path.isNotEmpty())path.removeAt(path.lastIndex)
                continue
            }
            val (key,value)=iterator.next()
            path.add(part((key as String).toByteArray(StandardCharsets.ISO_8859_1)))
            if(!descend(dictionary(value,"Invalid BEP52 file-tree node")))path.removeAt(path.lastIndex)
        }
        return entries
    }
    private fun validatePaths(entries:List<Entry>){
        val files=HashMap<String,Entry>();val dirs=HashSet<String>();var total=0L
        for(entry in entries){
            val path=entry.path
            // The local selected-file staging path must be representable by
            // the Android/Linux filesystem. This is a byte extent, not an
            // artificial number of nested folders.
            require(path.toByteArray(StandardCharsets.UTF_8).size<4096){"Torrent path exceeds local filesystem extent"}
            val prior=files.putIfAbsent(path,entry)
            // BEP47 alignment pads may reuse a virtual path/extent. No
            // real member can share that path or be selected as padding.
            require((prior==null||prior.padding&&entry.padding&&prior.size==entry.size)&&path !in dirs){"Duplicate or conflicting file path"}
            var parent=path.substringBeforeLast('/',"")
            while(parent.isNotEmpty()){require(parent !in files){"File/directory path collision"};dirs.add(parent);parent=parent.substringBeforeLast('/',"")}
            total=Math.addExact(total,entry.size)
        }
        require(entries.isNotEmpty())
    }
    fun parse(bytes:ByteArray):Manifest=parse(bytes,true)
    /** Raw authenticated native magnet info is not a complete .torrent.
     * Its file roots authorize a chooser; selected transfer must obtain
     * native piece verification and independently prove the complete root. */
    fun parseNativeMagnetInfo(raw:ByteArray):Manifest {
        require(raw.size>=27 && TorrentDescriptorBudget.allows(raw.size.toLong()))
        return parse("d4:info".toByteArray(StandardCharsets.US_ASCII)+raw+byteArrayOf('e'.code.toByte()),false).also{require(it.v2!=null&&!it.completeDescriptor)}
    }
    private fun parse(bytes:ByteArray,completeDescriptor:Boolean):Manifest {
        require(bytes.size>=33 && TorrentDescriptorBudget.allows(bytes.size.toLong())){"Insufficient working memory for torrent metadata; retry when available"}
        val decoder=Decoder(bytes)
        val root=dictionary(decoder.value(0),"Torrent root is not a dictionary")
        require(decoder.complete()){"Torrent has trailing data"}
        val info=dictionary(root["info"],"Torrent contains no info dictionary")
        val version=info["meta version"]
        require(version==null||version==2L){"Unsupported torrent metadata version"}
        val name=part(info["name.utf-8"]?:info["name"])
        val digest=decoder.infoSha256()
        if(version==null){
            require(completeDescriptor&&info["file tree"]==null){"Unexpected file tree without BEP52 version"}
            val files=v1Files(info,name);validatePaths(files)
            val v1=decoder.infoHashHex();return Manifest(name,files,v1,digest,v1,null)
        }
        // BEP52 canonical bencoding is required for raw-info authority.
        require(decoder.canonical){"Noncanonical BEP52 descriptor"}
        val piece=info["piece length"] as? Long?:error("Missing BEP52 piece length")
        require(piece>=16384L&&piece<=Int.MAX_VALUE&&piece and (piece-1L)==0L){"Invalid BEP52 piece length"}
        val tree=v2Files(info);validatePaths(tree)
        if(completeDescriptor)verifyLayers(root["piece layers"],tree,piece)
        else require(root["piece layers"]==null){"Raw info cannot claim piece-layer authority"}
        val hasV1=info["pieces"]!=null||info["files"]!=null||info["length"]!=null
        if(!hasV1)return Manifest(name,tree,digest,digest,null,digest,completeDescriptor)
        val pieces=info["pieces"] as? ByteArray?:error("Incomplete hybrid v1 authority")
        require(pieces.size%20==0)
        val legacy=v1Files(info,name);validatePaths(legacy)
        val extent=legacy.fold(0L){sum,item->Math.addExact(sum,item.size)}
        require(extent/piece+(if(extent%piece!=0L)1L else 0L)==pieces.size/20L){"Hybrid piece roster differs from file extent"}
        val real=legacy.filterNot{it.padding}
        // Reconcile exactly in file-tree order; name is only an optional
        // common storage root, not an alternative file identity.
        fun same(prefix:String)=real.size==tree.size&&real.zip(tree).all{(a,b)->a.path==prefix+b.path&&a.size==b.size}
        require(same("")||same("$name/")){"Hybrid v1 and v2 file rosters disagree"}
        val keys=real.zip(tree).associate{(a,b)->a.path to b.piecesRoot}
        var cursor=0L
        for(entry in legacy){if(!entry.padding&&entry.size>0)require(cursor%piece==0L){"Hybrid file is not piece aligned"};cursor=Math.addExact(cursor,entry.size)}
        val files=legacy.map{if(it.padding)it else it.copy(piecesRoot=keys[it.path])}
        val v1=decoder.infoHashHex();return Manifest(name,files,v1,digest,v1,digest,completeDescriptor)
    }
    /** Exact BEP19 HTTPS locator candidates and cryptographic member-piece
     * authority from a complete retained descriptor. URLs are only locators;
     * neither outer metadata nor an HTTP response certifies any bytes.
     * Unaligned v1 members require just the neighbouring boundary fragments;
     * a selected member and these private witnesses are verified together. */
    data class BoundaryFragment(val urls:List<String>,val offset:Long,val extent:Long,
                                val fileSize:Long,val witnessOffset:Long,val padding:Boolean)
    data class WebSeedAuthority(val member:Entry,val urls:List<String>,val pieceLength:Long,
                                val expected:ByteArray,val v2:Boolean,val fullPieceLeaves:Boolean,
                                val leading:Long=0,val trailing:Long=0,
                                val boundaries:List<BoundaryFragment> = emptyList()){
        val witnessExtent get()=Math.addExact(leading,trailing)
        fun pieceStart(index:Int)=maxOf(0L,Math.subtractExact(Math.multiplyExact(index.toLong(),pieceLength),leading))
        fun pieceEnd(index:Int)=minOf(member.size,Math.subtractExact(Math.multiplyExact(index.toLong()+1L,pieceLength),leading))
        fun nextIndex(verified:Long)=if(verified==member.size)pieces else Math.toIntExact(Math.addExact(verified,leading)/pieceLength)

        val digestBytes get()=if(v2)32 else 20
        val pieces get()=expected.size/digestBytes
        fun verifyPiece(file:java.io.RandomAccessFile,index:Int,witness:java.io.RandomAccessFile?=null,active:()->Unit){
            require(index in 0 until pieces)
            val start=pieceStart(index)
            val extent=pieceEnd(index)-start
            require(extent>0L&&file.length()>=start+extent)
            file.seek(start)
            val digest=java.security.MessageDigest.getInstance(if(v2)"SHA-256" else "SHA-1")
            val tree=if(v2)Merkle(ByteArray(32))else null
            val buffer=ByteArray(16384);var left=extent
            fun boundary(offset:Long,size:Long){
                if(size==0L)return
                val side=requireNotNull(witness){"Missing exact neighbour-piece witness"}
                require(side.length()==witnessExtent)
                side.seek(offset)
                var remaining=size
                while(remaining>0){active();val n=minOf(remaining,buffer.size.toLong()).toInt();side.readFully(buffer,0,n);digest.update(buffer,0,n);remaining-=n}
            }
            if(index==0)boundary(0,leading)
            while(left>0){
                active();val n=minOf(left,buffer.size.toLong()).toInt()
                file.readFully(buffer,0,n)
                digest.update(buffer,0,n)
                if(tree!=null)tree.add(digest.digest())
                left-=n
            }
            if(index==pieces-1)boundary(leading,trailing)
            val actual=if(tree==null)digest.digest()else tree.finish(if(fullPieceLeaves)pieceLength/16384L else 1L)
            require(java.security.MessageDigest.isEqual(actual,expected.copyOfRange(index*digestBytes,(index+1)*digestBytes))){"Web seed piece hash differs from the exact selected torrent"}
        }
        fun complete(file:java.io.File,witnessFile:java.io.File?=null,active:()->Unit):Boolean{
            if(!file.isFile||file.length()!=member.size)return false
            if(witnessExtent>0L&&(witnessFile?.isFile!=true||witnessFile.length()!=witnessExtent))return false
            return try{
                witnessFile?.takeIf{witnessExtent>0L}?.let{java.io.RandomAccessFile(it,"r")}.use{witness->
                    java.io.RandomAccessFile(file,"r").use{input->for(i in 0 until pieces)verifyPiece(input,i,witness,active)}
                };true
            }catch(_:IllegalArgumentException){false}
        }
        fun verifiedPrefix(file:java.io.RandomAccessFile,witness:java.io.RandomAccessFile?=null,active:()->Unit):Long{
            var end=0L
            for(i in 0 until pieces){
                val next=pieceEnd(i)
                if(file.length()<next)break
                try{verifyPiece(file,i,witness,active)}catch(failure:IllegalArgumentException){break}
                end=next
            }
            if(file.length()!=end){file.setLength(end);file.fd.sync()}
            return end
        }
    }
    fun webSeedAuthority(bytes:ByteArray,manifest:Manifest,index:Int):WebSeedAuthority?{
        if(!manifest.completeDescriptor||index !in manifest.files.indices)return null
        val member=manifest.files[index]
        if(member.padding||member.size<=0)return null
        val decoder=Decoder(bytes)
        val root=dictionary(decoder.value(0),"Invalid torrent descriptor")
        require(decoder.complete()&&decoder.infoSha256()==manifest.infoSha256)
        val info=dictionary(root["info"],"Missing exact torrent info")
        val rawUrls=when(val value=root["url-list"]){is ByteArray->listOf(value);is List<*>->value.filterIsInstance<ByteArray>();else->emptyList()}
        if(rawUrls.isEmpty())return null
        val multi=manifest.files.count{!it.padding}>1||info["files"]!=null
        fun memberUrls(entry:Entry):List<String>{
            val path=if(manifest.v1!=null)entry.path else if(entry.path==manifest.name||entry.path.startsWith(manifest.name+"/"))entry.path else manifest.name+"/"+entry.path
            return rawUrls.mapNotNull{raw->runCatching{
            val base=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString()
            val uri=java.net.URI(base)
            require(uri.scheme.equals("https",true)&&uri.host!=null&&uri.rawUserInfo==null&&uri.rawFragment==null&&uri.port in setOf(-1,443))
            val dir=uri.rawPath.orEmpty().endsWith('/')
            require(!multi||dir)
            if(!dir)base else {
                val encoded=path.split('/').joinToString("/"){component->java.net.URI(null,null,"/"+component,null).rawPath.substring(1)}
                base.substringBefore('?')+encoded+(uri.rawQuery?.let{"?$it"}?:"")
            }
            }.getOrNull()}.distinct()
        }
        val urls=memberUrls(member)
        if(urls.isEmpty())return null
        val piece=info["piece length"] as? Long?:return null
        if(piece<=0)return null
        val count=member.size/piece+if(member.size%piece!=0L)1L else 0L
        if(member.piecesRoot!=null){
            require(piece>=16384L&&piece and (piece-1L)==0L)
            val rootKey=member.piecesRoot.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
            val expected=if(member.size<=piece)rootKey else {
                val layers=root["piece layers"] as? Map<*,*>?:return null
                layers[rootKey.toString(StandardCharsets.ISO_8859_1)] as? ByteArray?:return null
            }
            require(expected.size%32==0&&expected.size/32L==count)
            return WebSeedAuthority(member,urls,piece,expected,true,member.size>piece)
        }
        val pieces=info["pieces"] as? ByteArray?:return null
        val total=manifest.files.fold(0L){sum,row->Math.addExact(sum,row.size)}
        val start=manifest.files.take(index).fold(0L){sum,row->Math.addExact(sum,row.size)}
        val end=Math.addExact(start,member.size)
        require(pieces.size%20==0&&pieces.size/20L==total/piece+(if(total%piece!=0L)1L else 0L))
        val firstPiece=start/piece
        val lastPiece=(end-1L)/piece
        val first=Math.toIntExact(Math.multiplyExact(firstPiece,20L))
        val stop=Math.toIntExact(Math.multiplyExact(lastPiece+1L,20L))
        val begin=Math.multiplyExact(firstPiece,piece)
        val finish=if(lastPiece==((total-1L)/piece))total else Math.multiplyExact(lastPiece+1L,piece)
        val lead=start-begin;val tail=finish-end
        val fragments=ArrayList<BoundaryFragment>()
        var cursor=0L
        var witnessOffset=0L
        for(entry in manifest.files){
            val next=Math.addExact(cursor,entry.size)
            for((low,high) in listOf(begin to start,end to finish)){
                val a=maxOf(low,cursor);val z=minOf(high,next)
                if(z>a){
                    val candidate=if(entry.padding)emptyList() else memberUrls(entry)
                    if(!entry.padding&&candidate.isEmpty())return null
                    fragments.add(BoundaryFragment(candidate,a-cursor,z-a,entry.size,witnessOffset,entry.padding))
                    witnessOffset=Math.addExact(witnessOffset,z-a)
                }
            }
            cursor=next
            if(cursor>=finish)break
        }
        require(witnessOffset==lead+tail)
        return WebSeedAuthority(member,urls,piece,pieces.copyOfRange(first,stop),false,false,lead,tail,fragments)
    }
    private fun hashPair(left:ByteArray,right:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").let{it.update(left);it.digest(right)}
    /** O(log n) retained digests, including BEP52 zero leaf padding. */
    private class Merkle(private val zero:ByteArray){
        private val nodes=arrayOfNulls<ByteArray>(64);private var count=0L
        private fun append(hash:ByteArray,level:Int){var h=hash;var i=level;var n=count ushr level
            require(count and ((1L shl level)-1L)==0L)
            while(n and 1L!=0L){h=hashPair(checkNotNull(nodes[i]),h);nodes[i]=null;i++;n=n ushr 1}
            nodes[i]=h;count=Math.addExact(count,1L shl level)}
        fun add(hash:ByteArray)=append(hash,0)
        fun finish(minimumLeaves:Long=1L):ByteArray{require(count>0L&&minimumLeaves>0L);var target=1L;while(target<maxOf(count,minimumLeaves))target=Math.multiplyExact(target,2L)
            val zeros=ArrayList<ByteArray>();zeros.add(zero)
            while(count<target){val level=java.lang.Long.numberOfTrailingZeros(count)
                while(zeros.size<=level)zeros.add(hashPair(zeros.last(),zeros.last()))
                append(zeros[level],level)
            };return checkNotNull(nodes[java.lang.Long.numberOfTrailingZeros(target)])}
    }
    private fun verifyLayers(raw:Any?,files:List<Entry>,piece:Long){
        val layers=dictionary(raw,"Missing BEP52 piece layers");val expected=HashSet<String>()
        var zero=ByteArray(32);var block=16384L
        while(block<piece){zero=hashPair(zero,zero);block*=2L}
        for(file in files.filter{it.size>piece}){
            val root=checkNotNull(file.piecesRoot);expected.add(root)
            val key=root.chunked(2).map{it.toInt(16).toByte()}.toByteArray().toString(StandardCharsets.ISO_8859_1)
            val bytes=layers[key] as? ByteArray?:error("Missing BEP52 piece layer")
            val n=file.size/piece+(if(file.size%piece!=0L)1L else 0L)
            require(n==bytes.size/32L&&bytes.size%32==0){"BEP52 piece layer extent differs"}
            val merkle=Merkle(zero);for(i in bytes.indices step 32)merkle.add(bytes.copyOfRange(i,i+32))
            require(hex(merkle.finish())==root){"BEP52 piece layer root mismatch"}
        }
        require(layers.keys.all{key->hex((key as String).toByteArray(StandardCharsets.ISO_8859_1)) in expected}){"Unrelated BEP52 piece layer"}
    }
    /** Independently prove every byte of a selected BEP52 member using its
     * actual file-root Merkle tree, while computing the ordinary custody SHA. */
    fun verifyFile(file:java.io.File,member:Entry,progress:()->Unit):String{
        val expected=checkNotNull(member.piecesRoot);require(file.length()==member.size&&member.size>0L)
        val digest=java.security.MessageDigest.getInstance("SHA-256");val leaf=java.security.MessageDigest.getInstance("SHA-256")
        val merkle=Merkle(ByteArray(32));var remaining=member.size;val buffer=ByteArray(16384)
        file.inputStream().buffered().use{input->while(remaining>0){progress();val wanted=minOf(remaining,buffer.size.toLong()).toInt();var at=0
            while(at<wanted){val n=input.read(buffer,at,wanted-at);require(n>0){"BEP52 member truncated"};at+=n}
            digest.update(buffer,0,wanted);leaf.update(buffer,0,wanted);merkle.add(leaf.digest());remaining-=wanted
        };require(input.read()==-1){"BEP52 member exceeds authorized extent"}}
        require(hex(merkle.finish())==expected){"BEP52 selected member Merkle root mismatch"}
        return hex(digest.digest())
    }

    private fun part(value:Any?):String {
        val bytes=value as? ByteArray
            ?:throw IllegalArgumentException("Invalid torrent name/path")
        require(bytes.size in 1..1024){"Unsafe torrent name length"}
        val text=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        require(text.isNotBlank() && text!="." && text!=".." &&
            text.length<=255 &&
            text.none{it=='/' || it=='\\' || it==':' || it.code<32 ||
                it.code==127 || it=='\u0000'}){
            "Unsafe torrent path component"
        }
        return text
    }
    private fun partOrEmpty(value:Any?):String=
        (value as? ByteArray)?.let{String(it,StandardCharsets.UTF_8)}.orEmpty()

    private class Decoder(private val data:ByteArray) {
        private var index=0
        private var allocation=0L
        private val allocationBudget=TorrentDescriptorBudget.availableHeap()/2
        private var infoFrom=-1
        private var infoEnd=-1
        private fun charge(bytes:Long){
            allocation=Math.addExact(allocation,bytes)
            require(allocation<=allocationBudget){"Insufficient working memory for decoded torrent metadata"}
        }
        var canonical=true;private set
        fun infoHashHex():String {
            require(infoFrom>=0 && infoEnd>infoFrom)
            return java.security.MessageDigest.getInstance("SHA-1")
                .also{it.update(data,infoFrom,infoEnd-infoFrom)}.digest().joinToString(""){"%02x".format(it)}
        }
        fun infoSha256():String=java.security.MessageDigest.getInstance("SHA-256")
            .also{require(infoFrom>=0 && infoEnd>infoFrom);it.update(data,infoFrom,infoEnd-infoFrom)}.digest().joinToString(""){"%02x".format(it)}
        fun complete()=index==data.size
        private class Frame(val map:LinkedHashMap<String,Any>?,val list:ArrayList<Any>?){
            var key:String?=null
            var previous:String?=null
            var childStart=-1
            fun result():Any=map?:checkNotNull(list)
        }
        /** Parse on an explicit heap-accounted stack. A deeply nested
         * valid descriptor is not a recursive JVM stack failure. */
        fun value(depth:Int):Any {
            require(depth==0)
            val stack=java.util.ArrayDeque<Frame>()
            var completed:Any?=null
            while(true){
                val result=completed
                if(result!=null){
                    if(stack.isEmpty())return result
                    val parent=stack.peekLast()
                    if(parent.map!=null){
                        val key=checkNotNull(parent.key)
                        parent.map[key]=result
                        if(stack.size==1&&key=="info"){infoFrom=parent.childStart;infoEnd=index}
                        parent.key=null
                    }else checkNotNull(parent.list).add(result)
                    completed=null
                    continue
                }
                val top=stack.peekLast()
                if(top!=null&&(top.map==null||top.key==null)){
                    if(current()=='e'){
                        index++;stack.removeLast();completed=top.result();continue
                    }
                    if(top.map!=null){
                        val key=String(bytes(),StandardCharsets.ISO_8859_1)
                        require(!top.map.containsKey(key)){"Duplicate metadata key"}
                        if(top.previous?.let{it>=key}==true)canonical=false
                        top.previous=key;top.key=key;top.childStart=index
                    }
                }
                charge(96)
                when(current()){
                    'd'->{index++;charge(96);stack.addLast(Frame(LinkedHashMap(),null))}
                    'l'->{index++;charge(64);stack.addLast(Frame(null,ArrayList()))}
                    'i'->{
                        index++;val start=index
                        while(current()!='e'){
                            require(data[index].toInt().toChar() in "-0123456789"){"Invalid torrent integer"}
                            index++;require(index-start<=21){"Torrent integer overflow"}
                        }
                        val integer=String(data,start,index-start,StandardCharsets.US_ASCII)
                        if(integer=="-0"||integer.startsWith("00")||integer.startsWith("-0")||integer.length>1&&integer[0]=='0')canonical=false
                        completed=integer.toLongOrNull()?:throw IllegalArgumentException("Bad torrent integer")
                        index++
                    }
                    in '0'..'9'->completed=bytes()
                    else->throw IllegalArgumentException("Invalid bencode token")
                }
            }
        }
        private fun current():Char {
            require(index<data.size){"Truncated torrent metadata"}
            return data[index].toInt().toChar()
        }
        private fun bytes():ByteArray{
            val start=index
            while(current()!=':'){
                require(current() in '0'..'9' && index-start<=9){
                    "Invalid bencoded string size"
                }
                index++
            }
            val numeral=String(data,start,index-start,StandardCharsets.US_ASCII)
            if(numeral.length>1&&numeral[0]=='0')canonical=false
            val count=numeral.toIntOrNull()?:throw IllegalArgumentException("Bad metadata size")
            index++
            require(count>=0 && count<=data.size-index){"Bencoded string out of bounds"}
            charge(count.toLong()*3+32)
            val value=data.copyOfRange(index,index+count)
            index+=count
            return value
        }
    }
}
