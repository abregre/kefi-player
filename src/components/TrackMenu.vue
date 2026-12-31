<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from '../i18n'
import { usePlaylists } from '../composables/usePlaylists'
import { useTrackMenu } from '../composables/useTrackMenu'
import { usePlayer } from '../composables/usePlayer'
import { useCast } from '../composables/useCast'
import { Player } from '../plugins/player'
import { formatBytes, formatMs } from '../utils/format'

/*
 * The app's first bottom sheet. It intentionally stays ONE component with no external
 * dependency (no sheet library, no focus-trap library) and no global overlay system —
 * every list that needs it (Songs, a Folders drill-down, a playlist's detail screen)
 * mounts this same component and shares the "which track" state in useTrackMenu.js
 * instead of building its own.
 *
 * EVENT SURFACE DECISION: of the five actions, four are fully self-contained here —
 * favourite/unfavourite and add-to-playlist (including creating the playlist) go through
 * usePlaylists(), set-as-ringtone/notification go straight through Player.setAsRingtone —
 * and none of them need to tell a parent anything. "View in folder" is the one exception:
 * the navigation it implies is a different view's job, so it is the only action that
 * crosses the component boundary. Given exactly ONE action escapes, this emits a single
 * named event (`view-in-folder`) rather than a generic discriminated `action` event — a
 * discriminator earns its keep once there are several outward actions to tell apart, and
 * adding one here for a single case would be premature generality. If a future action
 * needs to escape too, add a second named event the same way; that is additive, not a
 * breaking change for whatever already listens for `view-in-folder`.
 *
 * This one DOES close the sheet itself, unlike the four self-contained actions above,
 * which close (or don't) on their own terms — see `onViewInFolder` below for why: every
 * current listener navigates away, and closing lived in three different call sites before
 * a review caught that one of them (Now Playing) had never been given the closing call at
 * all. Centralising it here means a fourth future listener can't repeat that mistake.
 *
 * HARDWARE BACK: deliberately NOT wired here. Capacitor's `App.addListener('backButton',
 * ...)` calls every registered listener in turn (`listeners.forEach(l => l(data))` in
 * @capacitor/core's `WebPlugin` — there is no way for one listener to stop another from
 * also running). `wireHardwareBack` in src/router/index.js is already one such listener,
 * unconditionally navigating/exiting on every press. A second listener added here that
 * just closes the sheet would run ALONGSIDE it, not instead of it — so a back-press while
 * this sheet is open would close the sheet AND let the router act underneath it (on
 * `/library` that means backgrounding the whole app while the user only meant to dismiss a
 * menu). router/index.js is T10's file this batch and out of scope here, so this is left
 * for that task to close: see the MOUNTING RECIPE in the T8 notepad entry for the exact
 * change `wireHardwareBack` needs. Backdrop tap and the explicit close button below are
 * fully wired and are the only dismissal paths this component can safely own on its own.
 */
const emit = defineEmits(['view-in-folder'])

const { t } = useI18n()
const router = useRouter()
const {
  playlists,
  isFavorite,
  toggleFavorite,
  createPlaylist,
  addToPlaylist,
  removeFromPlaylist,
  deleteFromDevice,
  errorMessage: playlistError,
} = usePlaylists()
const { activeTrack, queueIndex, playlistId, closeTrackMenu } = useTrackMenu()
const player = usePlayer()
const cast = useCast()

/** 'menu' = the six top-level actions; 'playlist' = the add-to-playlist step; 'details' = the
 *  file-details step; 'confirmDelete' = the styled "are you sure?" step in front of
 *  `onDeleteFromDevice`'s actual delete call (see `openConfirmDeleteStep` below). */
const step = ref('menu')
/** Shows the inline "new playlist" text input in place of the "New playlist…" button. */
const creatingPlaylist = ref(false)
const newPlaylistName = ref('')
/** @type {import('vue').Ref<HTMLInputElement | null>} */
const newPlaylistInput = ref(null)
const creatingHaFolder = ref(false)
const newHaFolderName = ref('')
const newHaFolderInput = ref(null)
const haFoldersLoading = ref(false)
const sendingToHaFolder = ref('')
/** Disables the ringtone/notification/add-to-playlist controls during a native round
 *  trip, so a slow call can't be tapped twice. */
const busy = ref(false)
/** @type {import('vue').Ref<{ kind: 'info' | 'error' | 'success', text: string } | null>} */
const notice = ref(null)

/** getFileDetails()'s resolved value once the details step's on-demand fetch completes. Stays
 *  null both before the fetch starts and if it rejects — either way the three on-demand fields
 *  below fall back to "not available" once `fileDetailsLoading` goes false, exactly as a real
 *  device resolving those fields to null would render. This is deliberately NOT routed through
 *  `busy`/`notice`: unlike onSetAsRingtone, a failed lookup here isn't a destructive action gone
 *  wrong, just "we couldn't show extra info" — no error notice, no disabling of other controls.
 *  @type {import('vue').Ref<{ absolutePath: string | null, bitrate: number | null, sampleRate: number | null } | null>} */
const fileDetails = ref(null)
/** True only while the getFileDetails() round trip for the currently-open details step is in
 *  flight, so the three on-demand fields can show a loading state instead of a blank/`null`
 *  flash before it resolves. The free fields never need this — they come straight off
 *  `activeTrack`, already in hand the instant the step opens. */
const fileDetailsLoading = ref(false)

const isFavourite = computed(() => (activeTrack.value ? isFavorite(activeTrack.value) : false))

// Covers both a fresh open AND jumping straight from one track's menu to another's
// (openTrackMenu can be called again before this one is closed, skipping the null in
// between) — either way, stale step/draft/notice state from a previous track must not
// leak into the next one's menu.
watch(activeTrack, () => {
  step.value = 'menu'
  creatingPlaylist.value = false
  newPlaylistName.value = ''
  creatingHaFolder.value = false
  newHaFolderName.value = ''
  haFoldersLoading.value = false
  sendingToHaFolder.value = ''
  notice.value = null
  // A stale details fetch for the PREVIOUS track resolving after the user has already jumped
  // to a new one (same skip-the-null-in-between case the comment above already covers) must
  // not leave that old bitrate/sample-rate/path sitting under the new track's details step.
  fileDetails.value = null
  fileDetailsLoading.value = false
})

watch(creatingPlaylist, async (showing) => {
  if (!showing) return
  await nextTick()
  newPlaylistInput.value?.focus()
})

watch(creatingHaFolder, async (showing) => {
  if (!showing) return
  await nextTick()
  newHaFolderInput.value?.focus()
})

function close() {
  closeTrackMenu()
}

function onToggleFavourite() {
  if (!activeTrack.value) return
  toggleFavorite(activeTrack.value)
}

function openPlaylistStep() {
  step.value = 'playlist'
  notice.value = null
}

/** Opens the details step and kicks off the on-demand fetch immediately — the free fields
 *  render on this same tick straight from `activeTrack` in the template, no waiting needed. */
async function openDetailsStep() {
  if (!activeTrack.value) return
  step.value = 'details'
  notice.value = null
  fileDetails.value = null
  fileDetailsLoading.value = true
  // Snapshot the uri being looked up: openTrackMenu() can swap `activeTrack` to a different
  // track while this call is still in flight (same re-entrancy the top-of-file comment and the
  // watch(activeTrack) reset above both already guard against), and a stale resolve landing
  // after that swap must not overwrite the NEW track's (already-reset) details state.
  const uri = activeTrack.value.uri
  try {
    const details = await Player.getFileDetails({ uri })
    if (activeTrack.value?.uri === uri) fileDetails.value = details
  } catch {
    // See fileDetails' own doc comment: a failed lookup here just leaves the "not available"
    // fallback showing, no error notice.
  } finally {
    if (activeTrack.value?.uri === uri) fileDetailsLoading.value = false
  }
}

/** Opens the `confirmDelete` step, naming the real filename (`displayName`, not `title` — a
 *  confirmation for a destructive, irreversible action should name the actual file on disk,
 *  not a possibly-edited-looking tag value) via the EXISTING `trackMenu.confirmDelete` body
 *  text rendered in that step. Used to route through `window.confirm()` here, the same
 *  destructive-action gate `PlaylistView.vue`'s `deleteThis()` still uses — but this sheet is
 *  itself now a real component that can host that confirmation as one more step instead of a
 *  second, OS-owned dialog idiom, so the gate moved into the UI (see the `confirmDelete`
 *  template branch) and this just opens it. */
function openConfirmDeleteStep() {
  if (!activeTrack.value) return
  step.value = 'confirmDelete'
  notice.value = null
}

/**
 * Deletes the file from device storage. Only ever called from the `confirmDelete` step's
 * Delete button now (see `openConfirmDeleteStep` above) — the user has already confirmed via
 * that styled step by the time this runs, so there is no `window.confirm()` gate at the top
 * of this function any more.
 *
 * `Player.deleteTracks` itself still shows its OWN, second, OS-owned confirmation dialog
 * (Must NOT Have 7) before anything is actually removed, so this can resolve one of three
 * ways, handled with the same rigor as `onSetAsRingtone` above: a real deletion, a user
 * decline of that OS dialog (not an error — nothing changed, so no reload), or a genuine
 * failure.
 */
async function onDeleteFromDevice() {
  if (!activeTrack.value || busy.value) return
  busy.value = true
  notice.value = null
  try {
    const { deleted, cancelled } = await deleteFromDevice([activeTrack.value])
    if (deleted) closeTrackMenu()
    else if (cancelled) notice.value = { kind: 'info', text: t('trackMenu.deleteCancelled') }
  } catch {
    // A real failure. Reuses the same generic `actionFailed` string onSetAsRingtone's own
    // catch block already uses for its equivalent case, rather than a second near-identical
    // "something went wrong" key.
    notice.value = { kind: 'error', text: t('trackMenu.actionFailed') }
  } finally {
    busy.value = false
  }
}

function backToMenu() {
  step.value = 'menu'
  creatingPlaylist.value = false
  newPlaylistName.value = ''
  creatingHaFolder.value = false
  newHaFolderName.value = ''
  haFoldersLoading.value = false
  sendingToHaFolder.value = ''
  notice.value = null
  fileDetails.value = null
  fileDetailsLoading.value = false
}

function cancelNewPlaylist() {
  creatingPlaylist.value = false
  newPlaylistName.value = ''
}

function cancelNewHaFolder() {
  creatingHaFolder.value = false
  newHaFolderName.value = ''
}

async function openSendToHaStep() {
  if (!activeTrack.value) return
  step.value = 'sendToHa'
  notice.value = null
  creatingHaFolder.value = false
  newHaFolderName.value = ''
  haFoldersLoading.value = true
  const uri = activeTrack.value.uri
  try {
    await cast.loadFolders()
  } finally {
    if (activeTrack.value?.uri === uri) haFoldersLoading.value = false
  }
}

async function sendTrackToFolder(folder, label) {
  const targetFolder = (folder ?? '').trim()
  if (!targetFolder || !activeTrack.value || busy.value || cast.uploading.value) return
  sendingToHaFolder.value = (label ?? targetFolder).trim() || targetFolder
  busy.value = true
  notice.value = null
  try {
    const result = await cast.sendTrack(activeTrack.value, targetFolder)
    if (!result) {
      notice.value = { kind: 'error', text: cast.castError.value || t('trackMenu.actionFailed') }
      return
    }
    if (result.saved) {
      notice.value = { kind: 'success', text: t('trackMenu.sendToHaSaved') }
      creatingHaFolder.value = false
      newHaFolderName.value = ''
      await cast.loadFolders()
    } else if (result.skipped) {
      notice.value = { kind: 'info', text: t('trackMenu.sendToHaSkipped') }
    } else {
      notice.value = { kind: 'error', text: cast.castError.value || t('trackMenu.actionFailed') }
    }
  } finally {
    sendingToHaFolder.value = ''
    busy.value = false
  }
}

async function onSendToHaFolder(folder) {
  await sendTrackToFolder(folder.id, folder.label)
}

async function onCreateAndSendToHa() {
  await sendTrackToFolder(newHaFolderName.value, newHaFolderName.value)
}

/** @param {{ id: number }} playlist */
async function onAddToExisting(playlist) {
  if (!activeTrack.value || busy.value) return
  busy.value = true
  try {
    await addToPlaylist(playlist.id, [activeTrack.value])
    close()
  } finally {
    busy.value = false
  }
}

async function onCreateAndAdd() {
  const name = newPlaylistName.value.trim()
  if (!name || !activeTrack.value || busy.value) return
  busy.value = true
  try {
    const id = await createPlaylist(name)
    if (id === null) {
      // createPlaylist() never throws (usePlaylists.js's error policy) — a null id is
      // its own signal that the write failed, recorded in usePlaylists' own
      // errorMessage. Surfacing a plain generic notice here keeps this component from
      // having to know the shape of that message.
      notice.value = { kind: 'error', text: t('trackMenu.actionFailed') }
      return
    }
    await addToPlaylist(id, [activeTrack.value])
    close()
  } finally {
    busy.value = false
  }
}

/** @param {'ringtone' | 'notification'} type */
async function onSetAsRingtone(type) {
  if (!activeTrack.value || busy.value) return
  busy.value = true
  notice.value = null
  try {
    const { granted } = await Player.setAsRingtone({ uri: activeTrack.value.uri, type })
    if (granted) {
      notice.value = {
        kind: 'success',
        text: type === 'ringtone' ? t('trackMenu.ringtoneSet') : t('trackMenu.notificationSet'),
      }
    } else {
      // NOT an error: `{ granted: false }` means the native side has already sent the
      // user to system Settings to grant the WRITE_SETTINGS special permission (T12's
      // documented contract). Showing this as a failure would report that something
      // broke when nothing did, and retrying automatically would just bounce the user
      // back to Settings before they have had a chance to grant it there.
      notice.value = { kind: 'info', text: t('trackMenu.permissionNeeded') }
    }
  } catch {
    // A real rejection — this IS worth surfacing as a failure, unlike the branch above.
    notice.value = { kind: 'error', text: t('trackMenu.actionFailed') }
  } finally {
    busy.value = false
  }
}

async function onQueueAction(action) {
  if (!activeTrack.value || busy.value) return
  busy.value = true
  notice.value = null
  try {
    if (await player[action]([activeTrack.value])) close()
    else notice.value = { kind: 'error', text: t('trackMenu.actionFailed') }
  } catch {
    notice.value = { kind: 'error', text: t('trackMenu.actionFailed') }
  } finally {
    busy.value = false
  }
}

async function onRemoveFromQueue() {
  if (queueIndex.value === null || busy.value) return
  busy.value = true
  notice.value = null
  try {
    if (await player.removeQueueItems([queueIndex.value])) close()
    else notice.value = { kind: 'error', text: t('trackMenu.actionFailed') }
  } finally {
    busy.value = false
  }
}

async function onRemoveFromPlaylist() {
  if (!activeTrack.value || playlistId.value === null || busy.value) return
  busy.value = true
  notice.value = null
  try {
    await removeFromPlaylist(playlistId.value, [activeTrack.value])
    if (playlistError.value) notice.value = { kind: 'error', text: t('trackMenu.actionFailed') }
    else close()
  } finally {
    busy.value = false
  }
}

function onCrop() {
  const { id } = activeTrack.value
  closeTrackMenu()
  void router.push({ name: 'cropTrack', params: { id } })
}

function onViewInFolder() {
  if (!activeTrack.value) return
  // Every listener (LibraryView, PlaylistView, NowPlayingView) navigates to/within the
  // Library on this action, so leaving the sheet open would show the destination screen
  // with this `.backdrop` (position: fixed; inset: 0) still sitting on top of it until
  // the user dismissed it by hand. Snapshot the track BEFORE closing: closeTrackMenu()
  // nulls the shared activeTrack ref, and the listener needs the actual object, not
  // whatever the ref holds afterwards.
  const track = activeTrack.value
  closeTrackMenu()
  emit('view-in-folder', track)
}

/** @param {number | null | undefined} bitrate Bits per second, getFileDetails()'s own unit
 *  (T2's notepad entry — `MediaMetadataRetriever.METADATA_KEY_BITRATE` is bps). Shown in kbps,
 *  the unit listeners actually recognise. */
function formatBitrate(bitrate) {
  return bitrate == null ? t('trackMenu.notAvailable') : `${Math.round(bitrate / 1000)} kbps`
}

/** @param {number | null | undefined} sampleRate Hz, getFileDetails()'s own unit. `Number(...)`
 *  drops a trailing `.0` (48000 -> "48 kHz") while keeping one decimal where it matters
 *  (44100 -> "44.1 kHz"). */
function formatSampleRate(sampleRate) {
  return sampleRate == null
    ? t('trackMenu.notAvailable')
    : `${Number((sampleRate / 1000).toFixed(1))} kHz`
}

/** `dateAdded` is epoch SECONDS, not milliseconds (player.js's own JSDoc on `PlayerTrack`), and
 *  `0` means MediaStore never recorded one (the same convention usePlaylists.js's "Recently
 *  added" sort already relies on) — both need handling before `Date` ever sees the number,
 *  which otherwise expects milliseconds and would render the Unix epoch itself for an undated
 *  track. No date formatter already exists anywhere in this codebase (checked format.js and
 *  every other formatter call site), so this is the minimal `toLocaleDateString()` form rather
 *  than a new formatter module for a single call site.
 *  @param {number} dateAdded */
function formatDateAdded(dateAdded) {
  return dateAdded ? new Date(dateAdded * 1000).toLocaleDateString() : t('trackMenu.notAvailable')
}
</script>

<template>
  <Transition name="track-menu">
    <div v-if="activeTrack" class="backdrop" @click="close">
      <div
        class="sheet"
        role="dialog"
        aria-modal="true"
        :aria-label="t('trackMenu.open')"
        @click.stop
      >
        <div class="sheet-header">
          <button
            v-if="step !== 'menu'"
            type="button"
            class="icon-button"
            :aria-label="t('trackMenu.back')"
            @click="backToMenu"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9">
              <path d="m16 5-7 7 7 7" />
            </svg>
          </button>
          <p class="sheet-title">
            {{
              step === 'menu'
                ? activeTrack.title
                : step === 'sound'
                  ? t('trackMenu.setSound')
                : step === 'details'
                  ? t('trackMenu.fileDetails')
                  : step === 'confirmDelete'
                    ? t('trackMenu.deleteFromDevice')
                    : step === 'sendToHa'
                      ? t('trackMenu.sendToHa')
                      : t('trackMenu.addToPlaylist')
            }}
          </p>
          <button
            type="button"
            class="icon-button"
            :aria-label="t('trackMenu.close')"
            @click="close"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9">
              <path d="M6 6l12 12M18 6 6 18" />
            </svg>
          </button>
        </div>

        <template v-if="step === 'menu'">
          <div class="menu-tiles">
          <button type="button" class="option" :class="{ on: isFavourite }" :disabled="busy" :aria-pressed="isFavourite" @click="onToggleFavourite">
            <span class="option-icon" aria-hidden="true">
              <svg
                viewBox="0 0 24 24"
                :fill="isFavourite ? 'currentColor' : 'none'"
                stroke="currentColor"
                stroke-width="1.7"
              >
                <path
                  d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z"
                />
              </svg>
            </span>
            <span class="option-label">
              {{ t('trackMenu.tileFavourite') }}
            </span>
          </button>

          <button type="button" class="option" :disabled="busy" @click="openPlaylistStep">
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M4 6h11M4 12h11M4 18h6" />
                <path d="M17 15v6M14 18h6" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.tilePlaylist') }}</span>
          </button>

          <button type="button" class="option" :disabled="busy" @click="onQueueAction('playNext')">
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M4 7h9M4 12h9M4 17h9M16 9v8M12 13h8" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.tilePlayNext') }}</span>
          </button>

          <button type="button" class="option" :disabled="busy" @click="onQueueAction('addToQueue')">
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M4 7h11M4 12h11M4 17h11M18 14v7M14.5 17.5h7" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.tileQueue') }}</span>
          </button>
          </div>
          <button
            v-if="queueIndex !== null"
            type="button"
            class="option danger-option"
            :disabled="busy"
            @click="onRemoveFromQueue"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M5 7h14M9 7V5h6v2M8 7l1 12h6l1-12M11 11v4M13 11v4" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.removeFromQueue') }}</span>
          </button>

          <button
            v-if="playlistId !== null"
            type="button"
            class="option danger-option"
            :disabled="busy"
            @click="onRemoveFromPlaylist"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M4 6h11M4 12h11M4 18h6M14 18h6" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.removeFromPlaylist') }}</span>
          </button>

          <button
            type="button"
            class="option"
            :disabled="busy"
            @click="step = 'sound'"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M18 8a6 6 0 1 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
                <path d="M13.73 21a2 2 0 0 1-3.46 0" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.setSound') }}</span>
            <span class="option-meta">{{ t('trackMenu.setSoundMeta') }}</span>
          </button>

          <button v-if="activeTrack.displayName !== undefined" type="button" class="option" :disabled="busy" @click="onCrop">
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <circle cx="6" cy="6.5" r="2.5" />
                <circle cx="6" cy="17.5" r="2.5" />
                <path d="M8.2 7.9 20 16M8.2 16.1 20 8" stroke-linecap="round" />
              </svg>
            </span>
            <span class="option-label">{{ t('crop.title') }}</span>
          </button>

          <button
            v-if="cast.hasToken.value && cast.haUrl.value"
            type="button"
            class="option"
            :disabled="busy"
            @click="openSendToHaStep"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M12 16V4m0 0-4.5 4.5M12 4l4.5 4.5" stroke-linecap="round" stroke-linejoin="round" />
                <path d="M4 15v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3" stroke-linecap="round" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.sendToHa') }}</span>
          </button>

          <button type="button" class="option" @click="openDetailsStep">
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <circle cx="12" cy="12" r="9" />
                <path d="M12 11v5M12 8h.01" stroke-linecap="round" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.detailsAndFolder') }}</span>
          </button>

          <button type="button" class="option" :disabled="busy" @click="openConfirmDeleteStep">
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M4 7h16M9 7V5a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2m2 0-.867 12.142A2 2 0 0 1 14.138 21H9.862a2 2 0 0 1-1.995-1.858L7 7" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.delete') }}</span>
          </button>
        </template>

        <template v-else-if="step === 'sound'">
          <button
            type="button"
            class="option"
            :disabled="busy"
            @click="onSetAsRingtone('ringtone')"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M18 8a6 6 0 1 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
                <path d="M13.73 21a2 2 0 0 1-3.46 0" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.ringtone') }}</span>
          </button>

          <button
            type="button"
            class="option"
            :disabled="busy"
            @click="onSetAsRingtone('notification')"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M18 8a6 6 0 1 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
                <path d="M13.73 21a2 2 0 0 1-3.46 0" />
                <circle cx="18" cy="6" r="3" fill="currentColor" stroke="none" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.notification') }}</span>
          </button>
        </template>

        <template v-else-if="step === 'confirmDelete'">
          <!-- A short "are you sure?" step, not a `.option` list — closer in spirit to the
               'playlist' step's inline "New playlist…" prompt (a message plus actions) than
               to 'details'' label/value `<dl>`, though it doesn't need to literally reuse
               either markup. -->
          <div class="confirm-delete">
            <p class="confirm-message">
              {{ t('trackMenu.confirmDelete', { name: activeTrack.displayName }) }}
            </p>
            <div class="confirm-actions">
              <button type="button" class="text-button" :disabled="busy" @click="backToMenu">
                {{ t('trackMenu.cancel') }}
              </button>
              <button
                type="button"
                class="text-button danger"
                :disabled="busy"
                @click="onDeleteFromDevice"
              >
                {{ t('trackMenu.delete') }}
              </button>
            </div>
          </div>
        </template>

        <template v-else-if="step === 'details'">
          <button type="button" class="option" @click="onViewInFolder">
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path
                  d="M3.5 7.5a2 2 0 0 1 2-2h3.2l2 2.2h7.8a2 2 0 0 1 2 2v8.3a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2v-10.5Z"
                />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.viewInFolder') }}</span>
          </button>
          <dl class="details-list">
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailTitle') }}</dt>
              <dd class="detail-value">{{ activeTrack.title }}</dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailArtist') }}</dt>
              <dd class="detail-value">{{ activeTrack.artist ?? t('trackMenu.notAvailable') }}</dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailAlbum') }}</dt>
              <dd class="detail-value">{{ activeTrack.album ?? t('trackMenu.notAvailable') }}</dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailAlbumArtist') }}</dt>
              <dd class="detail-value">
                {{ activeTrack.albumArtist ?? t('trackMenu.notAvailable') }}
              </dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailTrackNumber') }}</dt>
              <dd class="detail-value">
                {{ activeTrack.trackNumber ?? t('trackMenu.notAvailable') }}
              </dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailYear') }}</dt>
              <dd class="detail-value">{{ activeTrack.year ?? t('trackMenu.notAvailable') }}</dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailDuration') }}</dt>
              <dd class="detail-value">{{ formatMs(activeTrack.durationMs) }}</dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailSize') }}</dt>
              <dd class="detail-value">
                {{ formatBytes(activeTrack.size) || t('trackMenu.notAvailable') }}
              </dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailDateAdded') }}</dt>
              <dd class="detail-value">{{ formatDateAdded(activeTrack.dateAdded) }}</dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailFolder') }}</dt>
              <dd class="detail-value">{{ activeTrack.folder || t('trackMenu.notAvailable') }}</dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailMimeType') }}</dt>
              <dd class="detail-value">
                {{ activeTrack.mimeType ?? t('trackMenu.unknownFormat') }}
              </dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailPath') }}</dt>
              <dd class="detail-value">
                {{
                  fileDetailsLoading
                    ? t('trackMenu.detailLoading')
                    : (fileDetails?.absolutePath ?? t('trackMenu.notAvailable'))
                }}
              </dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailBitrate') }}</dt>
              <dd class="detail-value">
                {{
                  fileDetailsLoading ? t('trackMenu.detailLoading') : formatBitrate(fileDetails?.bitrate)
                }}
              </dd>
            </div>
            <div class="detail-row">
              <dt class="detail-label">{{ t('trackMenu.detailSampleRate') }}</dt>
              <dd class="detail-value">
                {{
                  fileDetailsLoading
                    ? t('trackMenu.detailLoading')
                    : formatSampleRate(fileDetails?.sampleRate)
                }}
              </dd>
            </div>
          </dl>
        </template>

        <template v-else-if="step === 'sendToHa'">
          <div v-if="sendingToHaFolder || cast.uploading.value" class="ha-sending-banner" role="status">
            <span class="ha-spinner" aria-hidden="true" />
            <span>{{ sendingToHaFolder ? t('trackMenu.sendToHaSending', { folder: sendingToHaFolder }) : t('playlists.sendToHaProgressNoTitle', { done: cast.uploadProgress.value?.done ?? 0, total: cast.uploadProgress.value?.total ?? 1 }) }}</span>
          </div>

          <p v-if="haFoldersLoading" class="ha-folder-state">{{ t('trackMenu.sendToHaLoading') }}</p>
          <p v-else-if="cast.haFolders.value.length === 0" class="ha-folder-state">{{ t('trackMenu.sendToHaNoFolders') }}</p>

          <button
            v-for="folder in cast.haFolders.value"
            :key="folder.id"
            type="button"
            class="option"
            :disabled="busy || cast.uploading.value"
            @click="onSendToHaFolder(folder)"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M3.5 7.5a2 2 0 0 1 2-2h3.2l2 2.2h7.8a2 2 0 0 1 2 2v8.3a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2v-10.5Z" />
              </svg>
            </span>
            <span class="option-label">{{ folder.label }}</span>
          </button>

          <button
            v-if="!creatingHaFolder"
            type="button"
            class="option"
            :disabled="busy || cast.uploading.value"
            @click="creatingHaFolder = true"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M12 5v14M5 12h14" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.newHaFolder') }}</span>
          </button>

          <form v-else class="new-playlist-form" @submit.prevent="onCreateAndSendToHa">
            <input
              ref="newHaFolderInput"
              v-model="newHaFolderName"
              type="text"
              class="new-playlist-input"
              :placeholder="t('trackMenu.newHaFolderPlaceholder')"
              :aria-label="t('trackMenu.newHaFolderPlaceholder')"
              :disabled="busy || cast.uploading.value"
            />
            <div class="new-playlist-actions">
              <button
                type="button"
                class="text-button"
                :disabled="busy || cast.uploading.value"
                @click="cancelNewHaFolder"
              >
                {{ t('trackMenu.cancel') }}
              </button>
              <button
                type="submit"
                class="text-button primary"
                :disabled="busy || cast.uploading.value || !newHaFolderName.trim()"
              >
                {{ t('trackMenu.sendToHaCreateAndSend') }}
              </button>
            </div>
          </form>
        </template>

        <template v-else>
          <button
            v-for="playlist in playlists"
            :key="playlist.id"
            type="button"
            class="option"
            :disabled="busy"
            @click="onAddToExisting(playlist)"
          >
            <span class="option-label">{{ playlist.name }}</span>
            <span class="option-meta">
              {{ t('trackMenu.playlistTrackCount', { count: playlist.count }) }}
            </span>
          </button>

          <button
            v-if="!creatingPlaylist"
            type="button"
            class="option"
            @click="creatingPlaylist = true"
          >
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M12 5v14M5 12h14" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.newPlaylist') }}</span>
          </button>

          <form v-else class="new-playlist-form" @submit.prevent="onCreateAndAdd">
            <input
              ref="newPlaylistInput"
              v-model="newPlaylistName"
              type="text"
              class="new-playlist-input"
              :placeholder="t('trackMenu.newPlaylistPlaceholder')"
              :aria-label="t('trackMenu.newPlaylistPlaceholder')"
              :disabled="busy"
            />
            <div class="new-playlist-actions">
              <button
                type="button"
                class="text-button"
                :disabled="busy"
                @click="cancelNewPlaylist"
              >
                {{ t('trackMenu.cancel') }}
              </button>
              <button
                type="submit"
                class="text-button primary"
                :disabled="busy || !newPlaylistName.trim()"
              >
                {{ t('trackMenu.createAndAdd') }}
              </button>
            </div>
          </form>
        </template>

        <p v-if="notice" class="notice" :class="notice.kind" role="status">{{ notice.text }}</p>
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
  max-height: 80vh;
  overflow-y: auto;
  background: var(--surface-1);
  border-top: 1px solid var(--border);
  border-radius: 0.9rem 0.9rem 0 0;
  padding: 0.5rem 0 calc(var(--safe-bottom) + 0.5rem);
}

.track-menu-enter-active,
.track-menu-leave-active {
  transition: opacity 0.2s ease;
}

.track-menu-enter-from,
.track-menu-leave-to {
  opacity: 0;
}

.sheet {
  transition: transform 0.22s ease;
}

.track-menu-enter-from .sheet,
.track-menu-leave-to .sheet {
  transform: translateY(100%);
}

/* Vestibular disorders are a real accessibility need, and the slide/fade here is pure
   decoration — the sheet's presence already says everything the motion does. Mirrors
   MiniPlayer.vue's `.art` rule: motion off entirely, not merely shortened. */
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
  padding: 0.4rem 0.5rem 0.6rem;
}

.sheet-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  padding: 0 0.2rem;
  font-size: 0.95rem;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* Same secondary icon-button idiom as TrackRow.vue's `.row-menu` / Now Playing's
   `.icon-button`: 2.4rem box, transparent, muted, no `:active` fill. */
.icon-button {
  flex-shrink: 0;
  width: 2.4rem;
  height: 2.4rem;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
}

.icon-button svg {
  width: 1.3rem;
  height: 1.3rem;
}

/* Shared action shape. The playlist-picker step remains a conventional row list; the main
   menu below turns the same semantic buttons into compact, touch-friendly tiles. */
.option {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  width: 100%;
  min-height: 2.6rem;
  padding: 0.75rem 1rem;
  background: transparent;
  border: 0;
  text-align: left;
  font-size: 0.92rem;
}

.option:active {
  background: var(--surface-2);
}

.option:disabled {
  opacity: 0.5;
}

.option-icon {
  flex-shrink: 0;
  display: grid;
  place-items: center;
  width: 1.5rem;
  height: 1.5rem;
  color: var(--text-muted);
}

.option-icon svg {
  width: 100%;
  height: 100%;
}

.option-label {
  flex: 1;
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.option-meta {
  flex-shrink: 0;
  font-size: 0.78rem;
  color: var(--text-muted);
}

.menu-tiles {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 0.5rem;
  padding: 0.25rem 0.75rem 0.75rem;
  margin-bottom: 0.4rem;
  border-bottom: 1px solid var(--border);
}

.menu-tiles .option {
  min-height: 5.9rem;
  padding: 0.6rem 0.1rem;
  flex-direction: column;
  justify-content: center;
  gap: 0.45rem;
  border: 1px solid var(--border);
  border-radius: 0.65rem;
  background: var(--surface-2);
  text-align: center;
}

.menu-tiles .option.on,
.menu-tiles .option.on .option-icon {
  color: var(--accent);
}

.menu-tiles .option:active {
  background: var(--accent-soft);
}

.menu-tiles .option-icon {
  width: 1.65rem;
  height: 1.65rem;
}

.menu-tiles .option-label {
  flex: initial;
  width: 100%;
  min-height: 2.15em;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  white-space: normal;
  font-size: 0.74rem;
  line-height: 1.15;
}

.menu-tiles .danger-option {
  color: var(--danger);
  border-color: color-mix(in srgb, var(--danger) 35%, var(--border));
}

.menu-tiles .danger-option .option-icon {
  color: var(--danger);
}

/* The details step isn't a list of tappable actions like `.option` above, so it gets its own
   label/value row shape instead of being forced into that button markup. `<dl>` because this
   genuinely is a set of term/description pairs, not a list of items. */
.details-list {
  margin: 0;
  padding: 0.25rem 1rem 0.5rem;
}

.detail-row {
  display: flex;
  align-items: baseline;
  gap: 0.75rem;
  padding: 0.5rem 0;
  border-bottom: 1px solid var(--border);
}

.detail-row:last-child {
  border-bottom: 0;
}

.detail-label {
  flex-shrink: 0;
  width: 40%;
  margin: 0;
  font-size: 0.82rem;
  color: var(--text-muted);
}

.detail-value {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 0.88rem;
  overflow-wrap: break-word;
  text-align: right;
}

/* Same "message plus actions" shape as `.new-playlist-form` below, not the `.option` list or
   the `.details-list` `<dl>` — this step is neither a list of tappable actions nor a set of
   label/value pairs, just a short prompt with two buttons. */
.confirm-delete {
  padding: 0.5rem 1rem 0.25rem;
}

.confirm-message {
  margin: 0 0 0.6rem;
  font-size: 0.9rem;
  line-height: 1.4;
}

.confirm-actions {
  display: flex;
  justify-content: flex-end;
  gap: 0.5rem;
}

.new-playlist-form {
  padding: 0.5rem 1rem 0.25rem;
}

/* The app's only other text input (LibraryView.vue's `.search`/`.search-input`) is a
   pill; this one borrows the same border/radius/focus tokens so it reads as the same
   control family instead of a one-off. */
.new-playlist-input {
  width: 100%;
  padding: 0.6rem 0.75rem;
  background: var(--surface-2);
  border: 1px solid var(--border);
  border-radius: 0.6rem;
  color: var(--text);
  font: inherit;
  font-size: 0.9rem;
  user-select: text;
  -webkit-user-select: text;
}

.ha-sending-banner {
  display: flex;
  align-items: center;
  gap: 0.6rem;
  margin: 0.25rem 1rem 0.5rem;
  padding: 0.6rem 0.75rem;
  background: var(--surface-2);
  border: 1px solid var(--border);
  border-radius: 0.55rem;
  color: var(--text);
  font-size: 0.85rem;
  line-height: 1.35;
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

.ha-folder-state {
  margin: 0.25rem 1rem 0.5rem;
  font-size: 0.85rem;
  color: var(--text-muted);
}

.new-playlist-input:focus {
  outline: none;
  border-color: var(--accent);
}

.new-playlist-actions {
  display: flex;
  justify-content: flex-end;
  gap: 0.5rem;
  margin-top: 0.6rem;
}

.text-button {
  padding: 0.5rem 0.75rem;
  border-radius: 0.5rem;
  border: 0;
  background: transparent;
  color: var(--text-muted);
  font-size: 0.85rem;
}

.text-button.primary {
  color: var(--on-accent);
  background: var(--accent);
}

/* Same --danger/--danger-soft pairing `.notice.error` below already uses for this app's one
   other danger-coloured surface, not a new colour invented for this button. */
.text-button.danger {
  color: var(--danger);
  background: var(--danger-soft);
}

.text-button:disabled {
  opacity: 0.5;
}

.notice {
  margin: 0.4rem 1rem 0.2rem;
  padding: 0.55rem 0.7rem;
  border-radius: 0.5rem;
  font-size: 0.8rem;
  line-height: 1.4;
}

.notice.success {
  color: var(--success);
  background: var(--accent-soft);
}

.notice.info {
  color: var(--text-muted);
  background: var(--surface-2);
}

.notice.error {
  color: var(--danger);
  background: var(--danger-soft);
}
</style>
