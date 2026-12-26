package com.example.code

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.material.icons.filled.FormatListNumbered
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
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_CODE_LINES = 10_000
private val CODE_LANGUAGES = listOf("Kotlin", "Python", "JavaScript", "HTML/CSS", "C/C++", "JSON", "Auto")

/**
 * Fast device-local 10,000-line Code Studio IDE saved under filesDir/code_studio/.
 * Uses a single memoized line-number gutter synchronized with vertical scrolling so
 * large files stay smooth on mobile devices.
 */
@Composable
fun CodeStudioScreen(
    isAiBusy: Boolean,
    hasCustomApiToken: Boolean = false,
    onRequestAiAssist: suspend (language: String, instruction: String, codeContext: String) -> Result<String>,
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
    var aiInstruction by rememberSaveable { mutableStateOf("") }
    var aiResult by remember { mutableStateOf<String?>(null) }
    var aiError by remember { mutableStateOf<String?>(null) }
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

    // Build a single text block for the gutter instead of creating 10,000 separate Composables.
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

    fun loadFileListAndEnsureDefault() {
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
            val chosen = if (activeFileName in list) activeFileName else list.first()
            activeFileName = chosen
            codeText = runCatching { File(studioDir, chosen).readText() }.getOrDefault("")
        }
    }

    LaunchedEffect(Unit) {
        loadFileListAndEnsureDefault()
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .replace("..", "_")
        return cleaned.ifBlank { "snippet_${System.currentTimeMillis()}.txt" }.take(64)
    }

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
                File(studioDir, sanitizeFileName(activeFileName)).writeText(capped)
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
            val content = withContext(Dispatchers.IO) {
                runCatching { File(studioDir, sanitizeFileName(name)).readText() }.getOrDefault("")
            }
            activeFileName = name
            codeText = content
            selectedLanguage = inferLanguageFromName(name)
            statusBanner = null
            editorVerticalScroll.scrollTo(0)
            editorHorizontalScroll.scrollTo(0)
        }
    }

    fun deleteActiveFile() {
        val target = File(studioDir, sanitizeFileName(activeFileName))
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
                    text = "$lineCount / 10,000 lines${if (hasCustomApiToken) " · Custom Token Active" else " · Local"}",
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
                    tint = MaterialTheme.colorScheme.tertiary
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
                    tint = MaterialTheme.colorScheme.secondary
                )
            }
            IconButton(
                onClick = { shareCode(context, activeFileName, codeText) },
                modifier = Modifier.testTag("code_studio_share_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = "Share code",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        // File Tabs Strip + New / Clear / Delete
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
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("New", style = MaterialTheme.typography.labelMedium)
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

        // Language Pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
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

        // AI Result Panel (when available)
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
                                .height(130.dp)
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

        // AI Coding Assist Dock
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
                            "Ask AI to write, fix, or explain code…",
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
                            val res = onRequestAiAssist(selectedLanguage, prompt, codeText)
                            res.onSuccess { text ->
                                aiResult = text
                                aiInstruction = ""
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
                    Text("Assist", style = MaterialTheme.typography.labelMedium)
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
                        val safe = sanitizeFileName(newFileNameInput)
                        val file = File(studioDir, safe)
                        if (!file.exists()) {
                            file.writeText("")
                        }
                        showNewFileDialog = false
                        fileNames = (fileNames + safe).distinct().sorted()
                        openFile(safe)
                    }
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewFileDialog = false }) {
                    Text("Cancel")
                }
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
                ) {
                    Text("Go")
                }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) {
                    Text("Cancel")
                }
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
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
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

private fun shareCode(context: Context, fileName: String, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, fileName)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Share $fileName"))
    }
}
