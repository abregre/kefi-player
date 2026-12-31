<script setup>
import { computed } from 'vue'
import { useI18n } from '../i18n'
import { useAppUpdate } from '../composables/useAppUpdate'

const { locale, t } = useI18n()
const { autoCheck, release, step, percent, checkState, checkNow, setAutoCheck, start, install, openSheet } = useAppUpdate()

const current = __APP_VERSION__
const size = computed(() => Math.round(release.value.size / 1e6))
const action = computed(() => {
  if (step.value === 'downloading') return { label: `${percent.value}%`, run: openSheet }
  if (step.value === 'ready') return { label: t('update.install'), run: install }
  return { label: t('update.start'), run: start }
})
</script>

<template>
  <div v-if="release" class="card available">
    <p class="available-title">{{ t('update.title', { version: release.version }) }}</p>
    <p class="available-meta">{{ t('update.meta', { current, size }) }}</p>
    <ul v-if="release.highlights[locale].length" class="highlights">
      <li v-for="line in release.highlights[locale]" :key="line">{{ line }}</li>
    </ul>
    <button type="button" class="primary" @click="action.run">{{ action.label }}</button>
  </div>

  <div class="card">
    <button v-if="!release" type="button" class="option" :disabled="checkState === 'checking'" @click="checkNow">
      <span>{{ t('update.check') }}</span>
      <span v-if="checkState !== 'idle'" class="result" role="status">{{ t(`update.check.${checkState}`) }}</span>
    </button>
    <label class="option">
      <span>{{ t('update.auto') }}</span>
      <input type="checkbox" :checked="autoCheck" @change="setAutoCheck($event.target.checked)" />
    </label>
  </div>
  <p class="note">{{ t('update.auto.note') }}</p>
</template>

<style scoped>
.card {
  margin-top: 1.1rem;
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 0.85rem;
  background: var(--surface-1);
}

.available {
  padding: 1rem;
}

.available-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 1.1rem;
  font-weight: 700;
}

.available-meta {
  margin: 0.2rem 0 0.9rem;
  color: var(--text-muted);
  font-size: 0.8rem;
}

.highlights {
  display: grid;
  gap: 0.45rem;
  margin: 0 0 1rem;
  padding: 0;
  list-style: none;
  font-size: 0.9rem;
  line-height: 1.4;
}

.primary {
  width: 100%;
  min-height: 2.7rem;
  border: 0;
  border-radius: 0.7rem;
  background: var(--accent);
  color: var(--on-accent);
  font-size: 0.9rem;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.9rem;
  width: 100%;
  padding: 0.85rem 0.9rem;
  border: 0;
  border-bottom: 1px solid var(--border);
  background: transparent;
  color: var(--text);
  text-align: left;
  font-size: 0.95rem;
}

.option:last-child {
  border-bottom: 0;
}

.option:active {
  background: var(--surface-2);
}

.option input {
  flex-shrink: 0;
  width: 1.15rem;
  height: 1.15rem;
  accent-color: var(--accent);
}

.result {
  color: var(--text-muted);
  font-size: 0.82rem;
}

.note {
  margin: 0.5rem 0.2rem 0;
  color: var(--text-muted);
  font-size: 0.78rem;
  line-height: 1.45;
}
</style>
