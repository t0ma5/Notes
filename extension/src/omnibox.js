// Notes in the address bar: "n", a space, and then words to search for
import { compareOrder, getField, hasWords, linesWith, marksIn, searchWords } from '../shared/records.js'
import { nameIn } from './names.js'

const MAX_FOUND = 5
const MAX_NAME = 80

// All notes outside of the bin by a name that each has alone. The browser gives back only the text of what was chosen, so
// that has to lead to the note. The order of the list, with the archive last.
export function namedNotes(engine) {
  const [rows, images] = ['item', 'image'].map(kind => Map.groupBy(engine.records(kind).sort(compareOrder), record => getField(record, 'note')))
  const rank = note => getField(note, 'archived') ? 2 : getField(note, 'pinned') ? 0 : 1
  const named = new Map()
  for (const note of engine.records('note').filter(note => !getField(note, 'trashed')).sort((a, b) => rank(a) - rank(b) || compareOrder(a, b))) {
    const lines = (rows.get(note.id) ?? []).map(row => getField(row, 'text') ?? '')
    const plain = nameIn(note, rows.get(note.id)?.[0], images.has(note.id)).replace(/\s+/g, ' ').trim().slice(0, MAX_NAME).toWellFormed() || 'Untitled'
    let name = plain
    for (let i = 2; named.has(name); i++) {
      name = `${plain} (${i})`
    }
    named.set(name, { id: note.id, plain, lines: [getField(note, 'title') ?? '', ...(getField(note, 'body') ?? '').split('\n'), ...lines, ...(getField(note, 'tags') ?? []).map(tag => `#${tag}`)] })
  }
  return named
}

// The browser reads this as XML, and refuses all of it when something in it isn't
const escape = text => text.toWellFormed().replace(/[\p{Cc}\ufffe\uffff]/gu, ' ').replace(/[&<>"']/g, letter => `&#${letter.charCodeAt(0)};`)

function withMarks(text, words) {
  let [result, at] = ['', 0]
  for (const [start, end] of marksIn(text, words)) {
    result += `${escape(text.slice(at, start))}<match>${escape(text.slice(start, end))}</match>`
    at = end
  }
  return result + escape(text.slice(at))
}

// What the browser shows below the address bar. Notes with all the words in their name come first.
export function suggestions(engine, text) {
  const words = searchWords(text)
  if (words.length === 0) {
    return []
  }
  const found = [...namedNotes(engine)].filter(([, { plain, lines }]) => hasWords([plain, ...lines], words))
  const isNamed = ([, { plain }]) => hasWords([plain], words)
  return [...found.filter(isNamed), ...found.filter(note => !isNamed(note))].slice(0, MAX_FOUND).map(([content, { plain, lines }]) => {
    const line = linesWith(lines, words).find(line => line !== plain)
    return { content, description: withMarks(content, words) + (line ? ` <dim>${withMarks(line, words)}</dim>` : '') }
  })
}

// What to open for the text that was entered: { note } when it is the name of one, else { search }
export function toOpen(engine, text) {
  const note = namedNotes(engine).get(text.trim())
  return note ? { note: note.id } : { search: text.trim() }
}
