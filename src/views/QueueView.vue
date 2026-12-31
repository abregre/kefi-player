<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from '../i18n'
import { useLibrary } from '../composables/useLibrary'
import { usePlayer } from '../composables/usePlayer'
import { usePlaylists } from '../composables/usePlaylists'
import { useLazyArtwork } from '../composables/useLazyArtwork'
import { useDragReorder } from '../composables/useDragReorder'
import { useSwipeRemove } from '../composables/useSwipeRemove'
import { useTrackMenu } from '../composables/useTrackMenu'
import { useListMode } from '../composables/useListMode'
import { useLongPress } from '../composables/useLongPress'
import { useCast } from '../composables/useCast'
import { Player } from '../plugins/player'
import { formatMs } from '../utils/format'
import TrackRow from '../components/TrackRow.vue'
import TrackMenu from '../components/TrackMenu.vue'

const router = useRouter()
const { t } = useI18n()
const player = usePlayer()
const { trackByUri } = useLibrary()
const { openTrackMenu } = useTrackMenu()
const { mode, scope, startSelect, startReorder, dropSelected, exitListMode } = useListMode()
const { createPlaylist, addToPlaylist } = usePlaylists()

const queue = ref([])
const currentIndex = ref(0)
const trackList = ref(null)

/**
 * Which overlay the header's actions button has open: `null` (none), `'menu'` (the three
 * queue-wide actions), `'confirmClear'` (the gate in front of the destructive one) or
 * `'savePlaylist'` (the name field). One ref rather than three booleans, because they are
 * mutually exclusive steps of a single sheet — the same shape `TrackMenu` uses for its own
 * confirm/details steps.
 */
const sheet = ref(null)
const playlistName = ref('')
const busy = ref(false)

const displayTracks = computed(() =>
  queue.value.map((entry, index) => {
    const track = trackByUri.value.get(entry.uri)
    // Native queue entries deliberately stay compact. Reuse the richer library record when it
    // exists, otherwise retain enough shape for TrackRow to render a real queue item.
    return {
      ...(track ?? { id: `queue-${index}-${entry.uri}`, durationMs: 0 }),
      uri: entry.uri,
      title: entry.title || track?.title || t('nowPlaying.unknownTitle'),
      artist: entry.artist ?? track?.artist ?? null,
    }
  }),
)

/** Upcoming entries only — what "clear played" would leave behind, and what can be edited. */
const upcomingCount = computed(() => Math.max(0, displayTracks.value.length - currentIndex.value - 1))

const playedCount = computed(() => Math.min(currentIndex.value, displayTracks.value.length))

/**
 * Total duration of the current track and everything after it. Entries the library has no
 * record of contribute 0 rather than being guessed at, so this is a floor, not an estimate —
 * which is why it is only shown at all when the whole remainder is known.
 */
const remainingMs = computed(() =>
  displayTracks.value
    .slice(currentIndex.value)
    .reduce((total, track) => total + (track.durationMs || 0), 0),
)

const remainingKnown = computed(() =>
  displayTracks.value.slice(currentIndex.value).every((track) => track.durationMs > 0),
)

async function refreshQueue() {
  const result = await player.getQueue()
  const edited =
    result.items.length !== queue.value.length ||
    result.items.some((item, index) => item.uri !== queue.value[index].uri)
  queue.value = result.items
  currentIndex.value = result.currentIndex
  if (scope.value?.kind === 'queue') dropSelected((index) => edited || index <= result.currentIndex)
}

// Native pushes update these refs when a track advances or any timeline edit lands. Refetch the
// ordered rows rather than attempting to duplicate Media3's index semantics locally.
watch([player.currentIndex, player.queueLength], refreshQueue, { immediate: true })
useLazyArtwork(trackList, () => displayTracks.value)

/**
 * Opening the queue on a long list used to land on row 0 — i.e. on whatever was played
 * longest ago — so the track actually playing had to be hunted for. Scroll to it instead,
 * placing it near the top so the *upcoming* tracks (the reason to open this screen) fill the
 * screen below it.
 *
 * Deliberately once per visit, not on every track change: re-scrolling as tracks advance
 * would yank the list out from under someone who has scrolled away to reorder something.
 */
const didInitialScroll = ref(false)
watch(
  () => displayTracks.value.length,
  async (length) => {
    if (didInitialScroll.value || length === 0) return
    didInitialScroll.value = true
    await nextTick()
    const row = trackList.value?.children?.[currentIndex.value]
    row?.scrollIntoView({ block: 'start', behavior: 'auto' })
  },
  { immediate: true },
)

async function onDrop(from, to) {
  await player.moveQueueItem(from, to)
  await refreshQueue()
}

const { dragIndex, dragOffset, shiftFor, pickUp } = useDragReorder(trackList, {
  rowCount: () => displayTracks.value.length,
  onDrop,
  handle: '.reordering .row-menu',
  canHold: () => upcomingCount.value > 1,
  minIndex: () => currentIndex.value + 1,
})

async function onSwipeRemove(index) {
  if (await player.removeQueueItems([index])) await refreshQueue()
}

const { swipeIndex, swipeOffset, swipeProgress } = useSwipeRemove(trackList, {
  onRemove: onSwipeRemove,
  isBlocked: () => mode.value !== null || dragIndex.value !== null,
  ignore: '.row-menu',
})

useLongPress(trackList, {
  selector: '.row-wrap',
  ignore: '.row-menu',
  isBlocked: () => mode.value !== null,
  pickUp,
  onLongPress: (row) => {
    if (!row.dataset.rowIndex) return
    const index = Number(row.dataset.rowIndex)
    startSelect({
      scope: { kind: 'queue', canReorder: upcomingCount.value > 1 },
      key: index,
      track: displayTracks.value[index],
      all: () => displayTracks.value.map((track, i) => [i, track]).slice(currentIndex.value + 1),
    })
  },
})

function countLabel(count) {
  return count === 1 ? t('library.count.song') : t('library.count.songs', { count })
}

function jumpTo(index) {
  if (index !== currentIndex.value) player.jumpToQueueIndex(index)
}

function openOptions(track, index) {
  // Only upcoming tracks can be edited. The current row and playback history retain their
  // ordinary menu, but never receive a queue-removal context.
  if (index > currentIndex.value) openTrackMenu(track, { queueIndex: index })
  else openTrackMenu(track)
}

const SLEEP_MINUTES = [15, 30, 45, 60]
const cast = useCast()
const sleep = ref({ minutes: null, remainingMs: 0, endOfTrack: false })
const sleepOn = computed(() => sleep.value.minutes !== null || sleep.value.endOfTrack)
const sleepLeftMs = ref(0)
let sleepEndsAt = 0
let sleepTick = null

function applySleep(state) {
  sleep.value = state
  sleepEndsAt = Date.now() + state.remainingMs
  sleepLeftMs.value = state.remainingMs
}

async function tickSleep() {
  if (sleep.value.minutes === null) return
  sleepLeftMs.value = Math.max(0, sleepEndsAt - Date.now())
  if (sleepLeftMs.value === 0) applySleep(await Player.getSleepTimer())
}

watch(sheet, (open) => {
  clearInterval(sleepTick)
  if (open === 'menu' || open === 'sleep') sleepTick = setInterval(tickSleep, 1000)
})
onBeforeUnmount(() => clearInterval(sleepTick))

const sleepMeta = computed(() => {
  if (sleep.value.endOfTrack) return t('queue.sleep.atTrackEnd')
  if (sleep.value.minutes === null) return ''
  return formatMs(sleepLeftMs.value)
})

async function openMenu() {
  sheet.value = 'menu'
  applySleep(await Player.getSleepTimer())
}

async function setSleep(options) {
  applySleep(await Player.setSleepTimer(options))
  closeSheet()
}

function closeSheet() {
  sheet.value = null
  playlistName.value = ''
}

async function onClearPlayed() {
  if (busy.value) return
  busy.value = true
  try {
    const removed = await player.clearPlayedQueueItems()
    if (removed !== false) await refreshQueue()
  } finally {
    busy.value = false
    closeSheet()
  }
}

async function onClearAll() {
  if (busy.value) return
  busy.value = true
  try {
    if (await player.clearQueue()) await refreshQueue()
  } finally {
    busy.value = false
    closeSheet()
  }
}

function openSavePlaylist() {
  // Pre-filled with today's date so the common case is one tap on Save, while still leaving
  // a real, editable name rather than an auto-generated one the user never sees.
  playlistName.value = t('queue.savedPlaylistName', {
    date: new Date().toLocaleDateString(undefined, { day: '2-digit', month: '2-digit' }),
  })
  sheet.value = 'savePlaylist'
}

/**
 * Only queue entries the library actually knows can be saved: a playlist is stored as
 * `folder/displayName` paths (`usePlaylists.pathOf`), which a bare queue entry — uri, title,
 * artist — simply does not carry. In practice every entry comes from the library, so this
 * filter is a guard rather than a routine loss; the count in the button tells the user what
 * is really being saved either way.
 */
const savableTracks = computed(() =>
  queue.value.map((entry) => trackByUri.value.get(entry.uri)).filter(Boolean),
)

async function onSavePlaylist() {
  const name = playlistName.value.trim()
  if (!name || busy.value || savableTracks.value.length === 0) return
  busy.value = true
  try {
    const id = await createPlaylist(name)
    if (id !== null) await addToPlaylist(id, savableTracks.value)
  } finally {
    busy.value = false
    closeSheet()
  }
}
</script>

<template>
  <section class="page">
    <header class="bar pinned">
      <button type="button" class="icon-button" :aria-label="t('trackMenu.back')" @click="router.back()">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" aria-hidden="true">
          <path d="m16 5-7 7 7 7" />
        </svg>
      </button>
      <div class="bar-heading">
        <h1 class="bar-title">{{ t('queue.title') }}</h1>
        <p v-if="displayTracks.length > 0" class="bar-meta">
          {{ t('queue.upcomingCount', { count: upcomingCount }) }}
          <template v-if="remainingKnown && remainingMs > 0">
            · {{ t('queue.remaining', { duration: formatMs(remainingMs) }) }}
          </template>
        </p>
      </div>
      <button v-if="mode !== null" type="button" class="link" @click="exitListMode">
        {{ mode === 'reorder' ? t('reorder.done') : t('selection.cancel') }}
      </button>
      <button v-else-if="upcomingCount > 1" type="button" class="link" @click="startReorder">
        {{ t('reorder.start') }}
      </button>
      <button
        v-if="mode === null"
        type="button"
        class="icon-button"
        :disabled="displayTracks.length === 0"
        :aria-label="t('queue.actions')"
        @click="openMenu"
      >
        <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
          <circle cx="12" cy="5" r="1.7" />
          <circle cx="12" cy="12" r="1.7" />
          <circle cx="12" cy="19" r="1.7" />
        </svg>
      </button>
    </header>

    <div v-if="displayTracks.length === 0" class="state">
      <p class="state-title">{{ t('queue.empty.title') }}</p>
      <p class="hint">{{ t('queue.empty.body') }}</p>
    </div>

    <ul v-else ref="trackList" class="list" :class="{ carrying: dragIndex !== null }">
      <li
        v-for="(track, index) in displayTracks"
        :key="`${index}-${track.uri}`"
        class="row-wrap"
        :class="{ dragging: dragIndex === index, swiping: swipeIndex === index }"
        :data-row-index="index > currentIndex ? index : null"
        :style="
          dragIndex === index
            ? { transform: `translateY(${dragOffset}px)`, transition: 'none' }
            : swipeIndex === index
              ? {
                  transform: `translateX(${swipeOffset}px)`,
                  opacity: 1 - swipeProgress(index) * 0.55,
                  transition: 'none',
                }
              : shiftFor(index)
                ? { transform: `translateY(${shiftFor(index)}px)` }
                : null
        "
      >
        <TrackRow
          :track="track"
          :active="index === currentIndex"
          :playing="index === currentIndex && player.isPlaying.value"
          :select-key="index"
          :editable="index > currentIndex"
          @select="jumpTo(index)"
          @options="openOptions(track, index)"
        />
      </li>
    </ul>

    <Transition name="queue-sheet">
      <div v-if="sheet" class="backdrop" @click.self="closeSheet">
        <div class="sheet" role="dialog" aria-modal="true">
          <template v-if="sheet === 'menu'">
            <p class="sheet-title">{{ t('queue.actions') }}</p>
            <button v-if="cast.outputTarget.value !== 'h30'" type="button" class="option" :disabled="busy" @click="sheet = 'sleep'">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M20 14.5A8.5 8.5 0 0 1 9.5 4 8.5 8.5 0 1 0 20 14.5z" />
              </svg>
              <span class="option-label">{{ t('queue.sleep') }}</span>
              <span class="option-note" :class="{ on: sleepOn }">{{ sleepMeta }}</span>
            </button>

            <button
              type="button"
              class="option"
              :disabled="busy || savableTracks.length === 0"
              @click="openSavePlaylist"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M4 6h11M4 12h11M4 18h6M17 15v6M14 18h6" />
              </svg>
              <span class="option-label">{{ t('queue.saveAsPlaylist') }}</span>
              <span class="option-note">{{ countLabel(savableTracks.length) }}</span>
            </button>

            <button
              type="button"
              class="option"
              :disabled="busy || playedCount === 0"
              @click="onClearPlayed"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M5 7h14M9 7V5h6v2M7 7l1 13h8l1-13" />
              </svg>
              <span class="option-label">{{ t('queue.clearPlayed') }}</span>
              <span class="option-note">{{ countLabel(playedCount) }}</span>
            </button>

            <button
              type="button"
              class="option danger"
              :disabled="busy"
              @click="sheet = 'confirmClear'"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M5 7h14M9 7V5h6v2M7 7l1 13h8l1-13" />
              </svg>
              <span class="option-label">{{ t('queue.clearAll') }}</span>
            </button>
          </template>

          <template v-else-if="sheet === 'sleep'">
            <p class="sheet-title">{{ t('queue.sleep.title') }}</p>
            <p v-if="sleep.minutes !== null" class="countdown" role="timer">{{ formatMs(sleepLeftMs) }}</p>
            <div class="minutes">
              <button
                v-for="minutes in SLEEP_MINUTES"
                :key="minutes"
                type="button"
                class="minute"
                :class="{ on: sleep.minutes === minutes }"
                :aria-label="t('queue.sleep.minutes', { minutes })"
                :aria-pressed="sleep.minutes === minutes"
                @click="setSleep({ minutes })"
              >
                {{ minutes }}΄
              </button>
            </div>
            <button type="button" class="option" :aria-pressed="sleep.endOfTrack" @click="setSleep({ endOfTrack: true })">
              <span class="option-label" :class="{ on: sleep.endOfTrack }">{{ t('queue.sleep.endOfTrack') }}</span>
            </button>
            <button v-if="sleepOn" type="button" class="option" @click="setSleep({})">
              <span class="option-label">{{ t('queue.sleep.off') }}</span>
            </button>
          </template>

          <template v-else-if="sheet === 'confirmClear'">
            <p class="sheet-title">{{ t('queue.confirmClear.title') }}</p>
            <p class="sheet-body">{{ t('queue.confirmClear.body') }}</p>
            <div class="sheet-actions">
              <button type="button" class="ghost" :disabled="busy" @click="sheet = 'menu'">
                {{ t('queue.cancel') }}
              </button>
              <button type="button" class="solid danger-solid" :disabled="busy" @click="onClearAll">
                {{ t('queue.clearAll') }}
              </button>
            </div>
          </template>

          <template v-else>
            <p class="sheet-title">{{ t('queue.saveAsPlaylist') }}</p>
            <input
              v-model="playlistName"
              class="name-input"
              type="text"
              enterkeyhint="done"
              :aria-label="t('queue.playlistName')"
              :placeholder="t('queue.playlistName')"
              @keyup.enter="onSavePlaylist"
            />
            <div class="sheet-actions">
              <button type="button" class="ghost" :disabled="busy" @click="sheet = 'menu'">
                {{ t('queue.cancel') }}
              </button>
              <button
                type="button"
                class="solid"
                :disabled="busy || playlistName.trim() === ''"
                @click="onSavePlaylist"
              >
                {{ t('queue.save') }}
              </button>
            </div>
          </template>
        </div>
      </div>
    </Transition>

    <TrackMenu />
  </section>
</template>

<style scoped>
.page {
  min-height: 100%;
  padding: calc(var(--safe-top) + 0.6rem) 1rem 1rem;
}

.bar {
  display: flex;
  align-items: center;
  gap: 0.4rem;
  margin-bottom: 0.8rem;
}

.bar-heading {
  flex: 1;
  min-width: 0;
}

.bar-title {
  margin: 0;
  font-size: 1rem;
}

.bar-meta {
  margin: 0.1rem 0 0;
  font-size: 0.72rem;
  color: var(--text-muted);
}

.icon-button {
  width: 2.4rem;
  height: 2.4rem;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text);
}

.pinned {
  position: sticky;
  top: 0;
  z-index: 5;
  margin-top: calc(-1 * (var(--safe-top) + 0.6rem));
  margin-inline: -1rem;
  padding: calc(var(--safe-top) + 0.6rem) 1rem 0.3rem;
  background: var(--bg);
}

.link {
  flex-shrink: 0;
  padding: 0.5rem 0.4rem;
  border: 0;
  background: transparent;
  color: var(--accent);
  font-size: 0.88rem;
  font-weight: 500;
}

.icon-button:disabled { opacity: 0.35; }
.icon-button svg { width: 1.4rem; height: 1.4rem; }
.list { margin: 0; padding: 0; list-style: none; }
.row-wrap { transition: transform 0.18s ease; scroll-margin-top: calc(var(--safe-top) + 4.2rem); }
.row-wrap.dragging {
  position: relative;
  z-index: 1;
  background: var(--surface-2);
  border-radius: 0.6rem;
  box-shadow: 0 0.4rem 1.2rem rgb(0 0 0 / 35%);
}
/* The swiped row rides above its neighbours so the travel reads as one row leaving the
   list, rather than as a row sliding behind the ones next to it. */
.row-wrap.swiping { position: relative; z-index: 1; }
.state { padding: 3rem 1rem; text-align: center; }
.state-title { margin: 0 0 0.45rem; font-weight: 700; }
.hint { margin: 0; color: var(--text-muted); }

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
  background: var(--surface-1);
  border-top: 1px solid var(--border);
  border-radius: 0.9rem 0.9rem 0 0;
  padding: 0.6rem 0.9rem calc(var(--safe-bottom) + 0.9rem);
}

.option {
  display: flex;
  align-items: center;
  gap: 0.9rem;
  width: 100%;
  min-height: 3rem;
  padding: 0.6rem 0.4rem;
  border: 0;
  border-radius: 0.6rem;
  background: transparent;
  color: var(--text);
  text-align: start;
}

.option svg { flex-shrink: 0; width: 1.35rem; color: var(--text-muted); }
.option:active { background: var(--surface-2); }
.option:disabled { opacity: 0.4; }
.option.danger,
.option.danger svg { color: var(--danger); }
.option-label { flex: 1; min-width: 0; }
.option-note { flex-shrink: 0; font-variant-numeric: tabular-nums; font-size: 0.82rem; color: var(--text-muted); }
.option-label.on,
.option-note.on { color: var(--accent); }

.countdown {
  margin: 0.6rem 0 0.2rem;
  color: var(--accent);
  font: 700 2.4rem var(--font-display);
  font-variant-numeric: tabular-nums;
  text-align: center;
}

.minutes {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 0.5rem;
  margin: 0.8rem 0 0.6rem;
}

.minute {
  min-height: 3rem;
  border: 1px solid var(--border);
  border-radius: 0.65rem;
  background: var(--surface-2);
  color: var(--text);
}

.minute:active,
.minute.on {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
}

.sheet-title { margin: 0.3rem 0 0.35rem; font-weight: 700; }
.sheet-body { margin: 0 0 0.9rem; color: var(--text-muted); font-size: 0.86rem; }

.name-input {
  width: 100%;
  margin: 0 0 0.9rem;
  padding: 0.6rem 0.7rem;
  border: 1px solid var(--border);
  border-radius: 0.6rem;
  background: var(--surface-2);
  color: var(--text);
  font: inherit;
}

.sheet-actions {
  display: flex;
  justify-content: flex-end;
  gap: 0.5rem;
}

.ghost,
.solid {
  padding: 0.55rem 1rem;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: transparent;
  color: var(--text);
  font: inherit;
  font-weight: 600;
}

.solid {
  border-color: transparent;
  background: var(--accent);
  color: var(--on-accent);
}

.solid.danger-solid { background: var(--danger); color: #fff; }
.ghost:disabled,
.solid:disabled { opacity: 0.45; }

.queue-sheet-enter-active,
.queue-sheet-leave-active { transition: opacity 0.2s ease; }
.queue-sheet-enter-from,
.queue-sheet-leave-to { opacity: 0; }
.queue-sheet-enter-active .sheet,
.queue-sheet-leave-active .sheet { transition: transform 0.22s ease; }
.queue-sheet-enter-from .sheet,
.queue-sheet-leave-to .sheet { transform: translateY(100%); }

/* Mirrors TrackMenu.vue: the slide/fade is decoration, and the sheet's presence already
   says everything the motion does. */
@media (prefers-reduced-motion: reduce) {
  .backdrop,
  .sheet,
  .row-wrap { transition: none; }
}
</style>
