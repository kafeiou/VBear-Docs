<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import InputText from 'primevue/inputtext'
import Textarea from 'primevue/textarea'
import InputNumber from 'primevue/inputnumber'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import Chip from 'primevue/chip'
import type { WorkflowFormField } from '@/api/workflow'
import UserTargetPicker, { type SelectedTarget } from '@/components/UserTargetPicker.vue'
import GridEditor from './GridEditor.vue'
import { useDirectoryStore } from '@/stores/directory'
import {
  combineDateTimeValue,
  formatDateToIso,
  parseLabelSegments,
  splitDateTimeValue,
  TARGET_PICKER_MAX,
  TIME_SLOTS_30M,
  type TargetPickerChip,
} from '@/utils/workflowForm'

const props = withDefaults(
  defineProps<{
    fields: WorkflowFormField[]
    modelValue: Record<string, unknown>
    readonly?: boolean
    compact?: boolean
  }>(),
  {
    readonly: false,
    compact: false,
  },
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: Record<string, unknown>): void
}>()

const { t } = useI18n()
const directory = useDirectoryStore()

const targetPickerTemp = reactive<Record<string, SelectedTarget | null>>({})

const localData = ref<Record<string, unknown>>({ ...(props.modelValue || {}) })

watch(
  () => props.modelValue,
  (val) => {
    if (val !== localData.value) {
      localData.value = { ...(val || {}) }
    }
  },
)

const data = computed(() => localData.value)

function setFieldVal(key: string, val: unknown) {
  const next = { ...localData.value, [key]: val }
  localData.value = next
  emit('update:modelValue', next)
}

function getRangeObj(key: string): { start: string; end: string } {
  const v = data.value[key]
  if (v && typeof v === 'object') {
    const obj = v as Record<string, unknown>
    return {
      start: String(obj.start || ''),
      end: String(obj.end || ''),
    }
  }
  return { start: '', end: '' }
}

function setRangePart(key: string, part: 'start' | 'end', val: string) {
  const cur = getRangeObj(key)
  setFieldVal(key, { ...cur, [part]: val })
}

function setDateTimePart(key: string, part: 'start' | 'end', sub: 'date' | 'time', val: string) {
  const cur = getRangeObj(key)
  const split = splitDateTimeValue(cur[part])
  const nextDate = sub === 'date' ? val : split.date
  const nextTime = sub === 'time' ? val : split.time
  setFieldVal(key, { ...cur, [part]: combineDateTimeValue(nextDate, nextTime) })
}

function getCheckboxGroup(key: string): string[] {
  const v = data.value[key]
  if (Array.isArray(v)) return v.map((x) => String(x))
  if (v && typeof v === 'object') {
    return Object.entries(v as Record<string, unknown>)
      .filter(([, checked]) => Boolean(checked))
      .map(([k]) => k)
  }
  return []
}

function toggleCheckboxOption(key: string, opt: string, checked: boolean) {
  const cur = new Set(getCheckboxGroup(key))
  if (checked) cur.add(opt)
  else cur.delete(opt)
  setFieldVal(key, Array.from(cur))
}

function getSelectedUserTarget(key: string): SelectedTarget | null {
  const uname = data.value[key]
  if (!uname || typeof uname !== 'string') return null
  const disp = directory.formatUserDisplay(uname)
  return {
    type: 'USER',
    name: uname,
    label: disp !== uname ? `${disp} (${uname})` : uname,
  }
}

function onSelectUserPicker(key: string, target: SelectedTarget | null) {
  const nextName = target?.name || ''
  if (String(data.value[key] || '') === nextName) return
  setFieldVal(key, nextName)
}

function getTargetChips(key: string): TargetPickerChip[] {
  const v = data.value[key]
  return Array.isArray(v) ? (v as TargetPickerChip[]) : []
}

function addTargetChip(key: string, target: SelectedTarget) {
  const cur = getTargetChips(key)
  if (cur.length >= TARGET_PICKER_MAX) return
  if (cur.some((c) => c.type === target.type && c.name === target.name)) {
    targetPickerTemp[key] = null
    return
  }
  setFieldVal(key, [...cur, { type: target.type, name: target.name }])
  targetPickerTemp[key] = null
}

function removeTargetChip(key: string, idx: number) {
  const next = getTargetChips(key).slice()
  next.splice(idx, 1)
  setFieldVal(key, next)
}

function formatChipDisplay(c: TargetPickerChip): string {
  return c.type === 'GROUP'
    ? directory.formatGroupDisplay(c.name)
    : directory.formatUserDisplay(c.name)
}

function getGridRows(key: string): Array<Record<string, unknown>> {
  const v = data.value[key]
  return Array.isArray(v) ? (v as Array<Record<string, unknown>>) : []
}

function formatReadonlyValue(f: WorkflowFormField): string {
  const v = data.value[f.key]
  if (f.type === 'CHECKBOX') {
    return v ? t('yes') : t('no')
  }
  if (f.type === 'CHECKBOX_GROUP') {
    const arr = getCheckboxGroup(f.key)
    return arr.length > 0 ? arr.join(', ') : '-'
  }
  if (f.type === 'DATE') {
    return formatDateToIso(v) || '-'
  }
  if (f.type === 'DATE_RANGE' || f.type === 'DATETIME_RANGE') {
    const obj = getRangeObj(f.key)
    const s = obj.start.replace('T', ' ')
    const e = obj.end.replace('T', ' ')
    if (!s && !e) return '-'
    return `${s || '-'} ~ ${e || '-'}`
  }
  if (f.type === 'NUMBER') {
    if (v === null || v === undefined || v === '') return '-'
    return f.unit ? `${v} ${f.unit}` : String(v)
  }
  if (f.type === 'USER_PICKER') {
    if (!v) return '-'
    return directory.formatUserDisplay(String(v))
  }
  if (f.type === 'TARGET_PICKER') {
    const chips = getTargetChips(f.key)
    return chips.length > 0 ? chips.map(formatChipDisplay).join(', ') : '-'
  }
  const s = v === null || v === undefined ? '' : String(v)
  return s || '-'
}

onMounted(() => {
  void directory.ensureLoaded()
})
</script>

<template>
  <div v-if="fields && fields.length > 0" class="wf-form-renderer-box" :class="{ compact }" data-testid="wf-form-renderer">
    <!-- Readonly Display Mode -->
    <template v-if="readonly">
      <div class="wf-ro-list">
        <div v-for="f in fields" :key="f.key" class="wf-ro-row" :class="{ 'wf-ro-grid': f.type === 'GRID' }">
          <div class="wf-ro-label">{{ f.label }}</div>
          <div class="wf-ro-value">
            <GridEditor
              v-if="f.type === 'GRID'"
              :field="f"
              :model-value="getGridRows(f.key)"
              :readonly="true"
              :compact="compact"
            />
            <div v-else-if="f.type === 'TARGET_PICKER'" class="wf-chip-list">
              <template v-if="getTargetChips(f.key).length > 0">
                <Chip
                  v-for="(c, idx) in getTargetChips(f.key)"
                  :key="`${c.type}:${c.name}:${idx}`"
                  :label="formatChipDisplay(c)"
                  :icon="c.type === 'GROUP' ? 'pi pi-users' : 'pi pi-user'"
                />
              </template>
              <span v-else>-</span>
            </div>
            <div v-else-if="f.type === 'LABEL'" class="wf-label-block" :class="`tone-${f.tone || 'default'}`" data-testid="wf-label-block">
              <template v-for="(seg, sIdx) in parseLabelSegments(f.content)" :key="sIdx">
                <a
                  v-if="seg.type === 'link'"
                  :href="seg.href"
                  target="_blank"
                  rel="noopener noreferrer"
                  class="wf-label-link"
                >
                  {{ seg.text }}
                </a>
                <template v-else>{{ seg.text }}</template>
              </template>
              <span v-if="!f.content">-</span>
            </div>
            <span v-else class="wf-ro-text">{{ formatReadonlyValue(f) }}</span>
          </div>
        </div>
      </div>
    </template>

    <!-- Interactive Input Mode -->
    <template v-else>
      <div class="wf-input-list">
        <div v-for="f in fields" :key="f.key" class="wf-input-item">
          <label v-if="f.type !== 'CHECKBOX'" class="wf-input-label">
            <span>{{ f.label }}</span>
            <span v-if="f.unit && f.type === 'NUMBER'" class="wf-unit"> ({{ f.unit }})</span>
            <span v-if="f.required" class="wf-req">*</span>
          </label>

          <!-- LABEL (Display-only text + URL block) -->
          <div
            v-if="f.type === 'LABEL'"
            class="wf-label-block"
            :class="`tone-${f.tone || 'default'}`"
            data-testid="wf-label-block"
          >
            <template v-for="(seg, sIdx) in parseLabelSegments(f.content)" :key="sIdx">
              <a
                v-if="seg.type === 'link'"
                :href="seg.href"
                target="_blank"
                rel="noopener noreferrer"
                class="wf-label-link"
              >
                {{ seg.text }}
              </a>
              <template v-else>{{ seg.text }}</template>
            </template>
          </div>

          <!-- TEXT -->
          <InputText
            v-else-if="f.type === 'TEXT'"
            :model-value="String(data[f.key] ?? '')"
            :placeholder="f.placeholder || ''"
            size="small"
            style="width: 100%;"
            @update:model-value="(v) => setFieldVal(f.key, v)"
          />

          <!-- TEXTAREA -->
          <Textarea
            v-else-if="f.type === 'TEXTAREA'"
            :model-value="String(data[f.key] ?? '')"
            :placeholder="f.placeholder || ''"
            rows="3"
            auto-resize
            style="width: 100%;"
            @update:model-value="(v) => setFieldVal(f.key, v)"
          />

          <!-- NUMBER -->
          <div v-else-if="f.type === 'NUMBER'" class="wf-number-row">
            <InputNumber
              :model-value="data[f.key] === null || data[f.key] === '' || data[f.key] === undefined ? null : Number(data[f.key])"
              :min="f.min ?? undefined"
              :max="f.max ?? undefined"
              :max-fraction-digits="4"
              size="small"
              style="flex: 1;"
              :input-style="{ width: '100%' }"
              @input="(e) => setFieldVal(f.key, e.value)"
              @update:model-value="(v) => setFieldVal(f.key, v)"
            />
            <span v-if="f.unit" class="wf-unit-addon">{{ f.unit }}</span>
          </div>

          <!-- DATE -->
          <input
            v-else-if="f.type === 'DATE'"
            type="date"
            class="wf-native-input"
            :value="formatDateToIso(data[f.key])"
            @input="(e) => setFieldVal(f.key, (e.target as HTMLInputElement).value)"
          />

          <!-- DATE_RANGE -->
          <div v-else-if="f.type === 'DATE_RANGE'" class="wf-range-row">
            <input
              type="date"
              class="wf-native-input"
              :value="getRangeObj(f.key).start"
              @input="(e) => setRangePart(f.key, 'start', (e.target as HTMLInputElement).value)"
            />
            <span class="wf-range-sep">~</span>
            <input
              type="date"
              class="wf-native-input"
              :value="getRangeObj(f.key).end"
              @input="(e) => setRangePart(f.key, 'end', (e.target as HTMLInputElement).value)"
            />
          </div>

          <!-- DATETIME_RANGE (Split date + 30-min time select) -->
          <div v-else-if="f.type === 'DATETIME_RANGE'" class="wf-dtrange-wrap">
            <div class="wf-dtrange-pair">
              <input
                type="date"
                class="wf-native-input"
                :value="splitDateTimeValue(getRangeObj(f.key).start).date"
                @input="(e) => setDateTimePart(f.key, 'start', 'date', (e.target as HTMLInputElement).value)"
              />
              <Select
                :model-value="splitDateTimeValue(getRangeObj(f.key).start).time || null"
                :options="TIME_SLOTS_30M"
                placeholder="HH:MM"
                size="small"
                style="width: 112px;"
                @update:model-value="(v) => setDateTimePart(f.key, 'start', 'time', String(v || ''))"
              />
            </div>
            <span class="wf-range-sep">~</span>
            <div class="wf-dtrange-pair">
              <input
                type="date"
                class="wf-native-input"
                :value="splitDateTimeValue(getRangeObj(f.key).end).date"
                @input="(e) => setDateTimePart(f.key, 'end', 'date', (e.target as HTMLInputElement).value)"
              />
              <Select
                :model-value="splitDateTimeValue(getRangeObj(f.key).end).time || null"
                :options="TIME_SLOTS_30M"
                placeholder="HH:MM"
                size="small"
                style="width: 112px;"
                @update:model-value="(v) => setDateTimePart(f.key, 'end', 'time', String(v || ''))"
              />
            </div>
          </div>

          <!-- SELECT -->
          <Select
            v-else-if="f.type === 'SELECT'"
            :model-value="data[f.key] ? String(data[f.key]) : null"
            :options="f.options || []"
            :placeholder="t('workflow_form.select_placeholder')"
            show-clear
            size="small"
            style="width: 100%;"
            @update:model-value="(v) => setFieldVal(f.key, v ?? '')"
          />

          <!-- CHECKBOX_GROUP -->
          <div v-else-if="f.type === 'CHECKBOX_GROUP'" class="wf-checkgroup">
            <label v-for="opt in f.options || []" :key="opt" class="wf-check-opt">
              <Checkbox
                :model-value="getCheckboxGroup(f.key).includes(opt)"
                binary
                @update:model-value="(v) => toggleCheckboxOption(f.key, opt, Boolean(v))"
              />
              <span>{{ opt }}</span>
            </label>
          </div>

          <!-- CHECKBOX -->
          <label v-else-if="f.type === 'CHECKBOX'" class="wf-check-opt">
            <Checkbox
              :model-value="Boolean(data[f.key])"
              binary
              @update:model-value="(v) => setFieldVal(f.key, Boolean(v))"
            />
            <span>{{ f.label }}</span>
            <span v-if="f.required" class="wf-req">*</span>
          </label>

          <!-- USER_PICKER -->
          <UserTargetPicker
            v-else-if="f.type === 'USER_PICKER'"
            mode="user"
            :model-value="getSelectedUserTarget(f.key)"
            :placeholder="t('workflow_form.select_user_placeholder')"
            @update:model-value="(v) => onSelectUserPicker(f.key, v)"
          />

          <!-- TARGET_PICKER -->
          <div v-else-if="f.type === 'TARGET_PICKER'" class="wf-target-picker-field">
            <div v-if="getTargetChips(f.key).length > 0" class="wf-chip-list" style="margin-bottom: 6px;">
              <Chip
                v-for="(c, idx) in getTargetChips(f.key)"
                :key="`${c.type}:${c.name}:${idx}`"
                :label="formatChipDisplay(c)"
                :icon="c.type === 'GROUP' ? 'pi pi-users' : 'pi pi-user'"
                removable
                @remove="removeTargetChip(f.key, idx)"
              />
            </div>
            <UserTargetPicker
              v-model="targetPickerTemp[f.key]"
              mode="both"
              :disabled="getTargetChips(f.key).length >= TARGET_PICKER_MAX"
              :placeholder="t('workflow_form.select_targets_placeholder')"
              @select="(target) => addTargetChip(f.key, target)"
            />
          </div>

          <!-- GRID -->
          <GridEditor
            v-else-if="f.type === 'GRID'"
            :field="f"
            :model-value="getGridRows(f.key)"
            :readonly="false"
            :compact="compact"
            @update:model-value="(rows) => setFieldVal(f.key, rows)"
          />
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.wf-ro-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wf-ro-row {
  display: grid;
  grid-template-columns: 160px minmax(0, 1fr);
  gap: 8px 12px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--fbv-border);
  font-size: 0.88rem;
}

.wf-ro-row:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}

.wf-ro-row.wf-ro-grid,
.wf-form-renderer-box.compact .wf-ro-row {
  grid-template-columns: 1fr;
  gap: 4px;
}

.wf-ro-label {
  font-weight: 600;
  color: var(--fbv-text-muted);
}

.wf-ro-text {
  white-space: pre-wrap;
  word-break: break-word;
}

.wf-input-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  text-align: left;
}

.wf-input-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.wf-input-label {
  font-size: 0.86rem;
  font-weight: 600;
  color: var(--fbv-text);
}

.wf-unit {
  font-weight: 400;
  color: var(--fbv-text-muted);
}

.wf-req {
  color: #dc2626;
  margin-left: 2px;
}

.wf-number-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.wf-unit-addon {
  font-size: 0.84rem;
  color: var(--fbv-text-muted);
  white-space: nowrap;
}

.wf-native-input {
  width: 100%;
  padding: 6px 10px;
  border-radius: 6px;
  border: 1px solid var(--fbv-border);
  background: var(--fbv-surface);
  color: var(--fbv-text);
  font-family: inherit;
  font-size: 0.88rem;
}

.wf-range-row {
  display: grid;
  grid-template-columns: 1fr auto 1fr;
  align-items: center;
  gap: 8px;
}

.wf-dtrange-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-dtrange-pair {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  min-width: 210px;
}

.wf-range-sep {
  color: var(--fbv-text-muted);
  font-weight: 600;
}

.wf-checkgroup {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 14px;
}

.wf-check-opt {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.88rem;
  cursor: pointer;
}

.wf-chip-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.wf-label-block {
  padding: 8px 12px;
  border-radius: 6px;
  font-size: 0.88rem;
  line-height: 1.55;
  white-space: pre-line;
  word-break: break-word;
  border: 1px solid var(--fbv-border);
  background: var(--fbv-surface-alt);
  color: var(--fbv-text-color);
}

.wf-label-block.tone-info {
  border-color: color-mix(in srgb, #2563eb 45%, var(--fbv-border));
  background: color-mix(in srgb, #2563eb 10%, var(--fbv-surface));
}

.wf-label-block.tone-warn {
  border-color: color-mix(in srgb, #d97706 50%, var(--fbv-border));
  background: color-mix(in srgb, #f59e0b 12%, var(--fbv-surface));
}

.wf-label-link {
  color: var(--p-primary-color);
  text-decoration: underline;
  font-weight: 500;
}

.wf-label-link:hover {
  opacity: 0.85;
}
</style>
