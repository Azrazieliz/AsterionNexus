package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Authoring storage for complete aligned courses that exceed the native
 * enrollment's real working set. Each page is independently authorized
 * through the ordinary E07 path; a page is not an entire course or an
 * accepted edition. The full role digests and exact ordinal membership
 * survive even when the original course cannot fit one native envelope.
 */
internal object NexusAuthoredWritingCourse {
    private val p = NexusCorpusProtocol
    private val widths = listOf(2,3,3,3)
    private val io = Any()
    private const val SCHEMA = "nexus.authored-writing-course/1"
    private const val PAGE = "nexus.authored-writing-page/1"
    private const val POINTER = "nexus.authored-writing-pointer/1"
    data class Selection(val course:String,val page:Int,val first:Int,val end:Int,val total:Int,
                         val pages:Int,val roots:List<String>,val originals:List<NexusWrittenOriginal>,
                         val proof:String,val parent:String?,val external:Boolean=false) {
        fun marker()=if(pages==1&&!external)"" else " Authored course $course page $page records ${first+1}–$end/$total membership $proof predecessor ${parent?:"none"}."
    }
    private fun folder(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-authored-writing-courses")
        .also{require(it.canonicalFile==it);require(it.mkdirs()||it.isDirectory)}
    private fun dir(c:Context,course:String)=File(folder(c),course).also{
        require(p.sha.matches(course)&&it.canonicalFile==it);require(it.mkdirs()||it.isDirectory)
    }
    private fun file(dir:File,name:String)=AtomicFile(File(dir,name).also{require(it.canonicalFile==it)})
    private fun strings(a:JSONArray)=List(a.length()){a.getString(it)}
    private fun longs(a:JSONArray)=List(a.length()){a.getLong(it)}
    private fun pointer(c:Context)=file(folder(c),"current.signed")
    private fun pageFile(dir:File,index:Int)=file(dir,"page-$index.signed")
    private fun index(dir:File)=file(dir,"course.signed")
    private fun receipt(dir:File,n:Int)=file(dir,"completed-$n.signed")
    private fun header(dir:File)=checkNotNull(NexusPhoneReview.load(index(dir))).also{
        require(it.getString("schema")==SCHEMA&&it.getString("course")==dir.name&&
            it.getInt("records")>0&&it.getInt("pages")>0&&strings(it.getJSONArray("roots")).size==4)
    }
    private fun currentDir(c:Context):File? {
        val q=NexusPhoneReview.load(pointer(c))?:return null
        require(q.getString("schema")==POINTER)
        return dir(c,q.getString("course"))
    }
    private fun page(c:Context,dir:File,head:JSONObject,n:Int,signal:CancellationSignal,checkBytes:Boolean=true):Selection{
        signal.throwIfCanceled()
        require(n in 0 until head.getInt("pages"))
        val row=checkNotNull(NexusPhoneReview.load(pageFile(dir,n)))
        val roots=strings(head.getJSONArray("roots"))
        val first=row.getInt("first");val end=row.getInt("end")
        require(row.getString("schema")==PAGE&&row.getString("course")==dir.name&&row.getInt("page")==n&&
            strings(row.getJSONArray("roots"))==roots&&row.getInt("records")==head.getInt("records")&&
            first in 0 until end&&end<=head.getInt("records")&&
            (n!=0||first==0)&&(n!=head.getInt("pages")-1||end==head.getInt("records")))
        if(n>0){
            val prior=checkNotNull(NexusPhoneReview.load(pageFile(dir,n-1)))
            require(prior.getString("course")==dir.name&&prior.getInt("page")==n-1&&prior.getInt("end")==first&&
                row.getString("prior")==p.digest(prior))
        }else require(row.getString("prior").isEmpty())
        if(n==head.getInt("pages")-1)require(head.getString("terminal")==p.digest(row))
        val external=head.has("externalReferences")
        if(external){
            val total=longs(head.getJSONArray("lengths"))
            val starts=longs(row.getJSONArray("starts"));val ends=longs(row.getJSONArray("ends"))
            require(total.size==4&&starts.size==4&&ends.size==4&&
                strings(head.getJSONArray("externalReferences")).size==4&&
                starts.indices.all{starts[it]>=0&&ends[it]>starts[it]&&ends[it]<=total[it]})
            if(n==0)require(starts.all{it==0L})else{
                val prior=checkNotNull(NexusPhoneReview.load(pageFile(dir,n-1)))
                require(longs(prior.getJSONArray("ends"))==starts)
            }
            if(n==head.getInt("pages")-1)require(ends==total)
        }
        val hashes=strings(row.getJSONArray("hashes"))
        val refs=strings(row.getJSONArray("refs"))
        require(refs.size==4&&hashes.size==4&&hashes.distinct().size==4)
        val originals=NexusFirstWriting.Role.entries.map { role ->
            val uri=android.net.Uri.parse(refs[role.ordinal])
            if(checkBytes){
                val raw=NexusPrivateWritingOriginals.read(c,uri,role,signal)
                require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==hashes[role.ordinal])
                if(external)require(raw.size.toLong()==row.getJSONArray("ends").getLong(role.ordinal)-row.getJSONArray("starts").getLong(role.ordinal))
            }
            NexusWrittenOriginal(uri,hashes[role.ordinal])
        }
        val parent=if(n==0)null else {
            val prior=checkNotNull(NexusPhoneReview.load(receipt(dir,n-1))){"Finish the preceding course page before selecting this page."}
            require(prior.getString("course")==dir.name&&prior.getInt("page")==n-1&&
                prior.getString("membership")==row.getString("prior"))
            prior.getString("checkpoint").also{require(p.sha.matches(it))}
        }
        return Selection(dir.name,n,first,end,head.getInt("records"),head.getInt("pages"),roots,originals,p.digest(row),parent,external)
    }
    fun reopen(c:Context,signal:CancellationSignal):Selection?=synchronized(io){
        val d=currentDir(c)?:return@synchronized null
        val row=checkNotNull(NexusPhoneReview.load(pointer(c)))
        page(c,d,header(d),row.getInt("page"),signal)
    }
    fun select(c:Context,at:Int,signal:CancellationSignal):Selection?=synchronized(io){
        val d=currentDir(c)?:return@synchronized null
        val selected=page(c,d,header(d),at,signal)
        signal.throwIfCanceled()
        NexusPhoneReview.save(pointer(c),JSONObject().put("schema",POINTER).put("course",selected.course).put("page",at))
        selected
    }

    private val markerPattern=Regex(" Authored course ([a-f0-9]{64}) page ([0-9]+) records [0-9]+–[0-9]+/[0-9]+ membership [a-f0-9]{64} predecessor (?:none|[a-f0-9]{64})\\.$")
    private fun selection(c:Context,boundary:String,hashes:List<String>,signal:CancellationSignal):Selection?{
        val match=markerPattern.find(boundary)?:return null
        val d=dir(c,match.groupValues[1]);val selected=page(c,d,header(d),match.groupValues[2].toInt(),signal,checkBytes=false)
        require(match.value==selected.marker()&&selected.originals.map{it.sha}==hashes)
        return selected
    }
    /** A subsequent page is a genuine cumulative refinement only when its
     * actual predecessor is the currently acquired and operational edition.
     * Do not bypass the ordinary independent review and active-parent fence. */
    fun authorize(c:Context,approved:NexusCreatorWriting.Selection,signal:CancellationSignal){
        val selected=selection(c,approved.boundaries,approved.hashes,signal)?:return
        val parent=selected.parent?:return
        val acquisition=NexusIntegratedExecutables.acquisition(c,"E07")
        val operational=NexusIntegratedExecutables.operationalJournal(c,"E07")
        require(acquisition?.optString("checkpointSha256")==parent&&operational?.optString("checkpointSha256")==parent){
            "Prepare and retain the preceding page's actual E07 edition before continuing this course."
        }
    }
    fun terminal(c:Context,approved:NexusCreatorWriting.Selection,row:JSONObject,signal:CancellationSignal)=synchronized(io){
        if(!row.getBoolean("complete"))return@synchronized
        val selected=selection(c,approved.boundaries,approved.hashes,signal)?:return@synchronized
        val progress=NexusFirstWriting.read(NexusFirstWriting.Source(approved.job,approved.hashes,approved.records,approved.binding),row)
        require(progress.complete&&approved.records==selected.end-selected.first)
        if(!progress.productionSourceBound)return@synchronized
        require(selected.parent==null||row.optString("parentCheckpoint")==selected.parent){"The actual native terminal did not inherit this course page predecessor."}
        val d=dir(c,selected.course)
        val result=JSONObject().put("course",selected.course).put("page",selected.page).put("membership",selected.proof)
            .put("job",progress.job).put("request",progress.request).put("checkpoint",progress.checkpoint)
        val target=receipt(d,selected.page);val existing=NexusPhoneReview.load(target)
        if(existing!=null)require(p.same(existing,result))else NexusPhoneReview.save(target,result)
    }
    /** Import the four exact local role files as bounded signed source
     * pages only when a whole native enrollment is not currently feasible.
     * Small legacy selections retain their old URI-based approval identity.
     * A completed/partial paged course always rejoins the frozen partition. */
    fun prepareExternal(c:Context,refs:List<android.net.Uri>,signal:CancellationSignal):Selection?=synchronized(io){
        val audit=NexusExternalWritingCourse.audit(c,refs,signal)
        val course=p.digest(JSONObject().put("schema",SCHEMA).put("roots",JSONArray(audit.roots))
            .put("records",audit.records).put("externalReferences",JSONArray(audit.references)).put("lengths",JSONArray(audit.lengths)))
        val d=dir(c,course)
        NexusPhoneReview.load(index(d))?.let{old->
            require(strings(old.getJSONArray("roots"))==audit.roots&&old.getInt("records")==audit.records&&
                strings(old.getJSONArray("externalReferences"))==audit.references&&longs(old.getJSONArray("lengths"))==audit.lengths)
            val current=NexusPhoneReview.load(pointer(c))
            val n=if(current?.optString("course")==course)current.getInt("page")else 0
            val selected=page(c,d,old,n,signal)
            NexusPhoneReview.save(pointer(c),JSONObject().put("schema",POINTER).put("course",course).put("page",n))
            return@synchronized selected
        }
        if(audit.fits()&&NexusPhoneReview.load(pageFile(d,0))==null)return@synchronized null
        var ordinal=0;var first=0;var pages=0;var prior=""
        var widest=0
        var starts=List(4){0L};var ends=starts
        val staged=List(4){java.io.ByteArrayOutputStream()}
        fun clear(){staged.forEach{it.reset()};widest=0}
        fun flush(){
            if(first==ordinal)return
            signal.throwIfCanceled()
            val text=staged.map{output->
                val raw=output.toByteArray();val literal=raw.toString(Charsets.UTF_8)
                require(p.utf8(literal).contentEquals(raw))
                literal
            }
            val refsPage=NexusPrivateWritingOriginals.saveDerivedLesson(c,text,signal)
            require(refsPage.map{it.sha}.distinct().size==4)
            val row=JSONObject().put("schema",PAGE).put("course",course).put("page",pages)
                .put("first",first).put("end",ordinal).put("records",audit.records).put("roots",JSONArray(audit.roots))
                .put("hashes",JSONArray(refsPage.map{it.sha})).put("refs",JSONArray(refsPage.map{it.uri.toString()}))
                .put("starts",JSONArray(starts)).put("ends",JSONArray(ends)).put("prior",prior)
            require(staged.indices.all{staged[it].size().toLong()==ends[it]-starts[it]})
            val target=pageFile(d,pages)
            require(NexusPhoneReview.load(target)==null){"The retained page cannot be overwritten."}
            NexusPhoneReview.save(target,row)
            prior=p.digest(row);pages=Math.addExact(pages,1);first=ordinal;starts=ends;clear()
        }
        // Reopen every exact original, verify raw retained ranges in bounded
        // chunks, parse only the unpublished suffix. No full temporary
        // original or aggregate role JSON is created.
        NexusExternalWritingCourse.reopen(c,refs,audit,signal){cursors->
            while(ordinal<audit.records){
                val row=NexusPhoneReview.load(pageFile(d,pages))?:break
                require(row.getString("schema")==PAGE&&row.getString("course")==course&&row.getInt("page")==pages&&
                    row.getInt("first")==ordinal&&row.getString("prior")==prior&&row.getInt("records")==audit.records&&
                    strings(row.getJSONArray("roots"))==audit.roots)
                val next=row.getInt("end")
                val previousStarts=longs(row.getJSONArray("starts"));val stop=longs(row.getJSONArray("ends"))
                val hashes=strings(row.getJSONArray("hashes"));val privateRefs=strings(row.getJSONArray("refs"))
                require(next>ordinal&&next<=audit.records&&previousStarts==cursors.map{it.offset}&&stop.size==4&&
                    hashes.size==4&&hashes.distinct().size==4&&privateRefs.size==4)
                for(i in 0..3)cursors[i].prior(stop[i],hashes[i])
                NexusFirstWriting.Role.entries.forEach{role->
                    val raw=NexusPrivateWritingOriginals.read(c,android.net.Uri.parse(privateRefs[role.ordinal]),role,signal)
                    require(raw.size.toLong()==stop[role.ordinal]-previousStarts[role.ordinal]&&
                        p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==hashes[role.ordinal])
                }
                ordinal=next;first=ordinal;starts=stop;ends=stop;prior=p.digest(row);pages=Math.addExact(pages,1)
            }
            while(ordinal<audit.records){
                val record=NexusExternalWritingCourse.record(cursors)
                require(record.starts==ends)
                fun fits():Boolean{
                    val rt=Runtime.getRuntime();val heap=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory())
                    return NexusWritingIntake.courseFits(ordinal-first+1,NexusWritingIntake.extentForByteCount(maxOf(widest,record.widest)),
                        heap,NexusJournalWire.request.toLong())&&staged.indices.all{
                        staged[it].size().toLong()+record.lengths[it]<=NexusWritingIntake.sourceAllowance().toLong()
                    }
                }
                if(!fits()&&ordinal>first)flush()
                require(fits()){"One complete imported Writing record exceeds the current native workspace. No source bytes were omitted."}
                for(i in 0..3)record.roles[i].forEach{staged[i].write(it.bytes)}
                ends=record.ends;widest=maxOf(widest,record.widest);ordinal++
            }
            flush()
            require(ordinal==audit.records&&ends==audit.lengths)
        }
        // The second pass authenticated every exact original through EOF;
        // only now can its page roster become a selectable complete course.
        val head=JSONObject().put("schema",SCHEMA).put("course",course).put("roots",JSONArray(audit.roots))
            .put("records",audit.records).put("pages",pages).put("terminal",prior)
            .put("externalReferences",JSONArray(audit.references)).put("lengths",JSONArray(audit.lengths))
        signal.throwIfCanceled()
        NexusPhoneReview.save(index(d),head)
        val selected=page(c,d,head,0,signal)
        NexusPhoneReview.save(pointer(c),JSONObject().put("schema",POINTER).put("course",course).put("page",0))
        selected
    }

    /** Existing reviewed role strings are complete exact UTF-8. Freeze
     * their hashes before partitioning; use aligned role record ordinals,
     * not arbitrary byte cuts. Every retained page independently reopens. */
    fun save(c:Context,text:List<String>,signal:CancellationSignal):Selection=synchronized(io){
        require(text.size==4)
        val roots=text.map(p::digest)
        require(roots.distinct().size==4)
        val readers=text.map{it.reader().buffered()}
        try{
            // Complete original digests are exact; estimate only current page
            // tensor footprint. The current page's raw UTF-8 is accumulated
            // once and emitted without dropping or splitting any field.
            val records=text[0].count{it=='\n'}.let{Math.addExact(it,1)}/widths[0]
            require(records>0)
            val course=p.digest(JSONObject().put("schema",SCHEMA).put("roots",JSONArray(roots)).put("records",records))
            val d=dir(c,course)
            NexusPhoneReview.load(index(d))?.let{old->
                require(old.getInt("records")==records&&strings(old.getJSONArray("roots"))==roots)
                val selected=page(c,d,old,0,signal)
                NexusPhoneReview.save(pointer(c),JSONObject().put("schema",POINTER).put("course",course).put("page",0))
                return@synchronized selected
            }
            var first=0;var ordinal=0;var pages=0;var prior=""
            var widest=0
            val accum=List(4){StringBuilder()}
            val counts=LongArray(4)
            fun clear(){accum.forEach{it.setLength(0)};counts.fill(0);widest=0}
            fun flush(){
                if(ordinal==first)return
                signal.throwIfCanceled()
                val literal=accum.map{it.toString()}
                val refs=NexusPrivateWritingOriginals.saveDerivedLesson(c,literal,signal)
                val row=JSONObject().put("schema",PAGE).put("course",course).put("page",pages)
                    .put("first",first).put("end",ordinal).put("records",records).put("roots",JSONArray(roots))
                    .put("hashes",JSONArray(refs.map{it.sha})).put("refs",JSONArray(refs.map{it.uri.toString()})).put("prior",prior)
                val target=pageFile(d,pages)
                val existing=NexusPhoneReview.load(target)
                if(existing!=null)require(p.same(existing,row)){"The previously retained page partition differs; preserve it instead of overwriting."}
                else NexusPhoneReview.save(target,row)
                prior=p.digest(row);pages++;first=ordinal;clear()
            }
            // A process death can leave a complete prefix without its final
            // header. Reuse exactly those boundaries even if today's heap
            // would partition differently. Verify each role's original
            // bytes against the signed page rather than accepting a count.
            while(ordinal<records){
                val row=NexusPhoneReview.load(pageFile(d,pages))?:break
                require(row.getString("schema")==PAGE&&row.getString("course")==course&&
                    row.getInt("page")==pages&&row.getInt("first")==ordinal&&
                    row.getInt("records")==records&&row.getString("prior")==prior&&
                    strings(row.getJSONArray("roots"))==roots)
                val end=row.getInt("end");require(end>ordinal&&end<=records)
                val digests=List(4){java.security.MessageDigest.getInstance("SHA-256")}
                for(at in ordinal until end){
                    signal.throwIfCanceled()
                    for(i in 0..3)for(field in 0 until widths[i]){
                        if(at!=ordinal||field!=0)digests[i].update(10.toByte())
                        digests[i].update(p.utf8(checkNotNull(readers[i].readLine())))
                    }
                }
                val expected=digests.map{p.hex(it.digest())}
                require(expected==strings(row.getJSONArray("hashes")))
                val refs=strings(row.getJSONArray("refs"));require(refs.size==4)
                NexusFirstWriting.Role.entries.forEach{role->
                    val bytes=NexusPrivateWritingOriginals.read(c,android.net.Uri.parse(refs[role.ordinal]),role,signal)
                    require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))==expected[role.ordinal])
                }
                prior=p.digest(row);ordinal=end;first=end;pages++
            }
            while(ordinal<records){
                signal.throwIfCanceled()
                val lines=readers.mapIndexed{i,r->List(widths[i]){checkNotNull(r.readLine()){"An authored course role ended early."}}}
                val bytes=lines.map{role->role.sumOf{p.utf8(it).size.toLong()}+role.size-1}
                val width=lines.flatten().maxOf{p.utf8(it).size}
                fun fits():Boolean{
                    val rt=Runtime.getRuntime()
                    val heap=(rt.maxMemory()-(rt.totalMemory()-rt.freeMemory()))
                    return NexusWritingIntake.courseFits(ordinal-first+1,
                        NexusWritingIntake.extentForByteCount(maxOf(widest,width)),heap,NexusJournalWire.request.toLong())&&
                        bytes.indices.all{counts[it]+bytes[it]+(if(ordinal>first)1 else 0)<=NexusWritingIntake.sourceAllowance()}
                }
                if(!fits()&&ordinal>first)flush()
                require(fits()){"One complete aligned record exceeds the current native request workspace. Its source has not been truncated."}
                for(i in 0..3){
                    if(ordinal>first){accum[i].append('\n');counts[i]++}
                    accum[i].append(lines[i].joinToString("\n"));counts[i]+=bytes[i]
                }
                widest=maxOf(widest,width);ordinal++
            }
            require(readers.all{it.readLine()==null})
            flush()
            val head=JSONObject().put("schema",SCHEMA).put("course",course).put("records",records)
                .put("roots",JSONArray(roots)).put("pages",pages).put("terminal",prior)
            signal.throwIfCanceled()
            NexusPhoneReview.save(index(d),head)
            val selected=page(c,d,head,0,signal)
            NexusPhoneReview.save(pointer(c),JSONObject().put("schema",POINTER).put("course",course).put("page",0))
            selected
        }finally{readers.forEach{it.close()}}
    }
}
