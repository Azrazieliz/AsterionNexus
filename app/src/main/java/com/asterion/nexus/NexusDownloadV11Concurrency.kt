package com.asterion.nexus

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Shared execution primitives only: no work selection, queue, provider state,
 * publication lock or global dispatcher. Every module owns its discovery and
 * independent byte lanes. Android's wake is a lifetime/interrupt boundary. */
internal object NexusDownloadV11Concurrency {
    class FirstTurns(modules:Collection<String>){
        private val waiting=ConcurrentHashMap.newKeySet<String>().apply{addAll(modules)}
        fun admitted(module:String){waiting.add(module)}
        fun attempted(module:String){waiting.remove(module)}
        // Each module can open its own second lane after its own first
        // attempt. An unrelated stalled first claim is not a global barrier.
        fun secondaryAllowed(module:String):Boolean=module !in waiting
        fun awaitSecondary(module:String,stop:()->Boolean){while(!secondaryAllowed(module)&&!stop())Thread.sleep(25L)}
    }
    /** A wake admits each exact *revision* of a dead publication at most
     * once across both module lanes. A later due, durably deferred revision
     * must be eligible even while another original holds this module wake
     * for hours. Stale snapshots cannot replace a newer readback attempt.
     * The durable election CAS/in-flight fence remain authoritative. */
    class RecoveryTurns {
        private val attempted=ConcurrentHashMap<String,Long>()
        fun <T> next(candidates:List<T>,revision:(T)->Long={0L},identity:(T)->String):T? =
            candidates.firstOrNull{candidate->
                var accepted=false
                val version=revision(candidate)
                attempted.compute(identity(candidate)){_,prior->
                    if(prior==null||version>prior){accepted=true;version}else prior
                }
                accepted
            }
    }
    fun <T> runModules(modules:List<String>,run:(String,FirstTurns)->T):List<Result<T>>{
        val first=FirstTurns(modules)
        val pool=Executors.newCachedThreadPool{r->Thread(r,"nexus-v11-module").apply{isDaemon=true}}
        try{
            val tasks=modules.map{module->pool.submit<T>{try{run(module,first)}finally{first.attempted(module)}}}
            return tasks.map{task->runCatching{task.get()}}
        }finally{pool.shutdownNow()}
    }
    /** Wake-local lifecycle admission only. Signals coalesce to the most
     * recent requested generation per module; no work, transfer or provider
     * selection enters this monitor. Closing and a concurrent request are
     * atomic, so an unaccepted nudge can request the next Android wake. */
    class WakeAdmission{
        data class Snapshot(val sequence:Long,val global:Long,val targeted:Map<String,Long>){
            fun generation(module:String)=maxOf(global,targeted[module]?:0L)
        }
        private val monitor=java.lang.Object()
        private var sequence=0L
        private var global=0L
        private var closed=false
        private val targeted=hashMapOf<String,Long>()
        fun request(module:String?=null):Boolean=synchronized(monitor){
            if(closed)return@synchronized false
            sequence=Math.addExact(sequence,1L)
            if(module==null){global=sequence;targeted.clear()}else targeted[module]=sequence
            monitor.notifyAll();true
        }
        fun snapshot():Snapshot=synchronized(monitor){Snapshot(sequence,global,HashMap(targeted))}
        fun signalCompletion(){synchronized(monitor){monitor.notifyAll()}}
        fun await(sequence:Long,ms:Long){synchronized(monitor){if(!closed&&this.sequence==sequence)monitor.wait(ms)}}
        fun closeIfUnchanged(sequence:Long):Boolean=synchronized(monitor){
            if(this.sequence!=sequence||closed)return@synchronized false
            closed=true;monitor.notifyAll();true
        }
        fun close(){synchronized(monitor){closed=true;monitor.notifyAll()}}
    }
    /** The existing Android job owns the lifetime; independently admitted
     * module agents own their own discovery and two byte paths. An inactive
     * newly registered/resumed module can enter immediately without waiting
     * for an unrelated running Future. One agent per module, and a stopped
     * module cannot restart until its previous lifetime actually settled. */
    fun runAdmittedModules(admission:WakeAdmission,modules:()->Collection<String>,enabled:(String)->Boolean,
                           stop:()->Boolean,cancel:()->Unit,onFailure:(String,Throwable)->Unit={_,_->},
                           run:(String,FirstTurns)->Boolean):Boolean{
        return runAdmittedModules(admission,modules,enabled,stop,cancel,onFailure,{_,_->null},run)
    }
    /** A settled agent can independently re-enter a still-running OS wake
     * at its own retained deadline. Deadline calculation happens on that
     * agent's worker, never in the admission coordinator. A live long
     * transfer in another module is not a prerequisite for releasing it. */
    fun runAdmittedModules(admission:WakeAdmission,modules:()->Collection<String>,enabled:(String)->Boolean,
                           stop:()->Boolean,cancel:()->Unit,onFailure:(String,Throwable)->Unit={_,_->},
                           rearmAfter:(String,Boolean)->Long?,run:(String,FirstTurns)->Boolean):Boolean{
        data class Turn(val result:Result<Boolean>,val rearmAt:Long?)
        val first=FirstTurns(emptyList())
        val pool=Executors.newCachedThreadPool{r->Thread(r,"nexus-v11-module").apply{isDaemon=true}}
        val active=linkedMapOf<String,java.util.concurrent.Future<Turn>>()
        val rearm=hashMapOf<String,Long>()
        val launched=hashMapOf<String,Long>()
        val deferred=hashMapOf<String,Pair<Long,Long>>()
        var available=emptyList<String>();var loaded=Long.MIN_VALUE
        var progress=false;var interrupted=false;var stopping=false;var refreshFailed=false
        try{
            while(true){
                // Reap only settled lifetimes. No wait on one particular
                // module or collection-wide transfer result.
                for((module,task) in active.entries.toList())if(task.isDone){
                    active.remove(module)
                    val turn=runCatching{task.get()}.fold({it},{Turn(Result.failure<Boolean>(it),null)})
                    if(turn.result.getOrDefault(false))progress=true
                    turn.result.exceptionOrNull()?.let{onFailure(module,it)}
                    turn.rearmAt?.let{rearm[module]=it}
                }
                if(stop()&&!stopping){stopping=true;cancel();admission.close()}
                if(stopping){
                    if(active.isEmpty())return progress
                }else{
                    // A future deadline never prolongs an otherwise
                    // completed OS job. While another independent agent
                    // remains active, however, due modules re-enter now
                    // rather than waiting for that transfer to finish.
                    val now=System.nanoTime()
                    for((module,deadline) in rearm.entries.toList())if(now-deadline>=0L){
                        rearm.remove(module)
                        admission.request(module)
                    }
                    val requested=admission.snapshot()
                    if(loaded!=requested.sequence){
                        val observed=runCatching{modules().distinct()}
                        if(observed.isSuccess){available=observed.getOrThrow();loaded=requested.sequence;refreshFailed=false}
                        else{
                            val failure=checkNotNull(observed.exceptionOrNull())
                            if(active.isEmpty())throw failure
                            // A failed catalogue of module names must not
                            // cancel unrelated active transfers. Retry on
                            // the same still-pending admission generation.
                            onFailure("module-admission",failure);refreshFailed=true
                        }
                    }
                    if(loaded==requested.sequence){
                        for(module in available){
                            if(stop())break
                            val generation=requested.generation(module)
                            if(module in active||launched[module]?.let{it>=generation}==true)continue
                            val retry=deferred[module]
                            if(retry!=null&&retry.first==generation&&System.nanoTime()-retry.second<0L)continue
                            val admitted=runCatching{enabled(module)}
                            if(admitted.isFailure){onFailure(module,checkNotNull(admitted.exceptionOrNull()));continue}
                            if(!admitted.getOrThrow())continue
                            first.admitted(module)
                            try{
                                active[module]=pool.submit<Turn>{
                                    try{
                                        val result=runCatching{run(module,first)}
                                        val next=if(stop())null else runCatching{rearmAfter(module,result.getOrDefault(false))}
                                            .onFailure{onFailure(module,it)}.getOrNull()?.let{delay->
                                                val nanos=java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(delay.coerceAtLeast(1L))
                                                // nanoTime arithmetic is intentionally relative and
                                                // the duration remains shorter than signed wrap.
                                                System.nanoTime()+nanos.coerceAtMost(Long.MAX_VALUE/2)
                                            }
                                        Turn(result,next)
                                    }finally{
                                        first.attempted(module);admission.signalCompletion()
                                    }
                                }
                                launched[module]=generation;deferred.remove(module);rearm.remove(module)
                            }catch(t:Throwable){
                                first.attempted(module)
                                // Resource admission for one module is not
                                // permission to cancel other modules already
                                // acquiring. Retry while the wake/resources
                                // still exist, without a tight launch loop.
                                deferred[module]=generation to (System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2))
                                if(retry?.first!=generation)onFailure(module,t)
                            }
                        }
                        if(active.isEmpty()&&!stop()&&admission.closeIfUnchanged(requested.sequence))return progress
                    }
                }
                try{admission.await(if(refreshFailed)admission.snapshot().sequence else loaded,if(stopping)100L else if(refreshFailed)1000L else 250L)}
                catch(_:InterruptedException){interrupted=true;stopping=true;cancel();admission.close()}
                // During cancellation a closed admission does not wait;
                // allow the already-running transfer threads to unwind
                // cooperatively before releasing their wake.
                if(stopping&&active.isNotEmpty()){
                    try{Thread.sleep(100L)}catch(_:InterruptedException){interrupted=true;cancel()}
                }
            }
        }finally{
            admission.close()
            if(active.isNotEmpty())cancel()
            // Do not release module admission while any exact worker is
            // still settling its private stage or publication journal.
            pool.shutdown()
            while(!pool.isTerminated){
                try{pool.awaitTermination(250L,java.util.concurrent.TimeUnit.MILLISECONDS)}
                catch(_:InterruptedException){interrupted=true;cancel()}
            }
            if(interrupted)Thread.currentThread().interrupt()
        }
    }
    /** A work with many independent members may borrow its module's unused
     * second byte lane. A waiting sibling has priority; there are never more
     * than two physical transfer/verification/publication paths in a module. */
    fun <T,R> withSpareLane(items:List<T>,permits:java.util.concurrent.Semaphore,
                          allow:Boolean,stop:()->Boolean,action:(T)->R):List<R>{
        val results=ArrayList<R>(items.size);var index=0
        while(index<items.size){
            if(stop())throw InterruptedException("Module stopped")
            if(!allow||index+1>=items.size||!permits.tryAcquire(0L,java.util.concurrent.TimeUnit.MILLISECONDS)){
                results+=action(items[index++]);continue
            }
            val second=items[index+1];var secondResult:Result<R>?=null
            val worker=Thread({try{secondResult=runCatching{action(second)}}finally{permits.release()}},"nexus-v11-spare-member")
            worker.isDaemon=true
            try{worker.start()}catch(e:Throwable){permits.release();throw e}
            val first=runCatching{action(items[index])}
            // An ordinary first-member failure is not cancellation of
            // the independent sibling. Let its verified stage/receipt finish;
            // only a real module stop or interruption cancels both.
            if(first.exceptionOrNull() is InterruptedException||runCatching(stop).getOrDefault(true))worker.interrupt()
            var interrupted=false
            // Hold the exact work claim until both file paths have settled;
            // cancellation cannot release the workspace over an in-flight write.
            while(worker.isAlive){try{worker.join(100L)}catch(_:InterruptedException){interrupted=true;worker.interrupt()}}
            if(interrupted){Thread.currentThread().interrupt();throw InterruptedException("Module stopped")}
            results+=first.getOrThrow();results+=checkNotNull(secondResult).getOrThrow();index+=2
        }
        return results
    }
    /** The three independent paths share only quiescence. A completed
     * discovery slice and an idle byte lane remain available while another
     * claim is in progress. Otherwise the OS wake can finish once all paths
     * are idle. No foreground bytes, catalogue results or publication calls
     * enter this monitor. */
    class AgentActivity{
        private val monitor=java.lang.Object()
        private val idle=BooleanArray(3)
        private val finished=BooleanArray(3)
        private var closed=false
        private var discoveryRevision=0L
        private var workRevision=0L
        fun discoveryRevision():Long=synchronized(monitor){discoveryRevision}
        fun workRevision():Long=synchronized(monitor){workRevision}
        private fun reopen(path:Int){if(!finished[path])idle[path]=false}
        fun signalWork(){synchronized(monitor){
            if(!closed){workRevision++;reopen(1);reopen(2);monitor.notifyAll()}
        }}
        fun signalKick(){synchronized(monitor){
            if(!closed){discoveryRevision++;workRevision++;for(path in idle.indices)reopen(path);monitor.notifyAll()}
        }}
        fun busy(path:Int):Boolean=synchronized(monitor){
            require(path in idle.indices)
            if(closed||finished[path])return@synchronized false
            idle[path]=false;true
        }
        // A catalogue commit can race a lane's empty claim. Never let a
        // stale empty observation erase that wake and close the module.
        fun idle(path:Int,observedRevision:Long?=null):Boolean=synchronized(monitor){
            require(path in idle.indices)
            val revision=if(path==0)discoveryRevision else workRevision
            if(observedRevision!=null&&observedRevision!=revision)return@synchronized false
            idle[path]=true
            if(idle.all{it})closed=true
            monitor.notifyAll();true
        }
        fun finish(path:Int){synchronized(monitor){
            require(path in idle.indices)
            finished[path]=true;idle[path]=true
            if(idle.all{it})closed=true
            monitor.notifyAll()
        }}
        fun settled():Boolean=synchronized(monitor){closed}
        /** Wait for a retained discovery deadline, or until all paths settle.
         * Cancellation is checked outside the monitor, at bounded intervals. */
        fun awaitDelay(delayMs:Long,stop:()->Boolean):Boolean=await(delayMs,stop){false}
        fun awaitDiscovery(delayMs:Long,revision:Long,stop:()->Boolean):Boolean=
            await(delayMs,stop){discoveryRevision!=revision}
        fun awaitWork(delayMs:Long,revision:Long,stop:()->Boolean):Boolean=
            await(delayMs,stop){workRevision!=revision}
        private fun await(delayMs:Long,stop:()->Boolean,signalled:()->Boolean):Boolean{
            val duration=TimeUnit.MILLISECONDS.toNanos(delayMs.coerceAtLeast(0L))
            val start=System.nanoTime()
            while(!stop()){
                synchronized(monitor){
                    if(closed)return false
                    if(signalled())return true
                    val remaining=duration-(System.nanoTime()-start)
                    if(remaining<=0L)return true
                    monitor.wait(TimeUnit.NANOSECONDS.toMillis(remaining).coerceIn(1L,500L))
                }
            }
            return false
        }
    }
    // Module admission must outlive the actual child operations rather
    // than only their cancelled Futures. Android/process interruption can
    // cancel I/O, but a worker still sealing private state must first settle.
    internal fun stopAndSettle(pool:java.util.concurrent.ExecutorService){
        var interrupted=Thread.interrupted()
        pool.shutdownNow()
        while(!pool.isTerminated){
            try{pool.awaitTermination(250L,TimeUnit.MILLISECONDS)}
            catch(_:InterruptedException){interrupted=true}
        }
        if(interrupted)Thread.currentThread().interrupt()
    }
    fun runAgent(module:String,discover:()->Unit,lane:(Int)->Unit){
        val pool=Executors.newFixedThreadPool(3){r->Thread(r,"nexus-v11-$module").apply{isDaemon=true}}
        try{
            val catalogue=pool.submit{discover()}
            val transfers=(1..2).map{number->pool.submit{lane(number)}}
            // Every task was submitted before waiting. A slow catalogue or
            // lane never prevents a sibling from producing/verifying bytes.
            var failure:Throwable?=null
            for(task in transfers+catalogue){
                try{task.get()}catch(interrupted:InterruptedException){Thread.currentThread().interrupt();throw interrupted}
                catch(error:java.util.concurrent.ExecutionException){if(failure==null)failure=error.cause?:error}
                catch(error:Exception){if(failure==null)failure=error}
            }
            // Surface failure only after other independent paths settled.
            // A swallowed worker exception is not evidence of completion.
            failure?.let{throw it}
        }finally{stopAndSettle(pool)}
    }
}
