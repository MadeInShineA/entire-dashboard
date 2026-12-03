const ULID_ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ'

/** When a checkpoint was made: the time encoded in its ULID id (Entire CLI 0.13+), null for legacy hex ids */
export function checkpointCreatedAt(checkpointId: string): number | null {
  if (checkpointId.length !== 26) return null
  let t = 0
  for (const ch of checkpointId.slice(0, 10).toUpperCase()) {
    const v = ULID_ALPHABET.indexOf(ch)
    if (v < 0) return null
    t = t * 32 + v
  }
  return t
}
