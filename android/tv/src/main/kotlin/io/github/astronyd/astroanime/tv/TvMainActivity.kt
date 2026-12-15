package io.github.astronyd.astroanime.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import io.github.astronyd.astroanime.core.LocalDiagnostics
import io.github.astronyd.astroanime.core.PrivacyGate
import io.github.astronyd.astroanime.database.AstroDatabase
import io.github.astronyd.astroanime.database.AstroRepository
import io.github.astronyd.astroanime.designsystem.AstroTheme
import io.github.astronyd.astroanime.network.AstroHttpClientFactory
import io.github.astronyd.astroanime.providers.AstroProviderHub

class TvMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            LocalDiagnostics.record("UNCAUGHT", "${thread.name}: ${throwable::class.simpleName}: ${throwable.message}")
            prevHandler?.uncaughtException(thread, throwable)
        }

        val db = AstroDatabase.getInstance(applicationContext)
        val repo = AstroRepository(db)
        val gate = PrivacyGate()
        val http = AstroHttpClientFactory.create(gate)
        val providers = AstroProviderHub(http, gate, db.dao())

        setContent {
            AstroTheme {
                AstroTvApp(
                    repo = repo,
                    privacyGate = gate,
                    http = http,
                    providers = providers,
                )
            }
        }
    }
}
