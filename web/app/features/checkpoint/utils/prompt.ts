/** Text pasted into a prompt is wrapped by Claude Code in <pasted_content id="…">…</pasted_content id="…"> */
const PASTED = /<pasted_content[^>]*>([\s\S]*?)<\/pasted_content[^>]*>/g

export interface PromptPart {
  kind: 'text' | 'pasted'
  text: string
}

const clean = (text: string) => text.replaceAll('&#x20;', ' ').replace(/^\s*\n|\s+$/g, '')

/** A prompt's own text and the texts pasted into it, in order, without the markup */
export function promptParts(prompt: string): PromptPart[] {
  const parts: PromptPart[] = []
  let end = 0
  for (const m of prompt.matchAll(PASTED)) {
    parts.push({ kind: 'text', text: prompt.slice(end, m.index) }, { kind: 'pasted', text: m[1]! })
    end = m.index + m[0].length
  }
  parts.push({ kind: 'text', text: prompt.slice(end) })
  return parts.map((p) => ({ ...p, text: clean(p.text) })).filter((p) => p.text.trim())
}

/** One-line label of a prompt: what the user typed, else what they pasted */
export function promptLabel(prompt?: string | null): string {
  if (!prompt) return ''
  const parts = promptParts(prompt)
  const typed = parts.filter((p) => p.kind === 'text')
  return (typed.length ? typed : parts).map((p) => p.text).join(' ').replace(/\s+/g, ' ').trim()
}
