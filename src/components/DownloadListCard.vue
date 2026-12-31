<script setup>
import { computed, ref } from 'vue'
import { useI18n } from '../i18n'
import { downloadErrorText } from '../utils/format'

const props = defineProps({
  list: { type: Object, required: true },
  progress: { type: Number, required: true },
})
defineEmits(['cancel', 'remove', 'retry', 'open', 'crop'])

const { t } = useI18n()

const expanded = ref(false)

const isRunning = (item) => item.status === 'downloading' || item.status === 'converting'
const isActive = computed(() => props.list.items.some((item) => item.status === 'queued' || isRunning(item)))
const done = computed(() => props.list.items.filter((item) => item.status === 'done').length)
const total = computed(() => props.list.items.length)

const rows = computed(() => {
  if (expanded.value) return props.list.items
  return props.list.items.filter((item) => (isActive.value ? isRunning(item) : item.status === 'failed'))
})

function stateLabel(item) {
  const percent = Math.round(item.progress)
  switch (item.status) {
    case 'queued':
      return t('downloader.job.status.queued')
    case 'downloading':
      return t('downloader.job.status.downloading', { percent })
    case 'converting':
      return t('downloader.list.converting', { percent })
    case 'done':
      return t('downloader.list.trackDone')
    case 'failed':
      return t('downloader.job.status.failed')
    case 'cancelled':
      return t('downloader.job.status.cancelled')
    default:
      return ''
  }
}
</script>

<template>
  <article class="list-card">
    <div class="head">
      <img v-if="list.thumbnail" :src="list.thumbnail" alt="" class="thumb" />
      <span v-else class="thumb" />
      <div class="info">
        <p class="title">{{ list.title }}</p>
        <p class="status-line" :class="{ success: !isActive && done === total }">
          {{ t(isActive ? 'downloader.list.progress' : 'downloader.list.finished', { done, total }) }}
        </p>
      </div>
      <button v-if="isActive" type="button" class="action-btn" @click="$emit('cancel')">
        {{ t('downloader.job.stop') }}
      </button>
      <button
        v-else
        type="button"
        class="action-btn"
        :aria-label="t('downloader.job.removeAria')"
        @click="$emit('remove')"
      >
        {{ t('downloader.job.clear') }}
      </button>
    </div>

    <div v-if="isActive" class="progress-track">
      <div class="progress-fill" :style="{ '--progress-fill': `${progress}%` }" />
    </div>

    <div class="body">
      <ul v-if="rows.length" class="items">
        <li v-for="item in rows" :key="item.id" :class="['item', { failure: !expanded && !isActive }]">
          <template v-if="!expanded && !isActive">
            <div class="failure-text">
              <span class="name">{{ item.title }}</span>
              <span class="reason">{{ downloadErrorText(t, item.code, item.error) }}</span>
            </div>
            <button type="button" class="action-btn retry" @click="$emit('retry', item.id)">
              {{ t('downloader.list.retry') }}
            </button>
          </template>
          <template v-else>
            <span class="name">{{ item.title }}</span>
            <button
              v-if="item.status === 'done' && item.uri"
              type="button"
              class="action-btn crop"
              @click="$emit('crop', item.id)"
            >
              {{ t('crop.title') }}
            </button>
            <span v-else class="state" :class="item.status">{{ stateLabel(item) }}</span>
          </template>
        </li>
      </ul>

      <div class="links">
        <button type="button" class="link" :aria-expanded="expanded" @click="expanded = !expanded">
          {{ expanded ? t('downloader.list.showLess') : t('downloader.list.showAll') }}
        </button>
        <button v-if="!isActive && list.playlistId" type="button" class="link open" @click="$emit('open')">
          {{ t('downloader.list.open') }}
        </button>
      </div>
    </div>
  </article>
</template>

<style scoped>
.list-card {
  display: flex;
  flex-direction: column;
  gap: 0.6rem;
  padding: 0.75rem;
  border-radius: 0.85rem;
  background: var(--surface-1);
  border: 1px solid var(--border);
}

.head {
  display: flex;
  align-items: center;
  gap: 0.65rem;
}

.thumb {
  flex-shrink: 0;
  width: 3.4rem;
  aspect-ratio: 16 / 9;
  object-fit: cover;
  border-radius: 0.4rem;
  background: var(--surface-2);
}

.info {
  flex: 1;
  min-width: 0;
}

.title {
  margin: 0;
  font-size: 0.88rem;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.status-line {
  margin: 0.2rem 0 0;
  font-size: 0.76rem;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.status-line.success,
.state.done {
  color: var(--success);
}

.action-btn {
  flex-shrink: 0;
  min-height: 2.4rem;
  padding: 0.68rem 0.65rem;
  border: 1px solid var(--border);
  border-radius: 0.5rem;
  background: transparent;
  color: var(--text-muted);
  font-size: 0.78rem;
  line-height: 1.2;
}

.crop {
  color: var(--text);
}

.progress-track {
  height: 0.3rem;
  border-radius: 999px;
  background: var(--surface-2);
  overflow: hidden;
}

.progress-fill {
  width: 100%;
  height: 100%;
  border-radius: 999px;
  background:
    linear-gradient(
        90deg,
        transparent 0 var(--progress-fill, 0%),
        var(--surface-2) var(--progress-fill, 0%) 100%
      ),
    var(--progress-gradient);
}

.body {
  display: flex;
  flex-direction: column;
  gap: 0.55rem;
  padding-top: 0.65rem;
  border-top: 1px solid var(--border);
}

.items {
  display: flex;
  flex-direction: column;
  gap: 0.55rem;
  margin: 0;
  padding: 0;
  list-style: none;
}

.item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.8rem;
  font-size: 0.8rem;
}

.name {
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.state {
  flex-shrink: 0;
  font-size: 0.75rem;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.state.failed {
  color: var(--danger);
}

.failure {
  padding: 0.5rem 0.6rem;
  border-radius: 0.5rem;
  background: var(--danger-soft);
}

.failure-text {
  flex: 1;
  min-width: 0;
}

.failure-text .name {
  display: block;
}

.reason {
  display: block;
  font-size: 0.75rem;
  color: var(--danger);
  overflow-wrap: anywhere;
}

.retry {
  color: var(--text);
}

.links {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: -0.55rem 0;
}

.link {
  min-height: 2.4rem;
  padding: 0.7rem 0;
  border: 0;
  background: transparent;
  color: var(--accent);
  font-size: 0.8rem;
  font-weight: 500;
}

.open {
  margin-left: auto;
}
</style>
