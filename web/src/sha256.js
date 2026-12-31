import sha256 from 'js-sha256'

// Web Crypto requires a secure context; LAN HTTP still needs identical SHA-256
// values for image identity and safe retry checks.
export async function sha256Hex(bytes) {
  if (globalThis.crypto?.subtle) {
    const digest = await globalThis.crypto.subtle.digest('SHA-256', bytes)
    return Array.from(new Uint8Array(digest), value => value.toString(16).padStart(2, '0')).join('')
  }
  return sha256.create().update(bytes).hex()
}
