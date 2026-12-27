// What a note is called in lists
import { getField } from '../shared/records.js'

// Without a title the first words of the note stand in. Empty when there are none either.
export const nameIn = (note, firstRow, hasImages) => getField(note, 'title') ||
  (getField(note, 'body') ?? '').trim().split('\n')[0].replace(/^[#>\-*\s]+/, '').slice(0, 80) ||
  (firstRow && getField(firstRow, 'text')) || (hasImages ? 'Image' : '')
