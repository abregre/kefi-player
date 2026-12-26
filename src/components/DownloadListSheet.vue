<script setup>
import { computed } from 'vue'
import { useI18n } from '../i18n'
import { formatBytes, formatDuration } from '../utils/format'

const BITRATES = ['128', '192', '256', '320']

const props = defineProps({
  open: { type: Boolean, default: false },
  list: { type: Object, default: null },
  selected: { type: Set, required: true },
  bitrate: { type: String, required: true },
  disabled: { type: Boolean, default: false },
})
const emit = defineEmits(['close', 'update:selected', 'update:bitrate', 'download'])

const { t } = useI18n()

const tracks = computed(() => props.list?.tracks ?? [])
const available = computed(() => tracks.value.flatMap((track, index) => (track.duration > 0 ? [index] : [])))
const chosen = computed(() => available.value.filter((index) => props.selected.has(index)))
const count = computed(() => chosen.value.length)
const allSelected = computed(() => count.value > 0 && count.value === available.value.length)

const summary = computed(() => {
  if (!count.value) return t('downloader.list.pickOne')
  const seconds = chosen.value.reduce((sum, index) => sum + tracks.value[index].duration, 0)
  return t('downloader.list.summary', {
    duration: longDuration(seconds),
    size: formatBytes(seconds * Number(props.bitrate) * 125),
  })
})

function longDuration(seconds) {
  const total = Math.max(1, Math.round(seconds / 60))
  const hours = Math.floor(total / 60)
  const minutes = total % 60
  const parts = []
  if (hours) parts.push(hours === 1 ? t('downloader.list.hour') : t('downloader.list.hours', { count: hours }))
  if (minutes) {
    parts.push(minutes === 1 ? t('downloader.list.minute') : t('downloader.list.minutes', { count: minutes }))
  }
  return parts.join(' ')
}

function unavailableTitle(title) {
  return /^(\[.*\]|Untitled)?$/.test(title ?? '') ? t('downloader.list.unavailable') : title
}

function toggle(index) {
  const next = new Set(props.selected)
  if (!next.delete(index)) next.add(index)
  emit('update:selected', next)
}

function toggleAll() {
  emit('update:selected', new Set(allSelected.value ? [] : available.value))
}
</script>

<template>
  <Transition name="download-list-sheet">
    <div v-if="open && list" class="backdrop" @click.self="$emit('close')">
      <div class="sheet" role="dialog" aria-modal="true" :aria-label="list.title">
        <div class="sheet-header">
          <p class="sheet-title">{{ list.title }}</p>
          <button type="button" class="icon-button" :aria-label="t('trackMenu.close')" @click="$emit('close')">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
              <path d="M6 6l12 12M18 6 6 18" />
            </svg>
          </button>
        </div>

        <div class="meta">
          <span>{{ t('downloader.list.selected', { count, total: tracks.length }) }}</span>
          <button type="button" class="toggle-all" @click="toggleAll">
            {{ allSelected ? t('downloader.list.none') : t('downloader.list.all') }}
          </button>
        </div>

        <div class="rows">
          <template v-for="(track, index) in tracks" :key="index">
            <button
              v-if="track.duration > 0"
              type="button"
              class="row"
              :class="{ selected: selected.has(index) }"
              :aria-pressed="selected.has(index)"
              @click="toggle(index)"
            >
              <img v-if="track.thumbnail" :src="track.thumbnail" alt="" loading="lazy" class="thumb" />
              <span v-else class="thumb" />
              <span class="text">
                <span class="name">{{ track.title }}</span>
                <span class="sub">{{ formatDuration(track.duration) }}</span>
              </span>
              <span class="check" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                  <path d="m5 13 4.5 4.5L19 7" />
                </svg>
              </span>
            </button>
            <div v-else class="row">
              <img v-if="track.thumbnail" :src="track.thumbnail" alt="" loading="lazy" class="thumb" />
              <span v-else class="thumb" />
              <span class="text">
                <span class="name">{{ unavailableTitle(track.title) }}</span>
                <span class="sub">{{ t('downloader.list.unavailableReason') }}</span>
              </span>
            </div>
          </template>
        </div>

        <div class="footer">
          <span class="summary">{{ summary }}</span>
          <div class="actions">
            <select
              class="bitrate"
              :value="bitrate"
              :aria-label="t('downloader.bitrate.label')"
              @change="$emit('update:bitrate', $event.target.value)"
            >
              <option v-for="rate in BITRATES" :key="rate" :value="rate">
                {{ t('downloader.bitrate.kbps', { rate }) }}
              </option>
            </select>
            <button type="button" class="download" :disabled="disabled || !count" @click="$emit('download')">
              {{ count === 1 ? t('downloader.list.downloadOne') : t('downloader.list.download', { count }) }}
            </button>
          </div>
        </div>
      </div>
    </div>
  </Transition>
</template>

<style scoped>
.backdrop {
  position: fixed;
  inset: 0;
  z-index: 50;
  display: flex;
  align-items: flex-end;
  background: rgb(8 10 10 / 55%);
}

.sheet {
  width: 100%;
  height: 84%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--surface-1);
  border-top: 1px solid var(--border);
  border-radius: 0.9rem 0.9rem 0 0;
  transition: transform 0.22s ease;
}

.download-list-sheet-enter-active,
.download-list-sheet-leave-active {
  transition: opacity 0.2s ease;
}

.download-list-sheet-enter-from,
.download-list-sheet-leave-to {
  opacity: 0;
}

.download-list-sheet-enter-from .sheet,
.download-list-sheet-leave-to .sheet {
  transform: translateY(100%);
}

@media (prefers-reduced-motion: reduce) {
  .backdrop,
  .sheet {
    transition: none;
  }
}

.sheet-header {
  display: flex;
  align-items: center;
  gap: 0.4rem;
  padding: 0.6rem 0.5rem 0 1rem;
}

.sheet-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-family: var(--font-display);
  font-size: 1.15rem;
  font-weight: 700;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.icon-button {
  flex-shrink: 0;
  width: 2.5rem;
  height: 2.5rem;
  display: grid;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
}

.icon-button svg {
  width: 1.4rem;
  height: 1.4rem;
}

.meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 1rem;
  padding: 0 1rem;
  font-size: 0.82rem;
  color: var(--text-muted);
}

.toggle-all {
  padding: 0.7rem 0.3rem;
  margin: -0.1rem 0;
  border: 0;
  background: transparent;
  color: var(--accent);
  font-size: 0.85rem;
  font-weight: 500;
}

.rows {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  display: flex;
  flex-direction: column;
  gap: 0.1rem;
  padding: 0 1rem 0.5rem;
  scrollbar-width: none;
}

.row {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 0.75rem;
  width: 100%;
  min-height: 3.1rem;
  padding: 0.45rem 0.15rem;
  border: 0;
  border-radius: 0.6rem;
  background: transparent;
  text-align: left;
  content-visibility: auto;
  contain-intrinsic-size: auto 3.1rem;
}

.row:focus-visible {
  outline-offset: -2px;
}

.thumb {
  flex-shrink: 0;
  width: 3.4rem;
  aspect-ratio: 16 / 9;
  object-fit: cover;
  border-radius: 0.4rem;
  background: var(--surface-2);
}

.text {
  flex: 1;
  min-width: 0;
}

.name,
.sub {
  display: block;
}

.name {
  font-size: 0.88rem;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.sub {
  margin-top: 0.12rem;
  font-size: 0.75rem;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.row:not(.selected) .thumb {
  opacity: 0.4;
}

.row:not(.selected) .name {
  color: var(--text-muted);
}

.check {
  flex-shrink: 0;
  display: grid;
  place-items: center;
  width: 1.5rem;
  height: 1.5rem;
  border: 1.5px solid var(--text-muted);
  border-radius: 50%;
  color: transparent;
}

.check svg {
  width: 1rem;
  height: 1rem;
}

.selected .check {
  border-color: var(--accent);
  background: var(--accent);
  color: var(--on-accent);
}

.footer {
  display: grid;
  gap: 0.55rem;
  padding: 0.7rem 1rem calc(var(--safe-bottom) + 0.8rem);
  border-top: 1px solid var(--border);
  background: var(--surface-1);
}

.summary {
  font-size: 0.78rem;
  color: var(--text-muted);
  text-align: center;
  font-variant-numeric: tabular-nums;
}

.actions {
  display: flex;
  gap: 0.5rem;
}

.bitrate {
  flex-shrink: 0;
  padding: 0.7rem 0.5rem;
  border: 1px solid var(--border);
  border-radius: 0.6rem;
  background: var(--surface-2);
  color: var(--text);
  font: inherit;
  font-size: 0.85rem;
}

.download {
  flex: 1;
  min-width: 0;
  padding: 0.7rem 0.9rem;
  border: 1px solid transparent;
  border-radius: 0.6rem;
  background: linear-gradient(140deg, var(--accent-strong), var(--accent-deep));
  color: var(--on-accent);
  font-weight: 500;
}

.download:not(:disabled):active {
  filter: brightness(0.92);
}

.download:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
</style>
