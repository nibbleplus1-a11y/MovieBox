package com.cinematv.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.cinematv.app.BuildConfig
import com.cinematv.app.data.repository.CinemaRepository
import com.cinematv.app.ui.theme.CinemaColors
import kotlinx.coroutines.launch

private val FEEDBACK_TOPICS = listOf(
    "Playback / Buffering",
    "Audio / Subtitles",
    "App Speed",
    "Feature Idea",
    "Other",
)

@Composable
fun FeedbackScreen(
    repository: CinemaRepository,
    contentFocusRequester: FocusRequester? = null,
) {
    val scope = rememberCoroutineScope()
    var selectedTopic by remember { mutableStateOf(FEEDBACK_TOPICS.first()) }
    var messageText by remember { mutableStateOf("") }
    var contactText by remember { mutableStateOf("") }
    var messageFocused by remember { mutableStateOf(false) }
    var contactFocused by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var statusSuccess by remember { mutableStateOf<Boolean?>(null) }
    var statusMessage by remember { mutableStateOf("") }

    val firstFocus = remember(contentFocusRequester) { contentFocusRequester ?: FocusRequester() }
    val syncSession by repository.syncSessionFlow.collectAsState(initial = com.cinematv.app.data.local.UserPreferencesStore.SyncSession())
    var pairingCode by remember { mutableStateOf("") }
    var pairingPollToken by remember { mutableStateOf("") }
    var pairingStatus by remember { mutableStateOf("") }
    var pairingBusy by remember { mutableStateOf(false) }

    LaunchedEffect(pairingPollToken) {
        if (pairingPollToken.isBlank()) return@LaunchedEffect
        repeat(40) {
            kotlinx.coroutines.delay(3000L)
            val poll = repository.pollTvPairing(pairingPollToken) ?: return@repeat
            when (poll.status) {
                "approved" -> {
                    val user = poll.user
                    if (poll.token.isNotBlank() && user != null) {
                        repository.saveSyncSession(poll.token, user.displayName, user.email)
                        pairingCode = ""
                        pairingPollToken = ""
                        val (_, syncMsg) = repository.syncNowWithCloud(poll.token)
                        pairingStatus = "Linked to ${user.displayName.ifBlank { user.email }} · $syncMsg"
                        return@LaunchedEffect
                    }
                }
                "expired" -> {
                    pairingStatus = "Code expired — press Link TV for a new code."
                    pairingCode = ""
                    pairingPollToken = ""
                    return@LaunchedEffect
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(100L)
        runCatching { firstFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.ObsidianBg)
            .padding(top = 84.dp, start = 48.dp, end = 48.dp, bottom = 36.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 880.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Feedback,
                    contentDescription = null,
                    tint = CinemaColors.PrimeBlue,
                    modifier = Modifier.size(30.dp),
                )
                Column {
                    Text(
                        text = "Send Feedback",
                        style = MaterialTheme.typography.headlineMedium,
                        color = CinemaColors.TextPrimary,
                    )
                    Text(
                        text = "MovieVerse TV v${BuildConfig.VERSION_NAME} · Delivered privately to our team",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CinemaColors.TextSecondary,
                    )
                }
            }

            // Sincere apology & improvement commitment banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1A1216))
                    .border(
                        BorderStroke(1.dp, CinemaColors.PrimeBlue.copy(alpha = 0.45f)),
                        RoundedCornerShape(14.dp),
                    )
                    .padding(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "We apologize for the recent inconvenience",
                        style = MaterialTheme.typography.titleMedium,
                        color = CinemaColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "We are truly sorry for any slow loading, playback failures, or audio issues you faced earlier. We are committed to improving MovieVerse every single day — please tell us what we can make better for you.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CinemaColors.TextSecondary,
                    )
                }
            }

            Text(
                text = "TOPIC",
                style = MaterialTheme.typography.labelMedium,
                color = CinemaColors.TextMuted,
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(FEEDBACK_TOPICS) { idx, topic ->
                    val isSelected = selectedTopic == topic
                    Surface(
                        onClick = { selectedTopic = topic },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(999.dp)),
                        colors = ClickableSurfaceDefaults.colors(
                            containerColor = if (isSelected) CinemaColors.PrimeBlue else CinemaColors.ElevatedCard,
                            contentColor = Color.White,
                            focusedContainerColor = Color.White,
                            focusedContentColor = CinemaColors.ObsidianBg,
                        ),
                        border = ClickableSurfaceDefaults.border(
                            border = Border(
                                BorderStroke(
                                    1.dp,
                                    if (isSelected) CinemaColors.PrimeBlue else CinemaColors.GlassBorder,
                                ),
                                shape = RoundedCornerShape(999.dp),
                            ),
                            focusedBorder = Border(
                                BorderStroke(2.dp, Color.White),
                                shape = RoundedCornerShape(999.dp),
                            ),
                        ),
                        modifier = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier,
                    ) {
                        Text(
                            text = topic,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            Text(
                text = "YOUR FEEDBACK",
                style = MaterialTheme.typography.labelMedium,
                color = CinemaColors.TextMuted,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 112.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CinemaColors.ElevatedCard)
                    .border(
                        BorderStroke(
                            width = if (messageFocused) 2.dp else 1.dp,
                            color = if (messageFocused) Color.White else CinemaColors.GlassBorder,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .padding(14.dp),
            ) {
                if (messageText.isEmpty()) {
                    Text(
                        text = "Write what happened, which title/device, or what you'd like improved...",
                        style = MaterialTheme.typography.bodyLarge,
                        color = CinemaColors.TextMuted,
                    )
                }
                BasicTextField(
                    value = messageText,
                    onValueChange = {
                        messageText = it
                        if (statusSuccess == false) statusMessage = ""
                    },
                    textStyle = TextStyle(
                        color = CinemaColors.TextPrimary,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                    ),
                    cursorBrush = SolidColor(CinemaColors.PrimeBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 84.dp)
                        .onFocusChanged { messageFocused = it.isFocused },
                )
            }

            Text(
                text = "OPTIONAL CONTACT (ONLY IF YOU WANT A REPLY)",
                style = MaterialTheme.typography.labelMedium,
                color = CinemaColors.TextMuted,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CinemaColors.ElevatedCard)
                    .border(
                        BorderStroke(
                            width = if (contactFocused) 2.dp else 1.dp,
                            color = if (contactFocused) Color.White else CinemaColors.GlassBorder,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (contactText.isEmpty()) {
                    Text(
                        text = "Optional: your name or contact handle",
                        style = MaterialTheme.typography.bodyLarge,
                        color = CinemaColors.TextMuted,
                    )
                }
                BasicTextField(
                    value = contactText,
                    onValueChange = { contactText = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = CinemaColors.TextPrimary,
                        fontSize = 15.sp,
                    ),
                    cursorBrush = SolidColor(CinemaColors.PrimeBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { contactFocused = it.isFocused },
                )
            }

            if (statusMessage.isNotBlank()) {
                val isOk = statusSuccess == true
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isOk) CinemaColors.EmeraldBadge.copy(alpha = 0.16f)
                            else CinemaColors.CoralDanger.copy(alpha = 0.18f),
                        )
                        .border(
                            BorderStroke(
                                1.dp,
                                if (isOk) CinemaColors.EmeraldBadge else CinemaColors.CoralDanger,
                            ),
                            RoundedCornerShape(10.dp),
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isOk) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = CinemaColors.EmeraldBadge,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = CinemaColors.TextPrimary,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Button(
                    onClick = {
                        if (submitting) return@Button
                        val trimmed = messageText.trim()
                        if (trimmed.length < 3) {
                            statusSuccess = false
                            statusMessage = "Please write at least 3 characters before sending."
                            return@Button
                        }
                        submitting = true
                        statusMessage = ""
                        scope.launch {
                            val (ok, msg) = repository.submitFeedback(
                                category = selectedTopic,
                                message = trimmed,
                                contact = contactText.trim(),
                                appVersion = BuildConfig.VERSION_NAME,
                            )
                            submitting = false
                            statusSuccess = ok
                            statusMessage = msg
                            if (ok) {
                                messageText = ""
                            }
                        }
                    },
                    enabled = !submitting,
                    colors = ButtonDefaults.colors(
                        containerColor = CinemaColors.PrimeBlue,
                        contentColor = Color.White,
                        focusedContainerColor = Color.White,
                        focusedContentColor = CinemaColors.ObsidianBg,
                    ),
                    shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                ) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (submitting) "Sending..." else "Send Feedback",
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Cross-Device Account & TV 6-Digit Pairing Card
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(CinemaColors.DeepSurface)
                    .border(BorderStroke(1.dp, CinemaColors.GlassBorder), RoundedCornerShape(14.dp))
                    .padding(18.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Cross-Device Sync (Phone · Web · TV)",
                        style = MaterialTheme.typography.titleMedium,
                        color = CinemaColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                    if (syncSession.token.isNotBlank()) {
                        Text(
                            text = "Linked as ${syncSession.displayName.ifBlank { syncSession.email }}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = CinemaColors.EmeraldBadge,
                        )
                        if (pairingStatus.isNotBlank()) {
                            Text(
                                text = pairingStatus,
                                style = MaterialTheme.typography.bodyMedium,
                                color = CinemaColors.TextSecondary,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(
                                onClick = {
                                    if (pairingBusy) return@Button
                                    pairingBusy = true
                                    scope.launch {
                                        val (_, msg) = repository.syncNowWithCloud()
                                        pairingBusy = false
                                        pairingStatus = msg
                                    }
                                },
                                enabled = !pairingBusy,
                                colors = ButtonDefaults.colors(
                                    containerColor = CinemaColors.PrimeBlue,
                                    contentColor = Color.White,
                                    focusedContainerColor = Color.White,
                                    focusedContentColor = CinemaColors.ObsidianBg,
                                ),
                                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            ) {
                                Text(if (pairingBusy) "Syncing..." else "Sync Now", fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = {
                                    pairingStatus = ""
                                    scope.launch { repository.clearSyncSession() }
                                },
                                colors = ButtonDefaults.colors(
                                    containerColor = CinemaColors.ElevatedCard,
                                    contentColor = Color.White,
                                    focusedContainerColor = Color(0xFFE50914),
                                    focusedContentColor = Color.White,
                                ),
                                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            ) {
                                Text("Unlink TV Account", fontWeight = FontWeight.Bold)
                            }
                        }
                    } else {
                        Text(
                            text = "Generate a 6-digit code and enter it in MovieVerse Settings on your phone or browser to sync Watchlist & Continue Watching.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = CinemaColors.TextSecondary,
                        )
                        if (pairingCode.isNotBlank()) {
                            Text(
                                text = "TV Code: ${pairingCode.chunked(3).joinToString(" ")}",
                                style = MaterialTheme.typography.headlineMedium,
                                color = CinemaColors.ElectricCyan,
                                fontWeight = FontWeight.Black,
                            )
                        }
                        if (pairingStatus.isNotBlank()) {
                            Text(
                                text = pairingStatus,
                                style = MaterialTheme.typography.bodyMedium,
                                color = CinemaColors.TextPrimary,
                            )
                        }
                        Button(
                            onClick = {
                                if (pairingBusy) return@Button
                                pairingBusy = true
                                scope.launch {
                                    val pair = repository.createTvPairing()
                                    pairingBusy = false
                                    if (pair != null && pair.code.isNotBlank()) {
                                        pairingCode = pair.code
                                        pairingPollToken = pair.pollToken
                                        pairingStatus = "Waiting for approval from your signed-in phone or browser..."
                                    } else {
                                        pairingStatus = "Could not create pairing code — check connection."
                                    }
                                }
                            },
                            enabled = !pairingBusy,
                            colors = ButtonDefaults.colors(
                                containerColor = CinemaColors.ElevatedCard,
                                contentColor = Color.White,
                                focusedContainerColor = CinemaColors.PrimeBlue,
                                focusedContentColor = Color.White,
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Text(
                                text = if (pairingBusy) "Generating..." else if (pairingCode.isNotBlank()) "Refresh Pairing Code" else "Link TV Account",
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}
