package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.GeminiVoiceOption
import com.example.ui.ConversationEntry
import com.example.ui.LiveConnectionState
import com.example.ui.LiveSessionMode
import com.example.ui.RajDevUiState
import com.example.ui.components.AsciiPortraitFrame
import com.example.ui.components.CameraVisionView
import com.example.ui.components.ClickableMessageText
import com.example.util.DeviceActionHelper
import kotlinx.coroutines.delay

@Composable
fun LiveAssistantScreen(
    uiState: RajDevUiState,
    selectedVoice: GeminiVoiceOption,
    onToggleLive: () -> Unit,
    onInterruptAndSpeak: () -> Unit,
    onToggleMute: () -> Unit,
    onSetCameraEnabled: (Boolean) -> Unit,
    onToggleCameraLens: () -> Unit,
    onCameraFrame: (android.graphics.Bitmap, ByteArray) -> Unit,
    onSnapAndAsk: (String?) -> Unit,
    onAnalyzePhoto: (android.graphics.Bitmap, String?) -> Unit = { _, _ -> },
    onSendPrompt: (String) -> Unit,
    onSpeakMessage: (String, String) -> Unit,
    onSaveToVault: (String) -> Unit = {},
    onOpenVoiceSheet: () -> Unit,
    onOpenImageStudio: () -> Unit = {},
    onClearChat: () -> Unit,
    onDismissError: () -> Unit,
    onDismissAlarmNotice: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var promptInput by rememberSaveable { mutableStateOf("") }
    var permissionNotice by remember { mutableStateOf<String?>(null) }

    // Customizable photo analysis state
    var pendingPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var analysisMode by rememberSaveable { mutableStateOf("Detailed") }
    var analysisLanguage by rememberSaveable { mutableStateOf("Hinglish") }
    var analysisQuestion by rememberSaveable { mutableStateOf("") }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionNotice = null
            onToggleLive()
        } else {
            permissionNotice = "Microphone access is required for Raj Dev Live voice conversations."
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionNotice = null
            onSetCameraEnabled(true)
        } else {
            permissionNotice = "Camera access is required for real-time Camera Vision."
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val decoded = decodeSampledBitmap(context, uri, 1024)
            if (decoded != null) {
                analysisQuestion = promptInput.trim()
                pendingPhoto = decoded
            } else {
                Toast.makeText(context, "Could not load selected image.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    var istClockText by remember { mutableStateOf(DeviceActionHelper.getCurrentIstTimeShort()) }
    LaunchedEffect(Unit) {
        while (true) {
            istClockText = DeviceActionHelper.getCurrentIstTimeShort()
            delay(30_000L)
        }
    }

    LaunchedEffect(uiState.needsAlarmPermissions) {
        if (uiState.needsAlarmPermissions &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !DeviceActionHelper.hasNotificationPermission(context)
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(uiState.alarmNotice) {
        val msg = uiState.alarmNotice
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            onDismissAlarmNotice()
        }
    }

    val handleStartOrStopLive = {
        val isAssistantLive = uiState.activeLiveMode == LiveSessionMode.ASSISTANT &&
            uiState.liveState != LiveConnectionState.IDLE
        if (isAssistantLive) {
            onToggleLive()
        } else {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                permissionNotice = null
                onToggleLive()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val handleToggleCamera = {
        if (uiState.isCameraEnabled) {
            onSetCameraEnabled(false)
        } else {
            val hasCamera = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (hasCamera) {
                permissionNotice = null
                onSetCameraEnabled(true)
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    val isAssistantLive = uiState.activeLiveMode == LiveSessionMode.ASSISTANT &&
        uiState.liveState != LiveConnectionState.IDLE
    val effectiveLiveState = if (uiState.activeLiveMode == LiveSessionMode.ASSISTANT) {
        uiState.liveState
    } else {
        LiveConnectionState.IDLE
    }

    val primaryGlow = MaterialTheme.colorScheme.primary
    val secondaryGlow = MaterialTheme.colorScheme.secondary
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size, uiState.liveOutputCaption, uiState.liveInputCaption) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primaryGlow.copy(alpha = 0.11f), Color.Transparent),
                        center = Offset(size.width * 0.2f, size.height * 0.12f),
                        radius = size.maxDimension * 0.55f
                    ),
                    radius = size.maxDimension * 0.55f,
                    center = Offset(size.width * 0.2f, size.height * 0.12f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(secondaryGlow.copy(alpha = 0.08f), Color.Transparent),
                        center = Offset(size.width * 0.85f, size.height * 0.22f),
                        radius = size.maxDimension * 0.45f
                    ),
                    radius = size.maxDimension * 0.45f,
                    center = Offset(size.width * 0.85f, size.height * 0.22f)
                )
            }
            .padding(horizontal = 16.dp)
    ) {
        // Top Brand & Voice Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_rajdev_photo),
                contentDescription = stringResource(R.string.cd_brand_logo),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .border(
                        width = 1.5.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                        shape = CircleShape
                    )
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.brand_wordmark),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "${stringResource(R.string.brand_subtitle)} · $istClockText",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (uiState.messages.isNotEmpty()) {
                IconButton(
                    onClick = onClearChat,
                    modifier = Modifier.testTag("clear_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = stringResource(R.string.action_clear_chat),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Surface(
                onClick = onOpenVoiceSheet,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.86f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.testTag("open_settings_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = stringResource(R.string.action_settings),
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.action_settings),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Permission or AI Error Banner
        val activeBannerError = permissionNotice ?: uiState.assistantError
        AnimatedVisibility(
            visible = !activeBannerError.isNullOrBlank(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = activeBannerError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            permissionNotice = null
                            onDismissError()
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Dismiss error",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Live Camera Vision Viewport (when enabled)
        AnimatedVisibility(
            visible = uiState.isCameraEnabled,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .border(
                        width = 1.5.dp,
                        brush = Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.secondary
                            )
                        ),
                        shape = RoundedCornerShape(22.dp)
                    )
            ) {
                CameraVisionView(
                    useFrontCamera = uiState.useFrontCamera,
                    onFrameAvailable = onCameraFrame,
                    modifier = Modifier.fillMaxSize()
                )

                // Top Vision HUD overlay
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                        .align(Alignment.TopCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.78f),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isAssistantLive) MaterialTheme.colorScheme.tertiary
                                        else MaterialTheme.colorScheme.secondary
                                    )
                            )
                            Text(
                                text = stringResource(R.string.camera_vision_live_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalIconButton(
                            onClick = onToggleCameraLens,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.78f),
                                contentColor = MaterialTheme.colorScheme.onBackground
                            ),
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("switch_camera_lens_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Cameraswitch,
                                contentDescription = stringResource(R.string.action_switch_camera),
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        FilledTonalIconButton(
                            onClick = { onSetCameraEnabled(false) },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.78f),
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("close_camera_vision_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.action_camera_off),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // Bottom Snap & Ask action pill
                Button(
                    onClick = {
                        val custom = promptInput.trim().ifBlank { null }
                        if (custom != null) promptInput = ""
                        onSnapAndAsk(custom)
                    },
                    enabled = !uiState.isSendingText,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    ),
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .testTag("snap_and_ask_vision_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.CameraAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_snap_vision),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }

        val handleOrbClick = {
            if (effectiveLiveState == LiveConnectionState.LIVE_SPEAKING || uiState.isSpeakingOutput) {
                onInterruptAndSpeak()
            } else {
                handleStartOrStopLive()
            }
        }
        val activeOutputLevel = if (uiState.isSpeakingOutput) uiState.outputAudioLevel else 0f

        // Center Stage: Pure Talking ASCII Portrait Frame + Transcript Feed
        if (uiState.messages.isEmpty() && !uiState.isCameraEnabled) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                AsciiPortraitFrame(
                    liveState = effectiveLiveState,
                    isSpeakingOutput = uiState.isSpeakingOutput,
                    outputAudioLevel = activeOutputLevel,
                    onClick = handleOrbClick,
                    modifier = Modifier
                        .width(256.dp)
                        .height(308.dp)
                )

                Spacer(modifier = Modifier.height(14.dp))

                LiveStatusBadge(
                    liveState = effectiveLiveState,
                    isSendingText = uiState.isSendingText
                )

                AnimatedVisibility(
                    visible = effectiveLiveState == LiveConnectionState.LIVE_SPEAKING,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    InterruptToSpeakButton(
                        onClick = onInterruptAndSpeak,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }

                // Live real-time captions if speaking/listening before history commits
                LiveCaptionCard(
                    inputCaption = uiState.liveInputCaption,
                    outputCaption = uiState.liveOutputCaption
                )

                Spacer(modifier = Modifier.height(18.dp))

                // Quick Hindi/Hinglish/English Starter Chips
                QuickStarterChipsRow(
                    onChipClick = { prompt -> onSendPrompt(prompt) }
                )
            }
        } else {
            // Compact Talking Portrait Strip when messages or camera are active
            if (!uiState.isCameraEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AsciiPortraitFrame(
                        liveState = effectiveLiveState,
                        isSpeakingOutput = uiState.isSpeakingOutput,
                        outputAudioLevel = activeOutputLevel,
                        onClick = handleOrbClick,
                        modifier = Modifier
                            .width(78.dp)
                            .height(94.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        LiveStatusBadge(
                            liveState = effectiveLiveState,
                            isSendingText = uiState.isSendingText
                        )
                        Text(
                            text = "${selectedVoice.displayName} (${selectedVoice.gender.label}) · Hindi / Hinglish / English",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    AnimatedVisibility(visible = effectiveLiveState == LiveConnectionState.LIVE_SPEAKING) {
                        InterruptToSpeakButton(onClick = onInterruptAndSpeak)
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiveStatusBadge(
                        liveState = effectiveLiveState,
                        isSendingText = uiState.isSendingText
                    )
                    if (effectiveLiveState == LiveConnectionState.LIVE_SPEAKING) {
                        Spacer(modifier = Modifier.width(10.dp))
                        InterruptToSpeakButton(onClick = onInterruptAndSpeak)
                    }
                }
            }

            LiveCaptionCard(
                inputCaption = uiState.liveInputCaption,
                outputCaption = uiState.liveOutputCaption
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(uiState.messages, key = { it.id }) { entry ->
                    ConversationBubble(
                        entry = entry,
                        isSpeaking = uiState.speakingMessageId == entry.id,
                        onSpeakClick = { onSpeakMessage(entry.id, entry.text) },
                        onSaveToVaultClick = {
                            onSaveToVault(entry.text)
                            Toast.makeText(
                                context,
                                context.getString(R.string.saved_to_vault_toast),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
        }

        // Studio Control Dock: Camera Vision, Live Voice, Mute/Settings
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 10.dp)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Zero-Permission Photo Picker for Customizable Image Analysis
                    FilledTonalIconButton(
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = !uiState.isSendingText,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("pick_photo_analyze_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Image,
                            contentDescription = stringResource(R.string.action_analyze_photo)
                        )
                    }

                    // Nano Banana Image Studio Quick Shortcut
                    FilledTonalIconButton(
                        onClick = onOpenImageStudio,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.secondary
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("open_image_studio_dock_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = stringResource(R.string.image_studio_title)
                        )
                    }

                    // Camera Vision Toggle
                    FilledTonalIconButton(
                        onClick = handleToggleCamera,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (uiState.isCameraEnabled) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            contentColor = if (uiState.isCameraEnabled) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        ),
                        modifier = Modifier
                            .size(50.dp)
                            .testTag("camera_vision_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.isCameraEnabled) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
                            contentDescription = stringResource(
                                if (uiState.isCameraEnabled) R.string.action_camera_off else R.string.action_camera_on
                            )
                        )
                    }

                    // Primary Start / End Gemini Live Button
                    Button(
                        onClick = handleStartOrStopLive,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isAssistantLive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            contentColor = if (isAssistantLive) {
                                MaterialTheme.colorScheme.onError
                            } else {
                                MaterialTheme.colorScheme.onPrimary
                            }
                        ),
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                        modifier = Modifier.testTag("live_voice_primary_button")
                    ) {
                        if (effectiveLiveState == LiveConnectionState.CONNECTING) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = if (isAssistantLive) Icons.Filled.CallEnd else Icons.Filled.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (isAssistantLive) R.string.action_end_live else R.string.action_start_live
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Mute Mic (when live) OR Voice Selector (when idle)
                    if (isAssistantLive) {
                        val isMuted = effectiveLiveState == LiveConnectionState.MUTED
                        FilledTonalIconButton(
                            onClick = onToggleMute,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (isMuted) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (isMuted) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            ),
                            modifier = Modifier
                                .size(52.dp)
                                .testTag("live_mute_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                                contentDescription = stringResource(
                                    if (isMuted) R.string.action_unmute else R.string.action_mute
                                )
                            )
                        }
                    } else {
                        FilledTonalIconButton(
                            onClick = onOpenVoiceSheet,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.secondary
                            ),
                            modifier = Modifier
                                .size(52.dp)
                                .testTag("dock_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = stringResource(R.string.action_settings)
                            )
                        }
                    }
                }

                // Text Prompt Input Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = promptInput,
                        onValueChange = { promptInput = it },
                        placeholder = {
                            Text(
                                text = stringResource(R.string.input_placeholder_live),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (promptInput.isNotBlank() && !uiState.isSendingText) {
                                    val textToSend = promptInput.trim()
                                    promptInput = ""
                                    onSendPrompt(textToSend)
                                }
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("live_prompt_input")
                    )

                    FilledIconButton(
                        onClick = {
                            if (promptInput.isNotBlank() && !uiState.isSendingText) {
                                val textToSend = promptInput.trim()
                                promptInput = ""
                                onSendPrompt(textToSend)
                            }
                        },
                        enabled = promptInput.isNotBlank() && !uiState.isSendingText,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .size(50.dp)
                            .testTag("send_prompt_button")
                    ) {
                        if (uiState.isSendingText) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(R.string.action_send_message)
                            )
                        }
                    }
                }
            }
        }
    }

    // Customizable Photo Analysis Dialog
    pendingPhoto?.let { photo ->
        val modes = listOf("Detailed", "Read Text (OCR)", "Solve / Study", "Explain Code", "Identify", "Translate")
        val langs = listOf("Hinglish", "Hindi", "English", "Bengali", "Assamese")
        AlertDialog(
            onDismissRequest = { pendingPhoto = null },
            title = { Text("Customize Photo Analysis") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(
                        bitmap = photo.asImageBitmap(),
                        contentDescription = "Selected photo preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    )
                    Text(
                        text = "MODE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        modes.forEach { mode ->
                            FilterChip(
                                selected = analysisMode == mode,
                                onClick = { analysisMode = mode },
                                label = { Text(mode, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    Text(
                        text = "REPLY LANGUAGE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        langs.forEach { lang ->
                            FilterChip(
                                selected = analysisLanguage == lang,
                                onClick = { analysisLanguage = lang },
                                label = { Text(lang, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = analysisQuestion,
                        onValueChange = { analysisQuestion = it },
                        label = { Text("Custom question (optional)") },
                        placeholder = { Text("e.g. Solve Q3 or explain this screen") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("photo_analysis_question_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val modeInstruction = when (analysisMode) {
                            "Read Text (OCR)" -> "Extract and transcribe ALL visible text cleanly and accurately."
                            "Solve / Study" -> "Read the question/problem in the photo and solve it step-by-step clearly."
                            "Explain Code" -> "Read any code, error message, or UI shown and explain issues + exact fixes."
                            "Identify" -> "Identify the objects/products/landmarks in this photo, key details, and approximate context."
                            "Translate" -> "Read all text in this photo and translate it naturally."
                            else -> "Analyze this image in clear, structured detail including objects, text, scene, and key takeaways."
                        }
                        val extra = analysisQuestion.trim()
                        val fullPrompt = buildString {
                            append("Analyze this image in $analysisLanguage language.\n")
                            append("Mode ($analysisMode): $modeInstruction")
                            if (extra.isNotBlank()) {
                                append("\nUser Question: $extra")
                            }
                        }
                        promptInput = ""
                        pendingPhoto = null
                        onAnalyzePhoto(photo, fullPrompt)
                    },
                    modifier = Modifier.testTag("photo_analysis_confirm_button")
                ) {
                    Text("Analyze Photo")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPhoto = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun InterruptToSpeakButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.secondary,
            contentColor = MaterialTheme.colorScheme.onSecondary
        ),
        shape = RoundedCornerShape(999.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        modifier = modifier.testTag("interrupt_and_speak_button")
    ) {
        Icon(
            imageVector = Icons.Filled.Mic,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.action_interrupt_speak),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun LiveStatusBadge(
    liveState: LiveConnectionState,
    isSendingText: Boolean
) {
    val label = when {
        isSendingText -> stringResource(R.string.live_status_thinking)
        liveState == LiveConnectionState.CONNECTING -> stringResource(R.string.live_status_connecting)
        liveState == LiveConnectionState.LIVE_LISTENING -> stringResource(R.string.live_status_listening)
        liveState == LiveConnectionState.LIVE_SPEAKING -> stringResource(R.string.live_status_speaking)
        liveState == LiveConnectionState.MUTED -> stringResource(R.string.live_status_muted)
        else -> stringResource(R.string.live_status_idle)
    }

    val dotColor = when {
        isSendingText -> MaterialTheme.colorScheme.secondary
        liveState == LiveConnectionState.LIVE_LISTENING -> MaterialTheme.colorScheme.tertiary
        liveState == LiveConnectionState.LIVE_SPEAKING -> MaterialTheme.colorScheme.secondary
        liveState == LiveConnectionState.CONNECTING -> MaterialTheme.colorScheme.primary
        liveState == LiveConnectionState.MUTED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onBackground
        )
    }
}

@Composable
private fun LiveCaptionCard(
    inputCaption: String,
    outputCaption: String
) {
    if (inputCaption.isBlank() && outputCaption.isBlank()) return
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (inputCaption.isNotBlank()) {
                Text(
                    text = "YOU · $inputCaption",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (outputCaption.isNotBlank()) {
                ClickableMessageText(
                    text = outputCaption,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun QuickStarterChipsRow(onChipClick: (String) -> Unit) {
    val chips = listOf(
        stringResource(R.string.chip_about_raj),
        stringResource(R.string.chip_movie_site),
        stringResource(R.string.chip_hinglish),
        stringResource(R.string.chip_skills)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        chips.forEachIndexed { idx, label ->
            AssistChip(
                onClick = { onChipClick(label) },
                label = {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = if (idx % 2 == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.84f),
                    labelColor = MaterialTheme.colorScheme.onSurface
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.testTag("starter_chip_$idx")
            )
        }
    }
}

@Composable
private fun ConversationBubble(
    entry: ConversationEntry,
    isSpeaking: Boolean,
    onSpeakClick: () -> Unit,
    onSaveToVaultClick: () -> Unit
) {
    val alignment = if (entry.isUser) Alignment.End else Alignment.Start
    val bubbleColor = if (entry.isUser) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.86f)
    }
    val borderColor = if (entry.isUser) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.8f)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (entry.isUser) 18.dp else 4.dp,
                bottomEnd = if (entry.isUser) 4.dp else 18.dp
            ),
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (entry.hasVisionTag || entry.isLiveTranscript) {
                    Text(
                        text = when {
                            entry.hasVisionTag -> "CAMERA VISION"
                            entry.isLiveTranscript -> "RAJ DEV LIVE"
                            else -> ""
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                if (entry.text.isBlank() && entry.isStreaming) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.live_status_thinking),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    ClickableMessageText(
                        text = entry.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (!entry.isUser && !entry.isStreaming && entry.text.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onSaveToVaultClick,
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("save_vault_message_${entry.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BookmarkAdd,
                                contentDescription = stringResource(R.string.action_save_to_vault),
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = onSpeakClick,
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("speak_message_${entry.id}")
                        ) {
                            Icon(
                                imageVector = if (isSpeaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = stringResource(R.string.action_speak_reply),
                                tint = if (isSpeaking) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun decodeSampledBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? {
    return try {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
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
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            var sampleSize = 1
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxDim / sampleSize > maxSide * 2) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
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
