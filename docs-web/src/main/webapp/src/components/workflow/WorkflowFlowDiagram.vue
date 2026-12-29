<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import Tag from 'primevue/tag'
import Dialog from 'primevue/dialog'
import { formatCompactDateTime, formatDateTime } from '@/utils/format'
import { formatStepComment } from '@/utils/workflowForm'
import { useDirectoryStore } from '@/stores/directory'
import { useThemeStore } from '@/stores/theme'
import type { NotifyReadStats } from '@/api/workflow'

export interface FlowDiagramStep {
  id?: string
  name: string
  type: 'VALIDATE' | 'APPROVE' | 'NOTIFY' | 'ACTIVATE_DELEGATION' | string
  target?: { type?: string; name?: string } | null
  validator_username?: string
  validator_name?: string
  delegated_for_username?: string
  delegated_for_name?: string
  transition?: string
  comment?: string
  end_date?: number | null
  parallel_group?: string | null
  parallel_mode?: string | null
  read_stats?: NotifyReadStats | null
}

const props = withDefaults(
  defineProps<{
    mode?: 'runtime' | 'design'
    initiator?: { username?: string; name?: string; created_at?: number } | null
    steps: FlowDiagramStep[]
    routeStatus?: string
  }>(),
  {
    mode: 'runtime',
    initiator: null,
    routeStatus: '',
  },
)

const { t } = useI18n()
const directory = useDirectoryStore()
const themeStore = useThemeStore()

const selectedStep = ref<FlowDiagramStep | null>(null)
const detailOpen = ref(false)

interface DiagramColumn {
  key: string
  parallelMode?: string | null
  steps: FlowDiagramStep[]
}

const activeParallelGroup = computed(() => {
  if (props.mode !== 'runtime' || props.routeStatus !== 'PENDING') return null
  const firstOpen = props.steps.find((s) => !s.end_date)
  return firstOpen?.parallel_group || null
})

const firstOpenStepId = computed(() => {
  if (props.mode !== 'runtime' || props.routeStatus !== 'PENDING') return null
  return props.steps.find((s) => !s.end_date)?.id || null
})

const columns = computed<DiagramColumn[]>(() => {
  const cols: DiagramColumn[] = []
  for (let i = 0; i < props.steps.length; i++) {
    const step = props.steps[i]
    if (step.parallel_group) {
      const existing = cols[cols.length - 1]
      if (existing && existing.key === `pg:${step.parallel_group}`) {
        existing.steps.push(step)
        continue
      }
      cols.push({
        key: `pg:${step.parallel_group}`,
        parallelMode: step.parallel_mode || 'ALL',
        steps: [step],
      })
    } else {
      cols.push({
        key: step.id || `s:${i}`,
        steps: [step],
      })
    }
  }
  return cols
})

function isCurrentStep(s: FlowDiagramStep): boolean {
  if (props.mode !== 'runtime' || props.routeStatus !== 'PENDING' || s.end_date) return false
  if (activeParallelGroup.value) return s.parallel_group === activeParallelGroup.value
  return Boolean(firstOpenStepId.value && s.id === firstOpenStepId.value)
}

function nodeStateClass(s: FlowDiagramStep): string {
  if (props.mode === 'design') {
    if (s.type === 'ACTIVATE_DELEGATION') return 'fd-node-delegation-design'
    return s.type === 'NOTIFY' ? 'fd-node-notify-design' : 'fd-node-design'
  }
  if (isCurrentStep(s)) return 'fd-node-current'
  if (s.transition === 'ACTIVATED') return 'fd-node-delegation'
  if (s.transition === 'APPROVED' || s.transition === 'VALIDATED') return 'fd-node-done'
  if (s.transition === 'NOTIFIED') return 'fd-node-notified'
  if (s.transition === 'REJECTED') return 'fd-node-rejected'
  if (s.transition === 'SKIPPED' || s.transition === 'CANCELLED') return 'fd-node-muted'
  return 'fd-node-pending'
}

function stepIcon(type: string): string {
  if (type === 'ACTIVATE_DELEGATION') return 'pi pi-user-edit'
  if (type === 'NOTIFY') return 'pi pi-bell'
  if (type === 'APPROVE') return 'pi pi-verified'
  return 'pi pi-check-circle'
}

function targetLabel(s: FlowDiagramStep): string {
  if (s.type === 'ACTIVATE_DELEGATION' || s.target?.type === 'INITIATOR') {
    return t('workflow_flow.system_auto_delegation')
  }
  const tg = s.target
  if (!tg || !tg.name) return '-'
  if (tg.name === 'UNASSIGNED') return t('workflow_center.unassigned_badge')
  if (tg.type === 'GROUP') return directory.formatGroupDisplay(tg.name)
  if (tg.type === 'USER') return directory.formatUserDisplay(tg.name)
  return tg.name
}

function actorLabel(s: FlowDiagramStep): string {
  if (s.type === 'ACTIVATE_DELEGATION') {
    if (s.comment && s.comment.startsWith('AUTO_DELEGATION_ACTIVATED|')) {
      const rest = s.comment.slice('AUTO_DELEGATION_ACTIVATED|'.length)
      const sep = rest.indexOf('|')
      const csvUsers = sep >= 0 ? rest.slice(0, sep) : rest
      const users = csvUsers
        .split(',')
        .map((u) => u.trim())
        .filter(Boolean)
        .map((u) => directory.formatUserDisplay(u))
        .join(', ')
      if (users) return users
    }
    return t('workflow_flow.system_auto_delegation')
  }
  if (s.type === 'NOTIFY') {
    if (s.read_stats) {
      return t('workflow_flow.read_progress', {
        read: s.read_stats.read_count,
        total: s.read_stats.total_count,
      })
    }
    return targetLabel(s)
  }
  if (s.validator_username) {
    const base = directory.formatUserDisplay(s.validator_username, s.validator_name)
    if (s.delegated_for_username) {
      const pName = s.delegated_for_name || directory.formatUserDisplay(s.delegated_for_username)
      return `${base} (${t('delegation.workflow_badge', { principal: pName })})`
    }
    return base
  }
  return targetLabel(s)
}

function transitionSeverity(tr?: string): 'success' | 'danger' | 'secondary' | 'info' | 'warn' {
  if (tr === 'APPROVED' || tr === 'VALIDATED' || tr === 'ACTIVATED') return 'success'
  if (tr === 'NOTIFIED') return 'info'
  if (tr === 'REJECTED') return 'danger'
  if (tr === 'SKIPPED' || tr === 'CANCELLED') return 'secondary'
  return 'warn'
}

function openNodeDetail(s: FlowDiagramStep) {
  if (props.mode !== 'runtime') return
  selectedStep.value = s
  detailOpen.value = true
}

function renderComment(comment?: string): string {
  return formatStepComment(
    comment,
    t,
    (u) => directory.formatUserDisplay(u),
    (g) => directory.formatGroupDisplay(g),
  )
}
</script>

<template>
  <div class="fd-wrapper" :class="{ 'fd-dark': themeStore.isDark }" data-testid="workflow-flow-diagram">
    <div v-if="steps.length === 0" class="fd-empty">
      {{ t('workflow_flow.empty') }}
    </div>

    <div v-else class="fd-track">
      <!-- Initiator node (runtime mode) -->
      <template v-if="mode === 'runtime' && initiator">
        <div class="fd-node fd-node-initiator">
          <div class="fd-node-head">
            <i class="pi pi-send" />
            <span>{{ t('workflow_flow.initiator') }}</span>
          </div>
          <div class="fd-node-name" :title="initiator.name || initiator.username || ''">
            {{ directory.formatUserDisplay(initiator.username || '', initiator.name) }}
          </div>
          <div v-if="initiator.created_at" class="fd-node-meta">
            {{ formatCompactDateTime(initiator.created_at) }}
          </div>
        </div>
        <div class="fd-arrow" aria-hidden="true">
          <svg width="26" height="16" viewBox="0 0 26 16" fill="none">
            <line x1="0" y1="8" x2="20" y2="8" stroke="currentColor" stroke-width="2" />
            <polyline points="15,3 22,8 15,13" stroke="currentColor" stroke-width="2" fill="none" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
        </div>
      </template>

      <!-- Step columns -->
      <template v-for="(col, cIdx) in columns" :key="col.key">
        <div
          class="fd-col"
          :class="{ 'fd-col-parallel': col.steps.length > 1 }"
        >
          <span v-if="col.steps.length > 1" class="fd-parallel-badge">
            {{ col.parallelMode === 'ANY' ? 'ANY' : 'ALL' }}
          </span>
          <button
            v-for="(s, sIdx) in col.steps"
            :key="s.id || `${cIdx}-${sIdx}`"
            type="button"
            class="fd-node"
            :class="[nodeStateClass(s), { 'fd-node-clickable': mode === 'runtime' }]"
            :title="s.name"
            data-testid="wf-flow-node"
            @click="openNodeDetail(s)"
          >
            <div class="fd-node-head">
              <i :class="stepIcon(s.type)" />
              <span class="fd-node-type">{{ t(`workflow_type.${s.type}`) }}</span>
            </div>
            <div class="fd-node-name">{{ s.name }}</div>
            <div class="fd-node-actor" :title="actorLabel(s)">
              <i :class="s.type === 'ACTIVATE_DELEGATION' ? 'pi pi-bolt' : (s.type === 'NOTIFY' ? 'pi pi-eye' : (s.target?.type === 'GROUP' && !s.validator_username ? 'pi pi-users' : 'pi pi-user'))" />
              <span class="fd-node-actor-text">{{ actorLabel(s) }}</span>
            </div>
            <div v-if="mode === 'runtime'" class="fd-node-foot">
              <Tag
                v-if="s.transition"
                :severity="transitionSeverity(s.transition)"
                :value="t(`workflow_transition.${s.transition}`)"
                class="fd-status-tag"
              />
              <Tag
                v-else-if="isCurrentStep(s)"
                severity="warn"
                :value="t('workflow_center.current_step_badge')"
                class="fd-status-tag"
              />
              <span v-if="s.end_date" class="fd-node-date">{{ formatCompactDateTime(s.end_date) }}</span>
            </div>
          </button>
        </div>

        <div v-if="cIdx < columns.length - 1" class="fd-arrow" aria-hidden="true">
          <svg width="26" height="16" viewBox="0 0 26 16" fill="none">
            <line x1="0" y1="8" x2="20" y2="8" stroke="currentColor" stroke-width="2" />
            <polyline points="15,3 22,8 15,13" stroke="currentColor" stroke-width="2" fill="none" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
        </div>
      </template>
    </div>

    <!-- Node Detail Dialog (runtime click) -->
    <Dialog
      v-model:visible="detailOpen"
      modal
      :style="{ width: '440px', maxWidth: '94vw' }"
      :header="selectedStep ? `${selectedStep.name} (${t(`workflow_type.${selectedStep.type}`)})` : ''"
    >
      <div v-if="selectedStep" class="fd-detail" :class="{ 'fd-dark': themeStore.isDark }">
        <div class="fd-detail-row">
          <span class="fd-detail-label">{{ t('workflow_center.detail_target') }}</span>
          <span>{{ targetLabel(selectedStep) }}</span>
        </div>
        <div v-if="selectedStep.type !== 'NOTIFY' && selectedStep.type !== 'ACTIVATE_DELEGATION'" class="fd-detail-row">
          <span class="fd-detail-label">{{ t('workflow_center.detail_reviewer') }}</span>
          <span>
            {{ selectedStep.validator_username
              ? directory.formatUserDisplay(selectedStep.validator_username, selectedStep.validator_name)
              : '-' }}
            <Tag
              v-if="selectedStep.delegated_for_username"
              :value="t('delegation.workflow_badge', { principal: selectedStep.delegated_for_name || directory.formatUserDisplay(selectedStep.delegated_for_username) })"
              severity="info"
              style="margin-left: 4px; font-size: 0.72rem;"
            />
          </span>
        </div>
        <div class="fd-detail-row">
          <span class="fd-detail-label">{{ t('workflow_center.col_status') }}</span>
          <Tag
            :severity="transitionSeverity(selectedStep.transition)"
            :value="selectedStep.transition ? t(`workflow_transition.${selectedStep.transition}`) : (isCurrentStep(selectedStep) ? t('workflow_center.current_step_badge') : t('workflow_flow.waiting'))"
          />
        </div>
        <div v-if="selectedStep.end_date" class="fd-detail-row">
          <span class="fd-detail-label">{{ t('workflow_center.col_date') }}</span>
          <span>{{ formatDateTime(selectedStep.end_date) }}</span>
        </div>
        <div v-if="selectedStep.comment" class="fd-detail-row fd-detail-col">
          <span class="fd-detail-label">{{ t('workflow_center.col_comment') }}</span>
          <div class="fd-detail-comment">{{ renderComment(selectedStep.comment) }}</div>
        </div>

        <!-- NOTIFY Read Receipts List -->
        <div v-if="selectedStep.type === 'NOTIFY' && selectedStep.read_stats" class="fd-receipts">
          <div class="fd-receipts-title">
            <i class="pi pi-eye" />
            {{ t('workflow_flow.read_progress', {
              read: selectedStep.read_stats.read_count,
              total: selectedStep.read_stats.total_count,
            }) }}
          </div>
          <ul class="fd-receipts-list">
            <li v-for="rec in selectedStep.read_stats.recipients" :key="rec.user_id">
              <span>{{ directory.formatUserDisplay(rec.username, rec.name) }}</span>
              <span v-if="rec.read_date" class="fd-rec-read">
                <i class="pi pi-check" /> {{ formatCompactDateTime(rec.read_date) }}
              </span>
              <span v-else class="fd-rec-unread">
                {{ t('workflow_flow.unread') }}
              </span>
            </li>
          </ul>
        </div>
      </div>
    </Dialog>
  </div>
</template>

<style scoped>
.fd-wrapper {
  width: 100%;
  overflow-x: auto;
  padding: 10px 6px 12px;
  border: 1px solid var(--p-content-border-color, #e2e8f0);
  border-radius: 10px;
  background: var(--p-surface-50, #f8fafc);
}

:global(html.dark-mode) .fd-wrapper {
  background: #0f172a;
  border-color: #334155;
}

.fd-empty {
  text-align: center;
  padding: 14px;
  font-size: 0.85rem;
  color: var(--p-text-muted-color, #64748b);
}

.fd-track {
  display: flex;
  align-items: center;
  gap: 2px;
  min-width: max-content;
  padding: 4px 6px;
}

.fd-col {
  display: flex;
  flex-direction: column;
  gap: 8px;
  position: relative;
}

.fd-col-parallel {
  padding: 18px 8px 8px;
  border: 1px dashed var(--p-primary-400, #60a5fa);
  border-radius: 10px;
  background: rgba(59, 130, 246, 0.05);
}

.fd-parallel-badge {
  position: absolute;
  top: 3px;
  left: 8px;
  font-size: 0.65rem;
  font-weight: 700;
  letter-spacing: 0.05em;
  color: var(--p-primary-600, #2563eb);
}

.fd-arrow {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--p-text-muted-color, #94a3b8);
  flex-shrink: 0;
}

.fd-node {
  width: 172px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 9px 10px;
  border-radius: 9px;
  border: 1.5px solid var(--p-content-border-color, #cbd5e1);
  background: var(--p-content-background, #ffffff);
  text-align: left;
  font-family: inherit;
  color: var(--p-text-color, #1e293b);
  transition: transform 0.12s ease, box-shadow 0.12s ease;
}

.fd-node-clickable {
  cursor: pointer;
}

.fd-node-clickable:hover {
  transform: translateY(-1px);
  box-shadow: 0 3px 10px rgba(0, 0, 0, 0.08);
}

.fd-node-initiator {
  border-color: #64748b;
  background: rgba(100, 116, 139, 0.08);
}

.fd-node-done {
  border-color: #16a34a;
  background: rgba(22, 163, 74, 0.07);
}

.fd-node-notified,
.fd-node-notify-design {
  border-color: #0284c7;
  border-style: dashed;
  background: rgba(2, 132, 199, 0.07);
}

.fd-node-delegation,
.fd-node-delegation-design {
  border-color: #0d9488;
  border-style: dashed;
  background: rgba(13, 148, 136, 0.08);
}

.fd-node-current {
  border-color: #d97706;
  background: rgba(245, 158, 11, 0.1);
  box-shadow: 0 0 0 2px rgba(245, 158, 11, 0.25);
}

.fd-node-rejected {
  border-color: #dc2626;
  background: rgba(220, 38, 38, 0.07);
}

.fd-node-muted {
  border-color: #94a3b8;
  opacity: 0.72;
}

.fd-node-head {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 0.72rem;
  font-weight: 600;
  color: var(--p-text-muted-color, #64748b);
}

.fd-node-name {
  font-size: 0.86rem;
  font-weight: 700;
  line-height: 1.25;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  word-break: break-word;
}

.fd-node-actor {
  display: flex;
  align-items: flex-start;
  gap: 4px;
  font-size: 0.75rem;
  line-height: 1.25;
  color: var(--p-text-muted-color, #475569);
}

.fd-node-actor i {
  margin-top: 2px;
  flex-shrink: 0;
}

.fd-node-actor-text {
  min-width: 0;
  word-break: break-word;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.fd-node-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
  margin-top: 2px;
}

.fd-status-tag {
  font-size: 0.66rem;
  padding: 1px 6px;
}

.fd-node-date,
.fd-node-meta {
  font-size: 0.68rem;
  color: var(--p-text-muted-color, #64748b);
}

.fd-detail {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.fd-detail-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 0.88rem;
}

.fd-detail-col {
  flex-direction: column;
  align-items: flex-start;
}

.fd-detail-label {
  font-weight: 600;
  color: var(--p-text-muted-color, #64748b);
}

.fd-detail-comment {
  width: 100%;
  padding: 8px 10px;
  border-radius: 6px;
  background: var(--p-surface-100, #f1f5f9);
  font-size: 0.85rem;
  white-space: pre-wrap;
}

.fd-receipts {
  margin-top: 4px;
  padding-top: 10px;
  border-top: 1px solid var(--p-content-border-color, #e2e8f0);
}

.fd-receipts-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-weight: 700;
  font-size: 0.85rem;
  margin-bottom: 6px;
}

.fd-receipts-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
  max-height: 220px;
  overflow-y: auto;
}

.fd-receipts-list li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 0.82rem;
  padding: 4px 8px;
  border-radius: 6px;
  background: var(--p-surface-50, #f8fafc);
}

.fd-rec-read {
  color: #16a34a;
  font-weight: 600;
  font-size: 0.78rem;
}

.fd-rec-unread {
  color: #d97706;
  font-weight: 600;
  font-size: 0.78rem;
}

/* High-contrast Dark Mode (reactive class .fd-dark AND html.dark-mode fallback) */
.fd-wrapper.fd-dark,
:global(html.dark-mode) .fd-wrapper {
  background: #0f172a;
  border-color: #334155;
}

.fd-wrapper.fd-dark .fd-empty,
:global(html.dark-mode) .fd-wrapper .fd-empty {
  color: #cbd5e1;
}

.fd-wrapper.fd-dark .fd-arrow,
:global(html.dark-mode) .fd-wrapper .fd-arrow {
  color: #94a3b8;
}

.fd-wrapper.fd-dark .fd-col-parallel,
:global(html.dark-mode) .fd-wrapper .fd-col-parallel {
  border-color: #60a5fa;
  background: rgba(59, 130, 246, 0.14);
}

.fd-wrapper.fd-dark .fd-parallel-badge,
:global(html.dark-mode) .fd-wrapper .fd-parallel-badge {
  color: #93c5fd;
}

.fd-wrapper.fd-dark .fd-node,
:global(html.dark-mode) .fd-wrapper .fd-node {
  background: #1e293b;
  border-color: #475569;
  color: #f1f5f9;
}

.fd-wrapper.fd-dark .fd-node-name,
:global(html.dark-mode) .fd-wrapper .fd-node-name {
  color: #f8fafc;
}

.fd-wrapper.fd-dark .fd-node-head,
.fd-wrapper.fd-dark .fd-node-actor,
.fd-wrapper.fd-dark .fd-node-date,
.fd-wrapper.fd-dark .fd-node-meta,
:global(html.dark-mode) .fd-wrapper .fd-node-head,
:global(html.dark-mode) .fd-wrapper .fd-node-actor,
:global(html.dark-mode) .fd-wrapper .fd-node-date,
:global(html.dark-mode) .fd-wrapper .fd-node-meta {
  color: #cbd5e1;
}

.fd-wrapper.fd-dark .fd-node-initiator,
:global(html.dark-mode) .fd-wrapper .fd-node-initiator {
  background: #1e293b;
  border-color: #94a3b8;
}

.fd-wrapper.fd-dark .fd-node-done,
:global(html.dark-mode) .fd-wrapper .fd-node-done {
  background: #143326;
  border-color: #4ade80;
}

.fd-wrapper.fd-dark .fd-node-notified,
.fd-wrapper.fd-dark .fd-node-notify-design,
:global(html.dark-mode) .fd-wrapper .fd-node-notified,
:global(html.dark-mode) .fd-wrapper .fd-node-notify-design {
  background: #0c2e45;
  border-color: #38bdf8;
}

.fd-wrapper.fd-dark .fd-node-delegation,
.fd-wrapper.fd-dark .fd-node-delegation-design,
:global(html.dark-mode) .fd-wrapper .fd-node-delegation,
:global(html.dark-mode) .fd-wrapper .fd-node-delegation-design {
  background: #0d2f2d;
  border-color: #2dd4bf;
}

.fd-wrapper.fd-dark .fd-node-current,
:global(html.dark-mode) .fd-wrapper .fd-node-current {
  background: #3d2809;
  border-color: #fbbf24;
  box-shadow: 0 0 0 2px rgba(251, 191, 36, 0.35);
}

.fd-wrapper.fd-dark .fd-node-rejected,
:global(html.dark-mode) .fd-wrapper .fd-node-rejected {
  background: #3f1515;
  border-color: #f87171;
}

.fd-wrapper.fd-dark .fd-node-muted,
:global(html.dark-mode) .fd-wrapper .fd-node-muted {
  background: #1e293b;
  border-color: #64748b;
  opacity: 0.85;
}

/* Also ensure light mode explicitly keeps crisp dark text */
.fd-wrapper:not(.fd-dark) {
  background: #f8fafc;
  border-color: #e2e8f0;
}

.fd-wrapper:not(.fd-dark) .fd-node {
  color: #1e293b;
}

.fd-wrapper:not(.fd-dark) .fd-node-name {
  color: #0f172a;
}

.fd-wrapper:not(.fd-dark) .fd-node-head,
.fd-wrapper:not(.fd-dark) .fd-node-actor,
.fd-wrapper:not(.fd-dark) .fd-node-date,
.fd-wrapper:not(.fd-dark) .fd-node-meta {
  color: #475569;
}

/* Node detail dialog dark mode */
.fd-detail.fd-dark .fd-detail-comment,
.fd-detail.fd-dark .fd-receipts-list li,
:global(html.dark-mode) .fd-detail .fd-detail-comment,
:global(html.dark-mode) .fd-detail .fd-receipts-list li {
  background: #1e293b;
  color: #f1f5f9;
}

.fd-detail.fd-dark .fd-receipts,
:global(html.dark-mode) .fd-detail .fd-receipts {
  border-top-color: #334155;
}

.fd-detail.fd-dark .fd-rec-read,
:global(html.dark-mode) .fd-detail .fd-rec-read {
  color: #4ade80;
}

.fd-detail.fd-dark .fd-rec-unread,
:global(html.dark-mode) .fd-detail .fd-rec-unread {
  color: #fbbf24;
}
</style>
