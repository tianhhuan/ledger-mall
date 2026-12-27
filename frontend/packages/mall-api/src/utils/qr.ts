/**
 * Pure TypeScript ISO/IEC 18004 Byte-mode (ECC-L, Version 1..10) QR Code SVG generator.
 * Zero third-party dependencies for native NATIVE / QR cashier rendering.
 */

const GF_EXP = new Uint8Array(512)
const GF_LOG = new Uint8Array(256)
{
  let x = 1
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x
    GF_LOG[x] = i
    x <<= 1
    if (x & 0x100) x ^= 0x11d
  }
  for (let i = 255; i < 512; i++) {
    GF_EXP[i] = GF_EXP[i - 255]!
  }
}

function gfMul(a: number, b: number): number {
  if (a === 0 || b === 0) return 0
  return GF_EXP[(GF_LOG[a]! + GF_LOG[b]!) % 255]!
}

function rsGeneratorPoly(degree: number): number[] {
  let poly = [1]
  for (let i = 0; i < degree; i++) {
    const next = new Array<number>(poly.length + 1).fill(0)
    const root = GF_EXP[i]!
    for (let j = 0; j < poly.length; j++) {
      next[j]! ^= poly[j]!
      next[j + 1]! ^= gfMul(poly[j]!, root)
    }
    poly = next
  }
  return poly
}

function rsEncode(data: Uint8Array, ecCount: number): Uint8Array {
  const gen = rsGeneratorPoly(ecCount)
  const buf = new Uint8Array(data.length + ecCount)
  buf.set(data, 0)
  for (let i = 0; i < data.length; i++) {
    const coef = buf[i]!
    if (coef === 0) continue
    for (let j = 0; j < gen.length; j++) {
      buf[i + j]! ^= gfMul(gen[j]!, coef)
    }
  }
  return buf.slice(data.length)
}

interface VersionSpec {
  version: number
  dataCodewords: number
  ecPerBlock: number
  g1Blocks: number
  g1Data: number
  g2Blocks: number
  g2Data: number
  alignCenters: number[]
}

// ISO 18004 ECC-L tables (Version 1..10) covering up to ~271 UTF-8 bytes
const VERSIONS: VersionSpec[] = [
  { version: 1, dataCodewords: 19, ecPerBlock: 7, g1Blocks: 1, g1Data: 19, g2Blocks: 0, g2Data: 0, alignCenters: [] },
  { version: 2, dataCodewords: 34, ecPerBlock: 10, g1Blocks: 1, g1Data: 34, g2Blocks: 0, g2Data: 0, alignCenters: [6, 18] },
  { version: 3, dataCodewords: 55, ecPerBlock: 15, g1Blocks: 1, g1Data: 55, g2Blocks: 0, g2Data: 0, alignCenters: [6, 22] },
  { version: 4, dataCodewords: 80, ecPerBlock: 20, g1Blocks: 1, g1Data: 80, g2Blocks: 0, g2Data: 0, alignCenters: [6, 26] },
  { version: 5, dataCodewords: 108, ecPerBlock: 26, g1Blocks: 1, g1Data: 108, g2Blocks: 0, g2Data: 0, alignCenters: [6, 30] },
  { version: 6, dataCodewords: 136, ecPerBlock: 18, g1Blocks: 2, g1Data: 68, g2Blocks: 0, g2Data: 0, alignCenters: [6, 34] },
  { version: 7, dataCodewords: 156, ecPerBlock: 20, g1Blocks: 2, g1Data: 78, g2Blocks: 0, g2Data: 0, alignCenters: [6, 22, 38] },
  { version: 8, dataCodewords: 194, ecPerBlock: 24, g1Blocks: 2, g1Data: 97, g2Blocks: 0, g2Data: 0, alignCenters: [6, 24, 42] },
  { version: 9, dataCodewords: 232, ecPerBlock: 30, g1Blocks: 2, g1Data: 116, g2Blocks: 0, g2Data: 0, alignCenters: [6, 26, 46] },
  { version: 10, dataCodewords: 274, ecPerBlock: 18, g1Blocks: 2, g1Data: 68, g2Blocks: 2, g2Data: 69, alignCenters: [6, 28, 50] },
]

function bchFormat(mask: number): number {
  const data = (0b01 << 3) | mask // ECC L = 01
  let d = data << 10
  for (let i = 4; i >= 0; i--) {
    if (d & (1 << (i + 10))) d ^= 0x537 << i
  }
  return ((data << 10) | d) ^ 0x5412
}

function bchVersion(version: number): number {
  let d = version << 12
  for (let i = 5; i >= 0; i--) {
    if (d & (1 << (i + 12))) d ^= 0x1f25 << i
  }
  return (version << 12) | d
}

export function buildQrMatrix(text: string): boolean[][] {
  // WeChat's JS runtime need not provide the browser TextEncoder API.
  const bytes = typeof TextEncoder !== 'undefined'
    ? new TextEncoder().encode(text)
    : Uint8Array.from(encodeURIComponent(text).replace(/%([0-9A-F]{2})/g,
        (_, hex: string) => String.fromCharCode(Number.parseInt(hex, 16))), ch => ch.charCodeAt(0))
  const spec = VERSIONS.find((v) => {
    const countBits = v.version < 10 ? 8 : 16
    return Math.ceil((4 + countBits + bytes.length * 8) / 8) <= v.dataCodewords
  })
  if (!spec) throw new RangeError('QR payload exceeds supported capacity')

  const bits: number[] = []
  const pushBits = (val: number, len: number) => {
    for (let i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1)
  }

  pushBits(0b0100, 4) // Byte mode
  const countBits = spec.version < 10 ? 8 : 16
  pushBits(bytes.length, countBits)
  for (const byte of bytes) pushBits(byte, 8)
  const maxDataBits = spec.dataCodewords * 8
  pushBits(0, Math.min(4, maxDataBits - bits.length))
  while (bits.length % 8 !== 0) bits.push(0)
  const padBytes = [0xec, 0x11]
  for (let i = 0; bits.length < maxDataBits; i++) pushBits(padBytes[i % 2]!, 8)

  const data = new Uint8Array(spec.dataCodewords)
  for (let i = 0; i < data.length; i++) {
    let b = 0
    for (let j = 0; j < 8; j++) b = (b << 1) | bits[i * 8 + j]!
    data[i] = b
  }

  const dataBlocks: Uint8Array[] = []
  const ecBlocks: Uint8Array[] = []
  let offset = 0
  for (let i = 0; i < spec.g1Blocks; i++) {
    const block = data.slice(offset, offset + spec.g1Data)
    dataBlocks.push(block)
    ecBlocks.push(rsEncode(block, spec.ecPerBlock))
    offset += spec.g1Data
  }
  for (let i = 0; i < spec.g2Blocks; i++) {
    const block = data.slice(offset, offset + spec.g2Data)
    dataBlocks.push(block)
    ecBlocks.push(rsEncode(block, spec.ecPerBlock))
    offset += spec.g2Data
  }

  const codewordBits: number[] = []
  const maxBlockData = Math.max(spec.g1Data, spec.g2Data)
  for (let c = 0; c < maxBlockData; c++) {
    for (const blk of dataBlocks) {
      if (c < blk.length) {
        const val = blk[c]!
        for (let b = 7; b >= 0; b--) codewordBits.push((val >>> b) & 1)
      }
    }
  }
  for (let c = 0; c < spec.ecPerBlock; c++) {
    for (const ec of ecBlocks) {
      const val = ec[c]!
      for (let b = 7; b >= 0; b--) codewordBits.push((val >>> b) & 1)
    }
  }

  const size = spec.version * 4 + 17
  const mod: boolean[][] = Array.from({ length: size }, () => Array<boolean>(size).fill(false))
  const reserved: boolean[][] = Array.from({ length: size }, () => Array<boolean>(size).fill(false))

  const setFixed = (r: number, c: number, dark: boolean) => {
    mod[r]![c] = dark
    reserved[r]![c] = true
  }

  const drawFinder = (top: number, left: number) => {
    for (let r = -1; r <= 7; r++) {
      for (let c = -1; c <= 7; c++) {
        const rr = top + r
        const cc = left + c
        if (rr < 0 || rr >= size || cc < 0 || cc >= size) continue
        const onOuter = r === 0 || r === 6 || c === 0 || c === 6
        const onInner = r >= 2 && r <= 4 && c >= 2 && c <= 4
        const dark = r >= 0 && r <= 6 && c >= 0 && c <= 6 && (onOuter || onInner)
        setFixed(rr, cc, dark)
      }
    }
  }

  drawFinder(0, 0)
  drawFinder(0, size - 7)
  drawFinder(size - 7, 0)

  for (const r of spec.alignCenters) {
    for (const c of spec.alignCenters) {
      if (reserved[r]?.[c]) continue
      for (let dr = -2; dr <= 2; dr++) {
        for (let dc = -2; dc <= 2; dc++) {
          const dark = Math.max(Math.abs(dr), Math.abs(dc)) !== 1
          setFixed(r + dr, c + dc, dark)
        }
      }
    }
  }

  for (let i = 8; i < size - 8; i++) {
    if (!reserved[6]![i]) setFixed(6, i, i % 2 === 0)
    if (!reserved[i]![6]) setFixed(i, 6, i % 2 === 0)
  }
  setFixed(size - 8, 8, true)

  for (let i = 0; i <= 8; i++) {
    if (i !== 6) {
      reserved[8]![i] = true
      reserved[i]![8] = true
    }
  }
  for (let i = 0; i < 8; i++) reserved[8]![size - 1 - i] = true
  for (let i = 0; i < 7; i++) reserved[size - 1 - i]![8] = true

  if (spec.version >= 7) {
    const vBits = bchVersion(spec.version)
    for (let i = 0; i < 18; i++) {
      const dark = Boolean((vBits >>> i) & 1)
      const a = Math.floor(i / 3)
      const b = i % 3
      setFixed(size - 11 + b, a, dark)
      setFixed(a, size - 11 + b, dark)
    }
  }

  // Mask 0 ((r + c) % 2 === 0) with standard zig-zag module placement
  const fmt = bchFormat(0)
  for (let i = 0; i < 15; i++) {
    const dark = Boolean((fmt >>> i) & 1)
    if (i < 6) mod[i]![8] = dark
    else if (i < 8) mod[i + 1]![8] = dark
    else if (i === 8) mod[8]![7] = dark
    else mod[8]![14 - i] = dark

    if (i < 8) mod[8]![size - 1 - i] = dark
    else mod[size - 15 + i]![8] = dark
  }

  let bitIdx = 0
  let upward = true
  for (let right = size - 1; right > 0; right -= 2) {
    if (right === 6) right--
    for (let step = 0; step < size; step++) {
      const r = upward ? size - 1 - step : step
      for (const c of [right, right - 1]) {
        if (reserved[r]![c]) continue
        const bit = bitIdx < codewordBits.length ? codewordBits[bitIdx++]! === 1 : false
        mod[r]![c] = (r + c) % 2 === 0 ? !bit : bit
      }
    }
    upward = !upward
  }
  return mod
}

export function qrTextToSvgDataUri(text: string): string {
  const matrix = buildQrMatrix(text)
  const quiet = 4
  const dim = matrix.length + quiet * 2
  const rects: string[] = []
  for (let r = 0; r < matrix.length; r++) {
    for (let c = 0; c < matrix.length; c++) {
      if (matrix[r]![c]) {
        rects.push(`<rect x="${c + quiet}" y="${r + quiet}" width="1" height="1"/>`)
      }
    }
  }
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${dim} ${dim}" shape-rendering="crispEdges"><rect width="100%" height="100%" fill="#ffffff"/><g fill="#111827">${rects.join('')}</g></svg>`
  return `data:image/svg+xml;utf8,${encodeURIComponent(svg)}`
}
