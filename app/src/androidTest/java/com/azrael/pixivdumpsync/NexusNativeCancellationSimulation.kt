package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.util.Base64
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import com.ailm.android.runtime.ai.AiExecutionRequest
import com.ailm.android.runtime.ai.NativeInferenceCancellation
import com.ailm.android.runtime.ai.NativeInferenceCancelledException
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout

/** Actual ONNX JNI termination, followed by successful reuse of the same session. */
internal object NexusNativeCancellationSimulation {
    fun run(instrumentation: Instrumentation, status: (String) -> Unit) = runBlocking {
        val environment = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            environment.createSession(Base64.decode(MODEL, Base64.NO_WRAP), options).use { session ->
                // Dynamic N=1024, 64 dependent MatMul operations. No owner media,
                // downloaded weights or simulated inference are involved.
                val dimensions = longArrayOf(1024, 1024)
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(FloatArray(1024 * 1024) { 1f }), dimensions).use { x ->
                    OnnxTensor.createTensor(environment, FloatBuffer.wrap(FloatArray(1024 * 1024) { 1f / 1024 }), dimensions).use { b ->
                        var nativeTerminated = false
                        try {
                            NativeInferenceCancellation.withRequest(request("native-deadline", 500)) {
                                try { NativeInferenceCancellation.run(session, mapOf("X" to x, "B" to b)).close() }
                                catch (terminated: OrtException) {
                                    nativeTerminated = terminated.message.orEmpty().contains("terminate", ignoreCase = true)
                                    if (!nativeTerminated) throw terminated
                                }
                            }
                            error("Native deadline did not cancel execution")
                        } catch (cancelled: NativeInferenceCancelledException) {
                            check(cancelled.deadline && nativeTerminated) {
                                "Deadline must interrupt real ONNX execution, not only reject a later callback"
                            }
                        }
                        val cancelledInNative = AtomicBoolean(false)
                        supervisorScope {
                            val worker = launch(Dispatchers.IO) {
                                try {
                                    NativeInferenceCancellation.withRequest(request("native-worker-cancel", 15_000)) {
                                        try { NativeInferenceCancellation.run(session, mapOf("X" to x, "B" to b)).close() }
                                        catch (terminated: OrtException) {
                                            cancelledInNative.set(terminated.message.orEmpty().contains("terminate", true))
                                            throw terminated
                                        }
                                    }
                                } catch (cancelled: NativeInferenceCancelledException) {
                                    check(!cancelled.deadline) { "Worker cancellation waited for its long deadline" }
                                }
                            }
                            delay(500)
                            worker.cancel()
                            withTimeout(5_000) { worker.join() }
                        }
                        check(cancelledInNative.get()) { "Coroutine cancellation did not interrupt actual ONNX execution" }
                    }
                }
                // The same native session must still run with fresh request options.
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(1f)), longArrayOf(1, 1)).use { one ->
                    NativeInferenceCancellation.withRequest(request("native-after-cancel", 5_000)) {
                        NativeInferenceCancellation.run(session, mapOf("X" to one, "B" to one)).use { result ->
                            val tensor = result.iterator().next().value as OnnxTensor
                            check(tensor.floatBuffer.get(0) == 1f) { "Cancellation poisoned subsequent inference" }
                        }
                    }
                }
            }
        }
        status("NATIVE_INFERENCE_CANCELLATION_OK")
    }
    private fun request(id: String, timeout: Long) = AiExecutionRequest(
        sessionId = id, taskId = id, taskType = "tag_prediction", modelId = "nexus-test-matmul",
        version = "1", runtimeHint = "onnx", attempt = 1,
        deadlineAtMs = System.currentTimeMillis() + timeout, payload = emptyMap(),
    )
    // Controlled ONNX IR8/opset13 fixture: MatMul(X,B), repeated64times, symbolic[N,N].
    private const val MODEL = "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"
}
