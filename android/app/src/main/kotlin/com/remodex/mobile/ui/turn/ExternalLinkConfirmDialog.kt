package com.remodex.mobile.ui.turn

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.CodeFontFamily
import com.remodex.mobile.ui.theme.RemodexAlertDialog
import kotlinx.coroutines.launch

internal val LocalConfirmExternalLink = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun ExternalLinkConfirmDialog(
    url: String,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val isMail = url.startsWith("mailto:", ignoreCase = true)
    RemodexAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (isMail) R.string.external_link_dialog_title_mail else R.string.external_link_dialog_title_web,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onOpen() }) {
                Text(stringResource(R.string.external_link_dialog_open))
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(ClipData.newPlainText("link", url).toClipEntry())
                        onDismiss()
                    }
                },
            ) {
                Text(stringResource(R.string.external_link_dialog_copy))
            }
        },
    )
}
