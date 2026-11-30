package app.jubudu.ui.components

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Tag-visibility contract across list surfaces. Hiding the category tag
 * under a single-category pill is an inbox-only behaviour (see
 * `InboxFilterState.showsCategoryTags`); search results and the archived
 * list always mix categories, so their rows must keep the tag
 * unconditionally. These are source-level contracts (the repo has no
 * Compose UI test infrastructure) in the same file-reading style as
 * `StringFormatResourcesTest`: they fail if someone reuses the inbox
 * visibility flag - or any other condition - around these badges.
 */
class CategoryTagSurfacesTest {
    private fun source(path: String) = File("src/main/kotlin/app/jubudu/$path").readText()

    @Test
    fun `search results always carry the category tag`() {
        val search = source("ui/search/SearchScreen.kt")
        // The badge leads the row's overline unconditionally; the
        // sender-match label that can sit beside it is conditional, the
        // badge itself must never be - and the inbox-only visibility flag
        // may not leak in.
        val lines = search.lines()
        val badgeIndex = lines.indexOfFirst { "CategoryBadge(category = message.category)" in it }
        assertThat(badgeIndex).isAtLeast(1)
        assertThat(lines[badgeIndex - 1].trim()).doesNotContain("if ")
        assertThat(search).doesNotContain("showsCategoryTags")
    }

    @Test
    fun `archived rows always carry the category tag`() {
        val archived = source("ui/inbox/ArchivedScreen.kt")
        assertThat(archived).contains("CategoryBadge(category = message.category)")
        // Archived has no category pills, so nothing may gate its badge.
        assertThat(archived).doesNotContain("showsCategoryTags")
    }

    @Test
    fun `inbox rows gate the tag on the mixed-category flag of the pager emission that loaded them`() {
        val inbox = source("ui/inbox/InboxScreen.kt")
        // The row's own flag, never the live filter: switching pills must not flip the tags of the old rows while
        // the new rows are still loading.
        assertThat(inbox).contains("showCategoryTag = item.showCategoryTag")
        assertThat(inbox).doesNotContain("showCategoryTag = state.filter.showsCategoryTags")
        val viewModel = source("ui/inbox/InboxViewModel.kt")
        assertThat(viewModel).contains("showCategoryTag = key.showsCategoryTags")
    }
}
