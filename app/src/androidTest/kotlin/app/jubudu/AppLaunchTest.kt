package app.jubudu

import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Launches the app from the launcher intent and checks it shows a first screen and stays alive. */
class AppLaunchTest {
    @Test
    fun launchesAndShowsFirstScreenWithoutCrashing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context: Context = instrumentation.targetContext
        val pkg = context.packageName
        val device = UiDevice.getInstance(instrumentation)

        val label = context.packageManager.getApplicationLabel(context.applicationInfo).toString()
        assertTrue("app label should start with Jubudu, was '$label'", label.startsWith("Jubudu"))

        device.pressHome()
        val intent =
            requireNotNull(context.packageManager.getLaunchIntentForPackage(pkg)) { "no launch intent for $pkg" }
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)

        // First screen (onboarding on a fresh install) is up when a window of the app is on screen.
        assertTrue("app window did not appear", device.wait(Until.hasObject(By.pkg(pkg).depth(0)), 30_000))
        // Let the first frames and any start-up work run, then require the app is still in front
        // (a crash would show the system "has stopped" dialog and drop the app window).
        Thread.sleep(5_000)
        // Saved to AGP's additional-test-output directory, which Gradle pulls before the app is uninstalled.
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { dir ->
            File(dir).mkdirs()
            device.takeScreenshot(File(dir, "launch.png"))
        }
        assertTrue("app is no longer in the foreground (crash?)", device.hasObject(By.pkg(pkg)))
        assertTrue("crash dialog shown", !device.hasObject(By.textContains("keeps stopping")))
        assertTrue("crash dialog shown", !device.hasObject(By.textContains("has stopped")))
    }
}
