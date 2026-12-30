// The real storage.js, on a make-believe IndexedDB: transactions run one after the other in the order in which they were made
import assert from 'node:assert/strict'
import { test } from 'node:test'
import { getField } from '../extension/shared/records.js'
import { openNotes } from '../extension/src/storage.js'

const later = () => new Promise(resolve => setTimeout(resolve, 0))
const stores = new Map()
let last = Promise.resolve()

function transaction() {
  const requests = []
  const work = {
    objectStore: name => {
      const store = stores.get(name)
      const ask = run => {
        const request = { run }
        requests.push(request)
        return request
      }
      return {
        get: key => ask(() => structuredClone(store.get(key))),
        getAll: () => ask(() => [...store.keys()].sort().map(key => structuredClone(store.get(key)))),
        getAllKeys: () => ask(() => [...store.keys()].sort()),
        put: (value, key) => ask(() => { store.set(key, structuredClone(value)) }),
        delete: key => ask(() => { store.delete(key) })
      }
    }
  }
  last = last.then(async () => {
    await later()
    while (requests.length > 0) {
      const request = requests.shift()
      request.result = request.run()
      request.onsuccess?.()
      await later()
    }
    work.oncomplete?.()
  })
  return work
}

globalThis.indexedDB = {
  databases: async () => [],
  open: () => {
    const request = { result: { createObjectStore: name => stores.set(name, new Map()), transaction } }
    setTimeout(() => {
      request.onupgradeneeded()
      request.onsuccess()
    }, 0)
    return request
  }
}
globalThis.document = { addEventListener() {}, visibilityState: 'visible' }

// Types one key, waits until its save has merged with what was stored elsewhere, and types another before that save is finished
async function typeDuringSave(context, elsewhere) {
  let id
  let box = ''
  let page
  const refresh = () => { box = id ? getField(page.get(id), 'body') : '' }
  page = await openNotes(refresh)
  const background = await openNotes(() => {}, { isBackground: true })
  // An open one would keep the test from ending
  context.after(() => [page, background].forEach(({ channel }) => channel.close()))
  ;({ id } = await page.addNote('text', {}))
  await page.update(id, { body: 'one\ntwo\nthree' })
  refresh()
  await background.load()
  await background.update(id, { body: elsewhere })
  // Like in the editor: each key writes the whole field, and there is a refresh after its save
  const type = async key => {
    box = key + box
    await page.update(id, { body: box })
    refresh()
  }
  const first = type('a')
  while (getField(page.get(id), 'body') === 'aone\ntwo\nthree') {
    await later()
  }
  await Promise.all([first, type('b')])
  await last
  return [...stores.get('entries').values()].filter(({ record }) => record.kind === 'note' && (record.id === id || getField(record, 'conflictOf') === id))
    .map(({ record }) => getField(record, 'body'))
}

test('a text that was changed elsewhere is in the field before the next key', async context => {
  assert.deepEqual(await typeDuringSave(context, 'one\ntwo\nthree\nELSEWHERE'), ['baone\ntwo\nthree\nELSEWHERE'])
})
