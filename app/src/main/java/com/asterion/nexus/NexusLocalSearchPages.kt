package com.asterion.nexus

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** One source owns its revision and actual offset. A temporary More failure
 * is not a new successful page and is not authority to replace the prefix. */
internal class NexusLocalSearchPages<T>(private val taskScope:CoroutineScope,private val stamp:()->String,
    private val key:(T)->String,private val load:(Int)->Pair<List<T>,Int?>){
    var rows by mutableStateOf<List<T>>(emptyList());private set
    var next by mutableStateOf<Int?>(0);private set
    var busy by mutableStateOf(false);private set
    var problem by mutableStateOf("");private set
    var retryOnly by mutableStateOf(false);private set
    private var work:Job?=null
    private var revision:String?=null

    private class MoreUnavailable:IllegalStateException("Next page unavailable · retry this page")

    fun orderedPage():NexusSearchOrder.Stream<T> =
        if(problem.isBlank()||retryOnly)NexusSearchOrder.Stream(rows,next!=null)
        else NexusSearchOrder.Stream(emptyList(),false)

    fun page()=request(reset=false,retry=false)
    fun retry()=request(reset=!retryOnly,retry=true)
    fun refresh()=request(reset=true,retry=true)

    private fun request(reset:Boolean,retry:Boolean){
        if(busy||retryOnly&&!retry)return
        val offset=if(reset)0 else next?:return
        val expected=revision
        busy=true;problem="";retryOnly=false
        if(reset){rows=emptyList();revision=null;next=0}
        work=taskScope.launch{
            try{
                val (result,pin)=runInterruptible(Dispatchers.IO){
                    val before=stamp()
                    check(offset==0||before==expected){"Catalogue changed · refresh results"}
                    val loaded=try{load(offset)}
                    catch(e:CancellationException){throw e}
                    catch(e:InterruptedException){throw e}
                    catch(e:Exception){
                        if(offset==0)throw e
                        check(stamp()==before){"Catalogue changed · refresh results"}
                        throw MoreUnavailable()
                    }
                    check(stamp()==before){"Catalogue changed during search · refresh results"}
                    loaded to before
                }
                val (incoming,following)=result
                rows=(if(reset)incoming else rows+incoming).distinctBy(key)
                next=following;revision=pin
            }catch(e:CancellationException){throw e}
            catch(e:MoreUnavailable){retryOnly=true;problem=e.message.orEmpty()}
            catch(e:Exception){rows=emptyList();revision=null;next=null;problem=e.message?:"Search unavailable"}
            finally{busy=false}
        }
    }

    fun close(){work?.cancel()}
}
