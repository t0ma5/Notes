// For a new server that is deployed from the command line: node tools/new-vault.mjs <https://address of the server>
// Makes the pairing code of the admin, and the secret that tells the server who that is. Both stay on this PC, in .tools/
// (not in git). Nothing secret is printed. The admin adds everyone else in the app: menu, People.
import { existsSync, mkdirSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { adminSecret, deriveKeys, makeCode, newVaultKey, PAIRING, readCode } from '../extension/shared/crypto.js'

const address = process.argv[2]
const folder = join(import.meta.dirname, '../.tools')
const codeFile = join(folder, 'pairing-code.txt')
const stop = text => {
  console.error(text)
  process.exit(1)
}

if (!address) {
  stop('node tools/new-vault.mjs <https://address>')
}
// A new code would lock out the devices that have the old one
if (existsSync(codeFile)) {
  stop(`There is one already: ${codeFile}`)
}
const vaultKey = newVaultKey()
const code = await makeCode(PAIRING, new URL(address).origin, vaultKey)
if (!await readCode(PAIRING, code)) {
  stop('The address must start with https://')
}
const ADMINS = await adminSecret(await deriveKeys(vaultKey))
mkdirSync(folder, { recursive: true })
writeFileSync(codeFile, `${code}\n`)
writeFileSync(join(folder, 'secrets.json'), JSON.stringify({ ADMINS }))
console.log(`Written: ${codeFile} and secrets.json next to it`)
