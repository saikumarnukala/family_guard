package family.guard

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class AppRelease(val versionCode: Long, val versionName: String, val tag: String, val minSdk: Int,
    val size: Long, val sha256: String, val url: String, val notes: String)
data class UpdateState(val checking: Boolean = false, val downloading: Boolean = false, val progress: Int = 0,
    val release: AppRelease? = null, val ready: Boolean = false, val message: String? = null)

class AppUpdates(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS).callTimeout(10, TimeUnit.MINUTES)
        .followSslRedirects(false).build()
    private val mutable = MutableStateFlow(UpdateState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    @Volatile private var call: Call? = null
    private var lastCheck = 0L
    private val directory get() = File(context.cacheDir, "updates").apply { mkdirs() }
    private val apk get() = File(directory, UpdatePolicy.APK_NAME)

    fun checkIfDue() {
        if (System.currentTimeMillis() - lastCheck > TimeUnit.HOURS.toMillis(6)) check()
    }
    fun check() {
        if (job?.isActive == true) return
        mutable.update { it.copy(checking = true, message = null) }
        job = scope.launch {
            try {
                val release = withContext(Dispatchers.IO) { latest() }
                lastCheck = System.currentTimeMillis()
                val newer = release?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
                val previous = state.value.release
                val retainReady = newer != null && previous == newer && state.value.ready && apk.exists()
                mutable.update { it.copy(checking = false, release = newer, ready = retainReady,
                    message = when {
                        release == null -> "No downloadable update has been published yet."
                        newer == null -> "You’re using the latest available version."
                        newer.minSdk > Build.VERSION.SDK_INT -> "This update needs Android API ${newer.minSdk} or later."
                        else -> "Version ${newer.versionName} is available."
                    }) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(checking = false, message = e.message ?: "Could not check for updates. Try again.") } }
            finally { call = null }
        }
    }
    private fun request(url: String) = client.newCall(Request.Builder().url(url)
        .header("User-Agent", "FamilyGuard/${BuildConfig.VERSION_NAME}")
        .header("Accept", "application/vnd.github+json").build()).also { call = it }

    private fun readJson(url: String, maxBytes: Long, missingReleaseAllowed: Boolean = false): JSONObject? {
        request(url).execute().use { response ->
            if (missingReleaseAllowed && response.code == 404) return null
            check(response.isSuccessful) { if (response.code == 403 || response.code == 429)
                "Update checks are temporarily rate limited. Try again later." else "Could not retrieve update information (${response.code})." }
            val body = response.body ?: error("Empty update response")
            require(body.contentLength() <= maxBytes) { "Update information is too large" }
            val output = java.io.ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= maxBytes) { "Update information is too large" }
                    output.write(buffer, 0, count)
                }
            }
            val bytes = output.toByteArray()
            return JSONObject(String(bytes, Charsets.UTF_8))
        }
    }
    private fun latest(): AppRelease? {
        val release = readJson(UpdatePolicy.LATEST_URL, 512 * 1024, true) ?: return null
        require(!release.optBoolean("draft") && !release.optBoolean("prerelease")) { "This release is not ready for installation" }
        val tag = release.getString("tag_name")
        val assets = release.getJSONArray("assets")
        fun asset(name: String): JSONObject = (0 until assets.length()).map { assets.getJSONObject(it) }
            .singleOrNull { it.optString("name") == name && it.optString("state") == "uploaded" }
            ?: error("This release does not include a complete app update yet.")
        val metadataAsset = asset(UpdatePolicy.MANIFEST_NAME)
        val metadataUrl = metadataAsset.getString("browser_download_url")
        UpdatePolicy.validateAssetUrl(metadataUrl, tag, UpdatePolicy.MANIFEST_NAME)
        val manifest = readJson(metadataUrl, 32 * 1024) ?: error("Missing update information")
        require(manifest.getInt("schemaVersion") == 1 && manifest.getString("applicationId") == BuildConfig.APPLICATION_ID) { "Update is for a different application" }
        val apkAsset = asset(UpdatePolicy.APK_NAME)
        val apkUrl = apkAsset.getString("browser_download_url")
        UpdatePolicy.validateAssetUrl(apkUrl, tag, UpdatePolicy.APK_NAME)
        val update = AppRelease(manifest.getLong("versionCode"), manifest.getString("versionName"), tag,
            manifest.getInt("minSdk"), manifest.getLong("size"), manifest.getString("sha256"), apkUrl,
            manifest.optString("notes").take(6000))
        UpdatePolicy.validateManifest(update.versionCode, update.versionName, tag, update.minSdk, update.size, update.sha256)
        require(manifest.getString("assetName") == UpdatePolicy.APK_NAME && apkAsset.getLong("size") == update.size) { "Update asset does not match its metadata" }
        val githubDigest = apkAsset.optString("digest")
        if (githubDigest.startsWith("sha256:")) require(githubDigest.substringAfter(':').equals(update.sha256, true)) { "Update digests do not match" }
        return update
    }

    fun download() {
        if (job?.isActive == true) return
        val release = state.value.release ?: return
        if (release.minSdk > Build.VERSION.SDK_INT) return
        mutable.update { it.copy(downloading = true, ready = false, progress = 0, message = "Downloading update…") }
        job = scope.launch {
            val partial = File(directory, "download.part")
            try {
                withContext(Dispatchers.IO) {
                    require(directory.usableSpace > release.size + 32 * 1024 * 1024) { "Not enough free storage for this update" }
                    request(release.url).execute().use { response ->
                        check(response.isSuccessful) { "The update download failed (${response.code}). Try again." }
                        val body = response.body ?: error("Empty update download")
                        require(body.contentLength() == -1L || body.contentLength() == release.size) { "Unexpected update download size" }
                        var total = 0L
                        body.byteStream().use { input -> partial.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= release.size) { "Update exceeds the expected download size" }
                                output.write(buffer, 0, count)
                                val percent = (total * 100 / release.size).toInt()
                                if (percent != state.value.progress) mutable.update { it.copy(progress = percent) }
                            }
                        } }
                        require(total == release.size) { "Download was interrupted. Try downloading again." }
                    }
                    validateApk(partial, release)
                    if (apk.exists()) check(apk.delete()) { "Could not replace the previous download" }
                    check(partial.renameTo(apk)) { "Could not save the update" }
                }
                mutable.update { it.copy(downloading = false, ready = true, progress = 100, message = "Update verified. Ready to install.") }
            } catch (e: CancellationException) { mutable.update { it.copy(downloading = false, message = "Download cancelled") }; throw e }
            catch (e: Exception) { mutable.update { it.copy(downloading = false, message = e.message ?: "Download failed. Try again.") } }
            finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { partial.delete() }; call = null }
        }
    }
    @Suppress("DEPRECATION")
    private fun validateApk(file: File, release: AppRelease) {
        require(file.length() == release.size) { "Update file is incomplete" }
        UpdatePolicy.verifyChecksum(file, release.sha256)
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("The downloaded file is not a valid Android app")
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        require(archive.packageName == context.packageName && archive.longVersionCode == release.versionCode &&
            archive.longVersionCode > installed.longVersionCode && archive.versionName == release.versionName) { "Update package or version does not match" }
        require((archive.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) <= Build.VERSION.SDK_INT) { "This update needs a newer Android version" }
        fun signers(info: android.content.pm.PackageInfo) = info.signingInfo?.apkContentsSigners?.map { signature ->
            java.security.MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }?.toSet().orEmpty()
        val currentSigners = signers(installed)
        require(currentSigners.isNotEmpty() && currentSigners == signers(archive)) {
            "This update was signed with a different key. Install only an update signed by the original FamilyGuard key."
        }
    }
    suspend fun verifiedFile(): File = withContext(Dispatchers.IO) {
        val release = state.value.release ?: error("Check for updates first")
        require(state.value.ready) { "Download the update first" }
        validateApk(apk, release)
        apk
    }
    fun cancel() { call?.cancel(); job?.cancel() }
    fun message(value: String) { mutable.update { it.copy(message = value) } }
}
