package com.asterion.nexus

import org.json.JSONObject

/** Only the installed, certificate-pinned Control Binder principal can return
 * a receipt. A local owner action creates the challenge and is the only
 * operation that can consume it to change the Analysis choice. */
internal object NexusCoreApproval {
    const val SCHEMA = "nexus.core-artwork-analysis-approval/1"
    const val REQUEST = "asterion.control.core_analysis.v1.request"
    const val APPROVE = "asterion.control.core_analysis.v1.approve"
    const val WINDOW_MS = 15 * 60 * 1000L
    private val p = NexusCorpusProtocol
    private fun JSONObject.fields() = keys().asSequence().toSet()
    private fun JSONObject.nonnegative(key: String) = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Invalid Core approval field.")
    }.also { require(it >= 0L) }

    data class Receiver(val pkg: String, val signer: String) {
        init { require(pkg.isNotBlank() && p.sha.matches(signer)) }
    }

    data class Request(
        val nonce: String, val receiver: Receiver, val generation: Long, val authority: Long,
        val boot: Long, val issued: Long
    ) {
        init { require(p.sha.matches(nonce) && generation >= 0 && authority >= 0 && boot >= 0 && issued >= 0) }

        fun current(host: Receiver, epoch: Long, run: Long, bootCount: Long, now: Long) =
            receiver == host && authority == epoch && generation == run &&
                boot == bootCount && now >= issued && now - issued < WINDOW_MS

        fun encode() = JSONObject().put("schema", SCHEMA).put("role", NexusCoreAnalysisContract.ROLE)
            .put("nonce", nonce).put("package", receiver.pkg).put("signerSha256", receiver.signer)
            .put("generation", generation).put("authority", authority).put("bootCount", boot)
            .put("issuedElapsedMs", issued)

        companion object {
            fun parse(row: JSONObject): Request {
                require(row.fields() == setOf("schema", "role", "nonce", "package", "signerSha256",
                    "generation", "authority", "bootCount", "issuedElapsedMs") &&
                    row.get("schema") == SCHEMA && row.get("role") == NexusCoreAnalysisContract.ROLE)
                return Request(row.getString("nonce"), Receiver(row.getString("package"), row.getString("signerSha256")),
                    row.nonnegative("generation"), row.nonnegative("authority"), row.nonnegative("bootCount"),
                    row.nonnegative("issuedElapsedMs"))
            }
        }
    }

    data class Receipt(val request: Request, val grantSha: String, val reviewerSha: String) {
        init { require(p.sha.matches(grantSha) && p.sha.matches(reviewerSha)) }

        fun approval() = NexusCoreAnalysisContract.Approval(grantSha, reviewerSha, request.receiver.pkg)
        fun encode() = JSONObject().put("request", request.encode()).put("grantSha256", grantSha)
            .put("reviewerSpkiSha256", reviewerSha)

        companion object {
            fun parse(row: JSONObject): Receipt {
                require(row.fields() == setOf("request", "grantSha256", "reviewerSpkiSha256"))
                return Receipt(Request.parse(row.getJSONObject("request")), row.getString("grantSha256"),
                    row.getString("reviewerSpkiSha256"))
            }
        }
    }
}
