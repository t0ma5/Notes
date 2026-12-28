// When to sync. The Android app does the same, see Sync.kt. Every sync counts for the daily limit of the server, so there
// is none that only looks for news again and again.

// Several edits in a row go out together
export const WAIT_AFTER_CHANGE = 10_000

// Coming back within this time after a sync doesn't start another one
const FRESH = 60_000

// In minutes: what could not be sent is tried again after the first, then the second, and from then on the last
const RETRIES = [1, 5, 15]
export const retryWait = tries => RETRIES[Math.min(tries, RETRIES.length - 1)]

// status: { time, problem } of the last sync, time = when one worked last. A clock that was set back must not stop it.
export function isOld(status, now) {
  const age = now - (status?.time ?? -Infinity)
  return status?.problem === 'offline' || age < 0 || age >= FRESH
}
