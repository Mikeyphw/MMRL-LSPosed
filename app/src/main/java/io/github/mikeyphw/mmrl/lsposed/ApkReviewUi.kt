package io.github.mikeyphw.mmrl.lsposed

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun ApkReviewDialog(review: ApkReview, busy: Boolean, onDismiss: () -> Unit,
                             onApprove: (Set<String>) -> Unit) {
    val context = LocalContext.current
    var acknowledged by remember(review) { mutableStateOf(emptySet<String>()) }
    val identity = review.identity
    var canInstall by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    LaunchedEffect(Unit) { while (isActive) { canInstall = context.packageManager.canRequestPackageInstalls(); delay(500) } }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Review APK before installation") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(identity.packageName, style = MaterialTheme.typography.titleMedium)
            Text("Version ${identity.versionName} (${identity.versionCode}) · SDK ${identity.minSdk}–${identity.targetSdk}")
            Text("SHA-256 ${review.bytes.digest.hex}\n${review.bytes.bytes} bytes")
            Text("Signing certificate fingerprints (not publisher verification)")
            identity.signers.sorted().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("Requested permissions: ${identity.permissions.sorted().joinToString().ifEmpty { "None declared" }}")
            Text(if (identity.module) "Xposed module metadata detected" else "No recognized Xposed module metadata")
            review.risks.forEach { finding ->
                if (finding.acknowledgement) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Checkbox(checked = finding.code in acknowledged, enabled = !busy, onCheckedChange = { checked ->
                        acknowledged = if (checked) acknowledged + finding.code else acknowledged - finding.code
                    }, modifier = Modifier.testTag("apk_ack_${finding.code}"))
                    Text(finding.detail, Modifier.weight(1f))
                } else Text(finding.detail)
            }
            if (!canInstall) OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            }, enabled = !busy) { Text("Android install permission settings") }
            Text("Android will separately ask for installation confirmation. No scope or activation changes are made.")
        } },
        confirmButton = { TextButton(enabled = !busy && acknowledged == review.requiredAcknowledgements && canInstall,
            onClick = { onApprove(acknowledged) }, modifier = Modifier.testTag("apk_submit_reviewed")) { Text("Request Android confirmation") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel review") } })
}

@Composable
internal fun ApkBatchRow(row: ApkBatchItem, busy: Boolean, onQueue: () -> Unit,
                         onReview: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(row.source.name, style = MaterialTheme.typography.titleSmall)
        Text("Batch ${row.batch.take(8)} · ${row.state.name} · ${row.source.size / 1024} KiB")
        if (row.activityId.isNotEmpty()) Text("Activity ${row.activityId}", style = MaterialTheme.typography.labelSmall)
        if (row.packageName.isNotEmpty()) Text(row.packageName)
        when (row.state) {
            ApkBatchState.PLANNED, ApkBatchState.INTERRUPTED, ApkBatchState.DOWNLOAD_FAILED, ApkBatchState.CANCELLED -> OutlinedButton(onClick = onQueue, enabled = !busy) { Text("Queue / retry download") }
            ApkBatchState.READY, ApkBatchState.REVIEW_FAILED, ApkBatchState.INSTALL_FAILED -> OutlinedButton(onClick = onReview, enabled = !busy, modifier = Modifier.testTag("apk_batch_review")) { Text("Review this APK") }
            else -> Unit
        }
        if (row.state in setOf(ApkBatchState.PLANNED, ApkBatchState.INTERRUPTED, ApkBatchState.DOWNLOAD_FAILED, ApkBatchState.DOWNLOADING, ApkBatchState.READY, ApkBatchState.REVIEW_FAILED))
            OutlinedButton(onClick = onCancel, enabled = !busy) { Text("Cancel item") }
    }
}
