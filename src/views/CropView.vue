<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { App as CapacitorApp } from '@capacitor/app'
import { Capacitor } from '@capacitor/core'
import { useI18n } from '../i18n'
import { useCrop } from '../composables/useCrop'
import { useDownloads } from '../composables/useDownloads'
import { useLibrary } from '../composables/useLibrary'
import { usePlayer } from '../composables/usePlayer'
import { formatDuration } from '../utils/format'
import CropWave from '../components/CropWave.vue'
import TimeField from '../components/TimeField.vue'

const SHORTEST = 1
const TAIL = 4

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const player = usePlayer()
const { cropDialog, openCrop, saveCrop, saveCropCopy, cropRingtone, applyRingtone, resumeRingtone } = useCrop()
const { tracks, hideShortTracks, minDurationSec } = useLibrary()
const isTrack = route.name === 'cropTrack'
const target = isTrack
  ? tracks.value.find((track) => String(track.id) === route.params.id)
  : useDownloads().findJob(route.params.id)
const copyTitle = t('crop.copyName', { title: target.title })

const source = shallowRef(null)
const start = ref(0)
const end = ref(0)
const position = ref(0)
const playing = ref(false)
const busy = ref(false)
const error = ref('')
const audio = new Audio()
let frame = 0
let mounted = true
let resumeListener = null

const untouched = computed(() => start.value === 0 && end.value === source.value?.duration)

function pause() {
  audio.pause()
  playing.value = false
  cancelAnimationFrame(frame)
}

function follow() {
  position.value = Math.min(audio.currentTime, end.value)
  if (audio.currentTime >= end.value || audio.ended) pause()
  else frame = requestAnimationFrame(follow)
}

async function playFrom(seconds) {
  pause()
  if (player.isPlaying.value) await player.pause()
  if (!mounted) return
  audio.currentTime = seconds
  position.value = seconds
  try {
    await audio.play()
    if (!mounted) return
    playing.value = true
    follow()
  } catch {
    error.value = t('crop.playFailed')
  }
}

function toggle() {
  if (playing.value) return pause()
  const inside = position.value >= start.value && position.value < end.value - 0.05
  return playFrom(inside ? position.value : start.value)
}

function move(edge, seconds) {
  pause()
  const shortest = Math.min(SHORTEST, source.value.duration)
  if (edge === 'start') {
    start.value = Math.max(0, Math.min(seconds, end.value - shortest))
    position.value = start.value
  } else {
    end.value = Math.min(source.value.duration, Math.max(seconds, start.value + shortest))
    position.value = Math.max(start.value, end.value - TAIL)
  }
}

const range = () => ({ id: source.value.id, start: start.value, end: end.value })

async function run(action) {
  if (busy.value) return
  pause()
  busy.value = true
  error.value = ''
  try {
    await action()
  } catch {
    cropDialog.value = null
    error.value = t('crop.failed')
  } finally {
    busy.value = false
  }
}

function onSaveCopy() {
  return run(async () => {
    await saveCropCopy(copyTitle, range())
    if (!mounted) return
    const hidden = hideShortTracks.value && end.value - start.value < minDurationSec.value
    cropDialog.value = hidden ? 'copiedShort' : 'copied'
  })
}

function onDone() {
  const leaving = cropDialog.value !== 'ringtone'
  cropDialog.value = null
  if (leaving) router.back()
}

function onSave() {
  return run(async () => {
    await saveCrop(target, range())
    cropDialog.value = null
    if (mounted) router.back()
  })
}

const onRingtone = () => run(() => cropRingtone(target, range()))
const onSettings = () => run(applyRingtone)

function onHidden() {
  if (document.hidden) pause()
}

onMounted(async () => {
  document.addEventListener('visibilitychange', onHidden)
  resumeListener = CapacitorApp.addListener('resume', () => void resumeRingtone().catch(() => {}))
  try {
    const opened = await openCrop(target)
    if (!mounted) return
    audio.src = Capacitor.convertFileSrc(opened.path)
    end.value = opened.duration
    source.value = opened
  } catch {
    error.value = t('crop.openFailed')
  }
})

onBeforeUnmount(() => {
  mounted = false
  pause()
  audio.removeAttribute('src')
  audio.load()
  cropDialog.value = null
  document.removeEventListener('visibilitychange', onHidden)
  void resumeListener?.then((listener) => listener.remove())
})
</script>

<template>
  <section class="page">
    <header class="bar">
      <button type="button" class="icon-button" :aria-label="t('trackMenu.back')" @click="router.back()">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" aria-hidden="true">
          <path d="m16 5-7 7 7 7" />
        </svg>
      </button>
      <span class="bar-title">{{ t('crop.title') }}</span>
    </header>

    <div>
      <h1 class="title">{{ target.title }}</h1>
      <p v-if="source" class="kept">
        {{ t('crop.kept', { kept: formatDuration(end - start), total: formatDuration(source.duration) }) }}
      </p>
      <p v-else-if="!error" class="kept">{{ t('crop.opening') }}</p>
    </div>

    <p v-if="error" class="error" role="alert">{{ error }}</p>

    <template v-if="source">
      <CropWave
        :peaks="source.peaks"
        :duration="source.duration"
        :start="start"
        :end="end"
        :position="position"
        :height="64"
        :label="t('crop.whole')"
        @move="move"
      />

      <div v-for="edge in ['start', 'end']" :key="edge" class="edge">
        <div class="edge-head">
          <span>{{ t(`crop.${edge}`) }}</span>
          <TimeField
            :model-value="edge === 'start' ? start : end"
            :label="t(`crop.${edge}`)"
            @update:model-value="move(edge, $event)"
          />
        </div>
        <CropWave
          :peaks="source.peaks"
          :duration="source.duration"
          :start="start"
          :end="end"
          :position="position"
          :lens="edge"
          :height="96"
          :label="t(`crop.${edge}`)"
          @move="move"
        />
      </div>

      <div class="transport">
        <button type="button" class="text-button" @click="playFrom(start)">{{ t('crop.hearStart') }}</button>
        <button
          type="button"
          class="play"
          :aria-label="t(playing ? 'player.pause' : 'player.play')"
          @click="toggle"
        >
          <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
            <path :d="playing ? 'M7 5h4v14H7zM13 5h4v14h-4z' : 'M8 5v14l11-7z'" />
          </svg>
        </button>
        <button type="button" class="text-button" @click="playFrom(Math.max(start, end - TAIL))">
          {{ t('crop.hearEnd') }}
        </button>
      </div>

      <div class="actions">
        <button type="button" class="button" :disabled="busy" @click="onRingtone">
          {{ t('crop.ringtone') }}
        </button>
        <button type="button" class="button primary" :disabled="busy || untouched" @click="isTrack ? onSaveCopy() : (cropDialog = 'save')">
          {{ t('crop.save') }}
        </button>
      </div>
    </template>

    <Teleport to="body">
      <div v-if="cropDialog && source" class="backdrop" @click.self="busy || (cropDialog = null)">
        <div class="sheet" role="dialog" aria-modal="true" :aria-label="t(`crop.${cropDialog}.title`)">
          <p class="sheet-title">{{ t(`crop.${cropDialog}.title`) }}</p>
          <p class="sheet-body">
            {{
              t(`crop.${cropDialog}.body`, {
                title: target.title,
                copy: copyTitle,
                limit: minDurationSec,
                kept: formatDuration(end - start),
                total: formatDuration(source.duration),
              })
            }}
          </p>
          <div class="actions">
            <button
              v-if="cropDialog !== 'save' && cropDialog !== 'permission'"
              type="button"
              class="button wide"
              @click="onDone"
            >
              {{ t('crop.ok') }}
            </button>
            <template v-else>
              <button type="button" class="button" :disabled="busy" @click="cropDialog = null">
                {{ t(cropDialog === 'save' ? 'trackMenu.cancel' : 'crop.notNow') }}
              </button>
              <button
                type="button"
                class="button primary"
                :disabled="busy"
                @click="cropDialog === 'save' ? onSave() : onSettings()"
              >
                {{ t(cropDialog === 'save' ? 'crop.save' : 'crop.settings') }}
              </button>
            </template>
          </div>
        </div>
      </div>
    </Teleport>
  </section>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  min-height: 100%;
  padding: calc(var(--safe-top) + 0.6rem) 1rem 1rem;
}

.bar {
  display: flex;
  align-items: center;
  gap: 0.3rem;
  margin: 0 -0.4rem;
}

.bar-title {
  font-size: 0.95rem;
  font-weight: 500;
}

.icon-button {
  display: grid;
  place-items: center;
  width: 2.6rem;
  height: 2.6rem;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
}

.icon-button svg {
  width: 1.35rem;
  height: 1.35rem;
}

.title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 1.2rem;
  line-height: 1.3;
  overflow-wrap: anywhere;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  overflow: hidden;
}

.kept {
  margin: 0.3rem 0 0;
  font-size: 0.85rem;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.error {
  margin: 0;
  padding: 0.65rem 0.8rem;
  border-radius: 0.6rem;
  background: var(--danger-soft);
  color: var(--danger);
  font-size: 0.85rem;
  line-height: 1.4;
}

.edge {
  display: grid;
  gap: 0.45rem;
}

.edge-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 0.85rem;
  color: var(--text-muted);
}

.edge-head :deep(.time) {
  color: var(--text);
}

.transport {
  display: grid;
  grid-template-columns: 1fr auto 1fr;
  align-items: center;
  gap: 0.6rem;
}

.text-button {
  min-height: 2.8rem;
  padding: 0 0.4rem;
  border: 0;
  background: transparent;
  color: var(--text-muted);
  font-size: 0.85rem;
}

.play {
  display: grid;
  place-items: center;
  width: 3.2rem;
  height: 3.2rem;
  border: 0;
  border-radius: 50%;
  background: var(--accent);
  color: var(--on-accent);
}

.play svg {
  width: 1.4rem;
  height: 1.4rem;
}

.actions {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0.6rem;
  margin-top: auto;
}

.button {
  min-height: 3rem;
  padding: 0 0.8rem;
  border: 1px solid var(--border);
  border-radius: 0.65rem;
  background: var(--surface-2);
  color: var(--text);
  font-size: 0.9rem;
  font-weight: 500;
}

.button.primary {
  border: 0;
  background: linear-gradient(140deg, var(--accent-strong), var(--accent-deep));
  color: var(--on-accent);
}

.button.wide {
  grid-column: 1 / -1;
}

.button:disabled {
  opacity: 0.45;
}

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
  padding: 1.2rem 1rem calc(var(--safe-bottom) + 1.2rem);
  border-top: 1px solid var(--border);
  border-radius: 0.9rem 0.9rem 0 0;
  background: var(--surface-1);
}

.sheet-title {
  margin: 0;
  font-weight: 500;
}

.sheet-body {
  margin: 0.4rem 0 1.1rem;
  font-size: 0.88rem;
  line-height: 1.55;
  color: var(--text-muted);
  overflow-wrap: anywhere;
}
</style>
