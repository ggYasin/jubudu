package app.jubudu.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.jubudu.R
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.domain.model.InboxPill
import app.jubudu.domain.model.PillAppearance
import app.jubudu.domain.model.PillIcon
import app.jubudu.ui.components.PillIconDialog
import app.jubudu.ui.components.PillRenameDialog
import app.jubudu.ui.components.displayLabel
import app.jubudu.ui.components.vector
import app.jubudu.ui.inbox.CategoryTabs
import app.jubudu.ui.inbox.InboxPillConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** State and edits of the Categories screen: the Inbox pill order, visibility, names and icons. */
@HiltViewModel
class CategoriesViewModel
    @Inject
    constructor(
        private val settings: SettingsRepository,
    ) : ViewModel() {
        val config: StateFlow<InboxPillConfig> =
            combine(
                settings.inboxPillOrder,
                settings.inboxHiddenPills,
                settings.inboxPillNames,
                settings.inboxPillIcons,
                ::InboxPillConfig,
            ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxPillConfig())

        fun setOrder(order: List<InboxPill>) = viewModelScope.launch { settings.setInboxPillOrder(order) }

        fun toggleHidden(pill: InboxPill) =
            viewModelScope.launch {
                settings.setInboxHiddenPills(CategoryTabs.toggleHidden(settings.inboxHiddenPills.first(), pill))
            }

        fun rename(
            pill: InboxPill,
            name: String,
        ) = viewModelScope.launch {
            val cleaned = PillAppearance.cleanLabel(name)
            val labels = settings.inboxPillNames.first()
            settings.setInboxPillNames(if (cleaned.isEmpty()) labels - pill else labels + (pill to cleaned))
        }

        fun setIcon(
            pill: InboxPill,
            icon: PillIcon,
        ) = viewModelScope.launch {
            val icons = settings.inboxPillIcons.first()
            settings.setInboxPillIcons(if (icon == PillIcon.DEFAULT) icons - pill else icons + (pill to icon))
        }

        fun resetAll() =
            viewModelScope.launch {
                settings.setInboxPillOrder(InboxPill.entries.toList())
                settings.setInboxHiddenPills(emptySet())
                settings.setInboxPillNames(emptyMap())
                settings.setInboxPillIcons(emptyMap())
            }
    }

/** Settings > Inbox > Edit categories: manage the Inbox category tabs like Telegram folders (F27). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(
    onBack: () -> Unit,
    viewModel: CategoriesViewModel = hiltViewModel(),
) {
    val config by viewModel.config.collectAsStateWithLifecycle()
    var drag by remember { mutableStateOf(PillDragState(config.ordered)) }
    val rowHeights = remember { mutableMapOf<Int, Int>() }
    // Store changes are reconciled into the one holder, never while a finger is down.
    LaunchedEffect(config.ordered) {
        if (!drag.isDragging && drag.order != config.ordered) drag = PillDragState(config.ordered)
    }

    fun settle(settled: PillDragState.Settled<InboxPill>) {
        drag = settled.state
        settled.committed?.let(viewModel::setOrder)
    }
    var renaming by remember { mutableStateOf<InboxPill?>(null) }
    var choosingIcon by remember { mutableStateOf<InboxPill?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.categories_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.categories_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            drag.order.forEachIndexed { index, pill ->
                val name = pill.displayLabel(config.names)
                val dragging = drag.active == index
                val handle = stringResource(R.string.pill_order_drag_handle, name)
                val moveUp = stringResource(R.string.pill_order_move_up, name)
                val moveDown = stringResource(R.string.pill_order_move_down, name)
                val showLabel = stringResource(R.string.categories_show, name)
                val position = stringResource(R.string.pill_order_position, index + 1, drag.order.size)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (dragging) drag.offsetPx else 0f
                                shadowElevation = if (dragging) 6.dp.toPx() else 0f
                            }.background(
                                if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
                                MaterialTheme.shapes.small,
                            ).onSizeChanged { rowHeights[index] = it.height },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(48.dp)
                                .semantics {
                                    contentDescription = handle
                                    stateDescription = position
                                    customActions =
                                        buildList {
                                            if (index > 0) {
                                                add(
                                                    CustomAccessibilityAction(moveUp) {
                                                        settle(drag.moveBy(index, -1))
                                                        true
                                                    },
                                                )
                                            }
                                            if (index < drag.order.lastIndex) {
                                                add(
                                                    CustomAccessibilityAction(moveDown) {
                                                        settle(drag.moveBy(index, +1))
                                                        true
                                                    },
                                                )
                                            }
                                        }
                                }.focusable()
                                .pointerInput(index) {
                                    detectDragGestures(
                                        onDragStart = { drag = drag.begin(index) },
                                        onDrag = { change, delta ->
                                            change.consume()
                                            val height = drag.active?.let { rowHeights[it] } ?: 0
                                            drag = drag.dragBy(delta.y, height.toFloat())
                                        },
                                        onDragEnd = { settle(drag.finish()) },
                                        onDragCancel = { drag = drag.cancel() },
                                    )
                                },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.DragIndicator, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        config.icons[pill]?.vector()?.let { Icon(it, contentDescription = null) }
                    }
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    IconButton(onClick = { renaming = pill }) {
                        Icon(Icons.Outlined.Edit, stringResource(R.string.categories_rename, name))
                    }
                    IconButton(onClick = { choosingIcon = pill }) {
                        Icon(Icons.Outlined.Image, stringResource(R.string.categories_change_icon, name))
                    }
                    Switch(
                        checked = pill !in config.hidden,
                        onCheckedChange = { viewModel.toggleHidden(pill) },
                        modifier = Modifier.semantics { contentDescription = showLabel },
                    )
                }
            }
            TextButton(onClick = viewModel::resetAll, modifier = Modifier.padding(vertical = 8.dp)) {
                Text(stringResource(R.string.categories_reset))
            }
        }
    }
    renaming?.let { pill ->
        PillRenameDialog(
            current = config.names[pill].orEmpty(),
            onConfirm = {
                viewModel.rename(pill, it)
                renaming = null
            },
            onDismiss = { renaming = null },
        )
    }
    choosingIcon?.let { pill ->
        PillIconDialog(
            current = config.icons[pill] ?: PillIcon.DEFAULT,
            onPick = {
                viewModel.setIcon(pill, it)
                choosingIcon = null
            },
            onDismiss = { choosingIcon = null },
        )
    }
}

/** Rename dialog; an empty field restores the built-in name. */
@Composable
fun PillRenameDialog(
    current: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.category_rename_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(PillAppearance.MAX_LABEL) },
                singleLine = true,
                supportingText = { Text(stringResource(R.string.category_rename_hint)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text(stringResource(R.string.action_done)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
