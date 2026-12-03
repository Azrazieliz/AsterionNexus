package com.ailm.android.runtime.ai

import ai.onnxruntime.OnnxTensorLike
import ai.onnxruntime.OrtSession
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** Cancellation belongs to a concrete native request, never a reusable model session. */
class NativeInferenceCancelledException(val deadline: Boolean) : CancellationException(
    if (deadline) "Native inference deadline reached" else "Native inference cancelled",
)

internal class NativeInferenceScope(val automation: Boolean, val generation: Long? = null) : AutoCloseable {
    private val callbacks = linkedSetOf<() -> Unit>()
    private var reason: Boolean? = null
    private var closed = false

    fun supersededBy(nextGeneration: Long): Boolean = automation && generation != null && generation < nextGeneration

    @Synchronized fun checkActive() {
        reason?.let { throw NativeInferenceCancelledException(it) }
        check(!closed) { "Native inference request is closed" }
    }

    @Synchronized fun attach(callback: () -> Unit): AutoCloseable {
        checkActive()
        callbacks.add(callback)
        // Removal and cancellation share the same monitor. A native options
        // handle cannot be closed while another thread is terminating it.
        return AutoCloseable { synchronized(this) { callbacks.remove(callback) } }
    }

    @Synchronized fun cancel(deadline: Boolean = false): Boolean {
        if (closed || reason != null) return false
        reason = deadline
        callbacks.forEach { runCatching { it() } }
        return true
    }

    @Synchronized override fun close() {
        closed = true
        callbacks.clear()
    }
}

/** Real ONNX termination and one bounded watchdog shared by all native requests. */
object NativeInferenceCancellation {
    private val current = ThreadLocal<NativeInferenceScope?>()
    private val active = ConcurrentHashMap<String, NativeInferenceScope>()
    private val watchdog = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "nexus-native-deadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    suspend fun <T> withRequest(request: AiExecutionRequest, block: suspend () -> T): T {
        val generation = (request.payload["automation_generation"] as? Number)?.toLong()
        val scope = NativeInferenceScope(generation != null && request.payload["independent_request"] != true, generation)
        check(active.putIfAbsent(request.sessionId, scope) == null) { "Native request is already active" }
        val timeout = if (request.deadlineAtMs > 0) watchdog.schedule(
            { scope.cancel(deadline = true) },
            (request.deadlineAtMs - System.currentTimeMillis()).coerceAtLeast(0L), TimeUnit.MILLISECONDS,
        ) else null
        // The normal completion callback is too late for blocking JNI: wait
        // until cancellation starts, then signal its actual native RunOptions.
        val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion(
            onCancelling = true, invokeImmediately = true,
        ) { cause -> if (cause != null) scope.cancel(deadline = cause is TimeoutCancellationException) }
        var undelivered: Any? = null
        try {
            // Close the Stop/register race before the first native call.
            if (scope.automation && generation != null &&
                !com.ailm.android.runtime.StandaloneRuntime.automationRunIsCurrent(generation)) scope.cancel()
            val delivered = withContext(current.asContextElement(scope)) {
                scope.checkActive()
                val value = block()
                undelivered = value
                scope.checkActive()
                value
            }
            undelivered = null
            return delivered
        } catch (failure: Throwable) {
            (undelivered as? AutoCloseable)?.let { runCatching { it.close() } }
            // ORT throws OrtException when its terminate flag is observed.
            // Keep the correct cancelled/timeout result instead of presenting
            // a native termination as an unrelated model execution failure.
            scope.checkActive()
            throw failure
        } finally {
            cancellation?.dispose()
            timeout?.cancel(false)
            active.remove(request.sessionId, scope)
            scope.close()
        }
    }

    fun cancelSession(sessionId: String): Boolean = active[sessionId]?.cancel() ?: false

    fun cancelAutomation(beforeGeneration: Long) {
        // A delayed Stop callback must not kill work admitted by a later Resume.
        active.values.filter { it.supersededBy(beforeGeneration) }.forEach { it.cancel() }
    }

    /** Every call gets separate RunOptions; cancellation never poisons a later run. */
    fun run(session: OrtSession, inputs: Map<String, out OnnxTensorLike>): OrtSession.Result {
        val scope = current.get()
        scope?.checkActive()
        return OrtSession.RunOptions().use { options ->
            val registration = scope?.attach { options.setTerminate(true) }
            try {
                scope?.checkActive()
                val result = session.run(inputs, options)
                try { scope?.checkActive(); result }
                catch (cancelled: Throwable) { result.close(); throw cancelled }
            } finally { registration?.close() }
        }
    }
}
