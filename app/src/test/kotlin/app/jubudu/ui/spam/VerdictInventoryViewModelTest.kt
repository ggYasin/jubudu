package app.jubudu.ui.spam

import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import app.jubudu.domain.rules.VerdictEntry
import app.jubudu.domain.rules.VerdictInventory
import app.jubudu.domain.rules.VerdictKind
import app.jubudu.testing.FakeMessageRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

/** Selection and export wiring of the inventory screen. Synthetic rows only. */
@OptIn(ExperimentalCoroutinesApi::class)
class VerdictInventoryViewModelTest {
    @get:Rule
    val timeout: Timeout = Timeout(60, TimeUnit.SECONDS)

    private val dispatcher = StandardTestDispatcher()
    private lateinit var repository: FakeMessageRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        repository = FakeMessageRepository()
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun ids(entries: List<VerdictEntry>) = entries.map { it.message.id }

    private fun message(id: Long) =
        MessageEntity(
            id = id,
            threadId = 1,
            sender = "SENDER",
            normalizedSender = "SENDER",
            body = "Code 1234 body $id",
            timestamp = id * 1000,
            category = Category.SPAM,
        )

    private fun TestScope.viewModel(): VerdictInventoryViewModel {
        val vm = VerdictInventoryViewModel(repository, dispatcher)
        vm.uiState.launchIn(backgroundScope)
        repository.verdictInventory.value =
            VerdictInventory(
                markedSpamNoRule = listOf(1L, 2L, 3L).map { VerdictEntry(message(it), null) },
                markedNotSpamRuleMatched = listOf(VerdictEntry(message(9), null)),
            )
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `selection toggles, select all covers the tab and switching tabs clears it`() =
        runTest(dispatcher) {
            val vm = viewModel()
            vm.toggle(2)
            advanceUntilIdle()
            assertThat(vm.uiState.value.selected).containsExactly(2L)
            vm.selectAll()
            advanceUntilIdle()
            assertThat(vm.uiState.value.selected).containsExactly(1L, 2L, 3L)
            vm.selectTab(VerdictKind.MARKED_NOT_SPAM_RULE_MATCHED)
            advanceUntilIdle()
            assertThat(vm.uiState.value.selected).isEmpty()
            assertThat(ids(vm.uiState.value.entries)).containsExactly(9L)
        }

    @Test
    fun `the target is every row of the tab when nothing is selected, else the selection`() =
        runTest(dispatcher) {
            val vm = viewModel()
            assertThat(ids(vm.uiState.value.target)).containsExactly(1L, 2L, 3L)
            vm.toggle(3)
            advanceUntilIdle()
            assertThat(ids(vm.uiState.value.target)).containsExactly(3L)
        }

    @Test
    fun `a selection is cut back to live rows when the inventory changes`() =
        runTest(dispatcher) {
            val vm = viewModel()
            vm.selectAll()
            advanceUntilIdle()
            repository.verdictInventory.value =
                VerdictInventory(markedSpamNoRule = listOf(VerdictEntry(message(1), null)))
            advanceUntilIdle()
            assertThat(vm.uiState.value.selected).containsExactly(1L)
        }

    @Test
    fun `the export uses the current options and the confirmation gates every output`() =
        runTest(dispatcher) {
            val vm = viewModel()
            vm.requestOutput(VerdictOutput.COPY)
            assertThat(vm.pendingOutput.value).isEqualTo(VerdictOutput.COPY)
            assertThat(vm.confirmOutput()).isEqualTo(VerdictOutput.COPY)
            assertThat(vm.pendingOutput.value).isNull()
            assertThat(vm.confirmOutput()).isNull()

            val plain = vm.exportText(vm.uiState.value, VerdictExportFormat.TEXT) { "D" }
            assertThat(plain).contains("1234")
            vm.setMaskDigits(true)
            advanceUntilIdle()
            val masked = vm.exportText(vm.uiState.value, VerdictExportFormat.TEXT) { "D" }
            assertThat(masked).doesNotContain("1234")
            assertThat(masked).contains("0000")
            val jsonText = vm.exportText(vm.uiState.value, VerdictExportFormat.JSON) { "D" }
            assertThat(jsonText).contains("marked_spam_no_rule")
        }

    @Test
    fun `clearing a choice passes exactly the given ids`() =
        runTest(dispatcher) {
            val vm = viewModel()
            vm.clearChoice(listOf(1L, 2L))
            advanceUntilIdle()
            assertThat(repository.verdictCalls).containsExactly(listOf(1L, 2L) to null)
        }
}
