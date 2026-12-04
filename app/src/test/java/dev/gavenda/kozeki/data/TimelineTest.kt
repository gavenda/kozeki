package dev.gavenda.kozeki.data

import dev.gavenda.kozeki.data.db.PhysicalReadingEntity
import dev.gavenda.kozeki.data.db.ReadingSessionEntity
import dev.gavenda.kozeki.data.db.SyncStamp
import dev.gavenda.kozeki.data.model.Book
import dev.gavenda.kozeki.data.model.TimelineEntry
import dev.gavenda.kozeki.data.repository.SITTING_GAP_MS
import dev.gavenda.kozeki.data.repository.timeline
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineTest {

    private val epub = Book(id = "epub", title = "Piranesi")
    private val paper = Book(id = "paper", title = "Children of Time")
    private val books = listOf(epub, paper).associateBy { it.id }
    private var ids = 0

    private fun session(
        startedAt: Long,
        minutes: Long,
        startChapter: String? = null,
        endChapter: String? = null,
        bookId: String = epub.id,
    ) = ReadingSessionEntity(
        id = "session-${ids++}",
        bookId = bookId,
        readThroughId = null,
        startedAt = startedAt,
        endedAt = startedAt + minutes * 60_000,
        durationMs = minutes * 60_000,
        day = 0L,
        startProgression = 0.0,
        endProgression = 0.0,
        startChapter = startChapter,
        endChapter = endChapter,
        sync = SyncStamp.created(0L),
    )

    private fun pages(recordedAt: Long, from: Int, to: Int, bookId: String = paper.id) = PhysicalReadingEntity(
        id = "reading-${ids++}",
        bookId = bookId,
        readThroughId = null,
        recordedAt = recordedAt,
        day = 0L,
        startPage = from,
        endPage = to,
        sync = SyncStamp.created(0L),
    )

    @Test
    fun `a session is placed at its start, under the chapter it ended in`() {
        val entries = timeline(
            sessions = listOf(session(1_000, minutes = 20, startChapter = "One", endChapter = "Two")),
            physical = emptyList(),
            books = books,
        )

        assertEquals(listOf(TimelineEntry.Session(epub, 1_000, 1_000 + 20 * 60_000L, 20 * 60_000L, "Two")), entries)
    }

    @Test
    fun `a session that ended outside any chapter keeps the one it started in`() {
        val entries = timeline(listOf(session(1_000, minutes = 5, startChapter = "One")), emptyList(), books)

        assertEquals("One", (entries.single() as TimelineEntry.Session).chapter)
    }

    @Test
    fun `pages of a physical copy are placed at when they were entered`() {
        val entries = timeline(emptyList(), listOf(pages(7_000, from = 180, to = 212)), books)

        assertEquals(listOf(TimelineEntry.Pages(paper, 7_000, 7_000, 180, 212)), entries)
    }

    @Test
    fun `sessions and pages share one timeline, in the order they happened`() {
        val entries = timeline(
            sessions = listOf(session(2 * HOUR, minutes = 10), session(4 * HOUR, minutes = 15)),
            physical = listOf(pages(1 * HOUR, from = 0, to = 30), pages(3 * HOUR, from = 30, to = 64)),
            books = books,
        )

        assertEquals(listOf(1 * HOUR, 2 * HOUR, 3 * HOUR, 4 * HOUR), entries.map { it.at })
        assertEquals(listOf(paper, epub, paper, epub), entries.map { it.book })
    }

    @Test
    fun `what was read of a book that is gone is left out`() {
        val entries = timeline(
            sessions = listOf(session(1_000, minutes = 10, bookId = "gone")),
            physical = listOf(pages(2_000, from = 0, to = 30, bookId = "gone"), pages(3_000, from = 0, to = 12)),
            books = books,
        )

        assertEquals(listOf(TimelineEntry.Pages(paper, 3_000, 3_000, 0, 12)), entries)
    }

    @Test
    fun `a sitting timed in the reading mode is told by the pages it turned, from when it began`() {
        val entries = timeline(
            sessions = listOf(session(1_000, minutes = 25, bookId = paper.id)),
            physical = listOf(pages(4_000, from = 40, to = 61)),
            books = books,
        )

        assertEquals(listOf(TimelineEntry.Pages(paper, 1_000, 1_000 + 25 * MINUTE, 40, 61, 25 * MINUTE)), entries)
    }

    @Test
    fun `stretches of one book with short pauses are one sitting, under the last chapter`() {
        val entries = timeline(
            sessions = listOf(
                session(0, minutes = 5, startChapter = "One"),
                session(8 * MINUTE, minutes = 2, startChapter = "One", endChapter = "Two"),
                session(20 * MINUTE, minutes = 10, startChapter = "Two"),
            ),
            physical = emptyList(),
            books = books,
        )

        assertEquals(listOf(TimelineEntry.Session(epub, 0, 30 * MINUTE, 17 * MINUTE, "Two")), entries)
    }

    @Test
    fun `a pause longer than the gap starts a new sitting`() {
        val entries = timeline(
            sessions = listOf(session(0, minutes = 5), session(5 * MINUTE + SITTING_GAP_MS + 1, minutes = 5)),
            physical = emptyList(),
            books = books,
        )

        assertEquals(2, entries.size)
    }

    @Test
    fun `another book in between starts a new sitting`() {
        val entries = timeline(
            sessions = listOf(session(0, minutes = 5), session(10 * MINUTE, minutes = 5)),
            physical = listOf(pages(6 * MINUTE, from = 1, to = 4)),
            books = books,
        )

        assertEquals(listOf(epub, paper, epub), entries.map { it.book })
    }

    @Test
    fun `pausing in the reading mode is one sitting of pages, with all its time`() {
        // Each pause hands over a session; only the one the pages were entered in carries them.
        val entries = timeline(
            sessions = listOf(
                session(0, minutes = 2, bookId = paper.id),
                session(3 * MINUTE, minutes = 2, bookId = paper.id),
                session(60 * MINUTE, minutes = 4, bookId = paper.id),
                session(66 * MINUTE, minutes = 3, bookId = paper.id),
            ),
            physical = listOf(pages(2 * MINUTE, from = 10, to = 20), pages(69 * MINUTE, from = 20, to = 31)),
            books = books,
        )

        assertEquals(
            listOf(
                TimelineEntry.Pages(paper, 0, 5 * MINUTE, 10, 20, 4 * MINUTE),
                TimelineEntry.Pages(paper, 60 * MINUTE, 69 * MINUTE, 20, 31, 7 * MINUTE),
            ),
            entries,
        )
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
