package org.iurl.litegallery.benchmark

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

internal const val APP = "org.iurl.litegallery"

internal class GalleryUi {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    val args = InstrumentationRegistry.getArguments()
    fun id(name: String) = By.res(APP, name)
    fun find(selector: BySelector, ms: Long = 10_000): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), ms)) { "Missing $selector" }

    fun gone(selector: BySelector) {
        check(device.wait(Until.gone(selector), 10_000)) { "Still showing $selector" }
    }

    fun tap(name: String) = find(id(name)).click()
    fun choose(label: String) = find(By.text(label)).click()
    fun menu(label: String) {
        find(By.desc("More options")).click()
        choose(label)
    }

    fun prepareSearch(query: String?) {
        tap("action_search")
        val editor = find(id("search_src_text"))
        if (query == null) {
            tap("searchTypeChip")
            find(id("searchTypeChip").text("Images")).click()
            find(id("searchTypeChip").text("Videos"))
        } else {
            editor.text = query
            find(id("search_src_text").text(query))
        }
        device.waitForIdle()
    }

    fun submit() = tap("search_mag_icon")
}
