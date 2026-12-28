package es.zombielawng.nom.homeandi.ui.trash

import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 4.4: Deleted Chats row label parity with iOS ("N days left" /
 * "Expiring today" against the 30-day purge window).
 */
class TrashedAtLabelTest {

    private val dayMs = 24L * 60 * 60 * 1000

    @Test
    fun `freshly trashed chat shows full retention`() {
        val now = System.currentTimeMillis()
        assertEquals(
            "30 days left",
            trashedAtLabel(now, nowMillis = now)
        )
    }

    @Test
    fun `twenty nine days shows one day left`() {
        val now = System.currentTimeMillis()
        assertEquals(
            "1 day left",
            trashedAtLabel(now - 29 * dayMs, nowMillis = now)
        )
    }

    @Test
    fun `ten days trashed shows twenty days left`() {
        // iOS CloudKitSyncAndDeletedChatsTests parity case.
        val now = System.currentTimeMillis()
        assertEquals(
            "20 days left",
            trashedAtLabel(now - 10 * dayMs, nowMillis = now)
        )
    }

    @Test
    fun `almost purged chat expires today`() {
        val now = System.currentTimeMillis()
        assertEquals(
            "Expiring today",
            trashedAtLabel(now - 30 * dayMs + 60 * 60 * 1000, nowMillis = now)
        )
    }

    @Test
    fun `past-cutoff chat also expires today`() {
        val now = System.currentTimeMillis()
        assertEquals(
            "Expiring today",
            trashedAtLabel(now - ChatRepository.PURGE_AFTER_MS - dayMs, nowMillis = now)
        )
    }
}