// Whether a server is ready for its admin. Used before the first sync, to tell what is still missing.
import { deriveKeys } from './crypto.js'

const TIMEOUT = 20_000

// Resolves to 'ok', 'no admin' (it has no secret ADMINS, or one that can't be read), 'unknown' (somebody else is the
// admin), 'offline', or 'other' (something else than our server answers there)
export async function checkServer(server, vaultKey, get = fetch) {
  const { token, vault } = await deriveKeys(vaultKey)
  const ask = async headers => {
    let status = 0
    let body = null
    try {
      const response = await get(`${server}/v1/${vault}/sync`, {
        method: 'POST',
        headers,
        // Changes nothing, and only the admin gets a yes
        body: JSON.stringify({ people: { add: [], remove: [] } }),
        credentials: 'omit',
        redirect: 'error',
        signal: AbortSignal.timeout(TIMEOUT)
      })
      status = response.status
      body = await response.json()
    } catch {
      // No answer, or one that isn't JSON
    }
    return { status, body }
  }
  // Without the token first: a typing mistake must not give it to a stranger's server
  let answer = await ask({})
  if (answer.body?.error === 'no token') {
    answer = await ask({ Authorization: `Bearer ${token}` })
    if (answer.status === 200 && answer.body?.people === true) {
      return 'ok'
    }
  }
  const { status, body } = answer
  if (['no admin', 'unknown'].includes(body?.error)) {
    return body.error
  }
  return status === 0 || status === 429 || status >= 500 ? 'offline' : 'other'
}
