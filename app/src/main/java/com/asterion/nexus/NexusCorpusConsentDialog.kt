package com.asterion.nexus

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/** Compatibility route for older saved UI state; no per-collection grant
 * creation or revocation is required for embedded Asterion library reads. */
@Composable
internal fun NexusCorpusConsentDialog(partner:NexusPartnerBridge.Partner,onClose:()->Unit){
    AlertDialog(onDismissRequest=onClose,title={Text("Library read access")},
        text={Text("Embedded Asterion automatically reads every connected Nexus Library source. Manage actual storage connections in Library; file writes and external transfers have separate authorization.")},
        confirmButton={TextButton(onClick=onClose){Text("Done")}})
}
