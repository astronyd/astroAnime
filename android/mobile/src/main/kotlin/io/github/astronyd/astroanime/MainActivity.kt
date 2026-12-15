package io.github.astronyd.astroanime

import android.app.PictureInPictureParams
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.astronyd.astroanime.core.LocalDiagnostics
import io.github.astronyd.astroanime.core.PrivacyGate
import io.github.astronyd.astroanime.database.AstroDatabase
import io.github.astronyd.astroanime.database.AstroRepository
import io.github.astronyd.astroanime.designsystem.AstroTheme
import io.github.astronyd.astroanime.network.AstroHttpClientFactory
import io.github.astronyd.astroanime.network.SecureCredentialStore
import io.github.astronyd.astroanime.providers.AstroProviderHub

class MainActivity : ComponentActivity() {
    var isVideoPlaying by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            LocalDiagnostics.record("UNCAUGHT", "${thread.name}: ${throwable::class.simpleName}: ${throwable.message}")
            prevHandler?.uncaughtException(thread, throwable)
        }

        val db = AstroDatabase.getInstance(applicationContext)
        val repo = AstroRepository(db)
        val privacyGate = PrivacyGate()
        val http = AstroHttpClientFactory.create(privacyGate)
        val providers = AstroProviderHub(http, privacyGate, db.dao())
        val creds = SecureCredentialStore(applicationContext)

        setContent {
            AstroTheme {
                AstroMobileApp(
                    repo = repo,
                    privacyGate = privacyGate,
                    http = http,
                    providers = providers,
                    creds = creds,
                    onPlaybackActiveChanged = { active -> isVideoPlaying = active },
                    onRequestPip = { enterPipIfPossible() },
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (isVideoPlaying) {
            enterPipIfPossible()
        }
    }

    private fun enterPipIfPossible() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }
}
