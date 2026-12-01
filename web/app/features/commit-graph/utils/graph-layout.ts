/**
 * Lane layout for a commit graph (the `git log --graph` picture).
 *
 * Commits come newest first in topological order. Walking down, each lane holds the SHA it is waiting
 * for (the parent of the commit above it). A commit takes the lane waiting for it, or a free lane when
 * nothing points at it (a branch tip). Its first parent continues in its lane; other parents (merges)
 * get a free lane to the right, or join the lane already waiting for them.
 *
 * Every row's edges are given in row-local terms: from the top of the row (or the node) to the node
 * (or the bottom of the row), so rows can be drawn independently.
 */
import type { GraphCommit } from '../types/commit-graph.types'

export interface GraphEdge {
  fromCol: number
  /** 'top': enters from the row above; 'node': leaves the commit's node */
  from: 'top' | 'node'
  toCol: number
  /** 'node': ends at the commit's node; 'bottom': continues into the row below */
  to: 'node' | 'bottom'
  /** Lane color index */
  color: number
}

export interface GraphRow {
  commit: GraphCommit
  /** Lane of the commit's node */
  col: number
  /** Color index of the commit's lane */
  color: number
  edges: GraphEdge[]
}

export interface GraphLayout {
  rows: GraphRow[]
  /** Widest number of lanes used by any row */
  laneCount: number
}

export function layoutGraph(commits: GraphCommit[]): GraphLayout {
  const lanes: (string | null)[] = []
  const laneColor: number[] = []
  let nextColor = 0
  let laneCount = 0
  const rows: GraphRow[] = []

  const freeSlot = (after: number) => {
    for (let i = after + 1; i < lanes.length; i++) if (lanes[i] == null) return i
    return lanes.length
  }

  for (const commit of commits) {
    let col = lanes.indexOf(commit.sha)
    const isTip = col < 0
    if (isTip) {
      col = lanes.indexOf(null)
      if (col < 0) col = lanes.length
      lanes[col] = commit.sha
      laneColor[col] = nextColor++
    }
    const before = lanes.slice()
    const colorsBefore = laneColor.slice()
    const color = colorsBefore[col]!
    const edges: GraphEdge[] = []

    // Lanes coming down into this commit (several when branches forked from it)
    before.forEach((sha, i) => {
      if (sha === commit.sha && !(isTip && i === col)) {
        edges.push({ fromCol: i, from: 'top', toCol: col, to: 'node', color: colorsBefore[i]! })
      }
    })
    before.forEach((sha, i) => {
      if (sha === commit.sha) lanes[i] = null
    })

    // Parents: the first one continues this lane, the others branch out to the right
    commit.parents.forEach((parent, k) => {
      let j = lanes.indexOf(parent)
      if (j < 0) {
        if (k === 0 && lanes[col] == null) {
          j = col
          laneColor[j] = color
        } else {
          j = freeSlot(col)
          laneColor[j] = nextColor++
        }
        lanes[j] = parent
      }
      edges.push({ fromCol: col, from: 'node', toCol: j, to: 'bottom', color: laneColor[j]! })
    })

    // Lanes passing by
    before.forEach((sha, i) => {
      if (sha != null && sha !== commit.sha) {
        edges.push({ fromCol: i, from: 'top', toCol: i, to: 'bottom', color: colorsBefore[i]! })
      }
    })

    while (lanes.length && lanes[lanes.length - 1] == null) {
      lanes.pop()
      laneColor.pop()
    }
    laneCount = Math.max(laneCount, before.length, lanes.length)
    rows.push({ commit, col, color, edges })
  }

  return { rows, laneCount }
}
