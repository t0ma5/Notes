// Whether a server is ready for its admin. Used before the first sync, to tell what is still missing.
import { deriveKeys } from './crypto.js'

const TIMEOUT = 20_000

// Resolves to 'ok', 'no admin' (it has no secret ADMINS, or one that can't be read), 'unknown' (somebody else is the
// admin), 'offline', or 'other' (something else than our server answers there)
export async function checkServer(server, vaultKey, get = fetch) {
  const { token, vault } = await deriveKeys(vaultKey)
  let response
  let body = null
  try {
    response = await get(`${server}/v1/${vault}/sync`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}` },
      // Changes nothing, and only the admin gets a yes
      body: JSON.stringify({ people: { add: [], remove: [] } }),
      credentials: 'omit',
      redirect: 'error',
      signal: AbortSignal.timeout(TIMEOUT)
    })
    body = await response.json()
  } catch {
    // No answer, or one that isn't JSON
  }
  if (response?.status === 200 && body?.people === true) {
    return 'ok'
  }
  if (['no admin', 'unknown'].includes(body?.error)) {
    return body.error
  }
  return !response || response.status === 429 || response.status >= 500 ? 'offline' : 'other'
}
