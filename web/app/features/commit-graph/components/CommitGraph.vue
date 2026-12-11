<script setup lang="ts">
/**
 * Commit history drawn as a graph: one row per commit, its lanes on the left, its message, branch heads
 * and AI checkpoints on the right. Commits with a checkpoint get the agent's symbol as their node.
 */
import AgentBadge from '~/features/overview/components/AgentBadge.vue'
import { useAgentColors } from '~/features/overview/composables/useAgentColors'
import { formatDate, formatTokenCount } from '~/shared/utils/format'
import type { GraphCommit } from '../types/commit-graph.types'
import { layoutGraph, type GraphEdge } from '../utils/graph-layout'

const props = defineProps<{
  commits: GraphCommit[]
  defaultBranch?: string | null
  /** Fade commits without a checkpoint so the AI ones stand out */
  dimPlain?: boolean
  /** What a commit's AI work is shown as */
  groupBy: GroupBy
}>()

const emit = defineEmits<{ open: [commit: GraphCommit] }>()

const { getAgentColor, agentSymbolSvg } = useAgentColors()

const ROW = 34
const LANE = 16
const PAD = 10

const layout = computed(() => layoutGraph(props.commits))
const graphWidth = computed(() => PAD * 2 + Math.max(1, layout.value.laneCount) * LANE)
const height = computed(() => layout.value.rows.length * ROW)

const LANE_COLORS = 8
const laneColor = (i: number) => `var(--session-${(i % LANE_COLORS) + 1})`
const x = (col: number) => PAD + col * LANE + LANE / 2

function edgePath(e: GraphEdge, row: number): string {
  const top = row * ROW
  const y1 = e.from === 'top' ? top : top + ROW / 2
  const y2 = e.to === 'node' ? top + ROW / 2 : top + ROW
  const x1 = x(e.fromCol)
  const x2 = x(e.toCol)
  if (x1 === x2) return `M${x1} ${y1}V${y2}`
  const m = (y1 + y2) / 2
  return `M${x1} ${y1}C${x1} ${m} ${x2} ${m} ${x2} ${y2}`
}

const hovered = ref<string | null>(null)

/** Checkpoints without session data are shown as checkpoints */
const showSessions = (c: GraphCommit) => props.groupBy === 'sessions' && c.sessionIds.length > 0
/** Sessions or checkpoints on a commit */
const itemCount = (c: GraphCommit) => showSessions(c) ? c.sessionIds.length : c.checkpoints.length
/** Keys of the sessions or checkpoints shown on a commit */
const itemKeys = (c: GraphCommit) =>
  showSessions(c) ? c.sessionIds.map((id) => `s:${id}`) : c.checkpoints.map((cp) => `c:${cp.id}`)

/** Sessions or checkpoints of the hovered commit: their other commits are marked (both can span several commits) */
const hoveredItems = computed(() => {
  const c = props.commits.find((c) => c.sha === hovered.value)
  return new Set(c ? itemKeys(c) : [])
})
const sharesItem = (c: GraphCommit) => itemKeys(c).some((key) => hoveredItems.value.has(key))

const firstAgent = (c: GraphCommit) => c.checkpoints.find((cp) => cp.agent)?.agent ?? null
/**
 * Tokens spent on this commit: each checkpoint's share of its tokens (a checkpoint spread over several commits is
 * split between them, so it is not counted in full on each), its whole usage when sync has not linked it yet
 */
function commitTokens(c: GraphCommit): { tokens: number; estimated: boolean } {
  const shares = new Map((c.checkpointShares ?? []).map((s) => [s.checkpointId, s]))
  let tokens = 0
  let estimated = false
  for (const cp of c.checkpoints) {
    const share = shares.get(cp.id)
    tokens += share ? share.tokens : (cp.tokenUsage ?? 0)
    estimated ||= !!share?.tokensEstimated
  }
  return { tokens, estimated }
}

/** Opens the commit's checkpoints: the panel lists all of them when there are several */
function onRowClick(c: GraphCommit) {
  if (c.checkpoints.length) emit('open', c)
}

function tooltip(c: GraphCommit) {
  return [c.subject, c.body, '', `${c.sha}`, `${c.authorName ?? ''} · ${formatDate(new Date(c.commitTime), 'YYYY-MM-DD HH:mm')}`]
    .filter((s) => s != null)
    .join('\n')
}
</script>

<template>
  <div class="relative overflow-x-auto">
    <div class="relative min-w-[40rem]" :style="{ height: `${height}px` }">
      <!-- Lanes and nodes -->
      <svg
        class="absolute left-0 top-0 z-10 pointer-events-none"
        :width="graphWidth"
        :height="height"
        aria-hidden="true"
      >
        <g fill="none" stroke-width="2" stroke-linecap="round">
          <template v-for="(row, r) in layout.rows" :key="row.commit.sha">
            <path
              v-for="(e, k) in row.edges"
              :key="k"
              :d="edgePath(e, r)"
              :stroke="laneColor(e.color)"
            />
          </template>
        </g>
        <template v-for="(row, r) in layout.rows" :key="`n-${row.commit.sha}`">
          <g v-if="row.commit.checkpoints.length" :transform="`translate(${x(row.col)} ${r * ROW + ROW / 2})`">
            <circle r="8" class="fill-[var(--ui-bg)]" :stroke="getAgentColor(firstAgent(row.commit))" stroke-width="2" />
            <path :d="agentSymbolSvg(firstAgent(row.commit))" :fill="getAgentColor(firstAgent(row.commit))" transform="translate(-4.5 -4.5) scale(0.75)" />
          </g>
          <circle
            v-else
            :cx="x(row.col)"
            :cy="r * ROW + ROW / 2"
            :r="row.commit.parents.length > 1 ? 3 : 4"
            class="fill-[var(--ui-bg)]"
            :stroke="laneColor(row.color)"
            stroke-width="2"
          />
        </template>
      </svg>

      <!-- Rows -->
      <div
        v-for="row in layout.rows"
        :key="`r-${row.commit.sha}`"
        class="flex items-center gap-3 pr-2 border-b border-default/40 text-sm transition-opacity"
        :class="[
          row.commit.checkpoints.length ? 'cursor-pointer hover:bg-elevated/70' : 'hover:bg-elevated/40',
          sharesItem(row.commit) ? 'bg-primary/10' : '',
          dimPlain && !row.commit.checkpoints.length && hovered !== row.commit.sha ? 'opacity-45' : '',
        ]"
        :style="{ height: `${ROW}px`, paddingLeft: `${graphWidth}px` }"
        :title="tooltip(row.commit)"
        @mouseenter="hovered = row.commit.sha"
        @mouseleave="hovered = null"
        @click="onRowClick(row.commit)"
      >
        <div class="flex items-center gap-1.5 min-w-0 flex-1">
          <UBadge
            v-for="branch in row.commit.refs"
            :key="branch"
            :color="branch === defaultBranch ? 'primary' : 'neutral'"
            variant="subtle"
            size="sm"
            icon="i-lucide-git-branch"
            class="shrink-0 font-mono"
          >
            {{ branch }}
          </UBadge>
          <span
            class="truncate"
            :class="row.commit.checkpoints.length ? 'text-highlighted font-medium' : 'text-default'"
          >{{ row.commit.subject || '(no message)' }}</span>
        </div>

        <div v-if="row.commit.checkpoints.length" class="flex items-center gap-2 shrink-0">
          <IncompleteBadge v-if="row.commit.promptsOnly" />
          <span class="font-mono text-xs text-muted">{{
            showSessions(row.commit) ? row.commit.sessionIds[0]!.slice(0, 8) : row.commit.checkpoints[0]!.checkpointId.slice(0, 8)
          }}</span>
          <AgentBadge :agent="firstAgent(row.commit)" />
          <UTooltip
            v-if="itemCount(row.commit) > 1"
            :text="`${itemCount(row.commit)} ${showSessions(row.commit) ? 'sessions' : 'checkpoints'} on this commit: click the row to see them all`"
          >
            <span class="text-xs text-muted tabular-nums">+{{ itemCount(row.commit) - 1 }}</span>
          </UTooltip>
          <UTooltip
            v-if="commitTokens(row.commit).tokens"
            :text="commitTokens(row.commit).estimated
              ? 'Estimate: some of these checkpoints span several commits, so their tokens are shared between those commits in proportion to the lines changed in each'
              : `Tokens of the ${showSessions(row.commit) ? 'sessions' : 'checkpoints'} on this commit`"
          >
            <span class="hidden md:inline text-xs text-muted tabular-nums">
              {{ commitTokens(row.commit).estimated ? '~' : '' }}{{ formatTokenCount(commitTokens(row.commit).tokens) }} tok
            </span>
          </UTooltip>
        </div>

        <span class="hidden lg:block w-32 shrink-0 truncate text-xs text-muted">{{ row.commit.authorName }}</span>
        <span class="hidden sm:block w-28 shrink-0 text-xs text-muted tabular-nums">
          {{ formatDate(new Date(row.commit.commitTime), 'YYYY-MM-DD HH:mm') }}
        </span>
        <a
          v-if="row.commit.commitUrl"
          :href="row.commit.commitUrl"
          target="_blank"
          rel="noopener"
          class="w-16 shrink-0 font-mono text-xs text-muted hover:text-primary hover:underline"
          @click.stop
        >{{ row.commit.sha.slice(0, 7) }}</a>
        <span v-else class="w-16 shrink-0 font-mono text-xs text-muted">{{ row.commit.sha.slice(0, 7) }}</span>
      </div>
    </div>
  </div>
</template>
