/**
 * Unified diff (whole file, without hunk headers) from before/after content
 */

/** Above this many differing lines, a block is shown as removed then added instead of compared line by line */
const MAX_EDITS = 4000

/**
 * Shortest line diff (Myers): ' ' kept, '-' removed, '+' added lines.
 * Returns null when the contents differ by more than MAX_EDITS lines.
 */
function myers(a: string[], b: string[]): string[] | null {
  const max = Math.min(a.length + b.length, MAX_EDITS)
  const offset = max + 1
  const v = new Int32Array(2 * max + 3)
  /** Furthest x reached on each diagonal -d-1..d+1, before step d */
  const trace: Int32Array[] = []
  for (let d = 0; d <= max; d++) {
    trace.push(v.slice(offset - d - 1, offset + d + 2))
    for (let k = -d; k <= d; k += 2) {
      const down = k === -d || (k !== d && v[offset + k - 1]! < v[offset + k + 1]!)
      let x = down ? v[offset + k + 1]! : v[offset + k - 1]! + 1
      while (x < a.length && x - k < b.length && a[x] === b[x - k]) x++
      v[offset + k] = x
      if (x >= a.length && x - k >= b.length) return backtrack(a, b, trace)
    }
  }
  return null
}

function backtrack(a: string[], b: string[], trace: Int32Array[]): string[] {
  const out: string[] = []
  let x = a.length
  let y = b.length
  for (let d = trace.length - 1; d >= 0; d--) {
    const at = (k: number) => trace[d]![k + d + 1]!
    const k = x - y
    const down = k === -d || (k !== d && at(k - 1) < at(k + 1))
    const prevX = d === 0 ? 0 : down ? at(k + 1) : at(k - 1)
    const prevY = d === 0 ? 0 : prevX - (down ? k + 1 : k - 1)
    while (x > prevX && y > prevY) {
      out.push(' ' + a[--x])
      y--
    }
    if (d > 0) out.push(down ? '+' + b[--y] : '-' + a[--x])
  }
  return out.reverse()
}

/** Lines of a file; none for an empty one (created or deleted) */
function toLines(content: string): string[] {
  if (!content) return []
  const lines = content.split(/\r?\n/)
  if (lines[lines.length - 1] === '') lines.pop()
  return lines
}

export function createUnifiedDiff(filePath: string, before: string, after: string): string {
  const a = toLines(before)
  const b = toLines(after)
  // Most of a file is usually unchanged: only compare between its common start and end
  let start = 0
  while (start < a.length && start < b.length && a[start] === b[start]) start++
  let end = 0
  while (end < a.length - start && end < b.length - start && a[a.length - 1 - end] === b[b.length - 1 - end]) end++
  const oldPart = a.slice(start, a.length - end)
  const newPart = b.slice(start, b.length - end)
  const changes = myers(oldPart, newPart) ?? [...oldPart.map((l) => '-' + l), ...newPart.map((l) => '+' + l)]
  return [
    `--- a/${filePath}`,
    `+++ b/${filePath}`,
    ...a.slice(0, start).map((l) => ' ' + l),
    ...changes,
    ...a.slice(a.length - end).map((l) => ' ' + l),
  ].join('\n')
}
