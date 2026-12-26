package pl.przeor.photocleaner.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import pl.przeor.photocleaner.R

/**
 * Covers the screen while the app works: nothing else can be touched and Back does nothing until
 * the work is done or, with [onCancel], cancelled. The bar shows [done] of [total], or only that
 * something is going on as long as [total] is 0.
 */
@Composable
fun ProgressDialog(title: String, done: Int = 0, total: Int = 0, detail: String? = null, onCancel: (() -> Unit)? = null) {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = { if (onCancel != null) TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
        title = { Text(title) },
        text = {
            // The phone would put the app to sleep with the screen off.
            val view = LocalView.current
            DisposableEffect(view) {
                view.keepScreenOn = true
                onDispose { view.keepScreenOn = false }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (total == 0) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.progress, done, total))
                }
                detail?.let { Text(it) }
            }
        },
    )
}
