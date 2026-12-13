package app.bluedotoff

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Notification preview only. Leave setup and the main activity's auto-reapply lifecycle alone. */
class UpdateGuideActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tag = UpdateCheck.preview(this)
        if (tag == null || intent.action != UpdateCheck.PREVIEW) {
            finish()
            return
        }
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { JournalStore(applicationContext).entries() }
            }
            val m = UiModel(
                journalProblem = saved.isFailure, entries = saved.getOrDefault(emptyList()),
                backgroundWatch = BackgroundWatch.enabled(this@UpdateGuideActivity),
                autoReapply = getSharedPreferences("ui-state", 0).getBoolean("autoReapply", true)
            )
            setContent {
                MaterialTheme(colorScheme = BlueDotAppearance.scheme(this@UpdateGuideActivity, isSystemInDarkTheme(), 0f)) {
                    UpdatePreview(m, tag, { finish() }) {
                        if (tag == UpdateCheck.preview(this@UpdateGuideActivity))
                            UpdateCheck.open(this@UpdateGuideActivity, UpdateCheck.Release(tag))
                        finish()
                    }
                }
            }
        }
    }
}
