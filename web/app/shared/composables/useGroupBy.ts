/**
 * Whether the Tree and Files pages show AI work by session (default) or by checkpoint.
 * Kept in localStorage per browser; reads and writes never throw (private mode, blocked storage).
 */
export type GroupBy = 'sessions' | 'checkpoints'

const KEY = 'entire-dashboard:group-by'

export function useGroupBy() {
  const groupBy = useState<GroupBy>('group-by', () => {
    try {
      return localStorage.getItem(KEY) === 'checkpoints' ? 'checkpoints' : 'sessions'
    } catch {
      return 'sessions'
    }
  })

  function setGroupBy(value: GroupBy) {
    groupBy.value = value
    try {
      localStorage.setItem(KEY, value)
    } catch {
      // Remembered for this tab only
    }
  }

  return { groupBy, setGroupBy }
}
