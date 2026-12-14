package com.asterion.nexus

import com.azrael.pixivdumpsync.DownloadLiveRate
import java.util.Locale

/** Samples live on the dashboard only, one per transferring job, never in the
 * journal. A missed read, paused job, retry or changed extent breaks continuity. */
internal object NexusDownloadMeter {
    data class Bytes(val key: String, val received: Long, val expected: Long)
    data class Reading(val expected: Long, val sample: DownloadLiveRate.Sample) {
        val speed: Long? get() = sample.rateBytesPerSecond
        val eta: Long? get() = DownloadLiveRate.etaSeconds(sample.bytes, expected, speed)
    }

    fun observe(previous: Map<String, Reading>, active: List<Bytes>, now: Long): Map<String, Reading> =
        buildMap {
            for (row in active) {
                if (row.received < 0 || (row.expected > 0 && row.received > row.expected)) continue
                val old = previous[row.key]?.takeIf { it.expected == row.expected }?.sample
                put(row.key, Reading(row.expected, DownloadLiveRate.measure(old, row.received, now)))
            }
        }

    fun describe(received: Long, total: Long, reading: Reading?): String? {
        val extent = total.takeIf { it > 0 }
        val rate = reading?.takeIf { it.expected == total && it.sample.bytes <= received }?.speed
        val parts = buildList {
            when {
                received >= 0 && extent != null && received <= extent -> add(size(received) + " / " + size(extent))
                received > 0 -> add(size(received) + " received")
                extent != null -> add(size(extent) + " total")
            }
            if (rate != null) {
                add(size(rate) + "/s")
                DownloadLiveRate.etaSeconds(received, total, rate)?.let {
                    add("~" + DownloadLiveRate.etaLabel(it) + " left")
                }
            }
        }
        return parts.joinToString("  ·  ").ifBlank { null }
    }

    fun size(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val (unit, divisor) = when {
            bytes >= (1L shl 40) -> "TiB" to (1L shl 40)
            bytes >= (1L shl 30) -> "GiB" to (1L shl 30)
            bytes >= (1L shl 20) -> "MiB" to (1L shl 20)
            else -> "KiB" to 1024L
        }
        return String.format(Locale.ROOT, "%.1f %s", bytes.toDouble() / divisor, unit)
    }
}
