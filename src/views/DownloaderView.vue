<script setup>
import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from '../i18n'
import { useDownloads } from '../composables/useDownloads'
import { Ytdlp } from '../plugins/ytdlp'
import {
  downloadErrorText,
  formatDuration,
  hasTrack,
  looksLikeUrl,
  looksLikeYoutube,
  playlistIdOf,
} from '../utils/format'
import JobCard from '../components/JobCard.vue'
import DownloadListCard from '../components/DownloadListCard.vue'
import DownloadListSheet from '../components/DownloadListSheet.vue'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const {
  jobs,
  engineVersion,
  isPreparing,
  isUpdating,
  isCheckingUpdate,
  updateAvailable,
  latestVersion,
  updateCheckFailed,
  engineError,
  storageLocation,
  activeCount,
  initialize,
  lookup,
  start,
  cancel,
  remove,
  updateEngine,
  play,
  listSheetOpen,
  lookupList,
  startList,
  cancelList,
  retry,
  listProgress,
  waitForLibrary,
} = useDownloads()

const url = ref('')
const info = ref(null)
const bitrate = ref('192')
const isLookingUp = ref(false)
const lookupError = ref('')
const notice = ref('')
const list = shallowRef(null)
const selected = ref(new Set())
const isReadingList = ref(false)
let lookupRun = 0

const isListOnly = computed(() => {
  const value = url.value.trim()
  return Boolean(playlistIdOf(value)) && !hasTrack(value)
})

const BITRATES = ['128', '192', '256', '320']

/*
 * Hidden only when the engine is provably current. If the check itself could not run
 * (offline, GitHub rate limit) the button stays, because hiding it would remove a
 * working action on nothing more than a failed network call.
 */
const showUpdateButton = computed(() => updateAvailable.value || updateCheckFailed.value)

function resetLookup() {
  lookupRun += 1
  info.value = null
  list.value = null
  selected.value = new Set()
  isLookingUp.value = false
  isReadingList.value = false
  listSheetOpen.value = false
}

watch(url, resetLookup, { flush: 'sync' })

function lookupErrorText(err) {
  return downloadErrorText(t, err?.code, err?.message || t('downloader.lookup.error'))
}

function showList(result) {
  list.value = result
  selected.value = new Set(result.tracks.flatMap((track, index) => (track.duration > 0 ? [index] : [])))
}

async function lookupTrack(value, run) {
  isLookingUp.value = true
  try {
    const result = await lookup(value)
    if (run !== lookupRun) return
    info.value = result
  } catch (err) {
    if (run !== lookupRun) return
    lookupError.value = lookupErrorText(err)
  }
  isLookingUp.value = false
}

async function lookupListOnly(listUrl, run) {
  isLookingUp.value = true
  try {
    const result = await lookupList(listUrl)
    if (run !== lookupRun) return
    if (result.tracks.length) {
      showList(result)
      listSheetOpen.value = true
    } else {
      lookupError.value = downloadErrorText(t, 'listUnavailable')
    }
  } catch (err) {
    if (run !== lookupRun) return
    lookupError.value = lookupErrorText(err)
  }
  isLookingUp.value = false
}

async function readList(listUrl, run) {
  isReadingList.value = true
  try {
    const result = await lookupList(listUrl)
    if (run !== lookupRun) return
    if (result.tracks.length) showList(result)
  } catch {
    if (run !== lookupRun) return
  }
  isReadingList.value = false
}

async function handleLookup() {
  const value = url.value.trim()
  resetLookup()
  const run = lookupRun
  lookupError.value = ''

  if (!looksLikeUrl(value)) {
    lookupError.value = t('downloader.lookup.invalidUrl')
    return
  }

  const listId = playlistIdOf(value)
  const listUrl = `https://www.youtube.com/playlist?list=${listId}`
  if (listId && !hasTrack(value)) {
    await lookupListOnly(listUrl, run)
    return
  }

  await lookupTrack(value, run)
  if (listId && run === lookupRun) void readList(listUrl, run)
}

function handleListDownload() {
  if (isPreparing.value) return
  const source = list.value
  const tracks = source.tracks.filter((track, index) => track.duration > 0 && selected.value.has(index))
  url.value = ''
  lookupError.value = ''
  void startList(source, tracks, bitrate.value)
}

async function handleOpenList(job) {
  await waitForLibrary()
  await router.push({ name: 'playlist', params: { id: job.playlistId } })
}

async function handleDownload() {
  const value = url.value.trim()
  if (!looksLikeUrl(value)) {
    lookupError.value = t('downloader.lookup.invalidUrl')
    return
  }
  // Queue it and clear the box so the next link can be pasted right away.
  const captured = info.value
  url.value = ''
  info.value = null
  lookupError.value = ''
  await start(value, captured, bitrate.value)
}

async function handlePaste() {
  try {
    // The Capacitor WebView never grants the async Clipboard API's read permission, so
    // this reads through the native plugin instead of the browser's clipboard API.
    const { text } = await Ytdlp.readClipboard()
    const trimmed = text.trim()
    if (trimmed) {
      url.value = trimmed
      await handleLookup()
    } else {
      lookupError.value = t('downloader.url.clipboardEmpty')
    }
  } catch {
    lookupError.value = t('downloader.url.clipboardUnavailable')
  }
}

function handleCrop(id) {
  void router.push({ name: 'crop', params: { id } })
}

async function handlePlay(job) {
  notice.value = ''
  try {
    await play(job)
  } catch (err) {
    // Most likely no audio player installed, or the file was deleted or moved out
    // from under us since the download finished.
    notice.value = err instanceof Error ? err.message : t('downloader.play.error')
  }
}

async function handleUpdateEngine() {
  notice.value = t('downloader.update.checking')
  try {
    const status = await updateEngine()
    notice.value =
      status === 'ALREADY_UP_TO_DATE'
        ? t('downloader.update.upToDate')
        : t('downloader.update.updated', { status })
  } catch (err) {
    notice.value = err instanceof Error ? err.message : t('downloader.update.failed')
  }
}

/** App.vue consumes native shares; this view receives the URL after it has navigated here. */
async function applySharedUrl(shared) {
  if (typeof shared !== 'string' || !shared.trim()) return
  url.value = shared
  await router.replace({ name: 'downloader', query: {} })
  await handleLookup()
}

onUnmounted(resetLookup)

onMounted(async () => {
  // Unpacks yt-dlp/ffmpeg and, once a day, updates yt-dlp over the network. This tab
  // is hidden behind an easter egg, so this call must live HERE — a user who never
  // opens it must generate zero network traffic.
  await initialize()
  await applySharedUrl(route.query.sharedUrl)
})

watch(() => route.query.sharedUrl, (shared) => {
  // A second share while the downloader is already open reuses this component.
  void applySharedUrl(shared)
})
</script>

<template>
  <section class="page downloader-page">
    <header class="head">
      <div class="titles">
        <h1 class="page-title">{{ t('downloader.title') }}</h1>
        <p class="engine-line">
          <template v-if="isUpdating">{{ t('downloader.engine.updating') }}</template>
          <template v-else-if="isPreparing">{{ t('downloader.engine.preparing') }}</template>
          <template v-else-if="isCheckingUpdate">{{ t('downloader.engine.checking') }}</template>
          <template v-else-if="engineVersion">
            {{ t('downloader.engine.version', { version: engineVersion }) }}
            <span v-if="updateAvailable && latestVersion" class="new-version">
              &middot; {{ t('downloader.engine.available', { version: latestVersion }) }}
            </span>
          </template>
          <template v-else>{{ t('downloader.engine.notReady') }}</template>
        </p>
      </div>
      <button
        v-if="showUpdateButton"
        type="button"
        class="ghost-btn"
        :disabled="isPreparing || isUpdating"
        @click="handleUpdateEngine"
      >
        {{ isUpdating ? t('downloader.update.updating') : t('downloader.update.action') }}
      </button>
    </header>

    <p v-if="engineError" class="banner error">{{ engineError }}</p>
    <p v-else-if="notice" class="banner" @click="notice = ''">{{ notice }}</p>

    <section class="composer">
      <label class="field">
        <span class="field-label">{{ t('downloader.url.label') }}</span>
        <div class="url-row">
          <input
            v-model="url"
            type="url"
            inputmode="url"
            class="url-input"
            :placeholder="t('downloader.url.placeholder')"
            spellcheck="false"
            autocapitalize="none"
            :aria-label="t('downloader.url.label')"
            @keyup.enter="handleLookup"
          />
          <button
            type="button"
            class="ghost-btn small"
            :aria-label="t('downloader.url.paste')"
            @click="handlePaste"
          >
            {{ t('downloader.url.paste') }}
          </button>
        </div>
      </label>

      <p v-if="lookupError" class="hint error">{{ lookupError }}</p>
      <p v-else-if="url && !looksLikeYoutube(url)" class="hint">
        {{ t('downloader.url.notYoutube') }}
      </p>

      <button
        type="button"
        class="secondary-btn"
        :disabled="isLookingUp || !url.trim()"
        @click="handleLookup"
      >
        {{ isLookingUp ? t('downloader.lookup.loading') : t('downloader.lookup.action') }}
      </button>

      <div v-if="info" class="preview">
        <img v-if="info.thumbnail" :src="info.thumbnail" :alt="info.title" class="preview-thumb" />
        <div class="preview-body">
          <p class="preview-title">{{ info.title }}</p>
          <p class="preview-meta">
            <span v-if="info.uploader">{{ info.uploader }}</span>
            <span v-if="info.duration">{{ formatDuration(info.duration) }}</span>
          </p>
        </div>
      </div>

      <button v-if="list" type="button" class="more" @click="listSheetOpen = true">
        <span class="two">
          <b>{{ list.title }}</b>
          <small>
            {{ list.tracks.length === 1 ? t('downloader.list.rowOne') : t('downloader.list.row', { count: list.tracks.length }) }}
          </small>
        </span>
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="m9 5 7 7-7 7" />
        </svg>
      </button>
      <p v-else-if="isReadingList" class="hint">{{ t('downloader.list.loading') }}</p>

      <div class="field">
        <span class="field-label">{{ t('downloader.bitrate.label') }}</span>
        <div class="chips">
          <button
            v-for="rate in BITRATES"
            :key="rate"
            type="button"
            class="chip"
            :class="{ active: bitrate === rate }"
            @click="bitrate = rate"
          >
            {{ t('downloader.bitrate.kbps', { rate }) }}
          </button>
        </div>
      </div>

      <button
        v-if="!isListOnly"
        type="button"
        class="primary-btn"
        :disabled="isPreparing || !url.trim()"
        @click="handleDownload"
      >
        {{ t('downloader.convert.action') }}
      </button>
    </section>

    <section class="jobs">
      <h2 v-if="jobs.length" class="jobs-title">
        {{ t('downloader.jobs.title') }}
        <span v-if="activeCount" class="running-count">
          {{ t('downloader.jobs.running', { count: activeCount }) }}
        </span>
      </h2>
      <p v-else class="empty">
        {{ t('downloader.jobs.empty', { location: storageLocation.label }) }}
      </p>

      <template v-for="job in jobs" :key="job.id">
        <DownloadListCard
          v-if="job.kind === 'list'"
          :list="job"
          :progress="listProgress(job)"
          @cancel="cancelList(job.id)"
          @remove="remove(job.id)"
          @retry="retry(job.id, $event)"
          @open="handleOpenList(job)"
          @crop="handleCrop"
        />
        <JobCard
          v-else
          :job="job"
          @cancel="cancel(job.id)"
          @remove="remove(job.id)"
          @open="handlePlay(job)"
          @crop="handleCrop(job.id)"
        />
      </template>
    </section>

    <DownloadListSheet
      v-model:selected="selected"
      v-model:bitrate="bitrate"
      :open="listSheetOpen"
      :list="list"
      :disabled="isPreparing"
      @close="listSheetOpen = false"
      @download="handleListDownload"
    />
  </section>
</template>

<style scoped>
.page {
  padding: calc(var(--safe-top) + 1.1rem) 1rem 1rem;
  min-height: 100%;
  display: flex;
  flex-direction: column;
  gap: 1rem;
}

.head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 0.75rem;
}

.titles {
  min-width: 0;
}

.page-title {
  font-family: var(--font-display);
  font-size: 1.6rem;
  margin: 0;
}

.engine-line {
  margin: 0.15rem 0 0;
  font-size: 0.78rem;
  color: var(--text-muted);
}

.new-version {
  color: var(--accent);
  white-space: nowrap;
}

.banner {
  margin: 0;
  padding: 0.65rem 0.8rem;
  border-radius: 0.6rem;
  background: var(--surface-2);
  font-size: 0.85rem;
  color: var(--text-muted);
  overflow-wrap: anywhere;
}

.banner.error {
  background: var(--danger-soft);
  color: var(--danger);
}

.composer {
  display: flex;
  flex-direction: column;
  gap: 0.9rem;
  padding: 1rem;
  border-radius: 0.9rem;
  background: var(--surface-1);
  border: 1px solid var(--border);
}

.field {
  display: flex;
  flex-direction: column;
  gap: 0.4rem;
}

.field-label {
  font-family: var(--font-display);
  font-size: 0.72rem;
  text-transform: uppercase;
  letter-spacing: 0.06em;
  color: var(--text-muted);
}

.url-row {
  display: flex;
  gap: 0.5rem;
}

.url-input {
  flex: 1;
  min-width: 0;
  padding: 0.7rem 0.8rem;
  border-radius: 0.6rem;
  border: 1px solid var(--border);
  background: var(--surface-2);
  color: var(--text);
  font: inherit;
  font-size: 0.92rem;
}

.url-input:focus {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
}

.hint {
  margin: 0;
  font-size: 0.78rem;
  color: var(--text-muted);
  padding: 0.4rem 0.55rem;
  border-radius: 0.45rem;
  overflow-wrap: anywhere;
}

.hint.error {
  background: var(--danger-soft);
  color: var(--danger);
}

button {
  font: inherit;
  cursor: pointer;
  border-radius: 0.6rem;
  border: 1px solid transparent;
  padding: 0.7rem 0.9rem;
}

button:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.primary-btn {
  background: linear-gradient(140deg, var(--accent-strong), var(--accent-deep));
  color: var(--on-accent);
  font-weight: 500;
}

.primary-btn:not(:disabled):active {
  filter: brightness(0.92);
}

.secondary-btn {
  background: var(--surface-2);
  color: var(--text);
  border-color: var(--border);
}

.ghost-btn {
  background: transparent;
  color: var(--text-muted);
  border-color: var(--border);
  flex-shrink: 0;
}

.ghost-btn.small {
  padding: 0.7rem 0.75rem;
  font-size: 0.85rem;
}

.chips {
  display: flex;
  gap: 0.4rem;
}

.chip {
  flex: 1;
  padding: 0.5rem 0.4rem;
  background: var(--surface-2);
  border-color: var(--border);
  color: var(--text-muted);
  font-size: 0.82rem;
}

.chip.active {
  background: var(--accent-soft);
  border-color: var(--accent);
  color: var(--text);
  font-weight: 500;
}

.more {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  width: 100%;
  padding: 0.75rem 0.8rem;
  border-color: var(--border);
  border-radius: 0.75rem;
  background: transparent;
  color: var(--text);
}

.more svg {
  width: 1.1rem;
  height: 1.1rem;
  flex-shrink: 0;
  color: var(--text-muted);
}

.two {
  flex: 1;
  min-width: 0;
  display: grid;
  gap: 0.2rem;
  text-align: left;
}

.two b {
  font-size: 0.9rem;
  font-weight: 500;
  line-height: 1.3;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
}

.two small {
  font-size: 0.76rem;
  color: var(--text-muted);
}

.preview {
  display: flex;
  gap: 0.75rem;
  padding: 0.6rem;
  border-radius: 0.75rem;
  background: var(--surface-2);
}

.preview-thumb {
  width: 6rem;
  aspect-ratio: 16 / 9;
  object-fit: cover;
  border-radius: 0.5rem;
  flex-shrink: 0;
  background: var(--surface-1);
}

.preview-body {
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 0.25rem;
}

.preview-title {
  margin: 0;
  font-size: 0.9rem;
  font-weight: 500;
  line-height: 1.3;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
}

.preview-meta {
  margin: 0;
  display: flex;
  gap: 0.6rem;
  font-size: 0.75rem;
  color: var(--text-muted);
}

.jobs {
  display: flex;
  flex-direction: column;
  gap: 0.6rem;
}

.jobs-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 0.8rem;
  text-transform: uppercase;
  letter-spacing: 0.06em;
  color: var(--text-muted);
  display: flex;
  align-items: center;
  gap: 0.5rem;
}

.running-count {
  font-size: 0.7rem;
  padding: 0.15rem 0.45rem;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--text);
  letter-spacing: 0;
  text-transform: none;
}

.empty {
  margin: 0;
  font-size: 0.85rem;
  line-height: 1.5;
  color: var(--text-muted);
  text-align: center;
  padding: 1.5rem 1rem;
  border: 1px solid var(--border);
  border-radius: 0.85rem;
  overflow-wrap: anywhere;
}
</style>
