package app.jubudu.work

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import app.jubudu.data.backup.restore.BackupFileKind
import app.jubudu.data.backup.restore.RestoreCoordinator
import app.jubudu.data.backup.restore.RestoreMode
import app.jubudu.data.backup.restore.RestoreProgress
import app.jubudu.data.backup.restore.RestoreRejectedException
import app.jubudu.data.backup.restore.RestoreReport
import app.jubudu.data.backup.restore.RestoreRequest
import app.jubudu.data.backup.restore.RestoreRun
import app.jubudu.data.backup.restore.RestoreRunner
import app.jubudu.data.backup.restore.RestoreSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RestoreWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val coordinator = RestoreCoordinator()
    private val sources =
        RestoreSourceFactory(
            context,
            object : BackupDocumentStore.Factory {
                override fun create(treeUri: Uri): BackupDocumentStore = error("no folder in this test")
            },
        )

    private class Worker(
        context: Context,
        params: WorkerParameters,
        runner: RestoreRunner,
        coordinator: RestoreCoordinator,
        sources: RestoreSourceFactory,
        private val refuseForeground: Boolean,
    ) : RestoreWorker(context, params, runner, coordinator, sources) {
        override suspend fun getForegroundInfo(): ForegroundInfo =
            if (refuseForeground) throw IllegalStateException("not allowed to start a foreground service") else super.getForegroundInfo()
    }

    private fun worker(
        runner: RestoreRunner,
        refuseForeground: Boolean = false,
    ): RestoreWorker =
        TestListenableWorkerBuilder<RestoreWorker>(context)
            .setInputData(RestoreWorker.inputOf(RestoreRequest(label = "backup.xml", kind = BackupFileKind.XML)))
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker = Worker(appContext, workerParameters, runner, coordinator, sources, refuseForeground)
                },
            ).build()

    private fun report(added: Int = 0) = RestoreReport(dryRun = false, mode = RestoreMode.APP_ONLY, added = added)

    @Test
    fun `a finished restore reports its result to the coordinator and succeeds`() =
        runBlocking<Unit> {
            val runner =
                object : RestoreRunner {
                    override suspend fun restore(
                        source: RestoreSource,
                        nowMs: Long,
                        onProgress: suspend (RestoreProgress) -> Unit,
                    ): RestoreReport {
                        onProgress(RestoreProgress(1, 2, report(1)))
                        return report(2)
                    }
                }

            val result = worker(runner).doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.success())
            assertThat((coordinator.state.value as RestoreRun.Finished).report.added).isEqualTo(2)
        }

    @Test
    fun `a refused foreground start does not stop the restore`() =
        runBlocking<Unit> {
            val runner =
                object : RestoreRunner {
                    override suspend fun restore(
                        source: RestoreSource,
                        nowMs: Long,
                        onProgress: suspend (RestoreProgress) -> Unit,
                    ): RestoreReport = report(3)
                }

            val result = worker(runner, refuseForeground = true).doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.success())
            assertThat((coordinator.state.value as RestoreRun.Finished).report.added).isEqualTo(3)
        }

    @Test
    fun `a refused file fails the run with its reason`() =
        runBlocking<Unit> {
            val runner =
                object : RestoreRunner {
                    override suspend fun restore(
                        source: RestoreSource,
                        nowMs: Long,
                        onProgress: suspend (RestoreProgress) -> Unit,
                    ): RestoreReport = throw RestoreRejectedException("not a backup")
                }

            val result = worker(runner).doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.failure())
            assertThat((coordinator.state.value as RestoreRun.Failed).reason).isEqualTo("not a backup")
        }

    @Test
    fun `a cancelled restore keeps what it did as a cancelled report and rethrows`() =
        runBlocking<Unit> {
            val runner =
                object : RestoreRunner {
                    override suspend fun restore(
                        source: RestoreSource,
                        nowMs: Long,
                        onProgress: suspend (RestoreProgress) -> Unit,
                    ): RestoreReport {
                        onProgress(RestoreProgress(1, 5, report(1)))
                        throw CancellationException("stopped")
                    }
                }

            val thrown = runCatching { worker(runner).doWork() }.exceptionOrNull()

            assertThat(thrown).isInstanceOf(CancellationException::class.java)
            val finished = coordinator.state.value as RestoreRun.Finished
            assertThat(finished.report.cancelled).isTrue()
            assertThat(finished.report.added).isEqualTo(1)
        }
}
