package com.example.code

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val MAX_CODE_LINES = 10_000
private val CODE_LANGUAGES = listOf("Kotlin", "Python", "JavaScript", "HTML/CSS", "C/C++", "JSON", "Auto")

private data class GeneratedProjectFile(
    val fileName: String,
    val content: String,
    val lineCount: Int
)

/**
 * Fast device-local 10,000-line Code Studio IDE saved under filesDir/code_studio/.
 * Supports single-file editing AND multi-file AI project generation with individual
 * file download links (MediaStore Downloads) and one-tap ZIP export & share.
 */
@Composable
fun CodeStudioScreen(
    isAiBusy: Boolean,
    hasCustomApiToken: Boolean = false,
    onRequestAiAssist: suspend (language: String, instruction: String, codeContext: String, projectMode: Boolean) -> Result<String>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioDir = remember(context) {
        File(context.filesDir, "code_studio").apply { mkdirs() }
    }

    var fileNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var activeFileName by rememberSaveable { mutableStateOf("main.kt") }
    var codeText by remember { mutableStateOf("") }
    var selectedLanguage by rememberSaveable { mutableStateOf("Kotlin") }
    var projectMode by rememberSaveable { mutableStateOf(true) }
    var aiInstruction by rememberSaveable { mutableStateOf("") }
    var aiResult by remember { mutableStateOf<String?>(null) }
    var aiError by remember { mutableStateOf<String?>(null) }
    var generatedFiles by remember { mutableStateOf<List<GeneratedProjectFile>>(emptyList()) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var newFileNameInput by remember { mutableStateOf("") }
    var showJumpDialog by remember { mutableStateOf(false) }
    var jumpLineInput by remember { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    val editorVerticalScroll = rememberScrollState()
    val editorHorizontalScroll = rememberScrollState()

    val lineCount by remember {
        derivedStateOf {
            if (codeText.isEmpty()) 1 else codeText.count { it == '\n' } + 1
        }
    }

    val gutterText = remember(lineCount) {
        buildString(lineCount * 6) {
            for (i in 1..lineCount) {
                if (i > 1) append('\n')
                append(i)
            }
        }
    }

    val gutterWidth = remember(lineCount) {
        when {
            lineCount >= 10_000 -> 50.dp
            lineCount >= 1_000 -> 44.dp
            lineCount >= 100 -> 36.dp
            else -> 28.dp
        }
    }

    fun loadFileListAndEnsureDefault(preferFile: String? = null) {
        val list = studioDir.listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
        if (list.isEmpty()) {
            val defaultFile = File(studioDir, "main.kt")
            if (!defaultFile.exists()) {
                defaultFile.writeText(
                    "// Raj Dev Code Studio — up to 10,000 lines saved locally on this device.\n" +
                        "fun main() {\n    println(\"Hello from Raj Dev!\")\n}\n"
                )
            }
            fileNames = listOf("main.kt")
            activeFileName = "main.kt"
            codeText = defaultFile.readText()
        } else {
            fileNames = list
            val chosen = when {
                preferFile != null && preferFile in list -> preferFile
                activeFileName in list -> activeFileName
                else -> list.first()
            }
            activeFileName = chosen
            codeText = runCatching { File(studioDir, chosen).readText() }.getOrDefault("")
        }
    }

    LaunchedEffect(Unit) { loadFileListAndEnsureDefault() }

    fun enforceLineCap(raw: String): Pair<String, Boolean> {
        var newlines = 0
        for (i in raw.indices) {
            if (raw[i] == '\n') {
                newlines++
                if (newlines >= MAX_CODE_LINES) {
                    return raw.substring(0, i) to true
                }
            }
        }
        return raw to false
    }

    fun saveActiveFile(showToast: Boolean = true) {
        scope.launch {
            val (capped, wasTrimmed) = enforceLineCap(codeText)
            val savedLines = if (capped.isEmpty()) 1 else capped.count { it == '\n' } + 1
            withContext(Dispatchers.IO) {
                File(studioDir, sanitizeSafeFileName(activeFileName)).writeText(capped)
            }
            if (wasTrimmed) {
                codeText = capped
                statusBanner = "Trimmed to the 10,000-line workspace limit."
            } else {
                statusBanner = "Saved $activeFileName locally ($savedLines lines)"
            }
            if (showToast) {
                Toast.makeText(context, "Saved $activeFileName", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openFile(name: String) {
        scope.launch {
            val safe = sanitizeSafeFileName(name)
            val content = withContext(Dispatchers.IO) {
                runCatching { File(studioDir, safe).readText() }.getOrDefault("")
            }
            activeFileName = safe
            codeText = content
            selectedLanguage = inferLanguageFromName(safe)
            statusBanner = null
            editorVerticalScroll.scrollTo(0)
            editorHorizontalScroll.scrollTo(0)
        }
    }

    fun deleteActiveFile() {
        val target = File(studioDir, sanitizeSafeFileName(activeFileName))
        if (target.exists()) target.delete()
        loadFileListAndEnsureDefault()
        Toast.makeText(context, "Deleted file", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Top IDE Header Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("code_studio_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Icon(
                imageVector = Icons.Filled.Code,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.code_studio_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$lineCount / 10,000 lines${if (hasCustomApiToken) " · Token Active" else " · Local"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (lineCount >= MAX_CODE_LINES) {
                        MaterialTheme.colorScheme.error
                    } else if (hasCustomApiToken) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = {
                    val filesToZip = studioDir.listFiles()?.filter { it.isFile }.orEmpty()
                    if (filesToZip.isEmpty()) {
                        Toast.makeText(context, "No files to export.", Toast.LENGTH_SHORT).show()
                        return@IconButton
                    }
                    scope.launch {
                        val savedName = withContext(Dispatchers.IO) {
                            exportWorkspaceZipToDownloads(context, filesToZip)
                        }
                        if (savedName != null) {
                            statusBanner = "ZIP saved to Downloads/RajDevCode/$savedName"
                            Toast.makeText(context, "Saved $savedName to Downloads", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "Could not export ZIP.", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                modifier = Modifier.testTag("code_studio_export_zip_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.FolderZip,
                    contentDescription = "Download workspace as ZIP",
                    tint = MaterialTheme.colorScheme.tertiary
                )
            }
            IconButton(
                onClick = {
                    jumpLineInput = ""
                    showJumpDialog = true
                },
                modifier = Modifier.testTag("code_studio_jump_line_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.FormatListNumbered,
                    contentDescription = "Jump to line",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = { saveActiveFile(true) },
                modifier = Modifier.testTag("code_studio_save_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Save,
                    contentDescription = "Save file",
                    tint = MaterialTheme.colorScheme.secondary
                )
            }
            IconButton(
                onClick = {
                    copyToClipboard(context, codeText)
                    Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.testTag("code_studio_copy_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "Copy code",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        // File Tabs Strip + New / Download Active / Clear / Delete
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            fileNames.forEach { name ->
                FilterChip(
                    selected = name == activeFileName,
                    onClick = { openFile(name) },
                    label = {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier.testTag("code_file_chip_$name")
                )
            }
            FilledTonalButton(
                onClick = {
                    newFileNameInput = ""
                    showNewFileDialog = true
                },
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.testTag("code_new_file_button")
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("New", style = MaterialTheme.typography.labelMedium)
            }
            IconButton(
                onClick = {
                    val saved = saveTextFileToDownloads(context, activeFileName, codeText)
                    Toast.makeText(
                        context,
                        if (saved) "Saved to Downloads/RajDevCode/$activeFileName" else "Could not download file.",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                modifier = Modifier.testTag("code_download_active_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = "Download active file",
                    tint = MaterialTheme.colorScheme.tertiary
                )
            }
            IconButton(
                onClick = { shareCodeFile(context, activeFileName, codeText) },
                modifier = Modifier.testTag("code_studio_share_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = "Share active file",
                    tint = MaterialTheme.colorScheme.secondary
                )
            }
            if (codeText.isNotEmpty()) {
                IconButton(
                    onClick = { showClearConfirm = true },
                    modifier = Modifier.testTag("code_clear_file_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.ClearAll,
                        contentDescription = "Clear editor content",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (fileNames.size > 1) {
                IconButton(
                    onClick = { deleteActiveFile() },
                    modifier = Modifier.testTag("code_delete_file_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Delete active file",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // Language & Mode Pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = projectMode,
                onClick = { projectMode = !projectMode },
                label = {
                    Text(
                        text = if (projectMode) "Build Project (Multi-File)" else "Single File Mode",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                },
                modifier = Modifier.testTag("code_project_mode_chip")
            )
            CODE_LANGUAGES.forEach { lang ->
                FilterChip(
                    selected = lang == selectedLanguage,
                    onClick = { selectedLanguage = lang },
                    label = { Text(lang, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        if (!statusBanner.isNullOrBlank()) {
            Text(
                text = statusBanner.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        // Generated Multi-File Download Cards (when AI created project files)
        AnimatedVisibility(visible = generatedFiles.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Generated Project Files (${generatedFiles.size})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilledTonalButton(
                                onClick = {
                                    scope.launch {
                                        val pairs = generatedFiles.map { it.fileName to it.content }
                                        val zipName = withContext(Dispatchers.IO) {
                                            exportPairsZipToDownloads(context, pairs)
                                        }
                                        if (zipName != null) {
                                            Toast.makeText(context, "Saved $zipName to Downloads/RajDevCode", Toast.LENGTH_LONG).show()
                                            statusBanner = "Saved project ZIP: Downloads/RajDevCode/$zipName"
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("code_download_all_zip_button")
                            ) {
                                Icon(Icons.Filled.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("ZIP All", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(onClick = { generatedFiles = emptyList() }) {
                                Text("Hide", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        generatedFiles.forEach { gf ->
                            Surface(
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.InsertDriveFile,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column {
                                        Text(
                                            text = gf.fileName,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "${gf.lineCount} lines",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(onClick = { openFile(gf.fileName) }) {
                                        Text("Open", style = MaterialTheme.typography.labelSmall)
                                    }
                                    IconButton(
                                        onClick = {
                                            val ok = saveTextFileToDownloads(context, gf.fileName, gf.content)
                                            Toast.makeText(
                                                context,
                                                if (ok) "Saved ${gf.fileName} to Downloads/RajDevCode" else "Download failed.",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Download,
                                            contentDescription = "Download ${gf.fileName}",
                                            tint = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(onClick = { shareCodeFile(context, gf.fileName, gf.content) }) {
                                        Icon(
                                            imageVector = Icons.Filled.Share,
                                            contentDescription = "Share ${gf.fileName}",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Synchronized 10,000-Line IDE Editor (Single Gutter Text + Horizontal Code Scroll)
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f)),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(editorVerticalScroll)
            ) {
                Box(
                    modifier = Modifier
                        .width(gutterWidth)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                        .padding(start = 4.dp, end = 6.dp, top = 12.dp, bottom = 24.dp)
                ) {
                    Text(
                        text = gutterText,
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 19.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            textAlign = TextAlign.End
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(editorHorizontalScroll)
                        .padding(start = 10.dp, end = 16.dp, top = 12.dp, bottom = 24.dp)
                ) {
                    BasicTextField(
                        value = codeText,
                        onValueChange = { updated ->
                            val (capped, trimmed) = enforceLineCap(updated)
                            codeText = capped
                            if (trimmed) {
                                statusBanner = "Maximum 10,000 lines reached for this page."
                            }
                        },
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 19.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        decorationBox = { innerTextField ->
                            Box(modifier = Modifier.widthIn(min = 280.dp)) {
                                if (codeText.isEmpty()) {
                                    Text(
                                        text = "Write or paste up to 10,000 lines of code here…",
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            lineHeight = 19.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                        )
                                    )
                                }
                                innerTextField()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("code_editor_input")
                    )
                }
            }
        }

        // Single-File AI Result Panel (when AI didn't emit multi-file markers)
        AnimatedVisibility(visible = !aiError.isNullOrBlank() || !aiResult.isNullOrBlank()) {
            Surface(
                color = if (!aiError.isNullOrBlank()) MaterialTheme.colorScheme.errorContainer
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(
                    1.dp,
                    if (!aiError.isNullOrBlank()) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!aiError.isNullOrBlank()) {
                        Text(
                            text = aiError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    } else {
                        val output = aiResult.orEmpty()
                        Text(
                            text = "AI Code Suggestion",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = output,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .verticalScroll(rememberScrollState())
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = {
                                    val cleaned = stripMarkdownFence(output)
                                    val (capped, _) = enforceLineCap(
                                        if (codeText.isBlank()) cleaned else "$codeText\n\n$cleaned"
                                    )
                                    codeText = capped
                                    aiResult = null
                                    saveActiveFile(false)
                                }
                            ) {
                                Text("Append", style = MaterialTheme.typography.labelMedium)
                            }
                            Button(
                                onClick = {
                                    val (capped, _) = enforceLineCap(stripMarkdownFence(output))
                                    codeText = capped
                                    aiResult = null
                                    saveActiveFile(false)
                                }
                            ) {
                                Text("Replace", style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(onClick = { aiResult = null }) {
                                Text("Close")
                            }
                        }
                    }
                }
            }
        }

        // AI Coding & Multi-File Project Builder Dock
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = aiInstruction,
                    onValueChange = { aiInstruction = it },
                    placeholder = {
                        Text(
                            if (projectMode) "Build a project (e.g. login page HTML/CSS/JS)…"
                            else "Ask AI to write, fix, or explain code…",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("code_ai_instruction_input")
                )
                Button(
                    onClick = {
                        val prompt = aiInstruction.trim()
                        if (prompt.isBlank() || isAiBusy) return@Button
                        aiError = null
                        aiResult = null
                        scope.launch {
                            val res = onRequestAiAssist(selectedLanguage, prompt, codeText, projectMode)
                            res.onSuccess { text ->
                                aiInstruction = ""
                                val parsed = parseMultiFileOutput(text)
                                if (parsed.isNotEmpty()) {
                                    withContext(Dispatchers.IO) {
                                        parsed.forEach { gf ->
                                            File(studioDir, gf.fileName).writeText(gf.content)
                                        }
                                    }
                                    generatedFiles = parsed
                                    loadFileListAndEnsureDefault(preferFile = parsed.first().fileName)
                                    statusBanner = "Created ${parsed.size} downloadable project file(s)!"
                                    Toast.makeText(context, "Created ${parsed.size} files — tap ZIP All or Download!", Toast.LENGTH_SHORT).show()
                                } else {
                                    aiResult = text
                                }
                            }.onFailure { err ->
                                aiError = err.localizedMessage ?: "Code assist failed. Check your API token in Raj Dev Profile."
                            }
                        }
                    },
                    enabled = !isAiBusy && aiInstruction.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("code_ai_generate_button")
                ) {
                    if (isAiBusy) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "Generate code",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (projectMode) "Build" else "Assist", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }

    if (showNewFileDialog) {
        AlertDialog(
            onDismissRequest = { showNewFileDialog = false },
            title = { Text("Create New Code File") },
            text = {
                OutlinedTextField(
                    value = newFileNameInput,
                    onValueChange = { newFileNameInput = it },
                    label = { Text("File name (e.g. app.py, index.html)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val safe = sanitizeSafeFileName(newFileNameInput)
                        val file = File(studioDir, safe)
                        if (!file.exists()) file.writeText("")
                        showNewFileDialog = false
                        fileNames = (fileNames + safe).distinct().sorted()
                        openFile(safe)
                    }
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFileDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showJumpDialog) {
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            title = { Text("Jump to Line") },
            text = {
                OutlinedTextField(
                    value = jumpLineInput,
                    onValueChange = { input -> jumpLineInput = input.filter { it.isDigit() }.take(5) },
                    label = { Text("Line number (1 – $lineCount)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = jumpLineInput.toIntOrNull()?.coerceIn(1, lineCount) ?: 1
                        showJumpDialog = false
                        scope.launch {
                            val ratio = if (lineCount <= 1) 0f else (target - 1).toFloat() / (lineCount - 1).toFloat()
                            val targetPx = (editorVerticalScroll.maxValue * ratio).toInt()
                            editorVerticalScroll.animateScrollTo(targetPx)
                            statusBanner = "Jumped to line $target of $lineCount"
                        }
                    }
                ) { Text("Go") }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear $activeFileName?") },
            text = { Text("This clears the current editor content. Remember to save if you want to overwrite the saved file.") },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        codeText = ""
                        statusBanner = "Editor cleared."
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

private fun sanitizeSafeFileName(raw: String): String {
    val leaf = raw.trim().replace('\\', '/').substringAfterLast('/')
    val cleaned = leaf.replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
        .replace(Regex("""\.{2,}"""), "_")
        .trim('.')
    return cleaned.ifBlank { "file_${System.currentTimeMillis()}.txt" }.take(64)
}

private fun parseMultiFileOutput(raw: String): List<GeneratedProjectFile> {
    val regex = Regex("""===FILE:\s*([^\r\n=]+?)\s*===\s*\r?\n([\s\S]*?)\r?\n===END_FILE===""")
    val matches = regex.findAll(raw).toList()
    if (matches.isEmpty()) return emptyList()
    return matches.map { m ->
        val safeName = sanitizeSafeFileName(m.groupValues[1])
        val content = stripMarkdownFence(m.groupValues[2])
        val lines = if (content.isEmpty()) 1 else content.count { it == '\n' } + 1
        GeneratedProjectFile(fileName = safeName, content = content, lineCount = lines)
    }.distinctBy { it.fileName }
}

private fun saveTextFileToDownloads(context: Context, fileName: String, content: String): Boolean {
    return try {
        val safeName = sanitizeSafeFileName(fileName)
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/RajDevCode")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            true
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "RajDevCode")
            dir.mkdirs()
            File(dir, safeName).writeBytes(bytes)
            true
        }
    } catch (_: Exception) {
        false
    }
}

private fun exportWorkspaceZipToDownloads(context: Context, files: List<File>): String? {
    val pairs = files.mapNotNull { f ->
        runCatching { f.name to f.readText() }.getOrNull()
    }
    return exportPairsZipToDownloads(context, pairs)
}

private fun exportPairsZipToDownloads(context: Context, pairs: List<Pair<String, String>>): String? {
    if (pairs.isEmpty()) return null
    return try {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            pairs.forEach { (name, body) ->
                val safe = sanitizeSafeFileName(name)
                zos.putNextEntry(ZipEntry(safe))
                zos.write(body.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        val zipBytes = baos.toByteArray()
        val zipName = "rajdev_project_${System.currentTimeMillis()}.zip"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, zipName)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/RajDevCode")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(zipBytes) }
            zipName
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "RajDevCode")
            dir.mkdirs()
            File(dir, zipName).writeBytes(zipBytes)
            zipName
        }
    } catch (_: Exception) {
        null
    }
}

private fun shareCodeFile(context: Context, fileName: String, text: String) {
    try {
        val safe = sanitizeSafeFileName(fileName)
        val dir = File(context.cacheDir, "code_exports").apply { mkdirs() }
        val file = File(dir, safe)
        file.writeText(text)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, safe)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share $safe"))
    } catch (_: Exception) {
        copyToClipboard(context, text)
        Toast.makeText(context, "Copied $fileName to clipboard", Toast.LENGTH_SHORT).show()
    }
}

private fun inferLanguageFromName(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "kt", "kts" -> "Kotlin"
        "py" -> "Python"
        "js", "ts", "jsx", "tsx" -> "JavaScript"
        "html", "css", "htm" -> "HTML/CSS"
        "c", "cpp", "h", "hpp" -> "C/C++"
        "json" -> "JSON"
        else -> "Auto"
    }
}

private fun stripMarkdownFence(raw: String): String {
    val trimmed = raw.trim()
    val fenceRegex = Regex("""^```[a-zA-Z0-9_+-]*\s*\n([\s\S]*?)\n```$""")
    return fenceRegex.find(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("Raj Dev Code", text))
}
