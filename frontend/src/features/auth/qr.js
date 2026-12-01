// The ONE importer of qrcode-generator in the SPA. DevicesPage.svelte imports
// this module lazily, so no route but the Devices page ever loads it.
import qrcode from 'qrcode-generator'

/** The pairing payload's format version — what the Android scanner checks first. */
const PAIRING_VERSION = 1

/** Modules of white around the code. The QR standard asks for four. */
const QUIET_ZONE = 4

/**
 * What a pairing QR code says (D-040): the server's address and the device's
 * token, as one JSON document. The app's own scanner reads it; a phone's
 * camera shows it as text and hands it to nobody. Key order is fixed so the
 * same pair always encodes to the same code.
 *
 * @param {string} baseUrl the server's BASE_URL, as the mint reported it
 * @param {string} secret the token's secret
 */
export function pairingPayload(baseUrl, secret) {
  return JSON.stringify({ sofalog: PAIRING_VERSION, url: baseUrl, token: secret })
}

/**
 * A QR code for `text`, ready to draw as one SVG path in a square viewBox of
 * `size` units (quiet zone included). The smallest version that fits is
 * picked; error correction is level M.
 *
 * @param {string} text
 * @returns {{ size: number, path: string }}
 */
export function qrPath(text) {
  const code = qrcode(0, 'M')
  code.addData(text, 'Byte')
  code.make()
  const count = code.getModuleCount()
  let path = ''
  for (let row = 0; row < count; row++) {
    for (let col = 0; col < count; col++) {
      if (code.isDark(row, col)) path += `M${col + QUIET_ZONE},${row + QUIET_ZONE}h1v1h-1z`
    }
  }
  return { size: count + 2 * QUIET_ZONE, path }
}
