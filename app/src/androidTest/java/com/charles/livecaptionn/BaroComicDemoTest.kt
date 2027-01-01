package com.charles.livecaptionn

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import android.widget.ImageView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.comic.ComicBlock
import com.charles.livecaptionn.comic.ComicOcr
import com.charles.livecaptionn.comic.ComicOverlay
import com.charles.livecaptionn.comic.ComicTranslation
import com.charles.livecaptionn.comic.saveComicImage
import java.io.File
import android.os.ParcelFileDescriptor
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Local demo. Real bundled OCR, overlay and PNG writer. The translated line is a fixed example. */
@RunWith(AndroidJUnit4::class)
class BaroComicDemoTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test fun showAndSaveTrainDialogue() {
        val run = InstrumentationRegistry.getInstrumentation()
        val app = run.targetContext
        check(app.packageName == "com.hebi.livetranslate.debug")
        val page = run.context.assets.open("baro-train.png").use { BitmapFactory.decodeStream(it)!! }
        val output = app.getExternalFilesDir(null)
        val original = runBlocking { ComicOcr("en").use { it.read(page) } }
        val words = original.joinToString(" ") { it.text }.uppercase()
        assertTrue("Expected the English demo text", "ALMOST" in words && "THERE" in words)
        val translated = mutableListOf<ComicBlock>()
        runBlocking {
            val demo = ComicTranslation("en") { _, lines ->
                lines.map { line ->
                    when {
                        line.contains("almost", true) && line.contains("there", true) -> "곧 도착해!"
                        line.contains("almost", true) -> "이제 거의"
                        line.contains("there", true) -> "다 왔어!"
                        else -> line
                    }
                }
            }
            demo.run(original, progressive = false) { translated.addAll(it) }
        }
        assertTrue("The demo needs a translated balloon", translated.isNotEmpty())
        ParcelFileDescriptor.AutoCloseInputStream(run.uiAutomation.executeShellCommand(
            "appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow"
        )).use { it.readBytes() }
        check(Settings.canDrawOverlays(app))
        var overlay: ComicOverlay? = null
        fun capture(name: String) {
            run.waitForIdleSync()
            SystemClock.sleep(450)
            val shot = requireNotNull(run.uiAutomation.takeScreenshot())
            try {
                File(output, "baro-$name.png").outputStream().use {
                    check(shot.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { shot.recycle() }
        }
        try {
            activity.scenario.onActivity { host ->
                host.addContentView(ImageView(host).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setImageBitmap(page)
                }, ViewGroup.LayoutParams(-1, -1))
            }
            capture("original")
            activity.scenario.onActivity {
                overlay = ComicOverlay(app).apply { show(translated, page.width, page.height) }
            }
            capture("overlay")
            val copy = page.copy(Bitmap.Config.ARGB_8888, true)
            try {
                val uri = saveComicImage(app, copy, translated, UUID.randomUUID().toString(), 1)
                try {
                    requireNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                        File(output, "baro-saved.png").outputStream().use { input.copyTo(it) }
                    }
                    check(!copy.sameAs(page))
                } finally { app.contentResolver.delete(uri, null, null) }
            } finally { copy.recycle() }
        } finally {
            activity.scenario.onActivity { overlay?.close() }
        }
    }
}
