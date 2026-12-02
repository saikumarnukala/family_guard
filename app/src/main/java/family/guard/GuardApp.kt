package family.guard

import android.app.Application
import android.content.Intent

class GuardApp : Application() {
    private val shareServiceIntent by lazy { Intent(this, ShareService::class.java) }
    lateinit var repository: GuardRepository
    lateinit var rtc: RtcEngine
    lateinit var updates: AppUpdates
    override fun onCreate() {
        super.onCreate()
        updates = AppUpdates(this)
        repository = GuardRepository(this)
        rtc = RtcEngine(this, repository)
        repository.onSignal = { rtc.receive(it) }
        repository.onParentSession = { rtc.startReceiver(it) }
        repository.onSessionEnd = {
            rtc.stop()
            stopService(shareServiceIntent)
        }
    }
}
