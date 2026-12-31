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
const title = computed(() => {
  if (section.value === 'about') return t('settings.about')
  return section.value === 'home-assistant' ? t('cast.settingsSection') : t('settings.title')
})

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

    <template v-if="!section">
      <h2 class="group">{{ t('settings.playback') }}</h2>
      <div class="card">
        <label class="option">
          <span>{{ t('settings.playback.resume') }}</span>
          <input class="switch" type="checkbox" :checked="resumeTracks" @change="setResumeTracks($event.target.checked)" />
        </label>
        <label class="option">
          <span>{{ t('settings.playback.continue') }}</span>
          <input class="switch" type="checkbox" :checked="continuePlaylists" @change="setContinuePlaylists($event.target.checked)" />
        </label>
        <RouterLink class="option" draggable="false" to="/settings/equalizer">
          <span>{{ t('sound.equalizer') }}</span>
          <span class="summary">{{ sound?.equalizer?.enabled ? t('sound.on') : t('sound.off') }} ›</span>
        </RouterLink>
        <RouterLink class="option" draggable="false" to="/settings/volume-booster">
          <span>{{ t('sound.booster') }}</span>
          <span class="summary">{{ sound?.volumeBooster?.enabled ? t('sound.on') : t('sound.off') }} ›</span>
        </RouterLink>
      </div>

      <h2 class="group">{{ t('settings.app') }}</h2>
      <div class="card">
        <label class="option">
          <span>{{ t('settings.library.hideShort') }}</span>
          <input class="switch" type="checkbox" :checked="hideShortTracks" @change="setHideShortTracks($event.target.checked)" />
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
        <label class="option">
          <span class="text">
            <span>{{ t('settings.playback.notification') }}</span>
            <span class="hint">{{ t('settings.playback.notification.hint') }}</span>
          </span>
          <input class="switch" type="checkbox" :checked="controlsNotification" @change="setControlsNotification($event.target.checked)" />
        </label>
        <button type="button" class="option" @click="addWidget">
          <span class="text">
            <span>{{ t('settings.widget.add') }}</span>
            <span v-if="pinRefused" class="hint" role="status">{{ t('settings.widget.manual') }}</span>
          </span>
          <span class="summary">›</span>
        </button>
        <div class="option">
          <span>{{ t('settings.language') }}</span>
          <span class="languages" role="radiogroup" :aria-label="t('settings.language')">
            <button
              v-for="code in LOCALES"
              :key="code"
              type="button"
              role="radio"
              :aria-checked="locale === code"
              :class="{ on: locale === code }"
              @click="setLocale(code)"
            >
              {{ t(`settings.language.${code}`) }}
            </button>
          </span>
        </div>
        <RouterLink v-if="cast.hasToken.value" class="option" draggable="false" to="/settings/home-assistant">
          <span>{{ t('cast.settingsSection') }}</span>
          <span class="summary">›</span>
        </RouterLink>
        <RouterLink class="option" draggable="false" to="/settings/about">
          <span>{{ t('settings.about') }}</span>
          <span class="summary">{{ version }} ›</span>
        </RouterLink>
      </div>
    </template>

    <template v-else-if="section === 'home-assistant'">
      <HomeAssistantSettings />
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
  margin: 0;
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

.group {
  margin: 1.4rem 0.2rem 0.5rem;
  color: var(--text-muted);
  font: 500 0.82rem var(--font-sans);
}

.text {
  display: flex;
  flex-direction: column;
  gap: 0.15rem;
  min-width: 0;
}

.hint {
  color: var(--text-muted);
  font-size: 0.78rem;
  line-height: 1.4;
}

.languages {
  display: flex;
  padding: 0.15rem;
  border-radius: 0.6rem;
  background: var(--surface-2);
}

.languages button {
  min-height: 2.1rem;
  padding: 0 0.75rem;
  border: 0;
  border-radius: 0.45rem;
  background: transparent;
  color: var(--text-muted);
  font-size: 0.82rem;
}

.languages .on {
  background: var(--accent);
  color: var(--on-accent);
  font-weight: 500;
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
  gap: 0.9rem;
  width: 100%;
  min-height: 3.1rem;
  padding: 0.6rem 0.9rem;
  color: var(--text);
  text-decoration: none;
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

.summary { flex-shrink: 0; color: var(--text-muted); font-size: .82rem; }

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
  border-bottom: 1px solid var(--border);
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
