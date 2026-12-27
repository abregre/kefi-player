<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from '../i18n'
import { useLibrary } from '../composables/useLibrary'
import { usePlaylists } from '../composables/usePlaylists'
import { usePlayer } from '../composables/usePlayer'
import { useCast } from '../composables/useCast'
import { useLazyArtwork } from '../composables/useLazyArtwork'
import { useDragReorder } from '../composables/useDragReorder'
import { useTrackMenu } from '../composables/useTrackMenu'
import { useListMode } from '../composables/useListMode'
import { useLongPress } from '../composables/useLongPress'
import { Player } from '../plugins/player'
import TrackRow from '../components/TrackRow.vue'
import TrackMenu from '../components/TrackMenu.vue'
// `expandFolder`/`tab` are T13's module-scope shared state (FolderList.vue/LibraryView.vue),
// not a component import — importing a named export from a `.vue` file's non-`setup`
// `<script>` block works exactly like importing from a plain `.js` module. This file only
// reads/writes that shared state; it does not touch either file (Must NOT Do 3).
import { expandFolder } from '../components/FolderList.vue'
import { tab as libraryTab } from '../views/LibraryView.vue'

const route = useRoute()
const router = useRouter()
const { t } = useI18n()
const { tracks, status: libraryStatus, load: loadLibrary, reload: reloadLibrary } = useLibrary()
const {
  playlists,
  favoriteTracks,
  recentlyAdded,
  pathOf,
  renamePlaylist,
  deletePlaylist,
  reorderPlaylistPaths,
  cleanMissingFromPlaylist,
  errorMessage,
} = usePlaylists()
const player = usePlayer()
const cast = useCast()
const { openTrackMenu } = useTrackMenu()
const { mode, startSelect, startReorder, exitListMode } = useListMode()

/** `'favorites' | 'recentlyAdded' | 'user'` — which of the three list kinds this route is. */
const kind = computed(() => {
  if (route.params.id === 'favorites') return 'favorites'
  if (route.params.id === 'recently-added') return 'recentlyAdded'
  return 'user'
})

const numericId = computed(() => Number(route.params.id))

/** The matching row from `usePlaylists().playlists` — undefined only for the instant before
 * the router guard (`src/router/index.js`) redirects an unknown/deleted id away. */
const summary = computed(() =>
  kind.value === 'user' ? playlists.value.find((playlist) => playlist.id === numericId.value) : undefined,
)

const title = computed(() => {
  if (kind.value === 'favorites') return t('playlists.favorites')
  if (kind.value === 'recentlyAdded') return t('playlists.recentlyAdded')
  return summary.value?.name ?? ''
})

/**
 * Lookup from a track's identity path to its full record — the shape of
 * `useLibrary.js`'s own `trackByUri` (`:195-199`), but keyed by `pathOf(track)` instead of
 * `uri`. A user playlist's stored membership is a list of paths, not tracks, so this is what
 * turns one back into the other; it is NOT a second derivation of the path itself, which
 * stays `pathOf`'s sole responsibility (usePlaylists.js).
 */
const trackByPath = computed(() => {
  const map = new Map()
  for (const track of tracks.value) map.set(pathOf(track), track)
  return map
})

/** Raw path list for a user playlist, in the database's own order. Empty for smart lists,
 * which have no stored membership at all. */
const playlistPaths = ref([])

/**
 * A user playlist's order is the `paths` array as Room returns it, NOT the library's title
 * sort — mapping over `playlistPaths` (rather than filtering `tracks`) is what preserves
 * that order. A path with no entry in `trackByPath` means the file was moved, renamed or
 * deleted since it was added (decision 3's accepted failure mode) and is skipped rather
 * than rendered as a blank row or thrown as an error.
 */
const userTracks = computed(() => {
  const resolved = []
  for (const path of playlistPaths.value) {
    const track = trackByPath.value.get(path)
    if (track) resolved.push(track)
  }
  return resolved
})

/** How many stored paths did NOT resolve to a track, for the "some entries are missing"
 * hint below. Always 0 for smart lists. Reactive over `trackByPath` too, so a library
 * rescan that finds a moved file again clears the count without a re-fetch. */
const missingCount = computed(() => {
  if (kind.value !== 'user') return 0
  return playlistPaths.value.filter((path) => !trackByPath.value.has(path)).length
})

const displayTracks = computed(() => {
  if (kind.value === 'favorites') return favoriteTracks.value
  if (kind.value === 'recentlyAdded') return recentlyAdded.value
  return userTracks.value
})

const countLabel = computed(() => {
  const count = displayTracks.value.length
  return count === 1 ? t('library.count.song') : t('library.count.songs', { count })
})

const emptyTitle = computed(() => {
  if (kind.value === 'favorites') return t('playlists.empty.favorites.title')
  if (kind.value === 'recentlyAdded') return t('playlists.empty.recentlyAdded.title')
  return t('playlists.empty.userPlaylist.title')
})
const emptyBody = computed(() => {
  if (kind.value === 'favorites') return t('playlists.empty.favorites.body')
  if (kind.value === 'recentlyAdded') return t('playlists.empty.recentlyAdded.body')
  return t('playlists.empty.userPlaylist.body')
})

async function fetchPlaylistPaths() {
  if (kind.value !== 'user') {
    playlistPaths.value = []
    return
  }
  try {
    const { paths } = await Player.listPlaylistPaths({ id: numericId.value })
    playlistPaths.value = paths
  } catch {
    // A failed fetch degrades to an empty list rather than a crash — the same posture
    // usePlaylists.js takes on every native call.
    playlistPaths.value = []
  }
}

/**
 * Refetches a user playlist's paths whenever the route param changes — navigating straight
 * from one playlist to another reuses this component instance, so an `onMounted`-only fetch
 * would leave the previous playlist's tracks on screen. `immediate: true` covers the first
 * mount too. Smart lists need no fetch at all: they are computeds over the library that
 * `usePlaylists.js` already keeps live.
 */
watch(() => route.params.id, fetchPlaylistPaths, { immediate: true })

/**
 * Re-fetches paths when the current playlist's count changes — it drops when a track is
 * deleted from device storage (`TrackMenu.onDeleteFromDevice`), which calls
 * `usePlaylists.deleteFromDevice` to patch the module-level `playlists` count without a
 * route change. Without this watch, `playlistPaths` would still contain the deleted path
 * and `missingCount` would stay at 1 indefinitely, showing a banner that can never
 * be dismissed.
 */
watch(
  () => summary.value?.count,
  (newCount, oldCount) => {
    if (kind.value === 'user' && newCount !== undefined && oldCount !== undefined && newCount !== oldCount) {
      fetchPlaylistPaths()
    }
  },
)

/**
 * Own root for this screen's `<ul>`, exactly like `LibraryView.vue`'s `songList`
 * (`:67-68`). The source array there includes `tab.value` because switching tabs remounts
 * the list with fresh, unobserved rows even when the track array is unchanged; the
 * equivalent here is the route param, since navigating from one playlist straight to
 * another is the same "fresh rows, same-looking data" case.
 */
const trackList = ref(null)
useLazyArtwork(trackList, () => [route.params.id, displayTracks.value])

/**
 * `data-row-index` (below, in the template) is only rendered when `kind === 'user'` —
 * reusing the exact same three-way check the rest of this file already uses to
 * distinguish a user playlist from the two smart lists, rather than inventing a second
 * "is this reorderable" flag. `useDragReorder` is still wired up unconditionally: with no
 * `[data-row-index]` on a Favorites/Recently-added row, every `touchstart` on those
 * screens fails the `closest` lookup inside the composable and returns immediately, so the
 * gesture is a complete no-op there — nothing needs a runtime `if (kind === 'user')` guard
 * around the wiring itself.
 */
const { dragIndex, dragOffset, shiftFor, pickUp } = useDragReorder(trackList, {
  rowCount: () => displayTracks.value.length,
  onDrop: onDragCommit,
  handle: '.reordering .row-menu',
  canHold: () => kind.value === 'user' && displayTracks.value.length > 1,
})

useLongPress(trackList, {
  selector: '.track-row',
  ignore: '.row-menu',
  isBlocked: () => mode.value !== null,
  pickUp,
  onLongPress: (row) => {
    const track = displayTracks.value.find((item) => String(item.id) === row.dataset.trackId)
    startSelect({
      scope: {
        kind: 'playlist',
        playlistId: kind.value === 'user' ? numericId.value : null,
        canReorder: kind.value === 'user' && displayTracks.value.length > 1,
      },
      key: track.id,
      track,
      all: () => displayTracks.value.map((item) => [item.id, item]),
    })
  },
})

/**
 * `fromIndex`/`toIndex` are positions within `userTracks` (== `displayTracks` for a user
 * playlist, the only case this ever fires for). Builds the resolved list's new order,
 * writes it to `playlistPaths` optimistically so the row visibly lands in place the instant
 * the finger lifts, then persists it.
 *
 * `reorderPlaylistPaths` (usePlaylists.js) rewrites a playlist's ENTIRE stored order in one
 * transaction, so any path left out of what's written is a path permanently deleted, not
 * merely left where it was. `userTracks`/`resolved` only ever contains paths that DID
 * resolve to a track (decision 3's missing-file case, `missingCount` above, is exactly the
 * complement of that set) — dragging can only ever touch a path the user can see, so a path
 * that never resolved to a track never appears in `resolved` at all. Those unresolved paths
 * are read from storage right before the write and appended after the
 * reordered/visible ones, so the write always carries every path this playlist held before,
 * just possibly in a new relative order for the ones the drag could actually reach.
 * Appending (rather than trying to reproduce their exact prior interleaving) is the honest
 * choice here: they render as nothing on screen, so there is no position for them that this
 * screen ever showed the user, and reconstructing one would mean tracking positions this UI
 * never displayed.
 * @param {number} fromIndex
 * @param {number} toIndex
 */
async function onDragCommit(fromIndex, toIndex) {
  const resolved = [...userTracks.value]
  const [moved] = resolved.splice(fromIndex, 1)
  resolved.splice(toIndex, 0, moved)
  const resolvedPaths = resolved.map(pathOf)

  const resolvedPathSet = new Set(resolvedPaths)
  const withUnresolved = (paths) => [...resolvedPaths, ...paths.filter((path) => !resolvedPathSet.has(path))]

  const id = numericId.value
  const previousPaths = playlistPaths.value
  playlistPaths.value = withUnresolved(previousPaths)

  let storedPaths
  try {
    ;({ paths: storedPaths } = await Player.listPlaylistPaths({ id }))
  } catch {
    playlistPaths.value = previousPaths
    return
  }
  const newPaths = withUnresolved(storedPaths)
  playlistPaths.value = newPaths

  await reorderPlaylistPaths(id, newPaths)
  // reorderPlaylistPaths() never throws (usePlaylists.js's error policy): success always
  // clears errorMessage to '', so a non-empty value right after the await is the only
  // signal this particular write failed. Reverting in that case matters because the
  // alternative is worse than a no-op — leaving the optimistic order applied would show an
  // order that isn't actually persisted, and the next time this playlist is opened (a
  // fresh `listPlaylistPaths` fetch) it would silently snap back with nothing to explain why.
  if (errorMessage.value) {
    playlistPaths.value = previousPaths
  }
}

let cleaningMissing = false

/**
 * "View in folder" from a playlist screen is a cross-view navigation: the Folders UI it
 * needs to land on lives in `LibraryView.vue`/`FolderList.vue`, which are T13's files, not
 * this one. T13 (landed earlier this batch, see the notepad's `## T13` entry) already
 * exported exactly the shared state this needs — `expandFolder` (`FolderList.vue`) and
 * `tab` (`LibraryView.vue`), both module-scope refs/functions, the same mechanism
 * `usePlayer.js` uses for its own module-level state — and documented this exact snippet as
 * what "T11" must call. No scroll-into-view step is needed here (unlike the same-view case
 * T13 handles inside `LibraryView.vue` itself): by the time `LibraryView` mounts fresh at
 * `/library`, `tab.value` is already `'folders'` and the target folder is already in
 * `expanded`, so `FolderList` renders open to it immediately with nothing left to trigger
 * after the navigation.
 * @param {import('../plugins/player').PlayerTrack} track
 */
async function cleanMissing() {
  if (cleaningMissing || kind.value !== 'user' || missingCount.value === 0) return
  cleaningMissing = true
  try {
    const id = numericId.value
    await fetchPlaylistPaths()
    const storedPaths = playlistPaths.value
    await loadLibrary()
    await reloadLibrary()
    if (libraryStatus.value !== 'ready') return
    const missingPaths = storedPaths.filter((path) => !trackByPath.value.has(path))
    if (id !== numericId.value || missingPaths.length === 0) return
    if (!window.confirm(t('playlists.confirmCleanMissing', { count: missingPaths.length }))) return
    await cleanMissingFromPlaylist(id, missingPaths)
    await fetchPlaylistPaths()
  } finally {
    cleaningMissing = false
  }
}

function onViewInFolder(track) {
  expandFolder(track.folder)
  libraryTab.value = 'folders'
  router.push('/library')
}

/**
 * The queue is the list the user is LOOKING at — the same rule `playFromList`
 * (`LibraryView.vue:150-153`) applies to the Songs tab and folders.
 * @param {import('../plugins/player').PlayerTrack} track
 */
function playFrom(track) {
  const list = displayTracks.value
  const startIndex = list.findIndex((candidate) => candidate.id === track.id)
  player.setQueue({
    uris: list.map((item) => item.uri),
    startIndex: Math.max(0, startIndex),
    playlistId: kind.value === 'user' ? numericId.value : undefined,
  })
}

const renaming = ref(false)
const renameValue = ref('')
const renameInput = ref(null)

function startRename() {
  renameValue.value = summary.value?.name ?? ''
  renaming.value = true
  nextTick(() => renameInput.value?.focus())
}

function cancelRename() {
  renaming.value = false
}

async function commitRename() {
  const name = renameValue.value.trim()
  renaming.value = false
  if (!name || name === summary.value?.name) return
  await renamePlaylist(numericId.value, name)
}

/**
 * The one confirmation gate Must NOT Have 12 requires. This app has no modal component of
 * its own yet (T8/T9 are separately solving the same "no text-input precedent" problem for
 * their own screens), so a native `confirm()` is the smallest thing that satisfies "behind a
 * confirm" without inventing a second dialog idiom the day before a third one might land.
 */
async function deleteThis() {
  if (!window.confirm(t('playlists.confirmDelete', { name: summary.value?.name ?? '' }))) return
  await deletePlaylist(numericId.value)
  router.replace('/library')
}

const haUploadOpen = ref(false)
const haFolderName = ref('')
const haFolderInput = ref(null)
const haUploadSummary = ref(null)
const haUploadError = ref(null)

const canSendToHa = computed(
  () => displayTracks.value.length > 0 && cast.hasToken.value && cast.haUrl.value,
)

function defaultHaFolder() {
  if (kind.value === 'favorites') return 'favorites'
  if (kind.value === 'recentlyAdded') return 'recently'
  return summary.value?.name ?? ''
}

function toggleHaUpload() {
  if (haUploadOpen.value) {
    haUploadOpen.value = false
    return
  }
  haFolderName.value = defaultHaFolder()
  haUploadSummary.value = null
  haUploadError.value = null
  haUploadOpen.value = true
  nextTick(() => haFolderInput.value?.focus())
}

function cancelHaUpload() {
  haUploadOpen.value = false
}

async function confirmHaUpload() {
  const folder = haFolderName.value.trim()
  if (!folder || displayTracks.value.length === 0 || cast.uploading.value) return
  haUploadOpen.value = false
  haUploadSummary.value = null
  haUploadError.value = null
  const result = await cast.sendPlaylist(displayTracks.value, folder)
  if (result) {
    haUploadSummary.value = result
  } else {
    haUploadError.value = cast.castError.value || t('error.generic')
  }
}

watch(
  () => route.params.id,
  () => {
    haUploadOpen.value = false
    haUploadSummary.value = null
    haUploadError.value = null
  },
)
</script>

<template>
  <section class="page">
    <header class="bar" :class="{ pinned: mode !== null }">
      <button type="button" class="icon-button" @click="router.back()">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9">
          <path d="M15 5.5 9 12l6 6.5" />
        </svg>
      </button>

      <input
        v-if="renaming"
        ref="renameInput"
        v-model="renameValue"
        class="rename-input"
        type="text"
        :aria-label="t('playlists.renameLabel')"
        @keyup.enter="commitRename"
        @keyup.esc="cancelRename"
      />
      <h1 v-else class="bar-title">{{ title }}</h1>

      <!-- Smart lists (decision 9) offer neither control. -->
      <div v-if="renaming" class="bar-actions">
        <button type="button" class="icon-button" @click="commitRename">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2">
            <path d="m5 13 4.5 4.5L19 7" />
          </svg>
        </button>
        <button type="button" class="icon-button" @click="cancelRename">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2">
            <path d="M6 6l12 12M18 6 6 18" />
          </svg>
        </button>
      </div>
      <button v-else-if="mode !== null" type="button" class="link" @click="exitListMode">
        {{ mode === 'reorder' ? t('reorder.done') : t('selection.cancel') }}
      </button>
      <div v-else-if="kind === 'user' || canSendToHa" class="bar-actions">
        <button
          v-if="canSendToHa"
          type="button"
          class="icon-button"
          :class="{ on: haUploadOpen }"
          :disabled="cast.uploading.value"
          :aria-label="t('playlists.sendToHa')"
          @click="toggleHaUpload"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
            <path d="M12 16V4m0 0-4.5 4.5M12 4l4.5 4.5" stroke-linecap="round" stroke-linejoin="round" />
            <path d="M4 15v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3" stroke-linecap="round" />
          </svg>
        </button>
        <template v-if="kind === 'user'">
          <button type="button" class="icon-button" :aria-label="t('playlists.rename')" @click="startRename">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
              <path d="M14.7 4.3 18 7.6 8 17.6l-4 1 1-4 9.7-10.3Z" />
            </svg>
          </button>
          <button type="button" class="icon-button" :aria-label="t('playlists.delete')" @click="deleteThis">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
              <path d="M5 6.5h14M9.5 6.5V4.8a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1v1.7M7 6.5l1 13.2a1 1 0 0 0 1 .9h6a1 1 0 0 0 1-.9l1-13.2" />
            </svg>
          </button>
        </template>
      </div>
      <span v-else class="bar-spacer" />
    </header>

    <div v-if="displayTracks.length > 0" class="count-line">
      <p class="count">{{ countLabel }}</p>
      <button
        v-if="kind === 'user' && displayTracks.length > 1 && mode === null"
        type="button"
        class="link"
        @click="startReorder"
      >
        {{ t('reorder.start') }}
      </button>
    </div>

    <form v-if="haUploadOpen && canSendToHa" class="ha-upload-bar" @submit.prevent="confirmHaUpload">
      <label class="ha-upload-label" for="ha-playlist-folder">{{ t('playlists.sendToHaFolderLabel') }}</label>
      <div class="ha-upload-row">
        <input
          id="ha-playlist-folder"
          ref="haFolderInput"
          v-model="haFolderName"
          type="text"
          class="ha-folder-input"
          :placeholder="t('playlists.sendToHaFolderPlaceholder')"
          :aria-label="t('playlists.sendToHaFolderLabel')"
          :disabled="cast.uploading.value"
          @keyup.esc="cancelHaUpload"
        />
        <button
          type="button"
          class="missing-action"
          :disabled="cast.uploading.value"
          @click="cancelHaUpload"
        >
          {{ t('playlists.sendToHaCancel') }}
        </button>
        <button
          type="submit"
          class="ha-send-btn"
          :disabled="cast.uploading.value || !haFolderName.trim()"
        >
          {{ t('playlists.sendToHaSend') }}
        </button>
      </div>
    </form>

    <div v-if="cast.uploading.value" class="missing-banner" role="status">
      <span class="ha-spinner" aria-hidden="true" />
      <span class="missing-text">
        {{
          cast.uploadProgress.value?.currentTitle
            ? t('playlists.sendToHaProgress', {
                done: cast.uploadProgress.value.done ?? 0,
                total: cast.uploadProgress.value.total ?? displayTracks.length,
                title: cast.uploadProgress.value.currentTitle,
              })
            : t('playlists.sendToHaProgressNoTitle', {
                done: cast.uploadProgress.value?.done ?? 0,
                total: cast.uploadProgress.value?.total ?? displayTracks.length,
              })
        }}
      </span>
    </div>
    <div v-else-if="haUploadSummary" class="missing-banner upload-done" role="status">
      <span class="missing-text">
        {{
          t('playlists.sendToHaSummary', {
            saved: haUploadSummary.saved,
            skipped: haUploadSummary.skipped,
            failed: haUploadSummary.failed,
          })
        }}
      </span>
      <button type="button" class="missing-action" @click="haUploadSummary = null">
        {{ t('trackMenu.close') }}
      </button>
    </div>
    <div v-else-if="haUploadError" class="missing-banner upload-error" role="status">
      <span class="missing-text">{{ haUploadError }}</span>
      <button type="button" class="missing-action" @click="haUploadError = null">
        {{ t('trackMenu.close') }}
      </button>
    </div>

    <div v-if="missingCount > 0" class="missing-banner">
      <span class="missing-text">
        {{ missingCount === 1 ? t('playlists.missingEntry') : t('playlists.missingEntries', { count: missingCount }) }}
      </span>
      <button type="button" class="missing-action" @click="cleanMissing">
        {{ t('playlists.cleanMissing') }}
      </button>
    </div>

    <div v-if="displayTracks.length === 0" class="state">
      <p class="state-title">{{ emptyTitle }}</p>
      <p class="hint">{{ emptyBody }}</p>
    </div>

    <!-- `data-row-index` only for a user playlist (see the useDragReorder wiring comment
         above) — that single condition is both "can this be reordered" and "does
         useDragReorder's row lookup find anything here" at once. -->
    <ul v-else ref="trackList" class="list" :class="{ carrying: dragIndex !== null }">
      <li
        v-for="(track, index) in displayTracks"
        :key="track.id"
        class="row-wrap"
        :class="{ dragging: dragIndex === index }"
        :data-row-index="kind === 'user' ? index : null"
        :style="
          dragIndex === index
            ? { transform: `translateY(${dragOffset}px)`, transition: 'none' }
            : shiftFor(index)
              ? { transform: `translateY(${shiftFor(index)}px)` }
              : null
        "
      >
        <TrackRow
          :track="track"
          :active="player.mediaId.value === track.uri"
          :playing="player.isPlaying.value && player.mediaId.value === track.uri"
          @select="playFrom"
          @options="openTrackMenu($event, { playlistId: kind === 'user' ? numericId : null })"
        />
      </li>
    </ul>
  </section>

  <TrackMenu @view-in-folder="onViewInFolder" />
</template>

<style scoped>
.page {
  padding: calc(var(--safe-top) + 0.6rem) 1rem 1rem;
  min-height: 100%;
}

.bar {
  display: flex;
  align-items: center;
  gap: 0.4rem;
}

.bar-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-family: var(--font-display);
  font-size: 1.3rem;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bar-spacer {
  width: 2.4rem;
  flex-shrink: 0;
}

.bar-actions {
  display: flex;
  align-items: center;
  flex-shrink: 0;
}

.icon-button {
  width: 2.4rem;
  height: 2.4rem;
  flex-shrink: 0;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
}

.icon-button svg {
  width: 1.4rem;
  height: 1.4rem;
}

.icon-button.on {
  color: var(--accent);
}

.icon-button:disabled {
  opacity: 0.5;
}

.rename-input {
  flex: 1;
  min-width: 0;
  padding: 0.4rem 0.6rem;
  border: 1px solid var(--accent);
  border-radius: 0.5rem;
  background: var(--surface-1);
  color: var(--text);
  font: inherit;
  font-size: 1rem;
}

.rename-input:focus {
  outline: none;
}

.pinned {
  position: sticky;
  top: 0;
  z-index: 5;
  margin-top: calc(-1 * (var(--safe-top) + 0.6rem));
  margin-inline: -1rem;
  padding: calc(var(--safe-top) + 0.6rem) 1rem 0.3rem;
  margin-bottom: -0.3rem;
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

.count-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 2.2rem;
  margin-top: 0.3rem;
}

.count {
  margin: 0;
  font-size: 0.76rem;
  color: var(--text-muted);
}

.list {
  list-style: none;
  margin: 0.2rem 0 0;
  padding: 0;
}

/* The displacement animation for rows a drag is passing over — NOT for the dragged row
   itself, which sets `transition: none` inline (see the template) so it tracks the finger
   with zero lag instead of chasing it. */
.row-wrap {
  transition: transform 0.15s ease;
}

.row-wrap.dragging {
  position: relative;
  z-index: 1;
  background: var(--surface-2);
  border-radius: 0.6rem;
  box-shadow: 0 0.4rem 1.2rem rgb(0 0 0 / 35%);
}

/* Same vestibular-motion carve-out as MiniPlayer.vue/TrackMenu.vue: the shift is
   informational (it shows where a row will land), not decorative, but the ANIMATION of
   that shift is skippable — turning it off just makes rows jump straight to their
   in-progress slot instead of sliding into it. */
@media (prefers-reduced-motion: reduce) {
  .row-wrap {
    transition: none;
  }
}

.hint {
  margin: 0.6rem 0 0;
  color: var(--text-muted);
  font-size: 0.85rem;
  line-height: 1.45;
}

.missing-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.8rem;
  margin: 0.6rem 0 0;
  padding: 0.6rem 0.8rem;
  background: var(--surface-1);
  border: 1px solid var(--border);
  border-radius: 0.6rem;
}

.missing-text {
  flex: 1;
  font-size: 0.82rem;
  color: var(--text-muted);
  line-height: 1.35;
}

.missing-action {
  background: transparent;
  border: 1px solid var(--border);
  border-radius: 0.4rem;
  color: var(--accent);
  font: inherit;
  font-size: 0.8rem;
  font-weight: 500;
  padding: 0.3rem 0.65rem;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
}

.missing-action:active {
  background: var(--surface-2);
  border-color: var(--accent);
}

.state {
  margin-top: 2rem;
  padding: 1.1rem;
  text-align: center;
  background: var(--surface-1);
  border: 1px solid var(--border);
  border-radius: 0.9rem;
}

.state-title {
  margin: 0 0 0.35rem;
  font-family: var(--font-display);
  font-size: 1.05rem;
  line-height: 1.3;
}

.ha-upload-bar {
  margin: 0.6rem 0 0;
  padding: 0.65rem 0.75rem;
  background: var(--surface-1);
  border: 1px solid var(--border);
  border-radius: 0.6rem;
  display: flex;
  flex-direction: column;
  gap: 0.4rem;
}

.ha-upload-label {
  font-size: 0.74rem;
  font-weight: 600;
  color: var(--text-muted);
}

.ha-upload-row {
  display: flex;
  align-items: center;
  gap: 0.45rem;
}

.ha-folder-input {
  flex: 1;
  min-width: 0;
  padding: 0.38rem 0.6rem;
  border: 1px solid var(--border);
  border-radius: 0.45rem;
  background: var(--surface-2);
  color: var(--text);
  font: inherit;
  font-size: 0.85rem;
  user-select: text;
  -webkit-user-select: text;
}

.ha-folder-input:focus {
  outline: none;
  border-color: var(--accent);
}

.ha-send-btn {
  background: var(--accent);
  border: 0;
  border-radius: 0.4rem;
  color: var(--on-accent);
  font: inherit;
  font-size: 0.8rem;
  font-weight: 600;
  padding: 0.36rem 0.7rem;
  white-space: nowrap;
  flex-shrink: 0;
}

.ha-send-btn:disabled {
  opacity: 0.5;
}

.missing-banner.upload-done {
  background: var(--accent-soft);
}

.missing-banner.upload-done .missing-text {
  color: var(--accent);
}

.missing-banner.upload-error {
  background: var(--danger-soft);
}

.missing-banner.upload-error .missing-text {
  color: var(--danger);
}

.ha-spinner {
  flex-shrink: 0;
  width: 1rem;
  height: 1rem;
  border: 2px solid var(--border);
  border-top-color: var(--accent);
  border-radius: 50%;
  animation: ha-spin 0.9s linear infinite;
}

@keyframes ha-spin {
  to {
    transform: rotate(1turn);
  }
}

@media (prefers-reduced-motion: reduce) {
  .ha-spinner {
    animation: none;
  }
}
</style>
