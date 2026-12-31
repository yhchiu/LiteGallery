package org.iurl.litegallery.benchmark

import android.os.Bundle
import android.os.SystemClock
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.regex.Pattern

/** Use the same English, fully granted synthetic library for every measurement. */
internal class BenchmarkLibrary {
    val ui = GalleryUi()
    val device = ui.device
    val iterations = ui.args.getString("rounds")?.toInt() ?: 5

    init {
        check(iterations in 1..50 && ui.args.getString("fixture") == "LiteGalleryBench")
    }

    fun home() = with(ui) {
        find(id("overviewTotal").text("100,160"), 90_000)
        find(id("statVideos").text("160"))
        find(id("statPhotos").text("100,000"))
        Unit
    }

    fun album() = with(ui) {
        home()
        choose("LiteGalleryBench")
        find(id("folderStatsTextView"), 30_000)
        find(By.descContains("IMG_"))
        device.waitForIdle()
    }
}

@OptIn(ExperimentalMetricApi::class)
class GalleryBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()
    private val library = BenchmarkLibrary()
    private val ui = library.ui

    @Before fun requireBenchmark() {
        check(ui.args.getString("variant") == "benchmark")
    }

    @Test fun firstIndex() = rule.measureRepeated(
        packageName = APP,
        metrics = listOf(TraceSectionMetric("GalleryIndex")),
        compilationMode = CompilationMode.Full(),
        iterations = 1,
        setupBlock = { pressHome() }
    ) {
        startActivityAndWait()
        library.home()
    }

    @Test fun cold() = rule.measureRepeated(
        packageName = APP,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Full(),
        iterations = library.iterations,
        startupMode = StartupMode.COLD,
        setupBlock = { pressHome() }
    ) {
        startActivityAndWait()
        library.home()
    }

    @Test fun images() = search("IMG")
    @Test fun videos() = search(null)

    private fun search(query: String?) = rule.measureRepeated(
        packageName = APP,
        metrics = listOf(TraceSectionMetric("GalleryBatch"), TraceSectionMetric("GalleryThumbnail")),
        compilationMode = CompilationMode.Full(),
        iterations = library.iterations,
        setupBlock = { killProcess() }
    ) {
        // Start tracing before opening the library. Trace files on shared storage
        // can advance MediaStore's generation between the home sync and submission.
        // Only the two asynchronous sections are measured, excluding setup.
        startActivityAndWait()
        library.home()
        ui.prepareSearch(query)
        ui.submit()
        val count = if (query == null) 160 else 100_000
        ui.find(ui.id("folderStatsTextView").textStartsWith("$count of 100160"), 30_000)
        ui.find(By.descContains(if (query == null) ".mp4" else "IMG_"))
        device.waitForIdle()
    }

    @Test fun shortScroll() = scroll(2)
    @Test fun longScroll() = scroll(8)

    private fun scroll(swipes: Int) = rule.measureRepeated(
        packageName = APP,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Full(),
        iterations = library.iterations,
        setupBlock = {
            killProcess()
            startActivityAndWait()
            library.album()
        }
    ) {
        val start = ui.find(ui.id("favoriteOptions")).contentDescription
        val width = device.displayWidth
        val height = device.displayHeight
        repeat(swipes) {
            check(device.swipe(width / 2, height * 4 / 5, width / 2, height / 3, 35))
        }
        device.waitForIdle()
        check(ui.find(ui.id("favoriteOptions")).contentDescription != start)
    }
}

/** Same process-external measurements for Debug, Benchmark and the actual release APK. */
class InstalledApkSample {
    private val library = BenchmarkLibrary()
    private val device = library.device

    @Test fun coldAndMemory() {
        repeat(library.iterations + 1) { iteration ->
            device.executeShellCommand("am force-stop $APP")
            val launch = device.executeShellCommand("am start -W -n $APP/.MainActivity")
            check("Status: ok" in launch && "LaunchState: COLD" in launch)
            val total = number("TotalTime", launch)
            library.album()
            SystemClock.sleep(1000)
            val memory = device.executeShellCommand("dumpsys meminfo $APP")
            val pss = number("TOTAL PSS", memory)
            val native = number("Native Heap", memory)
            val java = number("Java Heap", memory)
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("gallerySample", "$iteration,$total,$pss,$java,$native")
            })
        }
    }

    private fun number(key: String, text: String): Long {
        val match = Pattern.compile("\\b$key:\\s*(\\d+)").matcher(text)
        check(match.find()) { "Missing $key" }
        return match.group(1)!!.toLong()
    }
}
