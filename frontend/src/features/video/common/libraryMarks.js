// The library mark tabs a poster card wears for a title that may or may not
// be in the library — one per state that holds, the Android search card's
// glyphs, labels and order: watched, dropped, on the watchlist, in the
// favorites. Shared by the grid card (CreditCard) and the details pages'
// "Similar" rail, so a title reads the same wherever it appears.

// The Android app's glyphs (DetailIcons: CheckBold, Dropped, Bookmark,
// Heart), 24-unit viewBox.
const MARK_PATHS = {
  watched: 'M9.5 15.38 5.56 11.44 3.44 13.56 9.5 19.62 20.56 8.56 18.44 6.44z',
  dropped:
    'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zM4 12c0-4.42 3.58-8 8-8 1.85 0 3.55.63 4.9 1.69L5.69 16.9C4.63 15.55 4 13.85 4 12zm8 8c-1.85 0-3.55-.63-4.9-1.69L18.31 7.1C19.37 8.45 20 10.15 20 12c0 4.42-3.58 8-8 8z',
  watchlist: 'M17 3H7c-1.1 0-2 .9-2 2v16l7-3 7 3V5c0-1.1-.9-2-2-2z',
  favorite:
    'M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z',
}

/**
 * @typedef {Object} LibraryMark
 * @property {string} key the tab's class list, also the `{#each}` key
 * @property {string} label
 * @property {string} d the glyph's path
 */

/**
 * The tabs for one title, in the Android card's order. Its "watched" is the
 * looser one: a movie with any watch, a show with any episode watched —
 * unless the show was dropped, which then shows alone. A show started but not
 * finished (`watched` is the server's "completed") wears it in yellow. Every
 * flag is the server's; nothing here is derived from anything else.
 *
 * @param {{ watched: boolean, in_history: boolean, watchlisted: boolean,
 *   favorited: boolean, dropped: boolean }} entry
 * @param {boolean} isShow
 * @returns {LibraryMark[]}
 */
export function libraryMarks(entry, isShow) {
  const started = isShow && !entry.watched
  /** @type {LibraryMark[]} */
  const marks = []
  if (entry.in_history && !entry.dropped) {
    marks.push({
      key: started ? 'watched started' : 'watched',
      label: started ? 'Partly watched' : 'Watched',
      d: MARK_PATHS.watched,
    })
  }
  if (entry.dropped) marks.push({ key: 'dropped', label: 'Dropped', d: MARK_PATHS.dropped })
  if (entry.watchlisted) {
    marks.push({ key: 'watchlist', label: 'On your watchlist', d: MARK_PATHS.watchlist })
  }
  if (entry.favorited) {
    marks.push({ key: 'favorite', label: 'In your favorites', d: MARK_PATHS.favorite })
  }
  return marks
}
