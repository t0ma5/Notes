// The only part that talks to the server. The windows send it messages; it starts, syncs, and stops again by itself.
import { checkServer, isUsedUp } from '../shared/check.js'
import { deriveKeys, fromBase64Url, PAIRING, readCode } from '../shared/crypto.js'
import { syncWithImages } from '../shared/images.js'
import { isOld, retryWait, WAIT_AFTER_CHANGE } from '../shared/timing.js'
import { dueIn, showDue } from './badge.js'
import { clipToNote, saveClip } from './clip.js'
import { suggestions, toOpen } from './omnibox.js'
import { openTab, setOpens } from './opens.js'
import { readImage, readPage } from './page.js'
import { prepareImage } from './prepare.js'
import { getMeta, openNotes, setMeta } from './storage.js'

// A window tells about a change just before it saves it
const TIME_TO_SAVE = 1000
const TIMEOUT = 30_000
// 2 MB over a slow connection
const IMAGE_TIMEOUT = 120_000
const WAIT_FOR_IMAGES = 10_000

class Refused extends Error {}
class UsedUp extends Error {}

const notes = openNotes(() => {}, { isBackground: true })

// The link: { code, joined } - joined = the notes that were here before, until the first sync is through
async function open(link) {
  const engine = await notes
  const { server, vaultKey } = await readCode(PAIRING, link.code)
  const { encryptKey, token, vault } = await deriveKeys(vaultKey)
  engine.encryptKey = encryptKey
  const request = (path, method, body, headers = {}) => fetch(`${server}/v1/${vault}/${path}`, {
    method,
    headers: { Authorization: `Bearer ${token}`, ...headers },
    body,
    credentials: 'omit',
    // The code is never sent on to another address
    redirect: 'error',
    signal: AbortSignal.timeout(path === 'sync' ? TIMEOUT : IMAGE_TIMEOUT)
  })
  engine.requestImage = async (method, id, share, bytes) => {
    const response = await request(`image/${id}`, method, bytes, share ? { Share: `${share.vault}.${share.token}` } : {})
    return { status: response.status, bytes: new Uint8Array(await response.arrayBuffer()) }
  }
  engine.send = async body => {
    const response = await request('sync', 'POST', JSON.stringify(body))
    if (!response.ok) {
      if (isUsedUp(response.status, await response.text().catch(() => ''))) {
        throw new UsedUp()
      }
      if ([401, 403, 404].includes(response.status)) {
        throw new Refused()
      }
      throw new Error(`Status ${response.status}`)
    }
    return response.json()
  }
  await engine.load()
  if (engine.imageFailures.size === 0) {
    // The browser stops this script when there is nothing to do, and then it has forgotten them
    engine.imageFailures = new Map(await getMeta('imageFailures') ?? [])
  }
  return engine
}

// The sync that follows a change
let timer
let changedAt = 0
function syncLater() {
  clearTimeout(timer)
  timer = setTimeout(sendChanges, WAIT_AFTER_CHANGE)
}

// What could not be sent goes out later, also when no window is open. The browser stops this script meanwhile, so it is
// an alarm. One that is set already stays, or trying in between would move it further and further away.
async function planRetry(isNeeded) {
  if (!isNeeded) {
    await chrome.alarms.clear('retry')
    await setMeta('retries', undefined)
  } else if (!await chrome.alarms.get('retry')) {
    await chrome.alarms.create('retry', { delayInMinutes: retryWait(await getMeta('retries') ?? 0) })
  }
}

chrome.alarms.onAlarm.addListener(async ({ name }) => {
  if (name === 'reminder') {
    await refreshDue()
    return
  }
  await setMeta('retries', (await getMeta('retries') ?? 0) + 1)
  await sync()
})

const hasUnsent = async engine => engine.countUnsent() > 0 || (await engine.images.unsent()).some(id => engine.get(id))

async function syncOnce() {
  if (Date.now() - changedAt > TIME_TO_SAVE) {
    // This one sends it
    clearTimeout(timer)
  }
  const link = await getMeta('link')
  if (!link) {
    await planRetry(false)
    return
  }
  let isRetryNeeded = false
  const { channel } = await notes
  try {
    const engine = await open(link)
    const syncAll = () => syncWithImages(engine, engine.images, engine.requestImage)
    let result = await syncAll()
    const { unreadable } = result
    // Both delete for good, so they need what the windows wrote during the sync: a note may be out of the bin again
    if (link.joined) {
      await engine.load()
      await engine.deleteDoubles(link.joined)
      result = await syncAll()
      await setMeta('link', { code: link.code })
    }
    await engine.load()
    const unsent = engine.countUnsent()
    await engine.emptyOldBin()
    await engine.showHiddenRows()
    if (engine.countUnsent() > unsent) {
      syncLater()
    }
    isRetryNeeded = result.imagesWaiting
    await setMeta('imageFailures', engine.imageFailures.size > 0 ? [...engine.imageFailures] : undefined)
    if (result.imagesLeft) {
      setTimeout(sync, WAIT_FOR_IMAGES)
    }
    // The windows may show an image that has just arrived
    engine.channel.postMessage('changed')
    await countDue(engine)
    const problem = unreadable > 0 ? 'unreadable' : result.tooLong > 0 ? 'tooLong' : result.refused > 0 ? 'shareRefused' : null
    const now = Date.now()
    await setMeta('status', { time: now, tried: now, problem, admin: result.admin })
  } catch (error) {
    const last = await getMeta('status')
    await setMeta('status', { ...last, time: last?.time ?? null, tried: Date.now(), problem: error instanceof Refused ? 'refused' : error instanceof UsedUp ? 'usedUp' : 'offline' })
    const engine = await notes
    isRetryNeeded = !(error instanceof Refused) && await hasUnsent(engine)
  }
  await planRetry(isRetryNeeded)
  channel.postMessage('status')
}

// work(engine) changes who may sync. Resolves to whether that worked.
const changePeople = work => inTurn(async () => {
  try {
    await work(await open(await getMeta('link')))
  } catch {
    return false
  }
  await syncOnce()
  return true
})

// One after the other, never two at once
let queue = Promise.resolve()
let waiting = 0
let running = 0
const inTurn = work => {
  running++
  const result = queue.then(work).finally(() => { running-- })
  queue = result.catch(() => {})
  return result
}

function sync() {
  // One that has not started yet covers everything until then
  if (waiting === 0) {
    waiting++
    return inTurn(() => {
      waiting--
      return syncOnce()
    })
  }
  return queue
}

// These only sync when it is needed once their turn comes: one before them may have done it, and several windows can ask.

// Somebody comes back to a window
const syncIfOld = () => inTurn(async () => isOld(await getMeta('status'), Date.now()) && syncOnce())

// The connection is back
const syncIfOffline = () => inTurn(async () => (await getMeta('status'))?.problem === 'offline' && syncOnce())

// Not for a new note that was closed empty, for example
const sendChanges = () => inTurn(async () => {
  const engine = await notes
  if (await getMeta('link')) {
    await engine.load()
    await hasUnsent(engine) && await syncOnce()
  }
})

// The number on the icon. Open windows keep it right while something is changed in them. For a moment it says that
// something was saved, and the sync that follows must not take that away.
let savedTimer = null
const countDue = async engine => savedTimer === null && showDue(dueIn(engine, Date.now()))
const refreshDue = () => inTurn(async () => {
  const engine = await notes
  await engine.load()
  await countDue(engine)
})

// The browser forgets it when it is closed, and when the extension is loaded again
refreshDue()

// code: null disconnects. The notes stay here either way.
const link = code => inTurn(async () => {
  const engine = await notes
  await engine.load()
  engine.startOver(null)
  engine.imageFailures.clear()
  await setMeta('imageFailures', undefined)
  await engine.save(null)
  await setMeta('status', undefined)
  await setMeta('link', code === null ? undefined : { code, joined: engine.records('note').map(note => note.id) })
  await syncOnce()
  engine.channel.postMessage('status')
})

// Saving from any page with a right click

chrome.runtime.onInstalled.addListener(() => {
  chrome.contextMenus.removeAll(() => {
    for (const [id, title, contexts] of [
      ['selection', 'Save text to Notes', ['selection']],
      ['link', 'Save link to Notes', ['link']],
      ['image', 'Save image to Notes', ['image']],
      ['page', 'Save page to Notes', ['page']]
    ]) {
      chrome.contextMenus.create({ id, title, contexts })
    }
  })
})

// Resolves to null where it is not allowed, for example in a PDF or in the settings of the browser
async function runInPage(tab, frameId, func, arg) {
  try {
    const [{ result }] = await chrome.scripting.executeScript({ target: { tabId: tab.id, frameIds: [frameId ?? 0] }, func, args: [arg ?? null] })
    return result
  } catch {
    return null
  }
}

// The file when the site gives it, else what is visible of it on the screen, or null
async function getImage({ srcUrl, frameId }, tab) {
  const { data, screen, place } = await runInPage(tab, frameId, readImage, srcUrl) ?? {}
  const image = data && await prepareImage(await (await fetch(data)).blob())
  if (image || !place || frameId || !(await chrome.tabs.get(tab.id)).active) {
    return image || null
  }
  const picture = await createImageBitmap(await (await fetch(await chrome.tabs.captureVisibleTab(tab.windowId, { format: 'png' }))).blob())
  const scale = picture.width / screen[0]
  const [left, top] = [place.left, place.top].map(side => Math.round(Math.max(side, 0) * scale))
  const [right, bottom] = [place.right, place.bottom].map((side, i) => Math.round(Math.min(side, screen[i]) * scale))
  const canvas = new OffscreenCanvas(Math.max(right - left, 1), Math.max(bottom - top, 1))
  canvas.getContext('2d').drawImage(picture, -left, -top)
  return prepareImage(await canvas.convertToBlob())
}

async function saveFrom(info, tab) {
  const { selection, linkText, description } = await runInPage(tab, info.frameId, readPage, info.linkUrl) ?? {}
  // With the keys it is what is marked, or else the page
  const kind = info.menuItemId ?? (selection?.trim() ? 'selection' : 'page')
  const image = kind === 'image' ? await getImage(info, tab).catch(() => null) : null
  const clip = clipToNote({
    // An image that can't be had is at least kept as an address
    selection: kind === 'selection' ? selection?.trim() || info.selectionText : kind === 'image' && !image && /^https?:/.test(info.srcUrl) ? info.srcUrl : '',
    link: kind === 'link' ? info.linkUrl : '',
    linkText,
    page: { title: tab?.title, url: info.pageUrl ?? tab?.url, description: kind === 'page' ? description : '' }
  })
  const engine = await notes
  const save = async () => {
    const id = await saveClip(engine, clip)
    if (image) {
      await engine.addImage(id, image)
    }
  }
  if (running > 0) {
    // A sync can take minutes with many images. It has read the notes just now, and edits may come in between.
    await save()
  } else {
    await inTurn(async () => {
      await engine.load()
      await save()
    })
  }
}

async function saveAndShow(info, tab) {
  const saved = await saveFrom(info, tab).then(() => true, () => false)
  clearTimeout(savedTimer)
  savedTimer = setTimeout(() => {
    savedTimer = null
    refreshDue()
  }, 3000)
  await chrome.action.setBadgeBackgroundColor({ color: saved ? '#444444' : '#a03030' })
  await chrome.action.setBadgeTextColor({ color: '#ffffff' })
  await chrome.action.setBadgeText({ text: saved ? '+1' : '!' })
  sync()
}

chrome.contextMenus.onClicked.addListener(saveAndShow)

chrome.commands.onCommand.addListener((command, tab) => {
  if (command === 'panel' && tab) {
    // Without waiting for anything first: the browser only allows it right after the key
    chrome.sidePanel.open({ windowId: tab.windowId }).catch(() => {})
  }
  // Not the pages of the browser itself, such as its settings or a new tab
  if (command === 'save' && /^https?:/.test(tab?.url)) {
    saveAndShow({ pageUrl: tab.url }, tab)
  }
})

// What the icon opens, chosen in the settings. Set at every start, because the browser may have forgotten it.
let setting = Promise.resolve()
const readOpens = () => {
  setting = setting.then(async () => setOpens(await getMeta('opens'))).catch(() => {})
}
readOpens()

// Only without a small window and a sidebar
chrome.action.onClicked.addListener(openTab)

// Searching in the address bar

chrome.omnibox.setDefaultSuggestion({ description: 'Search the notes for <match>%s</match>' })

let reading = Promise.resolve()
chrome.omnibox.onInputStarted.addListener(() => {
  // During a sync it has read the notes just now
  reading = notes.then(engine => running > 0 ? null : inTurn(() => engine.load())).catch(() => {})
})

chrome.omnibox.onInputChanged.addListener(async (text, suggest) => {
  const engine = await notes
  await reading
  suggest(suggestions(engine, text))
})

chrome.omnibox.onInputEntered.addListener(async (text, place) => {
  const engine = await notes
  await reading
  // Not in the address: that would stay in the history of the browser
  await setMeta('start', toOpen(engine, text))
  const url = chrome.runtime.getURL('app.html?start')
  await (place === 'currentTab' ? chrome.tabs.update({ url }) : chrome.tabs.create({ url, active: place !== 'newBackgroundTab' }))
})

// What was still waiting when the browser was closed
chrome.runtime.onStartup.addListener(sync)

chrome.runtime.onMessage.addListener((message, sender, answer) => {
  if (message === 'changed') {
    changedAt = Date.now()
    syncLater()
    return false
  }
  if (message === 'opens') {
    readOpens()
    return false
  }
  if (message === 'back') {
    syncIfOld()
    return false
  }
  if (message === 'online') {
    syncIfOffline()
    return false
  }
  if (message.addPerson || message.removePerson) {
    changePeople(engine => message.addPerson ? engine.addPerson(message.addPerson) : engine.removePerson(message.removePerson)).then(answer)
    return true
  }
  if (message.check) {
    checkServer(message.check, fromBase64Url(message.key)).then(answer)
    return true
  }
  const work = message === 'sync' ? sync() : message.link !== undefined ? link(message.link) : Promise.reject(new Error('Unknown message'))
  work.then(() => answer(true), () => answer(false))
  // The answer comes later
  return true
})
