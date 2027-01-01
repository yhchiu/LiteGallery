package org.iurl.litegallery.benchmark

import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Test
import java.util.regex.Pattern

/** Operates only on the two synthetic files prepared by release-05f.sh. */
class ReleaseJourney {
    private val ui = GalleryUi()
    private val device = ui.device
    private val photo = ui.id("favoriteOptions").descContains("LGProbe.jpg")
    private val positive = By.res("android", "button1")

    @Before fun launch() = with(ui) {
        check(Build.PRODUCT.startsWith("sdk_") && args.getString("fixture") == "LGSmoke")
        val fresh = args.getString("fresh") == "true"
        if (fresh) awaitMediaStore()
        device.executeShellCommand("am force-stop $APP")
        device.executeShellCommand("am start -W -n $APP/.MainActivity")
        if (fresh) {
            find(By.res(Pattern.compile("com\\.(google\\.)?android\\.permissioncontroller:id/permission_allow_all_button"))).click()
        }
        home()
        find(id("statPhotos").text("1"))
        find(id("statVideos").text("1"))
        check(device.hasObject(By.text("Network Shares")) == (args.getString("edition") == "plus"))
    }

    // On first boot the mount scan may finish after the explicit scan broadcast.
    // A later generation would correctly invalidate the gallery's edit snapshot.
    private fun awaitMediaStore() {
        check(Build.VERSION.SDK_INT == 34)
        val context = InstrumentationRegistry.getInstrumentation().context
        fun generation() = MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val start = SystemClock.elapsedRealtime()
        var changed = start
        var stamp = generation()
        while (true) {
            SystemClock.sleep(250)
            val next = generation()
            val now = SystemClock.elapsedRealtime()
            if (next != stamp) changed = now
            stamp = next
            if (now - start >= 8_000 && now - changed >= 3_000) return
            check(now - start < 45_000) { "MediaStore did not settle before first launch" }
        }
    }

    private fun home() {
        ui.find(ui.id("overviewTotal").text("2"))
        ui.find(By.text("LGSmoke"))
    }

    private fun backHome() {
        repeat(4) {
            if (device.wait(Until.hasObject(ui.id("overviewTotal")), 500)) return home()
            device.pressBack()
        }
        home()
    }

    private fun nameDialog(value: String) = with(ui) {
        find(By.res("android", "edit")).text = value
        find(positive).click()
        gone(By.res("android", "edit"))
    }

    private fun result() = with(ui) {
        find(id("folderStatsTextView"))
        find(photo)
    }

    private fun photoMenu(action: String) = with(ui) {
        device.waitForIdle()
        find(photo).click()
        choose(action)
    }

    @Test fun seed() = with(ui) {
        prepareSearch("LGProbe")
        submit()
        result()
        photoMenu("Add to favorites")
        find(By.descContains("Saved, favorite options"))
        menu("Save search")
        nameDialog("Probe rule")
        backHome()
        menu("Saved searches")
        choose("Probe rule")
        choose("Show as smart album")
        gone(By.text("Show as smart album"))
        home()
    }

    @Test fun persisted() = with(ui) {
        tap("action_favorites")
        result()
        backHome()
        menu("My albums")
        choose("Probe rule")
        result()
        check(!device.hasObject(By.descContains("LGMove.mp4")))
        tap("thumbnailImageView")
        find(id("photoImageView"))
        backHome()
        choose("LGSmoke")
        result()
        find(By.descContains("LGMove.mp4"))
        Unit
    }

    private fun play() = with(ui) {
        find(id("playButton"), 20_000).click()
        gone(id("playButton"))
        gone(id("videoLoadingIndicator"))
        // Open the overlay and require progress, not just the player Activity.
        if (!device.hasObject(id("currentTimeText"))) {
            SystemClock.sleep(550)
            tap("playerView")
        }
        find(id("currentTimeText").text(Pattern.compile(".*[1-9].*")), 15_000)
        Unit
    }

    @Test fun playback() = with(ui) {
        prepareSearch(null)
        submit()
        find(By.descContains("LGMove.mp4"))
        check(!device.hasObject(photo))
        tap("thumbnailImageView")
        play()
    }

    private fun select(action: String) = with(ui) {
        result()
        find(id("thumbnailImageView")).longClick()
        find(id("selectionToolbar"))
        menu(action)
    }

    @Test fun manualAlbum() = with(ui) {
        tap("openPhotos")
        select("Add to album")
        choose("Create manual album")
        nameDialog("Probe album")
        find(positive).click()
        gone(id("selectionToolbar"))
        backHome()
        menu("My albums")
        choose("Probe album")
        result()
        photoMenu("Remove from this album")
        find(positive).click()
        find(id("emptyView"))
        backHome()
        tap("openPhotos")
        result()
        Unit
    }

    private fun systemConsent() = with(ui) {
        val button = find(By.res("android", "button1").pkg(Pattern.compile("com\\.(google\\.)?android\\.providers\\.media.*")))
        button.click()
        gone(positive)
    }

    @Test fun trashAndRestore() = with(ui) {
        tap("openPhotos")
        select("Move to Trash")
        find(positive).click()
        systemConsent()
        find(id("emptyView"))
        backHomeAfterTrash()
        if (device.hasObject(id("action_trash_bin"))) tap("action_trash_bin") else menu("Trash Bin")
        tap("restoreButton")
        systemConsent()
        find(id("emptyView"))
        device.pressBack()
        home()
        tap("openPhotos")
        result()
        Unit
    }

    private fun backHomeAfterTrash() {
        device.pressBack()
        ui.find(ui.id("overviewTotal").text("1"))
    }

    @Test fun settings() = with(ui) {
        if (device.hasObject(id("action_settings"))) tap("action_settings") else menu("Settings")
        find(By.text("Offline forever"))

        val editionLabel = if (args.getString("edition") == "plus") "Plus" else "Core"
        val screens = listOf(
            "Display Settings" to listOf("Theme", "Default Sort Order"),
            "Video Settings" to listOf("Video resume and history", "Single Tap Action"),
            "Quick Rename Settings" to listOf("History Count"),
            "Storage & Privacy Settings" to listOf("Show Folder Access Prompt", "Trash Retention"),
            "Settings Backup" to listOf("Export Settings", "Import Settings"),
            "Advanced Settings" to listOf("Enable Playback Diagnostics"),
            "About" to listOf("Edition", "Version", editionLabel)
        )

        screens.forEach { (category, expectedLabels) ->
            choose(category)
            gone(By.text("Offline forever"))
            expectedLabels.forEach { label -> find(By.text(label)) }
            if (category == "Display Settings") {
                choose("Default Sort Order")
                find(By.text("Sort by Date (Newest First)"))
                find(By.res("android", "button2")).click()
                gone(By.res("android", "button2"))

                choose("Theme")
                find(id("pack_list"))
                find(By.text("First Light"))
                scrollToText("Custom", down = true).click()
                scrollToText("Customize Theme…", down = true).click()
                find(By.text("Custom Theme"))
                device.pressBack()
                find(id("pack_list"))
                scrollToText("First Light", down = false).click()
                gone(By.text("Customize Theme…"))
                find(id("pack_list"))
                find(By.text("First Light"))
                device.pressBack()
                find(By.text("Default Sort Order"))
            }
            if (category == "Video Settings") {
                choose("Playback history")
                find(id("status").text("Playback history is off. Choose a resume mode in Video Settings to start recording."))
                device.pressBack()
                find(By.text("Single Tap Action"))
            }
            device.pressBack()
            find(By.text("Offline forever"))
        }

        backHome()
    }

    @Test fun networkPlayback() = with(ui) {
        check(args.getString("edition") == "plus")
        val host = requireNotNull(args.getString("fixtureHost"))
        val protocol = requireNotNull(args.getString("protocol"))
        check(protocol in setOf("smb", "nfs"))
        val nfs = protocol == "nfs"
        choose("Network Shares")
        find(id("addressEditText")).text = if (nfs) "nfs://$host/srv/lg" else "smb://$host/lg"
        tap("connectButton")
        if (nfs) {
            find(id("exportEditText")).text = "/srv/lg"
            find(positive).click()
            find(id("serverNameText").text(host)).click()
        } else {
            find(id("guestCheckBox")).let { if (!it.isChecked) it.click() }
            find(positive).click()
        }
        find(id("addressEditText").textStartsWith("$protocol://"))
        choose("videos")
        choose("fast.mp4")
        play()
    }
}
