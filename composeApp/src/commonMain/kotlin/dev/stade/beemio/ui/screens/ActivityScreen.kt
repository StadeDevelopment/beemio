package dev.stade.beemio.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.TransferDirection
import dev.stade.beemio.ui.TransferStatus
import dev.stade.beemio.ui.TransferUi
import dev.stade.beemio.ui.components.CardSurface
import dev.stade.beemio.ui.components.formatBytes
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.theme.BeemColors

@Composable
fun ActivityScreen(state: BeemUiState, controller: BeemController, bottomPadding: Dp) {
    val strings = LocalStrings.current
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { ScreenTitle(strings.activityTitle) }
        if (state.transfers.isEmpty()) {
            item {
                CardSurface {
                    Text(strings.activityEmpty, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(state.transfers, key = { it.id }) { t -> TransferCard(t, onCancel = { controller.cancelTransfer(t.id) }) }
    }
}

@Composable
private fun TransferCard(t: TransferUi, onCancel: () -> Unit) {
    val strings = LocalStrings.current
    val active = t.status == TransferStatus.Waiting || t.status == TransferStatus.Transferring || t.status == TransferStatus.Resuming
    val (statusText, statusColor) = when (t.status) {
        TransferStatus.Waiting -> strings.statusWaiting to MaterialTheme.colorScheme.onSurfaceVariant
        TransferStatus.Transferring -> strings.statusTransferring to MaterialTheme.colorScheme.onSurface
        TransferStatus.Resuming -> strings.more.statusResuming to BeemColors.warning
        TransferStatus.Done -> strings.statusDone to BeemColors.online
        TransferStatus.Declined -> strings.statusDeclined to BeemColors.warning
        TransferStatus.Failed -> strings.statusFailed to BeemColors.danger
        TransferStatus.Cancelled -> strings.statusCancelled to MaterialTheme.colorScheme.onSurfaceVariant
    }
    CardSurface {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(40.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        if (t.direction == TransferDirection.Outgoing) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward,
                        null,
                        Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                val more = if (t.fileCount > 1) "  +${t.fileCount - 1}" else ""
                Text(t.firstName + more, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (if (t.direction == TransferDirection.Outgoing) strings.toPeer(t.peerLabel) else strings.fromPeer(t.peerLabel)) +
                        " · " + formatBytes(t.totalBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (active) {
                IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, strings.cancel, Modifier.size(18.dp)) }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (t.status == TransferStatus.Transferring || t.status == TransferStatus.Resuming) {
            LinearProgressIndicator(
                progress = { if (t.totalBytes == 0L) 1f else (t.bytesDone.toFloat() / t.totalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = MaterialTheme.colorScheme.onSurface,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                drawStopIndicator = {}
            )
            Spacer(Modifier.height(8.dp))
        }
        Row {
            Text(statusText, style = MaterialTheme.typography.labelMedium, color = statusColor, modifier = Modifier.weight(1f))
            if (t.status == TransferStatus.Transferring || t.status == TransferStatus.Resuming) {
                Text("${formatBytes(t.bytesDone)} / ${formatBytes(t.totalBytes)}", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (t.detail.isNotBlank()) {
            Text(when (t.detail) { "unreachable" -> strings.peerUnreachable; "retry" -> strings.beamRetry; "lan" -> strings.more.viaLan; else -> t.detail }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
    }
}
