// What a click on the button in the toolbar opens. Alt+N does the same: to the browser that key is a click on it.
const PAGE = 'app.html'

// 'window', 'tab' or 'sidebar'. Some browsers have no sidebar.
export const hasSidebar = Boolean(globalThis.chrome?.sidePanel?.setPanelBehavior)
export const opensNow = choice => choice === 'tab' || (choice === 'sidebar' && hasSidebar) ? choice : 'window'

export async function setOpens(stored) {
  const choice = opensNow(stored)
  if (hasSidebar) {
    // Without it, a click still opens a tab
    await chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: choice === 'sidebar' }).catch(() => {})
  }
  await chrome.action.setPopup({ popup: choice === 'window' ? `${PAGE}?popup` : '' })
}

// The tab that is open already, in this window if there is one, else a new one
let opening = null
export async function openTab(from) {
  if (opening) {
    // A second click. The first tab counts below only once its page is there.
    const { status } = await opening.then(({ id }) => chrome.tabs.get(id)).catch(() => ({}))
    if (status === 'loading') {
      return
    }
    opening = null
  }
  const address = chrome.runtime.getURL(PAGE)
  const tabs = (await chrome.runtime.getContexts({ contextTypes: ['TAB'] }))
    .filter(({ documentUrl, incognito }) => documentUrl?.startsWith(address) && !documentUrl.endsWith('?popup') && !incognito)
  const tab = tabs.find(({ windowId }) => windowId === from?.windowId) ?? tabs[0]
  if (!tab) {
    // Two clicks at once both get here
    opening ??= chrome.tabs.create({ url: address })
    await opening.catch(() => {})
    return
  }
  await chrome.tabs.update(tab.tabId, { active: true })
  const { state } = await chrome.windows.get(tab.windowId)
  await chrome.windows.update(tab.windowId, { focused: true, ...(state === 'minimized' ? { state: 'normal' } : {}) })
}
