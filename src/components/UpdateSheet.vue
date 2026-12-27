<script setup>
import { computed } from 'vue'
import { useI18n } from '../i18n'
import { useAppUpdate } from '../composables/useAppUpdate'

const { locale, t } = useI18n()
const { release, step, percent, sheetOpen, start, allowInstalls, install, dismiss, closeSheet } = useAppUpdate()

const current = __APP_VERSION__
const size = computed(() => Math.round(release.value.size / 1e6))
const title = computed(() => {
  if (step.value === 'offer') return t('update.title', { version: release.value.version })
  if (step.value === 'downloading') return t('update.downloading', { version: release.value.version })
  return t(`update.${step.value}.title`)
})
const primary = computed(
  () =>
    ({
      offer: { label: t('update.start'), run: start },
      permission: { label: t('update.permission.continue'), run: allowInstalls },
      denied: { label: t('update.denied.continue'), run: allowInstalls },
      ready: { label: t('update.install'), run: install },
      error: { label: t('update.retry'), run: start },
    })[step.value],
)
const secondary = computed(() => {
  if (step.value === 'downloading') return t('update.cancel')
  return step.value === 'error' ? t('update.close') : t('update.later')
})
</script>

<template>
  <Transition name="update-sheet">
    <div v-if="sheetOpen && release" class="backdrop" @click.self="closeSheet">
      <div class="sheet" role="dialog" aria-modal="true" :aria-label="title">
        <h2 class="title">{{ title }}</h2>

        <template v-if="step === 'offer'">
          <p class="meta">{{ t('update.meta', { current, size }) }}</p>
          <ul v-if="release.highlights[locale].length" class="highlights">
            <li v-for="line in release.highlights[locale]" :key="line">{{ line }}</li>
          </ul>
        </template>

        <template v-else-if="step === 'downloading'">
          <div class="track" role="progressbar" :aria-valuenow="percent" aria-valuemin="0" aria-valuemax="100">
            <div class="fill" :style="{ width: `${percent}%` }" />
          </div>
          <p class="progress">
            <span>{{ t('update.progress', { done: Math.round((size * percent) / 100), size }) }}</span>
            <span>{{ percent }}%</span>
          </p>
        </template>

        <p v-else class="body">{{ t(`update.${step}.body`) }}</p>

        <div class="actions">
          <button type="button" class="action" @click="dismiss">{{ secondary }}</button>
          <button v-if="primary" type="button" class="action primary" @click="primary.run">
            {{ primary.label }}
          </button>
        </div>
      </div>
    </div>
  </Transition>
</template>

<style scoped>
.backdrop {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  align-items: flex-end;
  background: rgb(8 10 10 / 55%);
}

.sheet {
  width: 100%;
  max-height: 80vh;
  overflow-y: auto;
  padding: 1.4rem 1.2rem calc(var(--safe-bottom) + 1.3rem);
  border-top: 1px solid var(--border);
  border-radius: 0.9rem 0.9rem 0 0;
  background: var(--surface-1);
  transition: transform 0.22s ease;
}

.title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 1.2rem;
}

.meta {
  margin: 0.2rem 0 0;
  color: var(--text-muted);
  font-size: 0.82rem;
}

.highlights {
  display: grid;
  gap: 0.55rem;
  margin: 1rem 0 0;
  padding: 0;
  list-style: none;
  font-size: 0.92rem;
  line-height: 1.4;
}

.body {
  margin: 0.8rem 0 0;
  font-size: 0.9rem;
  line-height: 1.45;
}

.track {
  height: 0.4rem;
  margin: 1.1rem 0 0.55rem;
  overflow: hidden;
  border-radius: 999px;
  background: var(--surface-2);
}

.fill {
  height: 100%;
  border-radius: 999px;
  background: var(--accent);
  transition: width 0.2s linear;
}

.progress {
  display: flex;
  justify-content: space-between;
  margin: 0;
  color: var(--text-muted);
  font-size: 0.8rem;
  font-variant-numeric: tabular-nums;
}

.actions {
  display: flex;
  gap: 0.6rem;
  margin-top: 1.3rem;
}

.action {
  flex: 1;
  min-height: 2.9rem;
  padding: 0.6rem 0.8rem;
  border: 0;
  border-radius: 0.7rem;
  background: var(--surface-2);
  color: var(--text);
  font-size: 0.92rem;
  font-weight: 600;
}

.action.primary {
  background: var(--accent);
  color: var(--on-accent);
}

.update-sheet-enter-active,
.update-sheet-leave-active {
  transition: opacity 0.2s ease;
}

.update-sheet-enter-from,
.update-sheet-leave-to {
  opacity: 0;
}

.update-sheet-enter-from .sheet,
.update-sheet-leave-to .sheet {
  transform: translateY(100%);
}

@media (prefers-reduced-motion: reduce) {
  .sheet,
  .fill {
    transition: none;
  }
}
</style>
