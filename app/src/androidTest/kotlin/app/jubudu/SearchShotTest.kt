package app.jubudu

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Helper of the screenshot tour (scripts/ci/emulator_screenshots.sh): `adb input text` cannot type
 * Persian, so this opens Search, types the query given as `-e query_b64 <base64>` and saves the
 * screen to `-e out <path>`. It only runs when `-e shots true` is passed, so normal test runs skip it.
 */
class SearchShotTest {
    @Test
    fun searchWithPersianQuery() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("shots") == "true")
        val encoded = args.getString("query_b64")
        val query = String(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT), Charsets.UTF_8)
        val out = args.getString("out") ?: "/data/local/tmp/06-search-persian.png"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)

        val intent =
            requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), 20_000)
        val search = device.wait(Until.findObject(By.desc("Search")), 15_000) ?: error("no Search button")
        search.click()
        val field =
            device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000) ?: error("no search field")
        field.text = query
        Thread.sleep(4_000)
        device.executeShellCommand("screencap -p $out")
    }
}
