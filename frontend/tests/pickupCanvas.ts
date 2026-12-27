import jsQR from 'jsqr'
import { qrSize } from '../apps/miniapp/src/utils/pickupCredential'

// Replay the exact native canvas commands into an RGBA buffer. Use a separate
// decoder rather than comparing the QR encoder's output with itself.
export function capturePickupCanvas(uni: object) {
  let color = 255
  let draws = 0
  const pixels = new Uint8ClampedArray(qrSize * qrSize * 4)
  Object.assign(uni, {
    createCanvasContext: () => ({
      setFillStyle(value: string) { color = value === '#ffffff' ? 255 : 0 },
      fillRect(x: number, y: number, width: number, height: number) {
        for (let r = y; r < y + height; r++) {
          for (let c = x; c < x + width; c++) {
            pixels.set([color, color, color, 255], 4 * (r * qrSize + c))
          }
        }
      },
      draw() { draws++ },
    }),
  })
  return {
    draws: () => draws,
    decode: () => jsQR(pixels, qrSize, qrSize)?.data,
  }
}
