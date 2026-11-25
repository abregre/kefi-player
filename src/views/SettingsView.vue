<script setup>
import { computed, ref, watch } from 'vue'
import { LOCALES, useI18n } from '../i18n'
import { Player } from '../plugins/player'
import { registerTap } from '../composables/useEasterEgg'
import { useRouter } from 'vue-router'
import { useSoundSettings } from '../composables/useSoundSettings'
import { usePlaybackSettings } from '../composables/usePlaybackSettings'
import { useLibrary } from '../composables/useLibrary'
import { useCast } from '../composables/useCast'

const { locale, t, setLocale } = useI18n()
const router = useRouter()
const { sound, load: loadSound } = useSoundSettings()
loadSound()
const { hideShortTracks, setHideShortTracks, minDurationSec, setMinDurationSec } = useLibrary()
const cast = useCast()

const haUrlInput = ref(cast.haUrl.value)
const haTokenInput = ref(cast.haToken.value)
const showToken = ref(false)
const castTested = ref(false)
const lastTestResult = ref(null)

watch(
  () => cast.haUrl.value,
  (val) => {
    if (!haUrlInput.value && val) haUrlInput.value = val
  },
)

watch(
  () => cast.haToken.value,
  (val) => {
    if (!haTokenInput.value && val) haTokenInput.value = val
  },
)

const castStatus = computed(() => {
  if (castTested.value && lastTestResult.value) {
    if (!lastTestResult.value.ok) {
      return {
        kind: 'err',
        text: lastTestResult.value.error || cast.castError.value || t('error.generic'),
      }
    }
    if (lastTestResult.value.btConnected) {
      return { kind: 'ok', text: t('cast.statusConnectedBtOk') }
    }
    return { kind: 'off', text: t('cast.statusConnectedBtOff') }
  }
  if (cast.castError.value) {
    return { kind: 'err', text: cast.castError.value }
  }
  if (cast.btConnected.value) {
    return { kind: 'ok', text: t('cast.statusConnectedBtOk') }
  }
  if (cast.connected.value) {
    return { kind: 'off', text: t('cast.statusConnectedBtOff') }
  }
  return { kind: 'off', text: t('cast.statusNotTested') }
})

async function onTestAndSaveCast() {
  const result = await cast.saveAndTestSettings({
    haUrl: haUrlInput.value,
    haToken: haTokenInput.value,
  })
  lastTestResult.value = result
  castTested.value = true
}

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
    <h1 class="page-title">{{ t('settings.title') }}</h1>

    <h2 class="section-title">{{ t('settings.language') }}</h2>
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

    <h2 class="section-title">{{ t('sound.title') }}</h2>
    <div class="card">
      <button type="button" class="option" @click="router.push('/settings/equalizer')"><span>{{ t('sound.equalizer') }}</span><span class="summary">{{ sound?.equalizer?.enabled ? t('sound.on') : t('sound.off') }} ›</span></button>
      <button type="button" class="option" @click="router.push('/settings/volume-booster')"><span>{{ t('sound.booster') }}</span><span class="summary">{{ sound?.volumeBooster?.enabled ? t('sound.on') : t('sound.off') }} ›</span></button>
    </div>

    <h2 class="section-title">{{ t('cast.settingsSection') }}</h2>
    <div class="card">
      <div class="field-row">
        <label class="field-label" for="ha-url-input">{{ t('cast.haUrlLabel') }}</label>
        <div class="field-input-wrap">
          <input
            id="ha-url-input"
            v-model="haUrlInput"
            type="url"
            inputmode="url"
            spellcheck="false"
            autocapitalize="none"
            class="field-input"
            :placeholder="t('cast.haUrlPlaceholder')"
          />
        </div>
      </div>
      <div class="field-row">
        <label class="field-label" for="ha-token-input">{{ t('cast.haTokenLabel') }}</label>
        <div class="field-input-wrap">
          <input
            id="ha-token-input"
            v-model="haTokenInput"
            :type="showToken ? 'text' : 'password'"
            spellcheck="false"
            autocapitalize="none"
            class="field-input"
            :placeholder="t('cast.haTokenPlaceholder')"
          />
          <button
            type="button"
            class="field-icon-btn"
            :aria-label="showToken ? t('cast.hideToken') : t('cast.showToken')"
            @click="showToken = !showToken"
          >
            <svg v-if="showToken" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
              <path d="M3 3l18 18" />
              <path d="M10.58 10.58a2 2 0 0 0 2.83 2.83" />
              <path d="M9.88 5.09A9.77 9.77 0 0 1 12 4.9c6.5 0 10 7.1 10 7.1a16.8 16.8 0 0 1-3.36 4.35" />
              <path d="M6.61 6.61A16.7 16.7 0 0 0 2 12s3.5 7.1 10 7.1a9.8 9.8 0 0 0 4.3-.98" />
            </svg>
            <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
              <path d="M2 12s3.5-6.5 10-6.5S22 12 22 12s-3.5 6.5-10 6.5S2 12 2 12Z" />
              <circle cx="12" cy="12" r="2.8" />
            </svg>
          </button>
        </div>
      </div>
      <div class="card-footer-pad">
        <div class="compact-status-line">
          <span>{{ t('cast.statusLabel') }}</span>
          <span class="status-badge" :class="castStatus.kind" role="status">{{ castStatus.text }}</span>
        </div>
        <button
          type="button"
          class="primary-btn"
          :disabled="cast.testing.value"
          @click="onTestAndSaveCast"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" aria-hidden="true">
            <path d="m5 13 4.5 4.5L19 7" />
          </svg>
          {{ cast.testing.value ? t('cast.testing') : t('cast.saveAndTest') }}
        </button>
      </div>
    </div>
    <p class="note">{{ t('cast.tokenHint') }}</p>

    <h2 class="section-title">{{ t('settings.playback') }}</h2>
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

    <h2 class="section-title">{{ t('settings.library') }}</h2>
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

    <h2 class="section-title">{{ t('settings.widget') }}</h2>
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

    <h2 class="section-title">{{ t('settings.about') }}</h2>
    <div class="card about">
      <p class="app-name">{{ t('app.name') }}</p>
      <p class="about-body">{{ t('settings.about.body') }}</p>
    </div>

    <!--
      Text only, deliberately: there is no donation link yet (decided 2026-08-20). When one
      exists this becomes a button that opens it — which needs a plugin method to hand the
      url to the system browser, since a Capacitor WebView would otherwise open it inside
      the app. Until then a dead button would be worse than none.
    -->
    <h2 class="section-title">{{ t('settings.support') }}</h2>
    <div class="card support" @click="registerTap()">
      <span class="support-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="currentColor">
          <path d="M12 20.3s-7.5-4.6-7.5-9.4a4.2 4.2 0 0 1 7.5-2.6 4.2 4.2 0 0 1 7.5 2.6c0 4.8-7.5 9.4-7.5 9.4Z" />
        </svg>
      </span>
      <p class="support-body">{{ t('settings.support.body') }}</p>
    </div>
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

.section-title {
  font-size: 0.72rem;
  font-weight: 600;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--text-muted);
  margin: 1.4rem 0 0.5rem;
}

.section-title:first-of-type {
  margin-top: 0;
}

.card {
  background: var(--surface-1);
  border: 1px solid var(--border);
  border-radius: 0.85rem;
  overflow: hidden;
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
}

.support {
  display: flex;
  align-items: flex-start;
  gap: 0.7rem;
  padding: 0.9rem;
  background: var(--accent-soft);
  border-color: var(--accent-soft);
}

.support-icon {
  flex-shrink: 0;
  color: var(--accent);
}

.support-icon svg {
  display: block;
  width: 1.3rem;
  height: 1.3rem;
}

.support-body {
  margin: 0;
  font-size: 0.85rem;
  line-height: 1.45;
  user-select: none;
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

.field-row {
  padding: 0.72rem 0.9rem;
  border-bottom: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
}

.field-label {
  font-size: 0.75rem;
  font-weight: 600;
  color: var(--text-muted);
}

.field-input-wrap {
  display: flex;
  align-items: center;
  gap: 0.45rem;
  background: var(--bg);
  border: 1px solid var(--border);
  border-radius: 0.55rem;
  padding: 0.45rem 0.65rem;
}

.field-input-wrap:focus-within {
  border-color: var(--accent);
}

.field-input {
  flex: 1;
  min-width: 0;
  border: 0;
  background: transparent;
  font: inherit;
  font-size: 0.85rem;
  color: var(--text);
  outline: none;
  user-select: text;
  -webkit-user-select: text;
}

.field-icon-btn {
  border: 0;
  background: transparent;
  color: var(--text-muted);
  padding: 0.15rem;
  display: grid;
  place-items: center;
  flex-shrink: 0;
}

.field-icon-btn svg {
  width: 1.05rem;
  height: 1.05rem;
}

.card-footer-pad {
  padding: 0.72rem 0.9rem;
  display: flex;
  flex-direction: column;
  gap: 0.6rem;
}

.compact-status-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.6rem;
  font-size: 0.76rem;
  color: var(--text-muted);
}

.status-badge {
  display: inline-flex;
  align-items: center;
  gap: 0.32rem;
  padding: 0.24rem 0.58rem;
  border-radius: 999px;
  font-size: 0.74rem;
  font-weight: 600;
  max-width: 70%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.status-badge.ok {
  background: var(--accent-soft);
  color: var(--accent);
}

.status-badge.off {
  background: var(--surface-2);
  color: var(--text-muted);
}

.status-badge.err {
  background: var(--danger-soft);
  color: var(--danger);
}

.primary-btn {
  width: 100%;
  padding: 0.68rem 0.9rem;
  border: 0;
  border-radius: 0.6rem;
  background: var(--accent);
  color: var(--on-accent);
  font-size: 0.85rem;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 0.45rem;
}

.primary-btn:disabled {
  opacity: 0.55;
}

.primary-btn svg {
  width: 1rem;
  height: 1rem;
}
</style>
