<script setup>
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from '../i18n'
import { useLibrary } from '../composables/useLibrary'
import { usePlayer } from '../composables/usePlayer'
import { useCast } from '../composables/useCast'
import { useTrackMenu } from '../composables/useTrackMenu'
import { useVerticalDismiss } from '../composables/useVerticalDismiss'
import { useHorizontalSwipe } from '../composables/useHorizontalSwipe'
import TrackMenu from '../components/TrackMenu.vue'
import { formatMs } from '../utils/format'
// `expandFolder`/`tab` are T13's module-scope shared state (FolderList.vue/LibraryView.vue),
// not a component import — same pattern PlaylistView.vue already uses for this exact
// cross-view navigation. This file only reads/writes that shared state; it does not touch
// either file (Must NOT Do).
import { expandFolder } from '../components/FolderList.vue'
import { tab as libraryTab } from '../views/LibraryView.vue'

const router = useRouter()
const { t } = useI18n()
const player = usePlayer()
const cast = useCast()
const { trackByUri, artwork, loadArtwork } = useLibrary()
const { openTrackMenu } = useTrackMenu()

/** Repeat cycles the way every music player does: none → whole queue → this track. */
const REPEAT_CYCLE = { off: 'all', all: 'one', one: 'off' }

const track = computed(() => (player.uri.value ? trackByUri.value.get(player.uri.value) : undefined))

watch(
  track,
  (value) => {
    if (value) loadArtwork(value.id)
  },
  { immediate: true },
)

const cover = computed(() => (track.value ? artwork.value[track.value.id] : null))
const title = computed(() => player.title.value || track.value?.title || t('nowPlaying.unknownTitle'))
const artist = computed(() => player.artist.value || track.value?.artist || t('nowPlaying.unknownArtist'))
const album = computed(() => track.value?.album || t('nowPlaying.unknownAlbum'))

/*
 * The ONLY local state on this screen, and only for the duration of a drag: the thumb
 * has to follow the finger, and the interpolated position would otherwise yank it back
 * four times a second. Everything else — including which icon the repeat button shows —
 * renders from the snapshot, so a resume after the WebView was destroyed rebuilds this
 * screen from the native truth rather than from anything remembered here.
 */
const dragging = ref(false)
const dragValue = ref(0)

const sliderValue = computed(() => (dragging.value ? dragValue.value : player.displayPosition.value))
/**
 * How much of the seek track is behind the thumb, as a percentage. Fed to the track as a
 * custom property because a range input's fill is not a thing CSS gives you: the track
 * pseudo-element uncovers this much of the full-width sweep itself.
 */
const progressFill = computed(() => {
  const total = player.duration.value
  if (!total) return 0
  return Math.min(100, (sliderValue.value / total) * 100)
})
const elapsedLabel = computed(() => formatMs(sliderValue.value))
const remainingLabel = computed(() =>
  player.duration.value ? `-${formatMs(player.duration.value - sliderValue.value)}` : '--:--',
)

/** @param {Event} event */
function onSeekInput(event) {
  dragging.value = true
  dragValue.value = Number(event.target.value)
}

/** @param {Event} event */
function onSeekCommit(event) {
  const positionMs = Number(event.target.value)
  dragging.value = false
  player.seek(positionMs)
}

function toggle() {
  if (player.isPlaying.value) player.pause()
  else player.resume()
}

function cycleRepeat() {
  player.setRepeatMode(REPEAT_CYCLE[player.repeatMode.value] ?? 'all')
}

const showCastButton = computed(
  () => cast.outputTarget.value === 'h30' || (cast.hasToken.value && Boolean(cast.haUrl.value)),
)

const volDragging = ref(false)
const volDragValue = ref(0)

const volumeMax = computed(() => (cast.maxVolume.value > 0 ? cast.maxVolume.value : 100))
const volumeSliderValue = computed(() => (volDragging.value ? volDragValue.value : cast.volume.value))
const volumeFill = computed(() =>
  volumeMax.value > 0 ? Math.min(100, (volumeSliderValue.value / volumeMax.value) * 100) : 0,
)

function volumeToLevel(raw) {
  if (cast.maxVolume.value <= 0) return 0
  return Math.max(0, Math.min(1, raw / cast.maxVolume.value))
}

function onVolumeInput(event) {
  volDragging.value = true
  volDragValue.value = Number(event.target.value)
  cast.setVolume(volumeToLevel(volDragValue.value))
}

function onVolumeChange(event) {
  const val = Number(event.target.value)
  volDragging.value = false
  cast.setVolume(volumeToLevel(val))
}

/*
 * Same cross-view navigation PlaylistView.vue already does — copied its shape rather
 * than inventing a second one. `track` is the emit payload TrackMenu.vue hands us, not
 * this screen's own `track` computed above: the player may have moved on to a different
 * uri by the time the user taps this, but the sheet was open for a specific track object
 * and that is the one whose folder should open. `track.folder === ''` is a real group key
 * (confirmed against `useLibrary.js`'s `groupBy('folder', '')`, same as PlaylistView/
 * LibraryView), not a case needing special handling.
 *
 * TrackMenu.vue closes the sheet itself before emitting `view-in-folder` (see its own
 * onViewInFolder), so nothing here calls `closeTrackMenu()` — that already happened by
 * the time this runs. `expandFolder`/`libraryTab` are set synchronously, immediately
 * before the (async) navigation, so `/library` mounts with both already applied: no
 * ordering gap where the Folders tab would render, then flip.
 * @param {import('../plugins/player').PlayerTrack} track
 */
function onViewInFolder(track) {
  expandFolder(track.folder)
  libraryTab.value = 'folders'
  router.push('/library')
}

const page = ref(null)
const artArea = ref(null)

useHorizontalSwipe(artArea, {
  onSwipe: (direction) => {
    if (direction === 'left') {
      player.next()
    } else if (direction === 'right') {
      player.previous()
    }
  },
})

/*
 * The back button at line 84 stays the primary way to leave this screen; this is an
 * additional path to the same `router.back()`, not a replacement. `offset` and
 * `sheetDragging` are presentation-only (how far the sheet currently sits below its rest
 * position, and whether it is being dragged right now) and live in the composable, not
 * here — nothing about this gesture becomes a second source of playback truth. Renamed
 * at the destructure (the composable's own `dragging` return stays as-is) because the
 * seek bar above already owns the identifier `dragging` for its own, unrelated drag
 * state — the two never read or write each other. Since the view is unmounted on every
 * navigation away from it (the MiniPlayer, not this component, stays alive), a fresh
 * mount always gets a fresh ref at 0 — there is no stale offset to reset explicitly.
 */
const { offset, dragging: sheetDragging } = useVerticalDismiss(page, {
  onDismiss: () => router.back(),
  // '.backdrop' is TrackMenu.vue's own root element (its `<Transition>` renders nothing
  // else at the top level). It is mounted as a DOM descendant of `.page` below, so
  // without this a touch starting anywhere inside the sheet — scrolling the
  // add-to-playlist list, or just a stray swipe on it — would bubble up to this
  // listener and drag the Now Playing screen out from underneath the sheet that is
  // supposed to be sitting on top of it.
  ignore: '.seek-input, .vol-range, .icon-button, .play, .backdrop',
})
</script>

<template>
  <section
    ref="page"
    class="page"
    :class="{ dragging: sheetDragging }"
    :style="{ transform: offset ? `translateY(${offset}px)` : undefined }"
  >
    <header class="bar">
      <button type="button" class="icon-button" @click="router.back()">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9">
          <path d="m6 9.5 6 6 6-6" />
        </svg>
      </button>
      <span class="bar-title">{{ t('nowPlaying.title') }}</span>
      <!-- `track` is undefined both when nothing is loaded (the `v-else="empty"` state
           below) and when the player is sitting on a uri the library never indexed (a
           real possibility — see `track`'s own comment above). TrackMenu needs a real
           track object (`track.uri`/`track.title`, its own path derivation), so there is
           nothing useful this button could open in that case. Disabled rather than
           hidden: it keeps this header's width/centering exactly as `.bar-spacer` already
           reserved it (no layout shift when a track loads), and disabled-but-visible is
           this app's own idiom for "not applicable right now" (TrackMenu.vue's own
           `.option:disabled` during a busy round trip). -->
      <div class="bar-actions">
        <button
          v-if="showCastButton"
          type="button"
          class="icon-button"
          :class="{ on: cast.outputTarget.value === 'h30' }"
          :aria-label="t('cast.toggleAria')"
          :aria-pressed="cast.outputTarget.value === 'h30'"
          @click="cast.toggleOutputTarget()"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
            <path d="M2 16.1A5 5 0 0 1 5.9 20M2 12.05A9 9 0 0 1 9.95 20M2 8V6a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-6" />
            <line x1="2" y1="20" x2="2.01" y2="20" stroke-width="2.5" stroke-linecap="round" />
          </svg>
        </button>
        <button type="button" class="icon-button" :aria-label="t('queue.title')" @click="router.push('/queue')">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
            <path d="M5 6h14M5 12h14M5 18h14" />
            <path d="M3 6h.01M3 12h.01M3 18h.01" stroke-width="3" stroke-linecap="round" />
          </svg>
        </button>
        <button
          type="button"
          class="icon-button"
          :disabled="!track"
          :aria-label="t('trackMenu.open')"
          @click="openTrackMenu(track)"
        >
          <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
            <circle cx="12" cy="5" r="1.7" />
            <circle cx="12" cy="12" r="1.7" />
            <circle cx="12" cy="19" r="1.7" />
          </svg>
        </button>
      </div>
    </header>

    <template v-if="player.mediaId.value">
      <div ref="artArea" class="art">
        <img v-if="cover" class="art-image" :src="cover" :alt="album" />
        <span v-else class="art-placeholder" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.1">
            <circle cx="12" cy="12" r="8.4" />
            <circle cx="12" cy="12" r="2" />
          </svg>
        </span>
      </div>

      <div class="meta">
        <h1 class="title">{{ title }}</h1>
        <p class="artist">{{ artist }}</p>
        <p class="album">{{ album }}</p>
      </div>

      <div class="seek">
        <input
          class="seek-input"
          type="range"
          min="0"
          :max="player.duration.value || 0"
          step="1000"
          :value="sliderValue"
          :style="{ '--progress-fill': `${progressFill}%` }"
          :aria-label="t('player.seek')"
          @input="onSeekInput"
          @change="onSeekCommit"
        />
        <div class="times">
          <span>{{ elapsedLabel }}</span>
          <span>{{ remainingLabel }}</span>
        </div>
      </div>

      <div class="transport">
        <button
          type="button"
          class="icon-button shuffle"
          :class="{ on: player.shuffleModeEnabled.value }"
          :aria-label="t('player.shuffle')"
          :aria-pressed="player.shuffleModeEnabled.value"
          @click="player.setShuffle(!player.shuffleModeEnabled.value)"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <path d="M16 4.5 19.5 8 16 11.5M4 8h4.2c1.4 0 2.7.7 3.4 2l3.2 5c.7 1.2 2 2 3.4 2h2.3" />
            <path d="M16 12.5 19.5 16 16 19.5M4 16h4.2c1.4 0 2.7-.7 3.4-2" />
          </svg>
        </button>

        <button
          type="button"
          class="icon-button"
          :aria-label="t('player.previous')"
          @click="player.previous()"
        >
          <svg viewBox="0 0 24 24" fill="currentColor">
            <rect x="5" y="5.5" width="2.6" height="13" rx="1" />
            <path d="M19 6.6v10.8c0 .9-1 1.4-1.7 1L9 13c-.7-.4-.7-1.4 0-1.8l8.3-5.5c.7-.5 1.7 0 1.7.9Z" />
          </svg>
        </button>

        <button
          type="button"
          class="play"
          :aria-label="player.isPlaying.value ? t('player.pause') : t('player.play')"
          @click="toggle"
        >
          <svg v-if="player.isPlaying.value" viewBox="0 0 24 24" fill="currentColor">
            <rect x="6.5" y="4.5" width="3.8" height="15" rx="1.2" />
            <rect x="13.7" y="4.5" width="3.8" height="15" rx="1.2" />
          </svg>
          <svg v-else viewBox="0 0 24 24" fill="currentColor">
            <path d="M8 4.9c0-.9 1-1.5 1.8-1.1l9.4 7.1c.7.4.7 1.5 0 1.9L9.8 20.2c-.8.5-1.8-.1-1.8-1V4.9Z" />
          </svg>
        </button>

        <button
          type="button"
          class="icon-button"
          :aria-label="t('player.next')"
          @click="player.next()"
        >
          <svg viewBox="0 0 24 24" fill="currentColor">
            <path d="M5 6.6v10.8c0 .9 1 1.4 1.7 1L15 13c.7-.4.7-1.4 0-1.8L6.7 5.7C6 5.2 5 5.7 5 6.6Z" />
            <rect x="16.4" y="5.5" width="2.6" height="13" rx="1" />
          </svg>
        </button>

        <button
          type="button"
          class="icon-button repeat"
          :class="{ on: player.repeatMode.value !== 'off' }"
          :aria-label="t(`player.repeat.${player.repeatMode.value}`)"
          @click="cycleRepeat"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <path d="M7 6h10a3 3 0 0 1 3 3v1M17 18H7a3 3 0 0 1-3-3v-1" />
            <path d="m9.5 3.5-2.6 2.6 2.6 2.6M14.5 20.5l2.6-2.6-2.6-2.6" />
          </svg>
          <!-- The "one" state needs to be distinguishable from "all" at a glance;
               the badge is cheaper to read than a second arrow glyph. -->
          <span v-if="player.repeatMode.value === 'one'" class="badge">1</span>
        </button>
      </div>
    </template>

    <div v-else class="empty">
      <p class="empty-title">{{ t('nowPlaying.empty.title') }}</p>
      <p class="hint">{{ t('nowPlaying.empty.body') }}</p>
    </div>

    <div v-if="cast.outputTarget.value === 'h30'" class="h30-volume-card">
      <div class="h30-volume-top">
        <span class="h30-speaker-tag">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" aria-hidden="true">
            <rect x="5" y="3" width="14" height="18" rx="2.5" />
            <circle cx="12" cy="14" r="3.5" />
            <circle cx="12" cy="7.2" r="1" fill="currentColor" />
          </svg>
          {{ t('cast.h30') }}
        </span>
        <span class="h30-bt-pill" :class="cast.btConnected.value ? 'ok' : 'off'">
          {{ cast.btConnected.value ? t('cast.btOk') : t('cast.btOff') }}
        </span>
      </div>
      <div class="vol-slider-row">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
          <path d="M11 5 6 9H3v6h3l5 4V5Z" />
          <path d="M15.5 8.5a5 5 0 0 1 0 7" />
        </svg>
        <input
          type="range"
          class="vol-range"
          min="0"
          :max="volumeMax"
          step="1"
          :value="volumeSliderValue"
          :disabled="cast.maxVolume.value <= 0"
          :style="{ '--vol-fill': `${volumeFill}%` }"
          :aria-label="t('cast.h30Volume')"
          @input="onVolumeInput"
          @change="onVolumeChange"
        />
        <span class="h30-vol-val">
          {{ cast.maxVolume.value > 0 ? `${volumeSliderValue}/${cast.maxVolume.value}` : '—' }}
        </span>
      </div>
      <p v-if="cast.castError.value" class="h30-error" role="status">{{ cast.castError.value }}</p>
    </div>

    <!-- Per T8's MOUNTING RECIPE: renders nothing (`v-if="activeTrack"` at its own root)
         until `openTrackMenu` above opens it, so its placement here doesn't affect this
         screen's layout. It DOES sit inside `.page`'s DOM subtree though, which is why
         its root is in `useVerticalDismiss`'s `ignore` list above. -->
    <TrackMenu @view-in-folder="onViewInFolder" />
  </section>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  padding: calc(var(--safe-top) + 0.6rem) 1.25rem 1.25rem;
  min-height: 100%;
  /* Settles back to translateY(0) after a drag that didn't cross the dismiss threshold.
     No transition while the finger is still down (below) — otherwise the sheet lags
     behind the touch instead of following it. */
  transition: transform 0.2s ease-out;
}

.page.dragging {
  transition: none;
}

/* Vestibular disorders are a real accessibility need, and this settle animation is
   decoration: the drag itself already communicated the state change. */
@media (prefers-reduced-motion: reduce) {
  .page {
    transition: none;
  }
}

.bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.bar-actions { display: flex; align-items: center; }

.bar-title {
  font-size: 0.72rem;
  letter-spacing: 0.09em;
  text-transform: uppercase;
  color: var(--text-muted);
}

.icon-button {
  width: 2.4rem;
  height: 2.4rem;
  display: grid;
  place-items: center;
  position: relative;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
}

.icon-button svg {
  width: 1.5rem;
  height: 1.5rem;
}

.icon-button.on {
  color: var(--accent);
}

/* Same "not applicable right now" idiom as TrackMenu.vue's `.option:disabled` — no new
   state colour invented for it. */
.icon-button:disabled {
  opacity: 0.5;
}

.badge {
  position: absolute;
  right: 0.15rem;
  bottom: 0.15rem;
  font-size: 0.6rem;
  line-height: 1;
  padding: 0.1rem 0.2rem;
  border-radius: 0.3rem;
  background: var(--accent);
  color: var(--on-accent);
}

.art {
  width: 100%;
  aspect-ratio: 1;
  /* Keeps the whole screen usable on a short device without scrolling. */
  max-height: 46vh;
  margin: 0 auto;
  border-radius: 1rem;
  overflow: hidden;
  background: var(--surface-2);
  border: 1px solid var(--border);
}

.art-image {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.art-placeholder {
  display: grid;
  place-items: center;
  width: 100%;
  height: 100%;
  background: linear-gradient(150deg, var(--surface-2), var(--accent-soft));
  color: var(--accent);
}

.art-placeholder svg {
  width: 40%;
  height: 40%;
  opacity: 0.8;
}

.meta {
  text-align: center;
}

/*
 * Long names are the norm in a local library — MediaStore falls back to the file name, which
 * is often one unbroken string with no spaces to break at. Two things follow, and both are
 * needed: `overflow-wrap: anywhere` so such a string cannot push the layout sideways, and a
 * hard line budget so it cannot push the transport controls off the bottom of the screen
 * either (an unclamped title took three lines on a 360px viewport and the play button went
 * below the fold).
 */
.title {
  font-family: var(--font-display);
  font-size: 1.3rem;
  margin: 0;
  line-height: 1.25;
  overflow-wrap: anywhere;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  overflow: hidden;
}

.artist,
.album {
  /* One line each: on this screen they are context for the title, not the subject. */
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.artist {
  margin: 0.25rem 0 0;
  font-size: 0.9rem;
}

.album {
  margin: 0.1rem 0 0;
  font-size: 0.78rem;
  color: var(--text-muted);
}

.seek {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
}

.seek-input {
  appearance: none;
  width: 100%;
  height: 1.2rem;
  background: transparent;
}

.seek-input::-webkit-slider-runnable-track {
  height: 0.28rem;
  border-radius: 999px;
  /*
   * A full-width green -> yellow -> red sweep with only the elapsed part uncovered.
   * `--progress-fill` is set on the input itself and inherits in here — a range input
   * gives no ::fill pseudo-element in Chromium, so the track paints its own.
   */
  /*
   * Two layers, no masks: the FIRST layer paints on TOP and is transparent up to
   * `--progress-fill`, then the empty-track colour — so the full-width sweep underneath
   * shows through exactly as far as playback has got. `--progress-fill` has to be read in
   * a normal property like this one, not from inside a custom property (see src/style.css).
   */
  background:
    linear-gradient(
        90deg,
        transparent 0 var(--progress-fill, 0%),
        var(--surface-2) var(--progress-fill, 0%) 100%
      ),
    var(--progress-gradient);
}

.seek-input::-webkit-slider-thumb {
  appearance: none;
  width: 0.85rem;
  height: 0.85rem;
  margin-top: -0.28rem;
  border-radius: 50%;
  background: var(--text);
}

.times {
  display: flex;
  justify-content: space-between;
  font-size: 0.72rem;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.transport {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.4rem;
  margin-top: auto;
  padding-top: 0.5rem;
}

.play {
  width: 3.9rem;
  height: 3.9rem;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 50%;
  background: var(--accent);
  color: var(--on-accent);
}

.play svg {
  width: 1.9rem;
  height: 1.9rem;
}

.empty {
  margin: auto 0;
  text-align: center;
}

.empty-title {
  margin: 0 0 0.3rem;
  font-family: var(--font-display);
  font-size: 1.1rem;
}

.hint {
  margin: 0;
  color: var(--text-muted);
  font-size: 0.85rem;
  line-height: 1.45;
}

.h30-volume-card {
  background: var(--surface-1);
  border: 1px solid var(--border);
  border-radius: 0.85rem;
  padding: 0.65rem 0.85rem;
  display: flex;
  flex-direction: column;
  gap: 0.45rem;
}

.h30-volume-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.5rem;
}

.h30-speaker-tag {
  display: inline-flex;
  align-items: center;
  gap: 0.4rem;
  font-size: 0.78rem;
  font-weight: 600;
  color: var(--accent);
}

.h30-speaker-tag svg {
  width: 0.95rem;
  height: 0.95rem;
}

.h30-bt-pill {
  font-size: 0.72rem;
  font-weight: 600;
  padding: 0.16rem 0.5rem;
  border-radius: 999px;
}

.h30-bt-pill.ok {
  background: var(--accent-soft);
  color: var(--accent);
}

.h30-bt-pill.off {
  background: var(--surface-2);
  color: var(--text-muted);
}

.vol-slider-row {
  display: flex;
  align-items: center;
  gap: 0.55rem;
}

.vol-slider-row svg {
  width: 1.05rem;
  height: 1.05rem;
  color: var(--text-muted);
  flex-shrink: 0;
}

.vol-range {
  -webkit-appearance: none;
  appearance: none;
  flex: 1;
  min-width: 0;
  height: 1.2rem;
  background: transparent;
}

.vol-range::-webkit-slider-runnable-track {
  height: 0.28rem;
  border-radius: 999px;
  background: linear-gradient(
    90deg,
    var(--accent) 0 var(--vol-fill, 0%),
    var(--surface-2) var(--vol-fill, 0%) 100%
  );
}

.vol-range::-webkit-slider-thumb {
  -webkit-appearance: none;
  appearance: none;
  width: 0.85rem;
  height: 0.85rem;
  margin-top: -0.28rem;
  border-radius: 50%;
  background: var(--text);
}

.vol-range:disabled {
  opacity: 0.5;
}

.h30-vol-val {
  font-size: 0.76rem;
  font-weight: 600;
  color: var(--text);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.h30-error {
  margin: 0;
  padding: 0.4rem 0.55rem;
  border-radius: 0.45rem;
  background: var(--danger-soft);
  color: var(--danger);
  font-size: 0.76rem;
  line-height: 1.35;
}
</style>
