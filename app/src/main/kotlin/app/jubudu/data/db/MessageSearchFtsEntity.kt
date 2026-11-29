package app.jubudu.data.db

import androidx.room.Entity
import androidx.room.Fts4

/**
 * FTS4 index over [MessageEntity.searchBody], the search-normalised body (Persian/Arabic
 * letters and digits folded, ZWNJ and punctuation turned into spaces). Rows whose
 * `searchBody` is null are not indexed here; the plain [MessageFtsEntity] covers them.
 * Search queries match both indexes (see `MessageDao`).
 */
@Fts4(contentEntity = MessageEntity::class)
@Entity(tableName = "messages_search_fts")
data class MessageSearchFtsEntity(
    val searchBody: String?,
)
