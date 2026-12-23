package com.remodex.mobile.ui.turn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.services.WorkspaceFileInfo
import com.remodex.mobile.services.WorkspaceFileTransferService
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val MAX_INLINE_PDF_PREVIEW_BYTES = 48L * 1024L * 1024L

internal fun isPdfFile(fileName: String?, mimeType: String? = null): Boolean {
    if (mimeType?.trim()?.equals("application/pdf", ignoreCase = true) == true) return true
    return fileName?.trim()?.endsWith(".pdf", ignoreCase = true) == true
}

internal fun pdfPreviewCacheFile(context: Context, path: String, revision: String?): File {
    val dir = File(context.cacheDir, "pdf-preview").apply { mkdirs() }
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$path|${revision.orEmpty()}".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(32)
    return File(dir, "$digest.pdf")
}

internal suspend fun loadPdfFileToCache(
    context: Context,
    transfers: WorkspaceFileTransferService,
    file: WorkspaceFileInfo,
    cwd: String?,
): File = withContext(Dispatchers.IO) {
    val target = pdfPreviewCacheFile(context, file.path, file.revision)
    if (target.isFile && target.length() == file.byteLength && target.length() > 0L) {
        return@withContext target
    }
    val temp = File(target.parentFile, "${target.name}.tmp")
    var succeeded = false
    try {
        FileOutputStream(temp).use { out ->
            transfers.copyTo(file, cwd, out) {}
        }
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        succeeded = true
        target
    } finally {
        if (!succeeded) temp.delete()
    }
}

private class PdfRenderHandle(
    val descriptor: ParcelFileDescriptor,
    val renderer: PdfRenderer,
    val mutex: Mutex = Mutex(),
) {
    val pageCount: Int get() = renderer.pageCount

    fun closeQuietly() {
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }
}

@Composable
internal fun WorkspacePdfPreview(
    pdfFile: File,
    modifier: Modifier = Modifier,
) {
    var handle by remember(pdfFile) { mutableStateOf<PdfRenderHandle?>(null) }
    var openError by remember(pdfFile) { mutableStateOf<String?>(null) }
    var zoomScale by remember(pdfFile) { mutableFloatStateOf(1f) }
    val listState = rememberLazyListState()

    LaunchedEffect(pdfFile) {
        openError = null
        val opened = withContext(Dispatchers.IO) {
            runCatching {
                val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    PdfRenderHandle(pfd, PdfRenderer(pfd))
                } catch (e: Exception) {
                    runCatching { pfd.close() }
                    throw e
                }
            }
        }
        opened.onSuccess { next ->
            handle?.closeQuietly()
            handle = next
        }.onFailure { err ->
            openError = err.message ?: err.javaClass.name
        }
    }

    DisposableEffect(pdfFile) {
        onDispose {
            handle?.closeQuietly()
            handle = null
        }
    }

    val currentHandle = handle
    if (openError != null) {
        Box(modifier = modifier.fillMaxWidth().heightIn(min = 140.dp), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.pdf_preview_open_failed, openError.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(16.dp),
            )
        }
        return
    }
    if (currentHandle == null) {
        Box(modifier = modifier.fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    val pageCount = currentHandle.pageCount
    if (pageCount <= 0) {
        Box(modifier = modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.pdf_preview_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    val currentPageIndex by remember(listState, pageCount) {
        derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, pageCount) }
    }
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.dp
    val basePageWidthDp = (screenWidthDp - 36.dp).coerceAtLeast(240.dp)
    val scaledPageWidthDp = basePageWidthDp * zoomScale
    val density = LocalDensity.current
    val targetBitmapWidthPx = remember(scaledPageWidthDp, density) {
        with(density) { scaledPageWidthDp.roundToPx() }.coerceIn(480, 2200)
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.pdf_preview_page_indicator, currentPageIndex, pageCount),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1f to "1x", 1.5f to "1.5x", 2f to "2x").forEach { (scale, label) ->
                    FilterChip(
                        selected = zoomScale == scale,
                        onClick = { zoomScale = scale },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }

        val hScroll = rememberScrollState()
        CompositionLocalProvider(LocalOverscrollFactory provides null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .then(if (zoomScale > 1f) Modifier.horizontalScroll(hScroll, overscrollEffect = null) else Modifier),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = if (zoomScale > 1f) Modifier.width(scaledPageWidthDp) else Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(count = pageCount, key = { index -> index }) { pageIndex ->
                        PdfRenderedPageCard(
                            handle = currentHandle,
                            pageIndex = pageIndex,
                            targetWidthPx = targetBitmapWidthPx,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfRenderedPageCard(
    handle: PdfRenderHandle,
    pageIndex: Int,
    targetWidthPx: Int,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember(handle, pageIndex, targetWidthPx) { mutableStateOf<Bitmap?>(null) }
    var aspectRatio by remember(handle, pageIndex) { mutableFloatStateOf(0.707f) }

    LaunchedEffect(handle, pageIndex, targetWidthPx) {
        val rendered = withContext(Dispatchers.IO) {
            handle.mutex.withLock {
                runCatching {
                    handle.renderer.openPage(pageIndex).use { page ->
                        val ratio = if (page.height > 0) page.width.toFloat() / page.height.toFloat() else 0.707f
                        val width = targetWidthPx.coerceAtLeast(360)
                        val height = (width / ratio).toInt().coerceIn(360, 3600)
                        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(out)
                        canvas.drawColor(AndroidColor.WHITE)
                        page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        out to ratio
                    }
                }.getOrNull()
            }
        }
        if (rendered != null) {
            bitmap = rendered.first
            aspectRatio = rendered.second
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = Color.White,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        val currentBitmap = bitmap
        if (currentBitmap != null) {
            Image(
                bitmap = currentBitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.pdf_preview_page_desc, pageIndex + 1),
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth().aspectRatio(aspectRatio.coerceIn(0.4f, 2.5f)),
            )
        } else {
            Box(
                modifier = Modifier.fillMaxWidth().aspectRatio(aspectRatio.coerceIn(0.4f, 2.5f)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(strokeWidth = 2.dp)
            }
        }
    }
}
