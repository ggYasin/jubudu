package app.jubudu.data.backup.restore

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A message that was SCHEDULED when the backup was made. A restore never arms it: it comes back as a draft
 * and as an entry here ("was scheduled for <time>"), and only the user's explicit "Schedule again" sends anything.
 */
@Serializable
data class RestoredScheduledItem(
    val key: String,
    val recipient: String,
    val body: String,
    val scheduledAtMs: Long,
    val subscriptionId: Int? = null,
)

/**
 * The list of [RestoredScheduledItem]s still waiting for the user, kept in a small file so it survives the screen
 * and the process. Entries leave it when the user schedules them again or dismisses them.
 */
@Singleton
class RestoredScheduleStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val json = Json { ignoreUnknownKeys = true }
        private val file get() = File(context.filesDir, FILE_NAME)
        private val state = MutableStateFlow(load())

        /** The waiting items, oldest schedule first. */
        val items: StateFlow<List<RestoredScheduledItem>> = state.asStateFlow()

        fun current(): List<RestoredScheduledItem> = state.value

        /** Adds the items whose key is not there yet; returns how many were new. */
        @Synchronized
        fun addAll(new: List<RestoredScheduledItem>): Int {
            val have = current().map { it.key }.toHashSet()
            val fresh = new.filter { have.add(it.key) }
            if (fresh.isNotEmpty()) save((current() + fresh).sortedBy { it.scheduledAtMs })
            return fresh.size
        }

        /** Removes and returns the item, or null when it is not there (already taken): the one guard against a double schedule. */
        @Synchronized
        fun take(key: String): RestoredScheduledItem? {
            val item = current().firstOrNull { it.key == key } ?: return null
            save(current().filter { it.key != key })
            return item
        }

        fun contains(key: String): Boolean = current().any { it.key == key }

        @Synchronized
        fun remove(key: String) {
            val left = current().filter { it.key != key }
            if (left.size != current().size) save(left)
        }

        private fun save(list: List<RestoredScheduledItem>) {
            state.value = list
            try {
                val tmp = File(context.filesDir, "$FILE_NAME.tmp")
                tmp.writeText(json.encodeToString(ListSerializer(RestoredScheduledItem.serializer()), list))
                if (!tmp.renameTo(file)) file.writeText(tmp.readText())
            } catch (e: Exception) {
                // The draft is in the chat anyway; the list is a convenience.
            }
        }

        private fun load(): List<RestoredScheduledItem> =
            try {
                if (file.exists()) {
                    json.decodeFromString(
                        ListSerializer(RestoredScheduledItem.serializer()),
                        file.readText(),
                    )
                } else {
                    emptyList()
                }
            } catch (e: Exception) {
                emptyList()
            }

        private companion object {
            const val FILE_NAME = "restored-scheduled.json"
        }
    }
