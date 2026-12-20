package com.ailm.android.runtime.ai

import ai.onnxruntime.OnnxTensorLike
import ai.onnxruntime.OrtSession
import com.ailm.android.runtime.CoreArtworkFallbackPolicy
import com.ailm.android.runtime.StandaloneRuntime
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

internal class NativeInferenceScope(
    val automation: Boolean,
    val generation: Long? = null,
    private val coreAuthority: CoreArtworkFallbackPolicy.Ticket? = null,
    private val isCoreCurrent: (CoreArtworkFallbackPolicy.Ticket) -> Boolean = { false },
) : AutoCloseable {
    private val callbacks = linkedSetOf<() -> Unit>()
    private var reason: Boolean? = null
    private var closed = false

    fun supersededBy(nextGeneration: Long): Boolean = automation && generation != null && generation < nextGeneration

    fun withdrawnBefore(revision: Long): Boolean = coreAuthority?.revision?.let { it < revision } == true

    // Never hold this request's monitor while reading the owner fence.
    fun checkAuthorized() {
        checkActive()
        if (coreAuthority != null && !isCoreCurrent(coreAuthority)) cancel()
        checkActive()
    }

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

    suspend fun <T> withRequest(request: AiExecutionRequest, block: suspend () -> T): T =
        withRequest(request, StandaloneRuntime::automationRunIsCurrent, StandaloneRuntime::coreArtworkAuthorityCurrent, block)

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    internal suspend fun <T> withRequest(
        request: AiExecutionRequest,
        isAutomationCurrent: (Long) -> Boolean,
        isCoreCurrent: (CoreArtworkFallbackPolicy.Ticket) -> Boolean,
        block: suspend () -> T,
    ): T {
        val coreKey = CoreArtworkFallbackPolicy.TASK_AUTHORITY
        val coreAuthority = CoreArtworkFallbackPolicy.ticket(request.payload[coreKey])
        if (coreKey in request.payload && coreAuthority == null) throw NativeInferenceCancelledException(false)
        val generation = if (coreAuthority != null) coreAuthority.generation
            else (request.payload["automation_generation"] as? Number)?.toLong()
        val automation = generation != null && (coreAuthority != null || request.payload["independent_request"] != true)
        val scope = NativeInferenceScope(automation, generation, coreAuthority, isCoreCurrent)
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
                !isAutomationCurrent(generation)) scope.cancel()
            // Register before checking durable approval: a concurrent
            // withdrawal sees this request, or the request sees the withdrawal.
            val delivered = withContext(current.asContextElement(scope)) {
                scope.checkAuthorized()
                val value = block()
                undelivered = value
                scope.checkAuthorized()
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

    internal fun cancelWithdrawnCoreArtwork(nextRevision: Long) {
        // A delayed callback must not kill work admitted by a later approval.
        active.values.filter { it.withdrawnBefore(nextRevision) }.forEach { it.cancel() }
    }

    /** Every call gets separate RunOptions; cancellation never poisons a later run. */
    fun run(session: OrtSession, inputs: Map<String, out OnnxTensorLike>): OrtSession.Result {
        val scope = current.get()
        scope?.checkAuthorized()
        return OrtSession.RunOptions().use { options ->
            val registration = scope?.attach { options.setTerminate(true) }
            try {
                scope?.checkAuthorized()
                val result = session.run(inputs, options)
                try { scope?.checkAuthorized(); result }
                catch (cancelled: Throwable) { result.close(); throw cancelled }
            } finally { registration?.close() }
        }
    }
}
