// What a click on the button in the toolbar opens. Alt+N does the same: to the browser that key is a click on it.
const PAGE = 'app.html'
// A second click while the first one is still opening its tab
const DOUBLE_CLICK = 1000

// 'window', 'tab' or 'sidebar'. Some browsers have no sidebar.
export const hasSidebar = Boolean(globalThis.chrome?.sidePanel?.setPanelBehavior)
export const opensNow = choice => choice === 'tab' || (choice === 'sidebar' && hasSidebar) ? choice : 'window'

export async function setOpens(stored) {
  const choice = opensNow(stored)
  if (hasSidebar) {
    await chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: choice === 'sidebar' })
  }
  await chrome.action.setPopup({ popup: choice === 'window' ? `${PAGE}?popup` : '' })
}

// The tab that is open already, in this window if there is one, else a new one
let openedAt = 0
export async function openTab(from) {
  if (Date.now() - openedAt < DOUBLE_CLICK) {
    return
  }
  openedAt = Date.now()
  const address = chrome.runtime.getURL(PAGE)
  const tabs = (await chrome.runtime.getContexts({ contextTypes: ['TAB'] }))
    .filter(({ documentUrl, incognito }) => documentUrl?.startsWith(address) && !documentUrl.endsWith('?popup') && !incognito)
  const tab = tabs.find(({ windowId }) => windowId === from?.windowId) ?? tabs[0]
  if (!tab) {
    await chrome.tabs.create({ url: address })
    return
  }
  openedAt = 0
  await chrome.tabs.update(tab.tabId, { active: true })
  const { state } = await chrome.windows.get(tab.windowId)
  await chrome.windows.update(tab.windowId, { focused: true, ...(state === 'minimized' ? { state: 'normal' } : {}) })
}
