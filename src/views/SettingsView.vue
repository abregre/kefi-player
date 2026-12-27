<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { LOCALES, useI18n } from '../i18n'
import { Player } from '../plugins/player'
import { registerTap } from '../composables/useEasterEgg'
import { useRoute, useRouter } from 'vue-router'
import { useSoundSettings } from '../composables/useSoundSettings'
import { usePlaybackSettings } from '../composables/usePlaybackSettings'
import { useLibrary } from '../composables/useLibrary'
import { useCast } from '../composables/useCast'
import HomeAssistantSettings from '../components/HomeAssistantSettings.vue'
import UpdateSettings from '../components/UpdateSettings.vue'

const { locale, t, setLocale } = useI18n()
const route = useRoute()
const router = useRouter()
const version = __APP_VERSION__
const { sound, load: loadSound } = useSoundSettings()
loadSound()
const { hideShortTracks, setHideShortTracks, minDurationSec, setMinDurationSec } = useLibrary()
const cast = useCast()

const section = computed(() => route.params.section || null)
const categories = computed(() => [
  { id: 'playback', title: t('settings.playback'), summary: t('settings.playback.summary') },
  { id: 'sound', title: t('sound.title'), summary: t('settings.sound.summary') },
  { id: 'library', title: t('settings.library'), summary: t('settings.library.summary') },
  { id: 'display', title: t('settings.display'), summary: t('settings.display.summary') },
  {
    id: 'home-assistant',
    title: t('cast.settingsSection'),
    summary: t('cast.settingsSummary'),
    hidden: !cast.hasToken.value,
  },
  { id: 'language', title: t('settings.language'), value: t(`settings.language.${locale.value}`) },
  { id: 'about', title: t('settings.about'), value: version },
])
const title = computed(
  () => categories.value.find((category) => category.id === section.value)?.title ?? t('settings.title'),
)

const HOME_ASSISTANT_HOLD_MS = 3000
let holdTimer = null

function startHold(event) {
  cancelHold()
  event.target.releasePointerCapture(event.pointerId)
  holdTimer = setTimeout(() => router.push('/settings/home-assistant'), HOME_ASSISTANT_HOLD_MS)
}

function cancelHold() {
  clearTimeout(holdTimer)
}

onBeforeUnmount(cancelHold)

const sliderSec = ref(minDurationSec.value || 60)
watch(minDurationSec, (val) => {
  if (val) sliderSec.value = val
})

function onThresholdInput(event) {
  sliderSec.value = Number(event.target.value)
}

function onThresholdChange(event) {
  const val = Number(event.target.value)
  sliderSec.value = val
  setMinDurationSec(val)
}

/*
 * Read here and written here, never consulted at playback time. The native side decides on its
 * own whether to resume a track, precisely so the decision can be made with no screen present —
 * the user may well be starting that track from a car stereo with the phone in a pocket.
 */
const {
  resumeTracks,
  continuePlaylists,
  controlsNotification,
  load: loadPlayback,
  setResumeTracks,
  setContinuePlaylists,
  setControlsNotification,
} = usePlaybackSettings()
loadPlayback()

/*
 * An app cannot place its own widget; it can only ASK the launcher to
 * (`requestPinAppWidget`), and some launchers refuse. There is no way to find out except by
 * asking, so the offer is always shown and a refusal turns into a line explaining the long
 * way round — the launcher's own widget list, which always works.
 */
const pinRefused = ref(false)

async function addWidget() {
  try {
    const { supported } = await Player.requestWidgetPin()
    pinRefused.value = !supported
  } catch {
    pinRefused.value = true
  }
}
</script>

<template>
  <section class="page">
    <h1 v-if="!section" class="page-title">{{ title }}</h1>
    <header v-else class="bar">
      <button type="button" class="icon-button" :aria-label="t('sound.back')" @click="router.back()">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9">
          <path d="M15 5.5 9 12l6 6.5" />
        </svg>
      </button>
      <h1 class="bar-title">{{ title }}</h1>
    </header>

    <nav v-if="!section" class="card">
      <RouterLink
        v-for="category in categories.filter((item) => !item.hidden)"
        :key="category.id"
        class="option category"
        draggable="false"
        :to="`/settings/${category.id}`"
      >
        <span class="category-text">
          <span>{{ category.title }}</span>
          <span v-if="category.summary" class="category-summary">{{ category.summary }}</span>
        </span>
        <span class="summary">{{ category.value }} ›</span>
      </RouterLink>
    </nav>

    <template v-else-if="section === 'playback'">
      <div class="card">
        <label class="option toggle">
          <span>{{ t('settings.playback.resume') }}</span>
          <input
            type="checkbox"
            :checked="resumeTracks"
            @change="setResumeTracks($event.target.checked)"
          >
        </label>
      </div>
      <p class="note">{{ t('settings.playback.resume.hint') }}</p>
      <div class="card">
        <label class="option toggle">
          <span>{{ t('settings.playback.continue') }}</span>
          <input
            type="checkbox"
            :checked="continuePlaylists"
            @change="setContinuePlaylists($event.target.checked)"
          >
        </label>
      </div>
      <p class="note">{{ t('settings.playback.continue.hint') }}</p>
    </template>

    <template v-else-if="section === 'sound'">
      <div class="card">
        <button type="button" class="option" @click="router.push('/settings/equalizer')"><span>{{ t('sound.equalizer') }}</span><span class="summary">{{ sound?.equalizer?.enabled ? t('sound.on') : t('sound.off') }} ›</span></button>
        <button type="button" class="option" @click="router.push('/settings/volume-booster')"><span>{{ t('sound.booster') }}</span><span class="summary">{{ sound?.volumeBooster?.enabled ? t('sound.on') : t('sound.off') }} ›</span></button>
      </div>
    </template>

    <template v-else-if="section === 'library'">
      <div class="card">
        <label class="option toggle">
          <span>{{ t('settings.library.hideShort') }}</span>
          <input
            type="checkbox"
            :checked="hideShortTracks"
            @change="setHideShortTracks($event.target.checked)"
          >
        </label>

        <div v-if="hideShortTracks" class="threshold-section">
          <div class="threshold-header">
            <span class="threshold-title">{{ t('settings.library.threshold') }}</span>
            <span class="threshold-value">{{ t('settings.library.thresholdVal', { sec: sliderSec }) }}</span>
          </div>
          <input
            type="range"
            class="threshold-slider"
            min="20"
            max="80"
            step="1"
            :value="sliderSec"
            :aria-label="t('settings.library.threshold')"
            @input="onThresholdInput"
            @change="onThresholdChange"
          />
          <div class="threshold-limits">
            <span>20s</span>
            <span>80s</span>
          </div>
        </div>
      </div>
      <p class="note">{{ t('settings.library.hideShort.hint') }}</p>
    </template>

    <template v-else-if="section === 'display'">
      <div class="card">
        <button type="button" class="option" @click="addWidget">
          <span>{{ t('settings.widget.add') }}</span>
          <span class="tick" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M12 5v14M5 12h14" />
            </svg>
          </span>
        </button>
      </div>
      <p v-if="pinRefused" class="note">{{ t('settings.widget.manual') }}</p>


      <div class="card">
        <label class="option toggle">
          <span>{{ t('settings.playback.notification') }}</span>
          <input
            type="checkbox"
            :checked="controlsNotification"
            @change="setControlsNotification($event.target.checked)"
          >
        </label>
      </div>
      <p class="note">{{ t('settings.playback.notification.hint') }}</p>
    </template>

    <template v-else-if="section === 'home-assistant'">
      <HomeAssistantSettings />
    </template>

    <template v-else-if="section === 'language'">
      <div class="card" role="radiogroup" :aria-label="t('settings.language')">
        <button
          v-for="code in LOCALES"
          :key="code"
          type="button"
          class="option"
          role="radio"
          :aria-checked="locale === code"
          :class="{ selected: locale === code }"
          @click="setLocale(code)"
        >
          <span>{{ t(`settings.language.${code}`) }}</span>
          <span v-if="locale === code" class="tick" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2">
              <path d="m5 13 4.5 4.5L19 7" />
            </svg>
          </span>
        </button>
      </div>
    </template>

    <template v-else-if="section === 'about'">
      <div
        class="card about"
        @click="registerTap()"
        @pointerdown="startHold"
        @pointerup="cancelHold"
        @pointercancel="cancelHold"
        @pointerleave="cancelHold"
        @contextmenu.prevent
      >
        <p class="app-name">{{ t('app.name') }}</p>
        <p class="app-version">{{ t('settings.about.version', { version }) }}</p>
        <p class="about-body">{{ t('settings.about.body') }}</p>
      </div>
      <UpdateSettings />
    </template>
  </section>
</template>

<style scoped>
.page {
  padding: calc(var(--safe-top) + 1.1rem) 1rem 1.5rem;
}

.page-title {
  font-family: var(--font-display);
  font-size: 1.6rem;
  margin: 0 0 1.2rem;
}

.bar {
  display: flex;
  align-items: center;
  gap: 0.3rem;
  margin: -0.4rem 0 1rem -0.5rem;
}

.bar-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 1.3rem;
}

.icon-button {
  flex-shrink: 0;
  display: grid;
  place-items: center;
  width: 2.4rem;
  height: 2.4rem;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
}

.icon-button svg {
  width: 1.4rem;
  height: 1.4rem;
}

.card {
  background: var(--surface-1);
  border: 1px solid var(--border);
  border-radius: 0.85rem;
  overflow: hidden;
}

.card + .card,
.note + .card {
  margin-top: 1.1rem;
}

.category {
  gap: 1rem;
  color: var(--text);
  text-decoration: none;
}

.category-text {
  display: flex;
  flex-direction: column;
  gap: 0.15rem;
  min-width: 0;
}

.category-summary {
  color: var(--text-muted);
  font-size: 0.78rem;
}

.app-version {
  margin: 0 0 0.6rem;
  color: var(--text-muted);
  font-size: 0.85rem;
}

.option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 0.85rem 0.9rem;
  background: transparent;
  border: 0;
  border-bottom: 1px solid var(--border);
  text-align: left;
  font-size: 0.95rem;
}

.option:last-child {
  border-bottom: 0;
}

.option:active {
  background: var(--surface-2);
}

.option.selected {
  color: var(--accent);
  background: var(--accent-soft);
}

/* The `.option` rows above are buttons; this one is a label wrapping a checkbox, so it needs
   the pointer affordance and shrink protection a button gets for free. */
.toggle {
  gap: 0.9rem;
}

.toggle input {
  flex-shrink: 0;
  width: 1.15rem;
  height: 1.15rem;
  accent-color: var(--accent);
}

.tick svg {
  display: block;
  width: 1.1rem;
  height: 1.1rem;
}

.note {
  margin: 0.5rem 0.2rem 0;
  font-size: 0.78rem;
  line-height: 1.45;
  color: var(--text-muted);
}
.summary { color: var(--text-muted); font-size: .82rem; }

.about {
  padding: 0.9rem;
  touch-action: none;
}

.app-name {
  margin: 0 0 0.25rem;
  font-family: var(--font-display);
  font-weight: 500;
}

.about-body {
  margin: 0;
  color: var(--text-muted);
  font-size: 0.85rem;
  line-height: 1.45;
}

.threshold-section {
  padding: 0.75rem 1rem 0.9rem;
  border-top: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  gap: 0.4rem;
}

.threshold-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.threshold-title {
  font-size: 0.82rem;
  color: var(--text-muted);
  font-weight: 500;
}

.threshold-value {
  font-size: 0.92rem;
  font-weight: 700;
  color: var(--accent);
}

.threshold-slider {
  width: 100%;
  accent-color: var(--accent);
  margin: 0.25rem 0;
}

.threshold-limits {
  display: flex;
  justify-content: space-between;
  font-size: 0.72rem;
  color: var(--text-muted);
}

</style>
