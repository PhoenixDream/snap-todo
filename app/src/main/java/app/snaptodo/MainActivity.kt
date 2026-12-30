package app.snaptodo

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    var openId by mutableStateOf<Long?>(null)
    var access by mutableStateOf(Access.NONE)
    var busy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openId = savedInstanceState?.getLong("open", 0)?.takeIf { it > 0 }
        if (savedInstanceState == null) handle(intent)
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= 31 ->
                    LocalContext.current.let { if (dark) dynamicDarkColorScheme(it) else dynamicLightColorScheme(it) }
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colors) { AppScreen(this) }
        }
    }

    override fun onResume() {
        super.onResume()
        access = repo.access()
        scan()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("open", openId ?: 0)
    }

    private fun handle(intent: Intent) {
        // 从「最近任务」重新打开时会带上旧的分享内容，不能重复导入
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (uri?.scheme == "content") importImage(uri)
        } else if (intent.data?.scheme == "snaptodo") {
            openId = intent.data?.lastPathSegment?.toLongOrNull()
        }
    }

    fun permissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            Manifest.permission.POST_NOTIFICATIONS
        )
        Build.VERSION.SDK_INT == 33 ->
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.POST_NOTIFICATIONS)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun scan(announce: Boolean = false) {
        if (busy || access == Access.NONE) return
        busy = true
        ScanWorker.watch(this)
        lifecycleScope.launch {
            try {
                val r = repo.scan()
                val failed = if (r.failed > 0) "，${r.failed} 张识别失败" else ""
                if (announce || r.added > 0 || r.failed > 0)
                    toast(if (r.scanned == 0) "没有新截图" else "看了 ${r.scanned} 张截图，新增 ${r.added} 条$failed")
            } finally { busy = false }
        }
    }

    fun importImage(uri: Uri) {
        lifecycleScope.launch {
            try { openId = repo.import(uri) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { toast("这张图片读取失败") }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
