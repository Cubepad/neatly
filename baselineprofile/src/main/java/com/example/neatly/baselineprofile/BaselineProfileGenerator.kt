package com.example.neatly.baselineprofile

import android.content.Intent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The profiling build has its own app id (see app/build.gradle.kts), so it never touches your notes. */
private const val PACKAGE = "io.github.cubepad.neatly.profile"

/**
 * Writes the app's baseline profile from a real run. With a device connected (API 33+):
 *
 *     ./gradlew :app:generateReleaseBaselineProfile
 *
 * The result is saved to app/src/release/generated/baselineProfiles.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    private var seeded = false

    @Test
    fun generate() = rule.collect(
        packageName = PACKAGE,
        maxIterations = 3,
        stableIterations = 2,
        includeInStartupProfile = true,
    ) {
        if (!seeded) { repeat(8) { addNote(it) }; seeded = true; killProcess() }
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.desc("New note menu")), 10_000)
        scroll()
        tap(By.textStartsWith("Sample note"))
        back()
        tap(By.textStartsWith("Search notes"))
        back()
        tap(By.desc("Open menu"))
        tap(By.text("Settings"))
        scroll()
        back()
    }

    /** Shares a little text into Neatly, which makes a note. */
    private fun MacrobenchmarkScope.addNote(i: Int) {
        startActivityAndWait(
            Intent(Intent.ACTION_SEND).setPackage(PACKAGE).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "# Sample note $i\nSome **bold** and *italic* text, a link to example.com\n- one\n- two\n- three")
        )
        settle()
        device.pressBack()
        settle()
    }

    private fun MacrobenchmarkScope.scroll() {
        for (direction in listOf(Direction.DOWN, Direction.UP)) {
            try {
                val list = device.findObject(By.scrollable(true)) ?: return
                list.setGestureMargin(device.displayWidth / 5) // clear of the system gesture edges
                list.fling(direction)
            } catch (_: StaleObjectException) {
                // Redrawn mid-gesture: skip this one rather than fail the run.
            }
            settle()
        }
    }

    private fun MacrobenchmarkScope.tap(selector: androidx.test.uiautomator.BySelector) {
        device.wait(Until.findObject(selector), 3_000)?.click()
        settle()
    }

    private fun MacrobenchmarkScope.back() { device.pressBack(); settle() }

    private fun MacrobenchmarkScope.settle() { device.waitForIdle(); Thread.sleep(700) }
}
