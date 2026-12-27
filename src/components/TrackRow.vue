<script setup>
import { computed } from 'vue'
import { useI18n } from '../i18n'
import { useLibrary } from '../composables/useLibrary'
import { useListMode } from '../composables/useListMode'
import { formatMs } from '../utils/format'

const props = defineProps({
  track: { type: Object, required: true },
  /** True for the track the player is currently sitting on (playing or paused). */
  active: { type: Boolean, default: false },
  playing: { type: Boolean, default: false },
  selectKey: { type: [Number, String], default: null },
  editable: { type: Boolean, default: true },
})

const emit = defineEmits(['select', 'options'])

const { t } = useI18n()
const { artwork } = useLibrary()

/*
 * The row shows the track's own cover, the same one the mini-player and Now Playing
 * show. It does NOT fetch it: the `data-track-id` on the root is picked up by the
 * list's `useLazyArtwork` observer, which loads covers as rows scroll into view.
 * Until then — and forever, for a track with no embedded art — this is null and the
 * token placeholder renders instead. `undefined` (not asked yet) and `null` (asked,
 * has none) deliberately look the same here.
 */
const cover = computed(() => artwork.value[props.track.id] ?? null)

const { mode, selecting, selected, toggleSelected } = useListMode()
const key = computed(() => props.selectKey ?? props.track.id)
const checked = computed(() => selected.has(key.value))
const locked = computed(() => !props.editable && mode.value !== null)

function onMain() {
  if (mode.value === null) emit('select', props.track)
  else if (selecting.value && props.editable) toggleSelected(key.value, props.track)
}

function onMenu() {
  if (mode.value === null) emit('options', props.track)
  else onMain()
}
</script>

<template>
  <!-- The row now holds TWO independently tappable buttons (play the track, open its
       options), and nesting one button inside another is invalid HTML — the inner one is
       unreachable by assistive tech, since focus/activation on a nested interactive
       element is undefined. So the root is a plain div and each control is its own
       sibling button. `data-track-id` moves here (not onto `.row-main`) because this is
       "the row" that `useLazyArtwork`'s observer means to watch — it still spans the
       row's full width, so the intersection it reports is unchanged. -->
  <div class="row track-row" :class="{ active: props.active, checked, locked }" :data-track-id="props.track.id">
    <button type="button" class="row-main" :aria-pressed="checked || null" @click="onMain">
      <span class="art" :class="{ 'has-cover': cover }">
        <img v-if="cover" class="art-image" :src="cover" alt="" />
        <span v-else class="art-placeholder" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
            <circle cx="12" cy="12" r="8.2" />
            <circle cx="12" cy="12" r="2.1" />
          </svg>
        </span>
        <!-- Three bars over the cover, animated only while this row is the one actually
             playing: motion is the cheapest way to say "this is the sound you hear", and
             laying it over the artwork keeps both facts visible at once. -->
        <span
          v-if="props.active"
          class="bars"
          :class="{ animate: props.playing }"
          aria-hidden="true"
        >
          <i /><i /><i />
        </span>
      </span>
      <span class="body">
        <span class="title">{{ props.track.title }}</span>
        <span class="sub">{{ props.track.artist || t('nowPlaying.unknownArtist') }}</span>
      </span>
      <span class="duration">{{ formatMs(props.track.durationMs) }}</span>
    </button>
    <button
      type="button"
      class="row-menu"
      :aria-label="t('trackMenu.open')"
      @click="onMenu"
    >
      <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
        <circle cx="12" cy="5" r="1.7" />
        <circle cx="12" cy="12" r="1.7" />
        <circle cx="12" cy="19" r="1.7" />
      </svg>
    </button>
  </div>
</template>

<style scoped>
.row {
  display: flex;
  align-items: center;
  width: 100%;
  border-radius: 0.6rem;
}

/* Everything the row used to be (art, title/artist, duration) plus the tap feedback,
   now scoped to just this button since `.row-menu` sits beside it and must not light up
   when the row is tapped to play. */
.row-main {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  flex: 1;
  /* Flex item AND the parent of `.body`'s own long, unbreakable title text — without this
     its automatic minimum width would grow to fit that text (see App.vue:92-107 for the
     bug this exact pattern already caused once), squeezing `.row-menu` instead of eliding. */
  min-width: 0;
  padding: 0.6rem 0.25rem;
  background: transparent;
  border: 0;
  border-radius: 0.6rem;
  text-align: left;
}

.row-main:active {
  background: var(--surface-1);
}

/* Secondary icon-button idiom used across the app (MiniPlayer's `.side`, Now Playing's
   `.icon-button`): 2.4rem box, ~1.4rem glyph, transparent background, muted colour, no
   `:active` state — a menu button lighting up on tap would read as "this did something"
   when all it did was open a sheet. */
.row-menu {
  flex-shrink: 0;
  width: 2.4rem;
  height: 2.4rem;
  margin-right: 0.25rem;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
}

.row-menu svg {
  width: 1.4rem;
  height: 1.4rem;
}

.row.checked {
  background: var(--accent-soft);
}

.row.locked {
  opacity: 0.45;
}

.row.locked .row-menu {
  visibility: hidden;
}

.selecting .row-menu svg,
.reordering .row-menu svg,
.carrying .row-menu svg {
  display: none;
}

.selecting .row-menu::before {
  content: '';
  grid-area: 1 / 1;
  width: 1.5rem;
  height: 1.5rem;
  border: 1.5px solid var(--text-muted);
  border-radius: 50%;
}

.selecting .row.checked .row-menu::before {
  border-color: var(--accent);
  background: var(--accent);
}

.selecting .row.checked .row-menu::after {
  content: '';
  grid-area: 1 / 1;
  width: 0.38rem;
  height: 0.7rem;
  margin-top: -0.15rem;
  border: solid var(--on-accent);
  border-width: 0 2.5px 2.5px 0;
  rotate: 45deg;
}

.reordering .row-menu {
  touch-action: none;
}

.reordering .row-menu::before,
.carrying .row-menu::before {
  content: '';
  width: 1.15rem;
  height: 0.8rem;
  background:
    linear-gradient(currentcolor 0 0) top / 100% 2px no-repeat,
    linear-gradient(currentcolor 0 0) center / 100% 2px no-repeat,
    linear-gradient(currentcolor 0 0) bottom / 100% 2px no-repeat;
}

.art {
  position: relative;
  flex-shrink: 0;
  width: 2.5rem;
  height: 2.5rem;
  border-radius: 0.45rem;
  overflow: hidden;
  background: var(--surface-2);
}

.art-image {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
  pointer-events: none;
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
  width: 55%;
  height: 55%;
}

.bars {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  gap: 2px;
  padding-bottom: 0.55rem;
}

/* The scrim is only needed over real artwork, which can be any colour. Over the
   placeholder it just turned a soft, on-palette tile into a grey blob — and the bars are
   already accent-on-accent-soft there, which clears 4.5:1 in both themes. */
.art.has-cover .bars {
  background: rgb(8 10 10 / 55%);
}

.bars i {
  width: 3px;
  height: 30%;
  border-radius: 1px;
  background: var(--accent);
}

/* Paused keeps the bars still rather than swapping the icon: the row stays
   recognisable as "the current one" without implying sound. */
.bars.animate i {
  animation: bounce 0.9s ease-in-out infinite;
}

.bars.animate i:nth-child(2) {
  animation-delay: 0.15s;
}

.bars.animate i:nth-child(3) {
  animation-delay: 0.3s;
}

@keyframes bounce {
  0%,
  100% {
    height: 30%;
  }
  50% {
    height: 100%;
  }
}

.body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 0.1rem;
}

.title {
  font-size: 0.92rem;
  line-height: 1.3;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.row.active .title {
  color: var(--accent);
}

.sub {
  font-size: 0.76rem;
  color: var(--text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.duration {
  flex-shrink: 0;
  font-size: 0.76rem;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}
</style>
