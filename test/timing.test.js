import assert from 'node:assert/strict'
import { test } from 'node:test'
import { isOld, retryWait } from '../extension/shared/timing.js'
import { makeDevice, makeServer } from './helpers.js'

test('coming back syncs after a minute, or when the last sync failed', () => {
  const now = 1_000_000
  const isDue = (tried, problem = null) => isOld({ time: problem === null ? tried : 0, tried, problem }, now)
  assert.deepEqual([isDue(now), isDue(now - 59_999), isDue(now - 60_000)], [false, false, true])
  // After one that failed the last try counts: a server that refuses is not asked at every return
  assert.deepEqual([isDue(now - 5000, 'offline'), isDue(now - 4999, 'offline')], [true, false])
  assert.deepEqual([isDue(now - 60_000, 'refused'), isDue(now - 59_999, 'refused')], [true, false])
  // Never synced, and a clock that was set back
  assert.deepEqual([isOld(undefined, now), isDue(null), isDue(now + 5000), isOld({ time: now - 1, problem: null }, now)], [true, true, true, false])
})

test('what could not be sent is tried again after 1, 5 and then every 15 minutes', () => {
  assert.deepEqual([0, 1, 2, 3, 50].map(retryWait), [1, 5, 15, 15, 15])
})

test('only what the server should get counts as unsent', async () => {
  const device = makeDevice(await makeServer())
  assert.equal(device.countUnsent(), 0)
  const { id } = await device.addNote('text')
  assert.equal(device.countUnsent(), 0)
  await device.update(id, { title: 'a' })
  assert.equal(device.countUnsent(), 1)
  await device.sync()
  assert.equal(device.countUnsent(), 0)
})
