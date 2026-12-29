package com.example.image

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.R
import com.example.ai.GeneratedImageResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

private val IMAGE_STYLES = listOf("Realistic", "Cinematic", "Anime", "3D Render", "Poster", "Logo", "Minimal", "None")
private val ASPECT_RATIOS = listOf("1:1", "16:9", "9:16", "4:3")

private data class SavedImageEntry(
    val file: File,
    val bitmap: Bitmap
)

/**
 * Nano Banana Image Generation & Editing Studio powered by the user's pasted API token.
 * Zero broad storage permissions: uses Photo Picker, MediaStore.Images, and FileProvider.
 */
@Composable
fun ImageStudioScreen(
    hasCustomApiToken: Boolean,
    onGenerateImage: suspend (prompt: String, style: String, aspectRatio: String, referenceImage: Bitmap?) -> Result<GeneratedImageResult>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val galleryDir = remember(context) {
        File(context.filesDir, "generated_images").apply { mkdirs() }
    }

    var prompt by rememberSaveable { mutableStateOf("") }
    var selectedStyle by rememberSaveable { mutableStateOf("Realistic") }
    var selectedRatio by rememberSaveable { mutableStateOf("1:1") }
    var referenceBitmap by remember { mutableStateOf<Bitmap?>(null) }

    var isGenerating by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var currentBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var currentBytes by remember { mutableStateOf<ByteArray?>(null) }
    var currentMime by remember { mutableStateOf("image/png") }
    var currentCaption by remember { mutableStateOf("") }
    var savedEntries by remember { mutableStateOf<List<SavedImageEntry>>(emptyList()) }

    fun loadGallery() {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                galleryDir.listFiles()
                    ?.filter { it.isFile && (it.name.endsWith(".png") || it.name.endsWith(".jpg")) }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(12)
                    ?.mapNotNull { f ->
                        val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
                        if (bmp != null) SavedImageEntry(f, bmp) else null
                    }
                    .orEmpty()
            }
            savedEntries = loaded
        }
    }

    LaunchedEffect(Unit) { loadGallery() }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val bmp = withContext(Dispatchers.IO) { decodeSafeBitmap(context, uri, 1024) }
                if (bmp != null) {
                    referenceBitmap = bmp
                } else {
                    Toast.makeText(context, "Could not load reference photo.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("image_studio_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Icon(
                imageVector = Icons.Filled.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.image_studio_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (hasCustomApiToken) {
                        stringResource(R.string.image_studio_subtitle_ready)
                    } else {
                        stringResource(R.string.image_studio_subtitle_needs_token)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasCustomApiToken) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                )
            }
        }

        if (!hasCustomApiToken) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Connect Cloud Service or add an optional API token in Raj Dev Profile to generate and edit images.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // Prompt Card
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("Image prompt or edit instruction") },
                    placeholder = { Text("e.g. Neon portrait in Assam hills at night, ultra sharp") },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("image_studio_prompt_input")
                )

                // Style Chips
                Text(
                    text = "STYLE",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IMAGE_STYLES.forEach { style ->
                        FilterChip(
                            selected = style == selectedStyle,
                            onClick = { selectedStyle = style },
                            label = { Text(style, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // Aspect Ratio Chips
                Text(
                    text = "ASPECT RATIO",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ASPECT_RATIOS.forEach { ratio ->
                        FilterChip(
                            selected = ratio == selectedRatio,
                            onClick = { selectedRatio = ratio },
                            label = { Text(ratio, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // Optional Reference Photo for Nano Banana Editing
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("image_studio_pick_ref_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AddPhotoAlternate,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (referenceBitmap == null) "Reference Photo" else "Change Photo")
                    }

                    referenceBitmap?.let { refBmp ->
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp))
                        ) {
                            Image(
                                bitmap = refBmp.asImageBitmap(),
                                contentDescription = "Reference photo",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        IconButton(onClick = { referenceBitmap = null }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Remove reference photo",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                Button(
                    onClick = {
                        val clean = prompt.trim()
                        if (clean.isBlank() || isGenerating) return@Button
                        isGenerating = true
                        errorMessage = null
                        scope.launch {
                            val res = onGenerateImage(clean, selectedStyle, selectedRatio, referenceBitmap)
                            res.onSuccess { generated ->
                                currentBitmap = generated.bitmap
                                currentBytes = generated.bytes
                                currentMime = generated.mimeType
                                currentCaption = generated.caption
                                withContext(Dispatchers.IO) {
                                    val ext = if (generated.mimeType.contains("jpeg")) "jpg" else "png"
                                    val outFile = File(galleryDir, "img_${System.currentTimeMillis()}.$ext")
                                    outFile.writeBytes(generated.bytes)
                                }
                                loadGallery()
                            }.onFailure { err ->
                                errorMessage = err.localizedMessage ?: "Could not generate image."
                            }
                            isGenerating = false
                        }
                    },
                    enabled = !isGenerating && prompt.isNotBlank() && hasCustomApiToken,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("image_studio_generate_button")
                ) {
                    if (isGenerating) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Generating with Nano Banana…")
                    } else {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (referenceBitmap == null) "Generate Image" else "Edit / Remix Image")
                    }
                }
            }
        }

        AnimatedVisibility(visible = !errorMessage.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // Result Display Card
        currentBitmap?.let { bmp ->
            val ratioFloat = when (selectedRatio) {
                "16:9" -> 16f / 9f
                "9:16" -> 9f / 16f
                "4:3" -> 4f / 3f
                else -> 1f
            }
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Generated image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(ratioFloat.coerceIn(0.6f, 1.8f))
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    )
                    if (currentCaption.isNotBlank()) {
                        Text(
                            text = currentCaption,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val bytes = currentBytes ?: bitmapToPngBytes(bmp)
                                val ok = saveImageToGallery(context, bytes, currentMime)
                                Toast.makeText(
                                    context,
                                    if (ok) "Saved to Pictures/RajDevAI" else "Could not save image.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("image_studio_save_button")
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save")
                        }
                        FilledTonalButton(
                            onClick = {
                                val bytes = currentBytes ?: bitmapToPngBytes(bmp)
                                shareImageBytes(context, bytes, currentMime)
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("image_studio_share_button")
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Share")
                        }
                        IconButton(
                            onClick = {
                                referenceBitmap = bmp
                                Toast.makeText(context, "Loaded as reference photo for editing", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.testTag("image_studio_edit_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = "Use as reference",
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }
        }

        // Saved Creations Strip
        if (savedEntries.isNotEmpty()) {
            Text(
                text = "RECENT CREATIONS",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                savedEntries.forEach { entry ->
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                            .clickable {
                                currentBitmap = entry.bitmap
                                currentBytes = runCatching { entry.file.readBytes() }.getOrNull()
                                currentMime = if (entry.file.name.endsWith(".jpg")) "image/jpeg" else "image/png"
                                currentCaption = ""
                            }
                    ) {
                        Image(
                            bitmap = entry.bitmap.asImageBitmap(),
                            contentDescription = "Saved creation",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        IconButton(
                            onClick = {
                                entry.file.delete()
                                loadGallery()
                            },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Delete creation",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

private fun bitmapToPngBytes(bmp: Bitmap): ByteArray {
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
    return out.toByteArray()
}

private fun saveImageToGallery(context: Context, bytes: ByteArray, mimeType: String): Boolean {
    return try {
        val ext = if (mimeType.contains("jpeg")) "jpg" else "png"
        val fileName = "rajdev_img_${System.currentTimeMillis()}.$ext"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/RajDevAI")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            true
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "RajDevAI")
            dir.mkdirs()
            File(dir, fileName).writeBytes(bytes)
            true
        }
    } catch (_: Exception) {
        false
    }
}

private fun shareImageBytes(context: Context, bytes: ByteArray, mimeType: String) {
    try {
        val ext = if (mimeType.contains("jpeg")) "jpg" else "png"
        val shareDir = File(context.cacheDir, "generated_images").apply { mkdirs() }
        val file = File(shareDir, "rajdev_share_${System.currentTimeMillis()}.$ext")
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share image"))
    } catch (_: Exception) {
        Toast.makeText(context, "Could not share image.", Toast.LENGTH_SHORT).show()
    }
}

private fun decodeSafeBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? {
    return try {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val src = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxDim = maxOf(info.size.width, info.size.height)
                if (maxDim > maxSide) {
                    val scale = maxSide.toFloat() / maxDim.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > maxSide * 2) sample *= 2
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } ?: return null

        val largest = maxOf(decoded.width, decoded.height)
        if (largest <= maxSide) return decoded
        val scale = maxSide.toFloat() / largest.toFloat()
        val resized = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (resized !== decoded) decoded.recycle()
        resized
    } catch (_: Exception) {
        null
    }
}
