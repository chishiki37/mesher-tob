package app.hermes.android

import android.app.Application
import app.hermes.android.core.AppContext
import app.hermes.android.vm.AppStore

class HermesApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppContext.app = this
        AppStore.start()
    }
}
