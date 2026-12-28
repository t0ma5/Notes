// The number on the button in the toolbar: how many reminders are due
import { getField } from '../shared/records.js'

// due: how many wait to be done. next: when that changes by itself, or null
export function dueIn(engine, now) {
  const times = engine.records('note').filter(note => !getField(note, 'trashed')).map(note => getField(note, 'remind') ?? 0).filter(time => time > 0)
  const later = times.filter(time => time > now)
  return { due: times.length - later.length, next: later.length > 0 ? Math.min(...later) : null }
}

// The browser stops the background script meanwhile, so the next one is an alarm
export async function showDue({ due, next }) {
  // Not there when the page is only shown for testing, outside of the extension
  if (!globalThis.chrome?.action) {
    return
  }
  await Promise.all([
    chrome.action.setBadgeBackgroundColor({ color: '#ededed' }),
    chrome.action.setBadgeTextColor({ color: '#111111' }),
    chrome.action.setBadgeText({ text: due > 0 ? String(due) : '' }),
    chrome.action.setTitle({ title: due === 0 ? 'Notes' : due === 1 ? 'Notes \u00b7 1 reminder' : `Notes \u00b7 ${due} reminders` }),
    next === null ? chrome.alarms.clear('reminder') : chrome.alarms.create('reminder', { when: next })
  ])
}
