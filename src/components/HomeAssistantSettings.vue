<script setup>
import { computed, ref, watch } from 'vue'
import { useI18n } from '../i18n'
import { useCast } from '../composables/useCast'

const { t } = useI18n()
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
</script>

<template>
  <div>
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
  </div>
</template>

<style scoped>
.card {
  background: var(--surface-1);
  border: 1px solid var(--border);
  border-radius: 0.85rem;
  overflow: hidden;
}

.note {
  margin: 0.5rem 0.2rem 0;
  font-size: 0.78rem;
  line-height: 1.45;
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
