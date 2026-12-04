import { describe, expect, it } from 'vitest';
import type { Book, PhysicalReading, ReadingSession } from '@/types';
import { SITTING_GAP_MS, timelineOf, withPaperTime, type BookReading } from './stats';

const sync = { createdAt: 0, updatedAt: 0 };
const paper: Book = { id: 'paper', title: 'Children of Time', sync } as Book;
const epub: Book = { id: 'epub', title: 'Piranesi', fileHash: 'x', sync } as Book;
const byId = new Map([paper, epub].map((book) => [book.id, book]));

const session = (bookId: string, startedAt: number, minutes: number): ReadingSession => ({
	id: `s-${bookId}-${startedAt}`,
	bookId,
	startedAt,
	endedAt: startedAt + minutes * 60_000,
	durationMs: minutes * 60_000,
	day: 0,
	startProgression: 0,
	endProgression: 0,
	sync,
});
const MINUTE = 60_000;
const chaptered = (startedAt: number, minutes: number, startChapter?: string, endChapter?: string): ReadingSession => ({
	...session('epub', startedAt, minutes),
	startChapter,
	endChapter,
});
const pages = (recordedAt: number, startPage: number, endPage: number): PhysicalReading =>
	({ id: `r-${recordedAt}`, bookId: 'paper', recordedAt, day: 0, startPage, endPage, sync }) as PhysicalReading;

describe('timelineOf', () => {
	it('tells a sitting timed in the reading mode by the pages it turned, from when it began', () => {
		const entries = timelineOf([session('paper', 1_000, 25), session('epub', 9_000_000, 10)], [pages(4_000, 40, 61)], byId);
		expect(entries).toEqual([
			{ kind: 'pages', book: paper, at: 1_000, until: 1_000 + 25 * MINUTE, startPage: 40, endPage: 61, durationMs: 25 * MINUTE },
			{ kind: 'session', book: epub, at: 9_000_000, until: 9_000_000 + 10 * MINUTE, durationMs: 10 * MINUTE, chapter: undefined },
		]);
	});

	it('makes stretches of one book with short pauses one sitting, under the last chapter', () => {
		const entries = timelineOf(
			[chaptered(0, 5, 'One'), chaptered(8 * MINUTE, 2, 'One', 'Two'), chaptered(20 * MINUTE, 10, 'Two')],
			[],
			byId,
		);
		expect(entries).toEqual([{ kind: 'session', book: epub, at: 0, until: 30 * MINUTE, durationMs: 17 * MINUTE, chapter: 'Two' }]);
	});

	it('starts a new sitting after a pause longer than the gap', () => {
		const entries = timelineOf([session('epub', 0, 5), session('epub', 5 * MINUTE + SITTING_GAP_MS + 1, 5)], [], byId);
		expect(entries).toHaveLength(2);
	});

	it('starts a new sitting when another book comes in between', () => {
		const entries = timelineOf([session('epub', 0, 5), session('epub', 10 * MINUTE, 5)], [pages(6 * MINUTE, 1, 4)], byId);
		expect(entries.map((entry) => entry.book.id)).toEqual(['epub', 'paper', 'epub']);
	});

	it('makes pausing in the reading mode one sitting of pages, with all its time', () => {
		// Each pause hands over a session; only the one the pages were entered in carries them.
		const entries = timelineOf(
			[session('paper', 0, 2), session('paper', 3 * MINUTE, 2), session('paper', 60 * MINUTE, 4), session('paper', 66 * MINUTE, 3)],
			[pages(2 * MINUTE, 10, 20), pages(69 * MINUTE, 20, 31)],
			byId,
		);
		expect(entries).toEqual([
			{ kind: 'pages', book: paper, at: 0, until: 5 * MINUTE, startPage: 10, endPage: 20, durationMs: 4 * MINUTE },
			{ kind: 'pages', book: paper, at: 60 * MINUTE, until: 69 * MINUTE, startPage: 20, endPage: 31, durationMs: 7 * MINUTE },
		]);
	});
});

describe('withPaperTime', () => {
	it('puts the time the reading mode kept on the paper card', () => {
		const row = (book: Book, durationMs: number, pageCount: number, physical: boolean): BookReading => ({
			book,
			durationMs,
			pages: pageCount,
			progressGained: 0,
			physical,
		});
		const read = row(epub, 600_000, 12, false);
		const cards = withPaperTime([row(paper, 1_800_000, 0, true), read], [row(paper, 0, 20, true)]);
		expect(cards).toEqual([read, row(paper, 1_800_000, 20, true)]);
	});
});
