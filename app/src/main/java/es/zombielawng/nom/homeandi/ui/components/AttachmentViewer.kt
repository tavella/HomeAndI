package es.zombielawng.nom.homeandi.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.util.DocumentTextExtractor
import es.zombielawng.nom.homeandi.util.FileDownloadHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

/** Zoom limits (iOS parity: UIScrollView minimumZoomScale 1, maximumZoomScale 6). */
private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 3f

/**
 * Full-screen attachment viewer (Phase 3.5):
 *  - images: pinch-zoom 1x-6x, double-tap 3x at point, HUD (zoom -/%/+/fit),
 *    share, save to device, copy URI
 *  - documents: extracted-text preview, share/copy of the text
 */
@Composable
fun AttachmentViewer(
    record: AttachmentRecord,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }

    val isDocument = !record.isImage
    val documentText = record.extractedText

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Scaffold(
            containerColor = if (isDocument) MaterialTheme.colorScheme.surface else Color.Black.copy(alpha = 0.9f),
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = barTint(isDocument))
                    }

                    Row {
                        if (isDocument && !documentText.isNullOrBlank()) {
                            IconButton(onClick = { copyTextToClipboard(context, documentText) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Text", tint = barTint(isDocument))
                            }
                        } else {
                            IconButton(onClick = { copyToClipboard(context, record.path) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy URI", tint = barTint(isDocument))
                            }
                        }

                        IconButton(onClick = { shareAttachment(context, record) }) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share", tint = barTint(isDocument))
                        }

                        IconButton(
                            onClick = {
                                scope.launch {
                                    isSaving = true
                                    saveToDevice(context, record)
                                    isSaving = false
                                }
                            },
                            enabled = !isSaving && record.path.isNotBlank()
                        ) {
                            if (isSaving) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), color = barTint(isDocument), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Download, contentDescription = "Save to Device", tint = barTint(isDocument))
                            }
                        }
                    }
                }
            }
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                if (isDocument) {
                    DocumentTextView(text = documentText, path = record.path)
                } else {
                    ZoomableImageView(path = record.path)
                }
            }
        }
    }
}

@Composable
private fun barTint(isDocument: Boolean): Color =
    if (isDocument) MaterialTheme.colorScheme.onSurface else Color.White

// ---------------------------------------------------------------------------
// Image: pinch/double-tap zoom + HUD
// ---------------------------------------------------------------------------

@Composable
private fun ZoomableImageView(path: String) {
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    fun clampOffset(candidate: Offset, newScale: Float, width: Int, height: Int): Offset {
        if (newScale <= 1f) return Offset.Zero
        val maxX = (newScale - 1f) * width / 2f
        val maxY = (newScale - 1f) * height / 2f
        return Offset(
            candidate.x.coerceIn(-maxX, maxX),
            candidate.y.coerceIn(-maxY, maxY)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoomChange, _ ->
                    val newScale = (scale * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
                    offset = clampOffset(offset + pan, newScale, size.width, size.height)
                    scale = newScale
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { pos ->
                        if (scale > 1.1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            // Zoom to 3x keeping the tapped point under the finger.
                            val center = Offset(size.width / 2f, size.height / 2f)
                            scale = DOUBLE_TAP_ZOOM
                            offset = clampOffset((center - pos) * (DOUBLE_TAP_ZOOM - 1f), scale, size.width, size.height)
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(path)
                .crossfade(true)
                .build(),
            contentDescription = "Attachment Image",
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y
                ),
            contentScale = ContentScale.Fit
        )

        // HUD: zoom -, percentage, zoom +, fit
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            shape = RoundedCornerShape(24.dp),
            color = Color.Black.copy(alpha = 0.6f)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    val newScale = (scale - 0.5f).coerceAtLeast(MIN_ZOOM)
                    scale = newScale
                    if (newScale == 1f) offset = Offset.Zero
                }) {
                    Icon(Icons.Rounded.Remove, contentDescription = "Zoom out", tint = Color.White)
                }
                Text(
                    text = "${(scale * 100).toInt()}%",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.width(52.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                IconButton(onClick = {
                    scale = (scale + 0.5f).coerceAtMost(MAX_ZOOM)
                }) {
                    Icon(Icons.Rounded.Add, contentDescription = "Zoom in", tint = Color.White)
                }
                IconButton(onClick = {
                    scale = 1f
                    offset = Offset.Zero
                }) {
                    Icon(Icons.Rounded.FitScreen, contentDescription = "Fit", tint = Color.White)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Document: extracted text preview
// ---------------------------------------------------------------------------

@Composable
private fun DocumentTextView(text: String?, path: String) {
    val scrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(20.dp)
    ) {
        val body = when {
            !text.isNullOrBlank() -> text
            path.isNotBlank() -> DocumentTextExtractor.BINARY_FALLBACK
            else -> "No text content available."
        }
        Text(
            text = body,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// ---------------------------------------------------------------------------
// Actions
// ---------------------------------------------------------------------------

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText("Attachment Path", text)
    clipboard.setPrimaryClip(clip)
    Toast.makeText(context, "Path copied to clipboard", Toast.LENGTH_SHORT).show()
}

private fun copyTextToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText("Attachment Text", text)
    clipboard.setPrimaryClip(clip)
    Toast.makeText(context, "Text copied to clipboard", Toast.LENGTH_SHORT).show()
}

/** Phase 3.5: share the attachment to other apps via ACTION_SEND. */
private fun shareAttachment(context: Context, record: AttachmentRecord) {
    try {
        val intent = Intent(Intent.ACTION_SEND)

        val fileUri: Uri? = when {
            record.path.startsWith("content://") -> Uri.parse(record.path)
            record.path.isNotBlank() -> {
                val file = File(record.path)
                if (file.exists()) {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                } else null
            }
            else -> null
        }

        when {
            fileUri != null -> {
                intent.type = FileDownloadHelper.getMimeType(record.path) ?: "*/*"
                intent.putExtra(Intent.EXTRA_STREAM, fileUri)
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            !record.extractedText.isNullOrBlank() -> {
                intent.setType("text/plain")
                intent.putExtra(Intent.EXTRA_TEXT, record.extractedText)
            }
            else -> {
                Toast.makeText(context, "Nothing to share", Toast.LENGTH_SHORT).show()
                return
            }
        }

        context.startActivity(Intent.createChooser(intent, "Share attachment"))
    } catch (e: Exception) {
        Toast.makeText(context, "Could not share: ${e.message}", Toast.LENGTH_LONG).show()
    }
}

private suspend fun saveToDevice(context: Context, record: AttachmentRecord) {
    if (record.path.isBlank()) {
        Toast.makeText(context, "Nothing to save", Toast.LENGTH_SHORT).show()
        return
    }
    withContext(Dispatchers.IO) {
        try {
            val loader = context.imageLoader
            val request = ImageRequest.Builder(context)
                .data(record.path)
                .build()

            val result = loader.execute(request)
            if (result is SuccessResult) {
                val bitmap = (result.drawable as BitmapDrawable).bitmap
                val filename = "HomeAndI_Attachment_${System.currentTimeMillis()}.jpg"

                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                }

                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                } else {
                    // Fallback for older versions - save to Pictures
                    val legacyValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    }
                    context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, legacyValues)
                }

                if (uri != null) {
                    val outputStream: OutputStream? = context.contentResolver.openOutputStream(uri)
                    outputStream?.use {
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Saved successfully", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Failed to save: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}