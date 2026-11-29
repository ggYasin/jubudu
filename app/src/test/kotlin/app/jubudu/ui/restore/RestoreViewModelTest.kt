package app.jubudu.ui.restore

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.backup.restore.BackupFileKind
import app.jubudu.data.backup.restore.DataOperationLock
import app.jubudu.data.backup.restore.RestoreCoordinator
import app.jubudu.data.backup.restore.RestoreEngine
import app.jubudu.data.backup.restore.RestoreLauncher
import app.jubudu.data.backup.restore.RestoreMode
import app.jubudu.data.backup.restore.RestoreProgress
import app.jubudu.data.backup.restore.RestoreRejectedException
import app.jubudu.data.backup.restore.RestoreReport
import app.jubudu.data.backup.restore.RestoreRequest
import app.jubudu.data.backup.restore.RestoreSource
import app.jubudu.data.backup.restore.RestoredScheduleStore
import app.jubudu.data.backup.restore.RestoredScheduledItem
import app.jubudu.testing.InMemoryPreferencesDataStore
import app.jubudu.testing.MemoryBackupDocumentStore
import app.jubudu.ui.common.UiPrefs
import app.jubudu.work.BackupDocumentStore
import app.jubudu.work.RestoreSourceFactory
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** The restore screen's states: pick, preview, confirm, running, cancel, result, errors. Fakes for the engine and the launcher. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RestoreViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dispatcher = StandardTestDispatcher()
    private val store = MemoryBackupDocumentStore()
    private val coordinator = RestoreCoordinator()
    private val launched = mutableListOf<RestoreRequest>()
    private val scheduledCalls = mutableListOf<Triple<String, String, Long>>()
    private var dry = RestoreReport(dryRun = true, mode = RestoreMode.APP_ONLY, inFile = 3, toAdd = 2, alreadyPresent = 1)
    private var dryFails: Exception? = null

    private val engine =
        object : RestoreEngine {
            override fun currentMode() = RestoreMode.APP_ONLY

            override suspend fun dryRun(
                source: RestoreSource,
                onProgress: suspend (RestoreProgress) -> Unit,
            ): RestoreReport {
                dryFails?.let { throw it }
                return dry
            }
        }
    private val launcher =
        RestoreLauncher { request ->
            if (!coordinator.tryBegin(request.label)) {
                false
            } else {
                launched += request
                true
            }
        }

    private fun vm(): RestoreViewModel {
        File(context.filesDir, "restored-scheduled.json").delete()
        val prefs = UiPrefs(InMemoryPreferencesDataStore())
        kotlinx.coroutines.runBlocking { prefs.setBackupDirectoryUri("content://tree/backup") }
        val factory =
            object : BackupDocumentStore.Factory {
                override fun create(treeUri: android.net.Uri) = store
            }
        return RestoreViewModel(
            context,
            engine,
            coordinator,
            launcher,
            prefs,
            factory,
            RestoreSourceFactory(context, factory),
            RestoredScheduleStore(context),
            { dest, body, _, at ->
                scheduledCalls += Triple(dest, body, at)
                1L
            },
        )
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        DataOperationLock.reset()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        DataOperationLock.reset()
    }

    private fun write(
        name: String,
        text: String,
    ) = store.openForWrite(name, "text/plain")!!.use { it.write(text.toByteArray()) }

    private val xmlText = "<?xml version='1.0'?>\n<smses count=\"0\"></smses>"

    /** The kind of the picked file is read on the real IO dispatcher: let it finish before looking at the state. */
    private fun kotlinx.coroutines.test.TestScope.settle(
        vm: RestoreViewModel,
        done: (RestorePhase) -> Boolean,
    ) {
        repeat(300) {
            advanceUntilIdle()
            if (done(vm.state.value.phase)) return
            Thread.sleep(20)
        }
    }

    private fun pick(
        vm: RestoreViewModel,
        name: String,
    ) {
        vm.pickFromFolder(FoundBackup(name, BackupFileKind.UNKNOWN, null, 10L, null, hasExtras = false))
    }

    @Test
    fun `an xml file goes to a preview and confirm starts one worker and shows running at once`() =
        runTest(dispatcher) {
            write("jubudu-sms-20260101000000.xml", xmlText)
            val vm = vm()
            pick(vm, "jubudu-sms-20260101000000.xml")
            settle(vm) { it is RestorePhase.Preview }
            val preview = vm.state.value.phase as RestorePhase.Preview
            assertThat(preview.report.toAdd).isEqualTo(2)

            vm.confirm()
            vm.confirm()

            assertThat(launched).hasSize(1)
            assertThat(launched.single().kind).isEqualTo(BackupFileKind.XML)
            assertThat(vm.state.value.phase).isInstanceOf(RestorePhase.Running::class.java)
        }

    @Test
    fun `progress from the worker shows and the result shows after it and survives a new screen`() =
        runTest(dispatcher) {
            val vm = vm()
            assertThat(coordinator.tryBegin("x")).isTrue()
            advanceUntilIdle()
            coordinator.progress(5, 10, dry)
            advanceUntilIdle()
            assertThat((vm.state.value.phase as RestorePhase.Running).done).isEqualTo(5)

            coordinator.finish(dry.copy(dryRun = false, added = 2))
            advanceUntilIdle()
            assertThat((vm.state.value.phase as RestorePhase.Done).report.added).isEqualTo(2)

            // Leaving and coming back: a new view model of the same app shows the same result.
            val again = vm()
            advanceUntilIdle()
            assertThat(again.state.value.phase).isInstanceOf(RestorePhase.Done::class.java)
        }

    @Test
    fun `a cancelled restore shows the result with the cancelled flag`() =
        runTest(dispatcher) {
            val vm = vm()
            coordinator.tryBegin("x")
            advanceUntilIdle()
            coordinator.finish(dry.copy(dryRun = false, added = 1, cancelled = true))
            advanceUntilIdle()
            assertThat((vm.state.value.phase as RestorePhase.Done).report.cancelled).isTrue()
        }

    @Test
    fun `the settings file, the side file and unknown files are rejected with a clear message and start nothing`() =
        runTest(dispatcher) {
            val vm = vm()
            write("a.json", """{"type":"jubudu-settings","settings":{}}""")
            write("b.jsonl", """{"format":"jubudu-extras","version":1}""")
            write("c.txt", "hello")
            for (name in listOf("a.json", "b.jsonl", "c.txt")) {
                pick(vm, name)
                settle(vm) { it is RestorePhase.Failed }
                val failed = vm.state.value.phase as RestorePhase.Failed
                assertThat(failed.reason).isNotEmpty()
                vm.reset()
                advanceUntilIdle()
            }
            assertThat(launched).isEmpty()
        }

    @Test
    fun `a dry run that fails shows the reason and confirm does nothing`() =
        runTest(dispatcher) {
            write("x.xml", xmlText)
            dryFails = RestoreRejectedException("not an SMS backup")
            val vm = vm()
            pick(vm, "x.xml")
            settle(vm) { it is RestorePhase.Failed }
            assertThat((vm.state.value.phase as RestorePhase.Failed).reason).isEqualTo("not an SMS backup")
            vm.confirm()
            assertThat(launched).isEmpty()
        }

    @Test
    fun `confirm does nothing while the import or a backup runs and the screen says so`() =
        runTest(dispatcher) {
            write("x.xml", xmlText)
            val vm = vm()
            pick(vm, "x.xml")
            settle(vm) { it is RestorePhase.Preview }
            assertThat(DataOperationLock.tryAcquireShared(DataOperationLock.Kind.IMPORT)).isTrue()

            vm.confirm()

            assertThat(launched).isEmpty()
            assertThat(vm.state.value.otherJobRunning).isTrue()
            assertThat(vm.state.value.phase).isInstanceOf(RestorePhase.Preview::class.java)
        }

    @Test
    fun `restored scheduled messages are only scheduled by the explicit action`() =
        runTest(dispatcher) {
            val vm = vm()
            val future = System.currentTimeMillis() + 3_600_000L
            val store = RestoredScheduleStore(context)
            store.addAll(listOf(RestoredScheduledItem("k1", "+989000000001", "hello later", future)))
            advanceUntilIdle()
            assertThat(scheduledCalls).isEmpty()
            val item = RestoredScheduledItem("k1", "+989000000001", "hello later", future)

            vm.scheduleAgain(item)
            advanceUntilIdle()

            assertThat(scheduledCalls).containsExactly(Triple("+989000000001", "hello later", future))
        }

    @Test
    fun `a past scheduled time cannot be scheduled again`() =
        runTest(dispatcher) {
            val vm = vm()
            vm.scheduleAgain(RestoredScheduledItem("k2", "+989000000001", "old", 1_000L))
            advanceUntilIdle()
            assertThat(scheduledCalls).isEmpty()
        }
}
