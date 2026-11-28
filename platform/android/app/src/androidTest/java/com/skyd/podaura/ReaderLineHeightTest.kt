package com.skyd.podaura

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import com.skyd.podaura.ui.activity.MainActivity
import com.skyd.podaura.ui.component.webview.HtmlStyleMode
import com.skyd.podaura.ui.component.webview.PodAuraWebView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReaderLineHeightTest {
    @Test
    fun spacingOverridesFeedStylesWithoutReplacingThePlayingDocument() {
        val height = mutableStateOf<Float?>(null)
        val mode = mutableStateOf(HtmlStyleMode.ReaderTheme)
        val content = """
            <style>.compact { line-height: 1 !important } p[style].plain, #inline[style*="line-height:3"] { display:none }</style>
            <h1 style="font-size:32px">Title<br>Title</h1><p class="plain">Body</p>
            <p class="compact">Compact</p><p id="inline" style="line-height:3 !important">Inline</p>
            <audio></audio>
        """.trimIndent()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    PodAuraWebView(
                        content = content,
                        styleMode = mode.value,
                        readerFontSize = 16f,
                        lineHeightMultiplier = height.value,
                    )
                }
            }
            lateinit var view: WebView
            await {
                scenario.onActivity { activity ->
                    (activity.window.decorView as ViewGroup).descendants.filterIsInstance<WebView>()
                        .firstOrNull()?.let { view = it }
                }
                runCatching { view }.isSuccess
            }
            val ratios = """
                Array.from(document.querySelectorAll('article, h1, p')).map(e => {
                    const s = getComputedStyle(e);
                    return (parseFloat(s.lineHeight) / parseFloat(s.fontSize)).toFixed(1);
                }).join(',')
            """.trimIndent()
            val plainVisible = "getComputedStyle(document.querySelector('.plain')).display !== 'none'"
            val original = "document.querySelector('#inline').getAttribute('style') === 'line-height:3 !important' && " +
                    "getComputedStyle(document.querySelector('#inline')).display === 'none'"
            await { js(view, "!!document.querySelector('#inline') && $original") == "true" }
            assertEquals("true", js(view, plainVisible))
            js(view, "window.originalArticle = document.querySelector('article')")
            scenario.onActivity { height.value = 1.7f }
            await { js(view, ratios) == "\"1.7,1.7,1.7,1.7,1.7\"" }
            assertEquals("true", js(view, plainVisible))
            assertEquals("true", js(view, "window.originalArticle === document.querySelector('article')"))
            js(view, "document.querySelector('article').insertAdjacentHTML('beforeend', '<p class=compact>Late</p>')")
            await { js(view, ratios) == "\"1.7,1.7,1.7,1.7,1.7,1.7\"" }

            // A local media stream exercises playback without network access or a bundled asset.
            js(view, """
                document.addEventListener('click', function() {
                    window.player = document.querySelector('audio');
                    window.audioContext = new AudioContext();
                    const output = audioContext.createMediaStreamDestination();
                    const tone = audioContext.createOscillator();
                    tone.connect(output);
                    tone.start();
                    player.srcObject = output.stream;
                    audioContext.resume();
                    player.play();
                }, {once: true});
            """.trimIndent())
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int) = scenario.onActivity {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 12f, 12f, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
            touch(MotionEvent.ACTION_DOWN)
            SystemClock.sleep(50)
            touch(MotionEvent.ACTION_UP)
            await { js(view, "!!window.player && !player.paused && player.currentTime > 0") == "true" }
            val before = js(view, "player.currentTime").toDouble()
            scenario.onActivity { height.value = 2f }
            await { js(view, ratios) == "\"2.0,2.0,2.0,2.0,2.0,2.0\"" }
            scenario.onActivity { height.value = null }
            await { js(view, original) == "true" }
            assertEquals("true", js(view, plainVisible))
            assertEquals("true", js(view, "window.player === document.querySelector('audio') && !player.paused && player.currentTime >= $before"))

            scenario.onActivity {
                mode.value = HtmlStyleMode.HarmonizedSource
                height.value = 2f
            }
            await { js(view, "typeof window.player") == "\"undefined\"" }
            await { js(view, ratios) == "\"2.0,2.0,2.0,2.0,2.0\"" }
        }
    }

    private fun js(view: WebView, code: String): String {
        val result = LinkedBlockingQueue<String>()
        getInstrumentation().runOnMainSync { view.evaluateJavascript(code) { result.add(it) } }
        return checkNotNull(result.poll(5, TimeUnit.SECONDS)) { "No JavaScript result for $code" }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for the reader" }
            SystemClock.sleep(50)
        }
    }
}
