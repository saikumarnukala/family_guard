package family.guard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import java.text.DateFormat
import java.util.Date

private val Pine = Color(0xFF145E50)
private val Cream = Color(0xFFF5F6F0)
private val Ink = Color(0xFF172C28)

@Composable
fun FamilyGuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = lightColorScheme(primary = Pine, secondary = Color(0xFF536B60),
        background = Cream, surface = Color.White, onSurface = Ink, onBackground = Ink,
        primaryContainer = Color(0xFFD7EBDF), error = Color(0xFFAE3434)), content = content)
}

@Composable
fun GuardScreen(repo: GuardRepository, rtc: RtcEngine, updates: AppUpdates, onInstallUpdate: () -> Unit, onAcceptShare: (LiveSession) -> Unit,
    permissions: PermissionReadiness, settingUpPermissions: Boolean, onSetupPermissions: (Set<String>) -> Unit,
    onAppSettings: () -> Unit, onNotificationSettings: () -> Unit,
    onAcceptCommand: (ChildRequest) -> Unit, onUsageSettings: () -> Unit, hasUsageAccess: () -> Boolean,
    onShareReport: (Boolean) -> Unit, onMap: (SharedLocation) -> Unit) {
    val state by repo.state.collectAsStateWithLifecycle()
    var settings by rememberSaveable { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    Surface(Modifier.fillMaxSize(), color = Cream) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("FG", color = Color.White, fontWeight = FontWeight.Bold,
                    modifier = Modifier.background(Pine, RoundedCornerShape(14.dp)).padding(12.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("FamilyGuard", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Text("A little closer. A little safer.", style = MaterialTheme.typography.labelMedium, color = Pine)
                }
                if (state.registered) TextButton(onClick = { settings = !settings }) { Text(if (settings) "Home" else "Settings") }
            }
            UpdateCard(updates, onInstallUpdate, state.live != null)
            if (!state.registered) Onboarding(state, repo)
            else {
                ConnectionCard(state, repo, now)
                if (state.role == "child") PermissionSetupCard(permissions, settingUpPermissions || state.live != null,
                    onSetupPermissions, onAppSettings, onNotificationSettings, onUsageSettings)
                if (settings) SettingsCard(state, repo)
                else {
                    Text(if (state.role == "parent") "Your family,\nwithin reach." else "Your space.\nYour safety.",
                        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    if (state.peer == null) PairingCard(state, repo, now)
                    else {
                        Panel {
                            Text(state.peer!!.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(if (state.peer!!.online) "FamilyGuard is open and connected" else "Offline • open FamilyGuard on the other phone",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        if (state.role == "parent") ParentHome(state, repo, onMap)
                        else ChildHome(state, repo, now, onUsageSettings, hasUsageAccess, onShareReport)
                    }
                    state.live?.let { live -> LiveCard(live, state.role, rtc, now, repo::stopSharing) }
                }
                Panel {
                    Text("Built on trust", fontWeight = FontWeight.SemiBold)
                    Text("Live sharing always needs approval on the child’s phone. Both apps must be open to receive new requests. There is no hidden recording.", style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("FAMILYGUARD  /  PRIVATE FAMILY EDITION", style = MaterialTheme.typography.labelSmall, color = Pine)
        }
    }
    state.notice?.let { message -> AlertDialog(onDismissRequest = { repo.notice(null) }, title = { Text("FamilyGuard") },
        text = { Text(message) }, confirmButton = { TextButton(onClick = { repo.notice(null) }) { Text("Got it") } }) }
    state.sos?.let { message -> AlertDialog(onDismissRequest = {}, title = { Text("Your child needs you", color = MaterialTheme.colorScheme.error) },
        text = { Text(message) }, confirmButton = { Button(onClick = repo::dismissSos) { Text("I’ve seen this") } }) }
    val live = state.live
    var approvingId by remember(live?.id) { mutableStateOf<String?>(null) }
    if (state.role == "child" && live != null && !live.accepted) {
        AlertDialog(onDismissRequest = { repo.respondShare(live.id, false) }, title = { Text("Share your ${live.kind}?") },
            text = { Text(when (live.kind) {
                "camera" -> "${state.peer?.name} wants to see your camera. This shares video only, for up to 10 minutes. You can stop at any time."
                "microphone" -> "${state.peer?.name} wants to hear your microphone. Nearby conversations may be audible. You can stop at any time."
                else -> "${state.peer?.name} wants to see your screen. Other apps may show messages or passwords. Choose one app in Android’s next prompt when available. No audio is shared."
            }) }, confirmButton = { Button(onClick = { approvingId = live.id; onAcceptShare(live) }, enabled = now < live.expiresAt && approvingId != live.id) { Text("Allow sharing") } },
            dismissButton = { TextButton(onClick = { repo.respondShare(live.id, false) }) { Text("Not now") } })
    }
    state.request?.let { request ->
        AlertDialog(onDismissRequest = { repo.respondCommand(request, false) }, title = { Text(when (request.command) {
            "location" -> "Share your location?"; "focus" -> "Time for a screen break?"; else -> "A quick check-in"
        }) }, text = { Text(when (request.command) {
            "location" -> "Share your approximate location once with ${state.peer?.name}. This does not turn on continuous tracking."
            "focus" -> "Your parent suggests a ${request.minutes}-minute focus session. This timer is a reminder; it does not block apps."
            else -> "${state.peer?.name} is checking that you’re okay. Tap ‘I’m okay’ to reply."
        }) }, confirmButton = { Button(onClick = { onAcceptCommand(request) }) { Text(if (request.command == "checkin") "I’m okay" else "Accept") } },
            dismissButton = { TextButton(onClick = { repo.respondCommand(request, false) }) { Text("Not now") } })
    }
}

@Composable
private fun ConnectionCard(state: GuardState, repo: GuardRepository, now: Long) {
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(when {
                state.connected -> "● Connected"
                state.connecting -> "◌ Connecting"
                state.retryAt > 0 -> "◌ Reconnecting"
                else -> "○ Offline"
            }, color = if (state.connected) Pine else MaterialTheme.colorScheme.secondary, modifier = Modifier.weight(1f))
            Text("${state.role.uppercase()} PHONE", style = MaterialTheme.typography.labelSmall)
        }
        state.connectionMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (state.retryAt > 0) Text("Retrying in ${((state.retryAt - now + 999) / 1000).coerceAtLeast(0)} seconds…", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Reconnect automatically while the app is open", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(checked = state.autoReconnect, onCheckedChange = repo::setAutoReconnect)
        }
        if (state.connected || state.connecting || state.retryAt > 0) {
            TextButton(onClick = repo::pauseConnection, enabled = state.live == null) { Text("Pause connection") }
        }
        if (!state.connected && !state.connecting) {
            OutlinedButton(onClick = repo::connect, modifier = Modifier.fillMaxWidth()) { Text(if (state.retryAt > 0) "Retry now" else "Connect now") }
        }
        Text("Reconnecting restores your family connection. It does not start or resume camera, microphone or screen sharing.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PermissionSetupCard(permissions: PermissionReadiness, busy: Boolean, request: (Set<String>) -> Unit,
    appSettings: () -> Unit, notificationSettings: () -> Unit, usageSettings: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf("camera", "microphone", "notifications")) }
    val readiness = listOf(
        Triple("camera", "Camera · video sharing", permissions.camera),
        Triple("microphone", "Microphone · audio sharing", permissions.microphone),
        Triple("location", "Approximate location · one-time requests", permissions.location),
        Triple("notifications", "Notifications · visible sharing controls", permissions.notifications)
    )
    val missing = readiness.filterNot { it.third }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Permission setup", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("${readiness.count { it.third }} of ${readiness.size} permissions allowed", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Close" else "Review") }
        }
        Text("Grant permissions here once for the features you want. Android remembers them while the grants remain valid.", style = MaterialTheme.typography.bodySmall)
        if (expanded) {
            readiness.forEach { (key, label, allowed) ->
                val canRequest = key != "notifications" || android.os.Build.VERSION.SDK_INT >= 33
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Checkbox(checked = allowed || key in selected, enabled = !allowed && !busy && canRequest,
                        onCheckedChange = { checked -> selected = if (checked) (selected + key).distinct() else selected - key })
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                        Text(if (allowed) "Allowed" else "Not allowed", color = if (allowed) Pine else MaterialTheme.colorScheme.secondary,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            val requested = missing.map { it.first }.filter { it in selected && (it != "notifications" || android.os.Build.VERSION.SDK_INT >= 33) }.toSet()
            Button(onClick = { request(requested) }, enabled = requested.isNotEmpty() && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "Finish the current request first" else "Grant selected permissions")
            }
            Text("This only opens Android permission prompts. It does not turn on your camera, microphone or location sharing. You still approve each live-sharing request.", style = MaterialTheme.typography.bodySmall)
            if (!permissions.notifications) TextButton(onClick = notificationSettings, enabled = !busy) { Text("Open notification settings") }
            TextButton(onClick = appSettings, enabled = !busy) { Text("Manage permissions in Android settings") }
            Text("If Android no longer shows a prompt after a denial, use Android settings to change your choice.", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("App usage · ${if (permissions.usage) "allowed" else "optional access not enabled"}", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = usageSettings, enabled = !busy) { Text("Manage usage access") }
            Text("Screen sharing always asks for Android’s screen-capture approval when a new session starts.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun UpdateCard(updates: AppUpdates, onInstall: () -> Unit, liveSharing: Boolean) {
    val state by updates.state.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val release = state.release
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(if (release != null) "Update available · ${release.versionName}" else "App updates", fontWeight = FontWeight.SemiBold)
                Text("Installed version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { expanded = true; updates.check() }, enabled = !state.checking && !state.downloading) {
                Text(if (state.checking) "Checking…" else "Check")
            }
        }
        if (expanded || release != null || state.downloading || state.ready) {
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (release != null && release.notes.isNotBlank()) {
                Text("What’s new", fontWeight = FontWeight.SemiBold)
                Text(release.notes, style = MaterialTheme.typography.bodySmall)
            }
            if (state.downloading) {
                LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Downloading · ${state.progress}%", modifier = Modifier.weight(1f))
                    TextButton(onClick = updates::cancel) { Text("Cancel") }
                }
            } else if (release != null) {
                if (state.ready) {
                    Button(onClick = onInstall, enabled = !liveSharing, modifier = Modifier.fillMaxWidth()) { Text("Install update") }
                    if (liveSharing) Text("Stop sharing before installing.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Button(onClick = { updates.download() }, enabled = !state.checking && release.minSdk <= android.os.Build.VERSION.SDK_INT,
                        modifier = Modifier.fillMaxWidth()) { Text("Download update · ${release.size / (1024 * 1024)} MB") }
                }
                Text("Android will ask you to confirm installation. Your family setup is kept when updating with the same signing key.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun Onboarding(state: GuardState, repo: GuardRepository) {
    var role by rememberSaveable { mutableStateOf("parent") }
    var name by rememberSaveable { mutableStateOf("") }
    var server by rememberSaveable { mutableStateOf(BuildConfig.DEFAULT_SERVER_URL) }
    // This setup secret is not persisted across process recreation or stored with the device token.
    var enrollmentCode by remember { mutableStateOf("") }
    var advancedConnection by rememberSaveable { mutableStateOf(BuildConfig.DEFAULT_SERVER_URL.isBlank()) }
    var acknowledged by rememberSaveable { mutableStateOf(false) }
    Text("Care that\ngoes with them.", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
    Text("Connect your family’s phones for check-ins, shared moments and healthier screen habits.", style = MaterialTheme.typography.bodyLarge)
    Panel {
        Text("Set up this phone", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterChip(selected = role == "parent", onClick = { role = "parent" }, label = { Text("Parent phone") })
            FilterChip(selected = role == "child", onClick = { role = "child" }, label = { Text("Child phone") })
        }
        OutlinedTextField(value = name, onValueChange = { name = it.take(60) }, label = { Text("Phone name") }, placeholder = { Text("e.g. Dad’s phone") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (advancedConnection) {
            OutlinedTextField(value = server, onValueChange = { server = it }, label = { Text("Family cloud URL") }, placeholder = { Text("https://family.example.com") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            Text("Use the same HTTPS cloud address on both phones to connect from different Wi-Fi or mobile networks.", style = MaterialTheme.typography.bodySmall)
        } else {
            Text("Your family cloud connection is already configured.", color = Pine)
            TextButton(onClick = { advancedConnection = true }) { Text("Change connection") }
        }
        OutlinedTextField(value = enrollmentCode, onValueChange = { enrollmentCode = it.take(128) },
            label = { Text("Family access code") }, supportingText = { Text("Provided during cloud setup. Leave blank for a local server without a code.") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = acknowledged, onCheckedChange = { acknowledged = it })
            Text("We understand what is shared and agree to use FamilyGuard together.", style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = { repo.register(server, role, name, enrollmentCode) }, enabled = acknowledged && name.isNotBlank() && server.isNotBlank() && !state.busy,
            modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(if (state.busy) "Connecting…" else "Set up $role phone") }
    }
}

@Composable
private fun PairingCard(state: GuardState, repo: GuardRepository, now: Long) {
    var code by rememberSaveable { mutableStateOf("") }
    Panel {
        Text("Bring your phones together", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (state.role == "child") {
            Text("Generate a code and enter it on your parent’s phone. Only share it with your parent.")
            val valid = state.invite != null && now < state.inviteExpires
            if (valid) {
                Text(state.invite!!.chunked(4).joinToString(" "), fontSize = 36.sp, fontWeight = FontWeight.Bold, color = Pine)
                Text("Expires in ${(state.inviteExpires - now) / 1000}s", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = repo::createInvite, enabled = state.connected && !state.busy) { Text(if (valid) "Create a new code" else "Create pairing code") }
        } else {
            Text("On the child’s phone, choose Child mode and create a pairing code.")
            OutlinedTextField(value = code, onValueChange = { code = it.filter(Char::isDigit).take(8) }, label = { Text("8-digit pairing code") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            Button(onClick = { repo.pair(code) }, enabled = code.length == 8 && state.connected && !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Connect child’s phone") }
        }
    }
}

@Composable
private fun ParentHome(state: GuardState, repo: GuardRepository, onMap: (SharedLocation) -> Unit) {
    val ready = state.connected && state.peer?.online == true
    Panel {
        Text("Stay connected", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Send a request. Your child chooses when to share.", style = MaterialTheme.typography.bodyMedium)
        ActionRow("Live camera", "See through their camera • video only", ready && state.live == null) { repo.requestShare("camera") }
        ActionRow("Live microphone", "Listen during an approved audio session", ready && state.live == null) { repo.requestShare("microphone") }
        ActionRow("Live screen", "Help with what’s on their screen • no audio", ready && state.live == null) { repo.requestShare("screen") }
    }
    Panel {
        Text("Everyday care", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        ActionRow("Location check", "Ask for a one-time approximate location", ready) { repo.command("location") }
        ActionRow("Check in", "Ask your child if they’re okay", ready) { repo.command("checkin") }
        ActionRow("Focus together", "Suggest a 25-minute break from screens", ready) { repo.command("focus", 25) }
    }
    Panel {
        Text("Latest shared report", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        val report = state.report
        if (report == null) Text("Ask your child to tap Share report on their phone. Reports are shared manually.")
        else {
            Text("Shared ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(report.at))}", style = MaterialTheme.typography.bodySmall)
            report.battery?.let { Text("Battery  ·  $it%", style = MaterialTheme.typography.titleMedium) }
            report.location?.let { location ->
                Text("Approximate location: %.4f, %.4f".format(location.latitude, location.longitude))
                OutlinedButton(onClick = { onMap(location) }) { Text("Open location in Maps") }
            }
            if (report.usage.isNotEmpty()) {
                Text("Usage reported by Android", fontWeight = FontWeight.SemiBold)
                report.usage.take(10).forEach { usage -> Row(Modifier.fillMaxWidth()) {
                    Text(usage.name, modifier = Modifier.weight(1f), maxLines = 2)
                    Text("${usage.minutes} min", color = Pine)
                } }
                Text("Approximate daily totals; Android may include activity from a wider interval.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ActionRow(title: String, subtitle: String, enabled: Boolean, action: () -> Unit) {
    OutlinedButton(onClick = action, enabled = enabled, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Text("→", fontSize = 22.sp)
    }
}

@Composable
private fun ChildHome(state: GuardState, repo: GuardRepository, now: Long, onUsageSettings: () -> Unit,
    hasUsageAccess: () -> Boolean, onShareReport: (Boolean) -> Unit) {
    var usage by rememberSaveable { mutableStateOf(false) }
    var confirmSos by remember { mutableStateOf(false) }
    Panel {
        Text("You’re in control", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Your parent can ask to connect. Your camera, microphone and screen stay off until you approve a request.")
        Button(onClick = { confirmSos = true }, enabled = state.connected && state.peer?.online == true,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), modifier = Modifier.fillMaxWidth()) { Text("SOS · I need my parent") }
        Text("SOS works only while your parent’s app is connected. For urgent help, call a trusted adult or your local emergency number.", style = MaterialTheme.typography.bodySmall)
    }
    Panel {
        Text("Share a little update", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Send your battery level and, if you choose, a summary of app usage.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = usage, onCheckedChange = { usage = it })
            Text("Include app usage", modifier = Modifier.weight(1f))
        }
        if (usage) TextButton(onClick = onUsageSettings) { Text("Allow usage access in Android settings") }
        Button(onClick = {
            if (usage && !hasUsageAccess()) repo.notice("Enable FamilyGuard in Usage access settings first.") else onShareReport(usage)
        }, enabled = state.connected && state.peer?.online == true, modifier = Modifier.fillMaxWidth()) { Text("Share report") }
    }
    if (state.focusUntil > 0) Panel {
        Text(if (state.focusUntil > now) "A moment to focus" else "Focus session complete", style = MaterialTheme.typography.titleLarge)
        val seconds = ((state.focusUntil - now) / 1000).coerceAtLeast(0)
        Text("%02d:%02d".format(seconds / 60, seconds % 60), fontSize = 42.sp, color = Pine, fontWeight = FontWeight.Bold)
        Text("Put down your phone and enjoy the break. This reminder does not block apps.")
        TextButton(onClick = repo::endFocus) { Text("Finish focus session") }
    }
    if (confirmSos) AlertDialog(onDismissRequest = { confirmSos = false }, title = { Text("Send an SOS?") },
        text = { Text("Your connected parent will see a request to contact you now.") },
        confirmButton = { Button(onClick = { confirmSos = false; repo.sos() }) { Text("Send SOS") } },
        dismissButton = { TextButton(onClick = { confirmSos = false }) { Text("Cancel") } })
}

@Composable
private fun LiveCard(live: LiveSession, role: String, rtc: RtcEngine, now: Long, stop: () -> Unit) {
    val video by rtc.video.collectAsStateWithLifecycle()
    val status by rtc.status.collectAsStateWithLifecycle()
    Panel {
        Text(if (live.accepted) "${live.kind.replaceFirstChar(Char::titlecase)} sharing is on" else "Waiting for approval", fontWeight = FontWeight.Bold)
        Text(if (live.accepted) status else "The child must approve on their phone. This request expires after one minute.")
        if (live.accepted) {
            Text("Stops in ${((live.expiresAt - now) / 1000).coerceAtLeast(0)} seconds", style = MaterialTheme.typography.bodySmall)
            video?.let { track -> VideoSurface(track, rtc) }
            if (live.kind == "microphone") Text(if (role == "parent") "Audio plays through your phone. Adjust your phone’s volume to listen." else "Your microphone is being shared with your parent.")
            if (role == "child" && live.kind == "camera") TextButton(onClick = rtc::switchCamera) { Text("Switch camera") }
        }
        Button(onClick = stop, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), modifier = Modifier.fillMaxWidth()) { Text(if (live.accepted) "Stop sharing now" else "Cancel request") }
    }
}

@Composable
private fun VideoSurface(track: VideoTrack, rtc: RtcEngine) {
    var renderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    AndroidView(factory = { context -> SurfaceViewRenderer(context).apply {
        init(rtc.egl.eglBaseContext, null); setEnableHardwareScaler(true); renderer = this
    } }, modifier = Modifier.fillMaxWidth().height(340.dp).background(Ink))
    DisposableEffect(track, renderer) {
        val view = renderer
        if (view != null) runCatching { track.addSink(view) }
        onDispose { if (view != null) runCatching { track.removeSink(view) } }
    }
    DisposableEffect(Unit) { onDispose { renderer?.release(); renderer = null } }
}

@Composable
private fun SettingsCard(state: GuardState, repo: GuardRepository) {
    var confirm by remember { mutableStateOf<String?>(null) }
    Panel {
        Text("Your family setup", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("${state.name} · ${state.role}")
        Text(state.server, style = MaterialTheme.typography.bodySmall)
        Text("One parent and one child per pair. Camera and screen sessions share video only. Microphone sessions share audio only.")
        Text("The server keeps device names and pairing records. Shared location and usage stay in memory only and are cleared when the child disconnects. Media is encrypted in transit and is not recorded by FamilyGuard.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Android boundaries", fontWeight = FontWeight.SemiBold)
        Text("This family version does not enforce app blocking, web filters, geofences or uninstall prevention. It does not read messages or notifications. Use Android’s dedicated family/device-management tools for enforced restrictions.", style = MaterialTheme.typography.bodySmall)
        if (state.peer != null) OutlinedButton(onClick = { confirm = "unpair" }, enabled = !state.busy) { Text("Unpair phones") }
        TextButton(onClick = { confirm = "delete" }, enabled = !state.busy) { Text("Remove this device and reset setup") }
    }
    confirm?.let { action -> AlertDialog(onDismissRequest = { confirm = null }, title = { Text(if (action == "unpair") "Unpair these phones?" else "Remove this device?") },
        text = { Text("This ends live sharing and removes the family connection. You can pair again with a new code. A server connection is required.") },
        confirmButton = { Button(onClick = { confirm = null; if (action == "unpair") repo.unpair() else repo.removeDevice() }) { Text("Confirm") } },
        dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }) }
}
