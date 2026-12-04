package dev.gavenda.kozeki.data.repository

import dev.gavenda.kozeki.data.db.KozekiDatabase
import dev.gavenda.kozeki.data.db.PhysicalReadingEntity
import dev.gavenda.kozeki.data.db.ReadThroughEntity
import dev.gavenda.kozeki.data.db.ReadingSessionEntity
import dev.gavenda.kozeki.data.db.SyncStamp
import dev.gavenda.kozeki.data.db.YearlyGoalEntity
import dev.gavenda.kozeki.data.model.AllTimeStats
import dev.gavenda.kozeki.data.model.Book
import dev.gavenda.kozeki.data.model.BookReading
import dev.gavenda.kozeki.data.model.CalendarBook
import dev.gavenda.kozeki.data.model.CalendarDay
import dev.gavenda.kozeki.data.model.CompletedBook
import dev.gavenda.kozeki.data.model.DailyStats
import dev.gavenda.kozeki.data.model.DayReading
import dev.gavenda.kozeki.data.model.PeriodStats
import dev.gavenda.kozeki.data.model.Purchases
import dev.gavenda.kozeki.data.model.TimelineEntry
import dev.gavenda.kozeki.data.model.YearReading
import dev.gavenda.kozeki.data.model.YearStats
import dev.gavenda.kozeki.data.settings.SettingsRepository
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Turns raw sessions and read-throughs into what the calendar and statistics screens show. */
class StatsRepository(
    db: KozekiDatabase,
    private val library: LibraryRepository,
    private val settings: SettingsRepository,
    private val clock: Clock,
) {
    private val sessions = db.readingSessionDao()
    private val physicalReadings = db.physicalReadingDao()
    private val readThroughs = db.readThroughDao()
    private val goals = db.yearlyGoalDao()
    private val comicChapters = db.comicChapterDao()

    /** The library, with each comic's [Book.chapterCount] set to the chapters it has, which is how long it is. */
    private fun booksWithLengths(): Flow<List<Book>> =
        combine(library.observeAll(), comicChapters.observeCounts()) { books, counts ->
            val byBook = counts.associate { it.bookId to it.count }
            books.map { if (it.isComic) it.copy(chapterCount = byBook[it.id]) else it }
        }

    fun observeDay(date: LocalDate, firstDayOfWeek: DayOfWeek): Flow<DailyStats> {
        val weekStart = date.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
        val weekEnd = weekStart.plusDays(7)
        return combine(
            sessions.observeBetween(weekStart.toEpochDay(), weekEnd.toEpochDay()),
            physicalReadings.observeBetween(weekStart.toEpochDay(), weekEnd.toEpochDay()),
            readThroughs.observeCompletedBetween(date.toEpochDay(), date.toEpochDay() + 1),
            library.observeAll(),
            settings.dailyGoalMinutes,
        ) { recorded, weekPhysical, finished, books, goal ->
            val byId = books.associateBy { it.id }
            val weekSessions = withoutComicPages(recorded, byId)
            val today = weekSessions.filter { it.day == date.toEpochDay() }
            val physical = weekPhysical.filter { it.day == date.toEpochDay() }
            val paper = paperOnly(physical, byId)
            DailyStats(
                date = date,
                goalMinutes = goal,
                durationMs = today.sumOf { it.durationMs },
                pages = today.sumOf { it.pages } + paper.sumOf { it.pages },
                books = perBook(today, paper, byId),
                timeline = timeline(today, physical, byId),
                completed = completed(finished, byId),
                week = perDay(weekSessions, paperOnly(weekPhysical, byId), weekStart, weekEnd),
                chapters = today.sumOf { it.chapters },
            )
        }.flowOn(Dispatchers.Default)
    }

    /** Stats for the days from [start] to [endInclusive], used for both the week and the month view. */
    fun observePeriod(start: LocalDate, endInclusive: LocalDate): Flow<PeriodStats> {
        val end = endInclusive.plusDays(1)
        return combine(
            sessions.observeBetween(start.toEpochDay(), end.toEpochDay()),
            physicalReadings.observeBetween(start.toEpochDay(), end.toEpochDay()),
            readThroughs.observeCompletedBetween(start.toEpochDay(), end.toEpochDay()),
            library.observeAll(),
            settings.dailyGoalMinutes,
        ) { periodSessions, physical, finished, books, goal ->
            val byId = books.associateBy { it.id }
            val known = withoutComicPages(periodSessions.filter { it.bookId in byId }, byId)
            val paper = paperOnly(physical, byId)
            PeriodStats(
                start = start,
                endInclusive = endInclusive,
                goalMinutes = goal,
                days = perDay(known, paper, start, end),
                durationMs = known.sumOf { it.durationMs },
                pages = known.sumOf { it.pages } + paper.sumOf { it.pages },
                sessionCount = known.size,
                books = perBook(known, paper, byId),
                completed = completed(finished, byId),
                chapters = known.sumOf { it.chapters },
            )
        }.flowOn(Dispatchers.Default)
    }

    fun observeYear(year: Int): Flow<YearStats> {
        val start = LocalDate.of(year, 1, 1)
        val end = start.plusYears(1)
        return combine(
            sessions.observeBetween(start.toEpochDay(), end.toEpochDay()),
            physicalReadings.observeBetween(start.toEpochDay(), end.toEpochDay()),
            readThroughs.observeCompletedBetween(start.toEpochDay(), end.toEpochDay()),
            booksWithLengths(),
            goals.observe(year),
        ) { yearSessions, physical, finished, books, goal ->
            val byId = books.associateBy { it.id }
            val known = withoutComicPages(yearSessions.filter { it.bookId in byId }, byId)
            val paper = paperOnly(physical, byId)
            val done = completed(finished, byId)
            val rated = ratings(done)

            val purchases = books.filter { it.purchasedOn?.year == year && it.purchasePriceMinor != null }
            val mainCurrency = mainCurrency(purchases)

            YearStats(
                year = year,
                goalBooks = goal?.books,
                completed = done,
                completedPerMonth = monthly { month -> done.count { it.finishedOn.monthValue == month } },
                durationPerMonth = monthly { month ->
                    known.filter { LocalDate.ofEpochDay(it.day).monthValue == month }.sumOf { it.durationMs }
                },
                pagesPerMonth = monthly { month ->
                    known.filter { LocalDate.ofEpochDay(it.day).monthValue == month }.sumOf { it.pages } +
                        paper.filter { LocalDate.ofEpochDay(it.day).monthValue == month }.sumOf { it.pages }
                },
                durationMs = known.sumOf { it.durationMs },
                pages = known.sumOf { it.pages } + paper.sumOf { it.pages },
                ratingAverage = rated.takeIf { it.isNotEmpty() }?.average()?.toFloat(),
                ratingCounts = starCounts(rated),
                spending = spendingByCurrency(purchases),
                spendingPerMonth = monthly { month ->
                    purchases
                        .filter { it.purchaseCurrency.orEmpty() == mainCurrency && it.purchasedOn?.monthValue == month }
                        .sumOf { it.purchasePriceMinor ?: 0L }
                },
                spendingCurrency = mainCurrency,
                chapters = known.sumOf { it.chapters },
            )
        }.flowOn(Dispatchers.Default)
    }

    /** The books bought in [year], or only in its [month] (1 for January) when one is given. */
    fun observePurchases(year: Int, month: Int?): Flow<Purchases> =
        library.observeAll().map { purchasesIn(it, year, month) }.flowOn(Dispatchers.Default)

    /** Everything on record. Its yearly figures and its monthly average run up to [today]. */
    fun observeAllTime(today: LocalDate): Flow<AllTimeStats> = combine(
        sessions.observeAll(),
        physicalReadings.observeAll(),
        readThroughs.observeCompleted(),
        booksWithLengths(),
    ) { allSessions, physical, finished, books ->
        val byId = books.associateBy { it.id }
        allTimeStats(
            sessions = withoutComicPages(allSessions.filter { it.bookId in byId }, byId),
            completed = completed(finished, byId),
            books = books,
            today = today,
            paper = paperOnly(physical, byId),
        )
    }.flowOn(Dispatchers.Default)

    /** Every day of [month] on which something was read or finished. */
    fun observeMonth(month: YearMonth): Flow<Map<LocalDate, CalendarDay>> {
        val start = month.atDay(1)
        val end = month.plusMonths(1).atDay(1)
        return combine(
            sessions.observeBetween(start.toEpochDay(), end.toEpochDay()),
            physicalReadings.observeBetween(start.toEpochDay(), end.toEpochDay()),
            readThroughs.observeCompletedBetween(start.toEpochDay(), end.toEpochDay()),
            library.observeAll(),
        ) { monthSessions, physical, finished, books ->
            val byId = books.associateBy { it.id }
            val finishedByDay = finished.groupBy { it.finishedOn }
            val sessionsByDay = monthSessions.groupBy { it.day }
            val paperByDay = paperOnly(physical, byId).groupBy { it.day }

            (sessionsByDay.keys + paperByDay.keys + finishedByDay.keys.filterNotNull()).associate { day ->
                val durations = sessionsByDay[day].orEmpty()
                    .groupBy { it.bookId }
                    .mapValues { (_, list) -> list.sumOf { it.durationMs } }
                val paperIds = paperByDay[day].orEmpty().map { it.bookId }.toSet()
                val finishedIds = finishedByDay[day].orEmpty().map { it.bookId }.toSet()
                val date = LocalDate.ofEpochDay(day)
                date to CalendarDay(
                    date = date,
                    books = (durations.keys + paperIds + finishedIds)
                        .mapNotNull { id ->
                            byId[id]?.let { CalendarBook(it, durations[id] ?: 0L, id in finishedIds, id in paperIds) }
                        }
                        // Finished books lead, since the day's rating belongs to them.
                        .sortedWith(compareByDescending<CalendarBook> { it.completed }.thenByDescending { it.durationMs }),
                )
            }.filterValues { it.books.isNotEmpty() }
        }.flowOn(Dispatchers.Default)
    }

    /** The number of books the user aims to finish in [year], or null when no goal is set. */
    fun observeYearlyGoal(year: Int): Flow<Int?> = goals.observe(year).map { it?.books }

    suspend fun setYearlyGoal(year: Int, books: Int) {
        val now = clock.millis()
        goals.upsert(YearlyGoalEntity(year, books.coerceAtLeast(1), SyncStamp.created(now)))
    }

    private fun perDay(
        list: List<ReadingSessionEntity>,
        paper: List<PhysicalReadingEntity>,
        start: LocalDate,
        endExclusive: LocalDate,
    ): List<DayReading> {
        val byDay = list.groupBy { it.day }
        val paperByDay = paper.groupBy { it.day }
        return generateSequence(start) { it.plusDays(1) }
            .takeWhile { it < endExclusive }
            .map { date ->
                val day = byDay[date.toEpochDay()].orEmpty()
                val onPaper = paperByDay[date.toEpochDay()].orEmpty()
                DayReading(date, day.sumOf { it.durationMs }, day.sumOf { it.pages } + onPaper.sumOf { it.pages })
            }
            .toList()
    }

    /** What was read of each book: in the reader, most time first, then on [paper]. */
    private fun perBook(
        list: List<ReadingSessionEntity>,
        paper: List<PhysicalReadingEntity>,
        books: Map<String, Book>,
    ): List<BookReading> = withPaperTime(readerBooks(list, books), paperBooks(paper, books))

    private fun readerBooks(list: List<ReadingSessionEntity>, books: Map<String, Book>): List<BookReading> =
        list.groupBy { it.bookId }
            .mapNotNull { (bookId, bookSessions) ->
                val book = books[bookId] ?: return@mapNotNull null
                val ordered = bookSessions.sortedBy { it.startedAt }
                val pages = ordered.sumOf { it.pages }
                BookReading(
                    book = book,
                    durationMs = ordered.sumOf { it.durationMs },
                    pages = pages,
                    // A comic's positions are pages of whichever chapter was open, which say nothing across chapters.
                    startPosition = ordered.firstNotNullOfOrNull { it.startPosition }.takeUnless { book.isComic },
                    endPosition = ordered.mapNotNull { it.endPosition }.maxOrNull().takeUnless { book.isComic },
                    // From the pages turned, so that jumping around the book does not count as progress.
                    progressGained = book.positionCount?.takeIf { it > 0 }?.let { pages.toDouble() / it } ?: 0.0,
                    chapters = ordered.sumOf { it.chapters },
                    physical = !book.inLibrary,
                )
            }
            .sortedByDescending { it.durationMs }

    private fun completed(list: List<ReadThroughEntity>, books: Map<String, Book>): List<CompletedBook> =
        list.mapNotNull { readThrough ->
            val book = books[readThrough.bookId] ?: return@mapNotNull null
            val day = readThrough.finishedOn ?: return@mapNotNull null
            CompletedBook(book, LocalDate.ofEpochDay(day), readThrough.id)
        }

    private fun <T> monthly(value: (Int) -> T): List<T> = (1..12).map(value)
}

/** A pause no longer than this between two stretches of reading one book keeps them one sitting. */
internal const val SITTING_GAP_MS = 15 * 60_000L

/**
 * A day's reading in the order it happened: its [sessions] in the reader and the pages of
 * [physical] copies entered on it, leaving out books that no longer exist. Stretches of one book
 * with short pauses between them are told as one sitting, so that pausing and resuming does not
 * add a line each time. Kept apart from the database so that it can be tested without one.
 */
internal fun timeline(
    sessions: List<ReadingSessionEntity>,
    physical: List<PhysicalReadingEntity>,
    books: Map<String, Book>,
): List<TimelineEntry> {
    // A sitting timed in the reading mode is told by the pages it turned, which carry its time.
    val folded = mutableSetOf<String>()
    val entered = physical.mapNotNull { reading ->
        val book = books[reading.bookId] ?: return@mapNotNull null
        val sitting = sessions.firstOrNull {
            it.bookId == reading.bookId && it.id !in folded && !book.inLibrary &&
                reading.recordedAt in it.startedAt..it.endedAt
        }
        sitting?.let { folded += it.id }
        TimelineEntry.Pages(
            book = book,
            at = sitting?.startedAt ?: reading.recordedAt,
            until = maxOf(reading.recordedAt, sitting?.endedAt ?: reading.recordedAt),
            startPage = reading.startPage,
            endPage = reading.endPage,
            durationMs = sitting?.durationMs,
        )
    }
    val read = sessions.filter { it.id !in folded }.mapNotNull { session ->
        val book = books[session.bookId] ?: return@mapNotNull null
        TimelineEntry.Session(
            book = book,
            at = session.startedAt,
            until = session.endedAt,
            durationMs = session.durationMs,
            chapter = session.endChapter ?: session.startChapter,
        )
    }
    return sittings((read + entered).sortedBy { it.at })
}

/** [entries], in order, with each run of one book whose pauses are no longer than [SITTING_GAP_MS] made one. */
private fun sittings(entries: List<TimelineEntry>): List<TimelineEntry> {
    val runs = mutableListOf<MutableList<TimelineEntry>>()
    for (entry in entries) {
        val run = runs.lastOrNull()
        if (run != null && run.first().book.id == entry.book.id && entry.at - run.maxOf { it.until } <= SITTING_GAP_MS) {
            run += entry
        } else {
            runs += mutableListOf(entry)
        }
    }
    return runs.map(::sitting)
}

/**
 * One line for a [run] of one book. Pages turned make it a line of pages, from where the first
 * entry began to where the last one ended, with all the time of the run; otherwise it is a session
 * under the last chapter reached.
 */
private fun sitting(run: List<TimelineEntry>): TimelineEntry {
    if (run.size == 1) return run.single()
    val first = run.first()
    val until = run.maxOf { it.until }
    val timed = run.mapNotNull {
        when (it) {
            is TimelineEntry.Session -> it.durationMs
            is TimelineEntry.Pages -> it.durationMs
        }
    }
    val pages = run.filterIsInstance<TimelineEntry.Pages>()
    return if (pages.isEmpty()) {
        TimelineEntry.Session(
            book = first.book,
            at = first.at,
            until = until,
            durationMs = timed.sum(),
            chapter = run.filterIsInstance<TimelineEntry.Session>().lastOrNull { it.chapter != null }?.chapter,
        )
    } else {
        TimelineEntry.Pages(
            book = first.book,
            at = first.at,
            until = until,
            startPage = pages.first().startPage,
            endPage = pages.last().endPage,
            durationMs = timed.takeIf { it.isNotEmpty() }?.sum(),
        )
    }
}

/**
 * [reader] and [paper] together, with the time of a book read only on paper, which the reading
 * mode timed as sessions, put on its paper line rather than on a line of its own.
 */
internal fun withPaperTime(reader: List<BookReading>, paper: List<BookReading>): List<BookReading> {
    val paperIds = paper.map { it.book.id }.toSet()
    val timed = reader.filter { it.physical && it.book.id in paperIds }.associate { it.book.id to it.durationMs }
    return reader.filterNot { it.book.id in timed } +
        paper.map { row -> timed[row.book.id]?.let { row.copy(durationMs = row.durationMs + it) } ?: row }
}

/**
 * [sessions] with the pages of comics left out. A comic's pages start over with every chapter, so
 * it is counted in chapters; sessions recorded before that still carry the pages it turned.
 */
internal fun withoutComicPages(sessions: List<ReadingSessionEntity>, books: Map<String, Book>): List<ReadingSessionEntity> =
    sessions.map { if (it.pages != 0 && books[it.bookId]?.isComic == true) it.copy(pages = 0) else it }

/**
 * The [physical] readings that the statistics tell a book by: those of books that have no EPUB.
 * A book with one is told by its sessions in the reader alone, so that reading it on paper as well
 * is not counted twice. Readings of books that no longer exist are left out too.
 */
internal fun paperOnly(physical: List<PhysicalReadingEntity>, books: Map<String, Book>): List<PhysicalReadingEntity> =
    physical.filter { books[it.bookId]?.inLibrary == false }

/**
 * What was read on [paper] of each book, most pages first. The pages are those of the physical
 * copy; the time, which only the reading mode keeps, is added by [withPaperTime].
 */
internal fun paperBooks(paper: List<PhysicalReadingEntity>, books: Map<String, Book>): List<BookReading> =
    paper.groupBy { it.bookId }
        .mapNotNull { (bookId, readings) ->
            val book = books[bookId] ?: return@mapNotNull null
            BookReading(
                book = book,
                durationMs = 0L,
                pages = readings.sumOf { it.pages },
                startPosition = readings.minOf { it.startPage },
                endPosition = readings.maxOf { it.endPage },
                physical = true,
            )
        }
        .sortedByDescending { it.pages }

private val PhysicalReadingEntity.pages: Int get() = endPage - startPage

/**
 * Adds up [sessions] and [completed] read-throughs, both of books that still exist, and what was
 * spent on [books]. What was read on [paper], of the books that have no EPUB, adds its pages and
 * its days but no time. Kept apart from the database so that it can be tested without one.
 */
internal fun allTimeStats(
    sessions: List<ReadingSessionEntity>,
    completed: List<CompletedBook>,
    books: List<Book>,
    today: LocalDate,
    paper: List<PhysicalReadingEntity> = emptyList(),
): AllTimeStats {
    val firstRead = (sessions.map { it.day } + paper.map { it.day }).minOrNull()?.let(LocalDate::ofEpochDay)
    val since = listOfNotNull(firstRead, completed.minOfOrNull { it.finishedOn }).minOrNull()
    // Counted from the month of the first reading: the time before it would only understate the average.
    val months = since?.let { ChronoUnit.MONTHS.between(YearMonth.from(it), YearMonth.from(today)) + 1 } ?: 1
    val durationPerYear = sessions.groupingBy { LocalDate.ofEpochDay(it.day).year }
        .fold(0L) { total, session -> total + session.durationMs }
    val completedPerYear = completed.groupingBy { it.finishedOn.year }.eachCount()
    val paperYears = paper.map { LocalDate.ofEpochDay(it.day).year }
    val timedDays = sessions.groupBy { it.day }.filterValues { day -> day.sumOf { it.durationMs } > 0 }.keys
    val rated = ratings(completed)

    val purchases = books.filter { it.purchasedOn != null && it.purchasePriceMinor != null }
    val mainCurrency = mainCurrency(purchases)
    val charted = purchases.filter { it.purchaseCurrency.orEmpty() == mainCurrency }

    return AllTimeStats(
        since = since,
        completed = completed,
        booksPerMonth = completed.size.toFloat() / months.coerceAtLeast(1),
        years = yearSpan(durationPerYear.keys + completedPerYear.keys + paperYears, today.year).map { year ->
            YearReading(year, completedPerYear[year] ?: 0, durationPerYear[year] ?: 0L)
        },
        durationMs = sessions.sumOf { it.durationMs },
        pages = sessions.sumOf { it.pages } + paper.sumOf { it.pages },
        // A day read on paper took no time on record, and is a day read all the same.
        daysRead = (timedDays + paper.map { it.day }).size,
        ratingAverage = rated.takeIf { it.isNotEmpty() }?.average()?.toFloat(),
        ratingCounts = starCounts(rated),
        spending = spendingByCurrency(purchases),
        spendingPerYear = yearSpan(charted.mapNotNull { it.purchasedOn?.year }, today.year).associateWith { year ->
            charted.filter { it.purchasedOn?.year == year }.sumOf { it.purchasePriceMinor ?: 0L }
        },
        spendingCurrency = mainCurrency,
        chapters = sessions.sumOf { it.chapters },
    )
}

/**
 * The [books] bought in [year], or only in its [month] when one is given, the latest first. A book
 * with no price on record is listed all the same; it only adds nothing to the totals.
 */
internal fun purchasesIn(books: List<Book>, year: Int, month: Int?): Purchases {
    val bought = books
        .filter { book -> book.purchasedOn?.let { it.year == year && (month == null || it.monthValue == month) } == true }
        .sortedWith(compareByDescending<Book> { it.purchasedOn }.thenBy { it.title })
    return Purchases(bought, spendingByCurrency(bought.filter { it.purchasePriceMinor != null }))
}

/**
 * Every year from the first of [years] to the [current] one, or none when there is none to start
 * from. A year past the current one, recorded while the clock ran ahead, is kept as well.
 */
private fun yearSpan(years: Collection<Int>, current: Int): IntRange =
    if (years.isEmpty()) IntRange.EMPTY else years.min()..maxOf(years.max(), current)

/** The ratings of the books among [completed], each counted once however often it was read. */
private fun ratings(completed: List<CompletedBook>): List<Float> =
    completed.map { it.book }.distinctBy { it.id }.mapNotNull { it.rating }

/** Number of [ratings] per whole star, index 0 being one star. A half star counts as the next whole one. */
private fun starCounts(ratings: List<Float>): List<Int> =
    (1..5).map { star -> ratings.count { kotlin.math.ceil(it.toDouble()).toInt() == star } }

/** What [purchases] cost in total, per currency code. */
private fun spendingByCurrency(purchases: List<Book>): Map<String, Long> =
    purchases.groupBy { it.purchaseCurrency.orEmpty() }
        .mapValues { (_, list) -> list.sumOf { it.purchasePriceMinor ?: 0L } }

/** The currency most of [purchases] were made in, which is the one their chart is drawn in. */
private fun mainCurrency(purchases: List<Book>): String? =
    purchases.groupingBy { it.purchaseCurrency.orEmpty() }.eachCount().maxByOrNull { it.value }?.key
