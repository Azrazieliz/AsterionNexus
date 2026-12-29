package com.asterion.nexus

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Shared execution primitives only: no work selection, queue, provider state,
 * publication lock or global dispatcher. Every module owns its discovery and
 * independent byte lanes. Android's wake is a lifetime/interrupt boundary. */
internal object NexusDownloadV11Concurrency {
    class FirstTurns(modules:Collection<String>){
        private val waiting=ConcurrentHashMap.newKeySet<String>().apply{addAll(modules)}
        fun attempted(module:String){waiting.remove(module)}
        // Each module can open its own second lane after its own first
        // attempt. An unrelated stalled first claim is not a global barrier.
        fun secondaryAllowed(module:String):Boolean=module !in waiting
        fun awaitSecondary(module:String,stop:()->Boolean){while(!secondaryAllowed(module)&&!stop())Thread.sleep(25L)}
    }
    /** A wake admits each exact dead publication at most once across both
     * module lanes. The durable election and in-flight content fence remain
     * authoritative; this only avoids selecting the same readback twice. */
    class RecoveryTurns {
        private val attempted=ConcurrentHashMap.newKeySet<String>()
        fun <T> next(candidates:List<T>,identity:(T)->String):T? =
            candidates.firstOrNull{attempted.add(identity(it))}
    }
    fun <T> runModules(modules:List<String>,run:(String,FirstTurns)->T):List<Result<T>>{
        val first=FirstTurns(modules)
        val pool=Executors.newCachedThreadPool{r->Thread(r,"nexus-v11-module").apply{isDaemon=true}}
        try{
            val tasks=modules.map{module->pool.submit<T>{try{run(module,first)}finally{first.attempted(module)}}}
            return tasks.map{task->runCatching{task.get()}}
        }finally{pool.shutdownNow()}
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
        }finally{pool.shutdownNow()}
    }
}
