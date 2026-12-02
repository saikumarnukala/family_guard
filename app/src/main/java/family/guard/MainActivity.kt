package family.guard

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as GuardApp
    private val repo get() = app.repository
    private var pendingShare: LiveSession? = null
    private var pendingLocation: ChildRequest? = null
    private val installPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (packageManager.canRequestPackageInstalls()) installUpdate()
        else app.updates.message("To install, allow FamilyGuard under Install unknown apps, then tap Install update again.")
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val live = pendingShare
        if (live != null) {
            if (requiredPermissions(live.kind).all(::granted)) continueSharing(live)
            else { repo.respondShare(live.id, false); repo.notice("Sharing needs permission and visible notifications."); pendingShare = null }
        } else pendingLocation?.let { request ->
            pendingLocation = null
            if (granted(Manifest.permission.ACCESS_COARSE_LOCATION)) shareLocation(request)
            else { repo.respondCommand(request, false); repo.notice("Location permission was declined") }
        }
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val live = pendingShare
        if (live != null && result.resultCode == Activity.RESULT_OK && result.data != null) startSharing(live, result.data)
        else if (live != null) repo.respondShare(live.id, false)
        pendingShare = null
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            FamilyGuardTheme {
                GuardScreen(repo, app.rtc, app.updates, onInstallUpdate = ::installUpdate,
                    onAcceptShare = ::acceptShare,
                    onAcceptCommand = { request ->
                        if (request.command == "location") requestLocation(request) else repo.respondCommand(request, true)
                    },
                    onUsageSettings = { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
                    hasUsageAccess = { DeviceInsights.hasUsageAccess(this) },
                    onShareReport = { includeUsage ->
                        if (repo.report(DeviceInsights.report(this, includeUsage))) repo.notice("Report sent to your parent")
                    },
                    onMap = { location ->
                        val uri = "geo:${location.latitude},${location.longitude}?q=${location.latitude},${location.longitude}(Shared+location)".toUri()
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure { repo.notice("Install a maps app to open this location") }
                    })
            }
        }
    }
    override fun onStart() { super.onStart(); repo.appVisible = true; repo.connect(); app.updates.checkIfDue() }
    private fun installUpdate() {
        if (repo.state.value.live != null) {
            app.updates.message("Stop the live sharing session before installing an update."); return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            runCatching { installPermission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:$packageName".toUri())) }
                .onFailure { app.updates.message("Open Android Settings → Apps → FamilyGuard → Install unknown apps, then allow updates.") }
            return
        }
        lifecycleScope.launch {
            try {
                val file = app.updates.verifiedFile()
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.updates", file)
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                app.updates.message("Confirm the update in Android’s installer. If you cancel, tap Install update to try again.")
            } catch (e: Exception) { app.updates.message(e.message ?: "Could not open the Android installer") }
        }
    }
    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        repo.appVisible = false
        // Parent viewing ends when leaving the app; child capture continues only via its visible service.
        if (repo.state.value.role == "parent") {
            if (repo.state.value.live != null) repo.stopSharing()
            repo.disconnect()
        } else if (repo.state.value.live?.accepted != true && pendingShare == null) repo.disconnect()
    }
    private fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    private fun requiredPermissions(kind: String) = buildList {
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        if (kind == "camera") add(Manifest.permission.CAMERA)
        if (kind == "microphone") add(Manifest.permission.RECORD_AUDIO)
    }
    private fun acceptShare(live: LiveSession) {
        pendingShare = live
        val missing = requiredPermissions(live.kind).filterNot(::granted)
        if (missing.isEmpty()) continueSharing(live) else permissions.launch(missing.toTypedArray())
    }
    private fun continueSharing(live: LiveSession) {
        if (live.kind == "screen") projection.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        else { startSharing(live, null); pendingShare = null }
    }
    private fun startSharing(live: LiveSession, capture: Intent?) {
        if (repo.state.value.live?.id != live.id || System.currentTimeMillis() >= live.expiresAt) {
            repo.notice("This request expired. Ask your parent to try again."); return
        }
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            repo.respondShare(live.id, false); repo.notice("Keep FamilyGuard open to start sharing."); return
        }
        runCatching {
            ContextCompat.startForegroundService(this, Intent(this, ShareService::class.java)
                .putExtra("sessionId", live.id).putExtra("kind", live.kind).putExtra("projection", capture))
        }.onFailure { repo.stopSharing(); repo.notice("Android could not start sharing: ${it.message}") }
    }
    private fun requestLocation(request: ChildRequest) {
        if (granted(Manifest.permission.ACCESS_COARSE_LOCATION)) shareLocation(request)
        else { pendingLocation = request; permissions.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)) }
    }
    private fun shareLocation(request: ChildRequest) {
        lifecycleScope.launch {
            repo.notice("Finding your approximate location…")
            val location = runCatching { DeviceInsights.location(this@MainActivity) }.getOrNull()
            if (repo.state.value.request?.id != request.id) { repo.notice("Location request expired"); return@launch }
            if (location == null) { repo.respondCommand(request, false); repo.notice("No recent location fix. Turn on Location and try again.") }
            else {
                if (repo.report(DeviceInsights.report(this@MainActivity, false).put("location", location))) {
                    repo.respondCommand(request, true); repo.notice("Approximate location shared once")
                }
            }
        }
    }
}
