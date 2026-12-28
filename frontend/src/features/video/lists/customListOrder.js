// The words for a custom list's stored order (D-048). The server sorts; this
// only names what it sorted on, for the form's options and the list page's
// header line.

/** @type {{ value: 'title' | 'rating' | 'added' | 'custom', label: string }[]} */
export const ORDER_KEYS = [
  { value: 'title', label: 'Title' },
  { value: 'rating', label: 'Your rating' },
  { value: 'added', label: 'Date added' },
  { value: 'custom', label: 'Custom order' },
]

// The direction means something different per key — "Newest first" above an
// alphabetical list reads as a bug. The value sent is asc/desc either way.
const DIRECTIONS = {
  title: { asc: 'A to Z', desc: 'Z to A' },
  rating: { asc: 'Lowest first', desc: 'Highest first' },
  added: { asc: 'Oldest first', desc: 'Newest first' },
  custom: { asc: 'As arranged', desc: 'Reversed' },
}

/**
 * @param {string} orderBy
 * @returns {{ asc: string, desc: string }}
 */
export function directionLabels(orderBy) {
  return DIRECTIONS[/** @type {keyof typeof DIRECTIONS} */ (orderBy)] ?? DIRECTIONS.title
}

/**
 * The header line of a list page, e.g. "Sorted by your rating · Highest first".
 * @param {{ order_by: string, order: string }} list
 */
export function orderSummary(list) {
  const key = ORDER_KEYS.find((k) => k.value === list.order_by)
  const dir = directionLabels(list.order_by)[list.order === 'desc' ? 'desc' : 'asc']
  if (list.order_by === 'custom') {
    return list.order === 'desc' ? 'Custom order · Reversed' : 'Custom order'
  }
  return `Sorted by ${(key?.label ?? list.order_by).toLowerCase()} · ${dir}`
}
