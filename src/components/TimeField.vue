<script setup>
import { ref, watch } from 'vue'
import { useI18n } from '../i18n'

const props = defineProps({
  modelValue: { type: Number, required: true },
  label: { type: String, required: true },
})
const emit = defineEmits(['update:modelValue'])

const { t } = useI18n()
const minutes = ref('')
const seconds = ref('')

function show() {
  const total = Math.round(props.modelValue * 100) / 100
  const rest = total % 60
  minutes.value = String(Math.floor(total / 60))
  seconds.value = rest.toFixed(Number(rest.toFixed(1)) === Number(rest.toFixed(2)) ? 1 : 2).padStart(4, '0')
}

watch(() => props.modelValue, show, { immediate: true })

function commit(event) {
  if (event.currentTarget.contains(event.relatedTarget)) return
  const typedMinutes = minutes.value.trim()
  const typedSeconds = seconds.value.trim().replace(',', '.')
  const before = [typedMinutes, typedSeconds].join(':')
  show()
  if (before === [minutes.value, seconds.value].join(':')) return
  if (!/^\d*$/.test(typedMinutes) || !/^\d*\.?\d*$/.test(typedSeconds)) return
  if (!/\d/.test(typedMinutes + typedSeconds)) return
  emit('update:modelValue', Number(typedMinutes) * 60 + Number(typedSeconds === '.' ? 0 : typedSeconds))
}
</script>

<template>
  <span class="time" role="group" :aria-label="label" @focusout="commit">
    <input
      v-model="minutes"
      class="minutes"
      inputmode="numeric"
      enterkeyhint="done"
      maxlength="4"
      :aria-label="t('crop.minutes')"
      @focus="$event.target.select()"
      @keydown.enter="$event.target.blur()"
    />
    <span aria-hidden="true">:</span>
    <input
      v-model="seconds"
      class="seconds"
      inputmode="decimal"
      enterkeyhint="done"
      maxlength="5"
      :aria-label="t('crop.seconds')"
      @focus="$event.target.select()"
      @keydown.enter="$event.target.blur()"
    />
  </span>
</template>

<style scoped>
.time {
  display: inline-flex;
  align-items: center;
  gap: 0.15rem;
  padding: 0 0.6rem;
  border: 1px solid var(--border);
  border-radius: 0.6rem;
  background: var(--surface-2);
  font-size: 1.05rem;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

.time:focus-within {
  border-color: var(--accent);
}

input {
  min-height: 2.6rem;
  padding: 0;
  border: 0;
  outline: 0;
  background: transparent;
  color: inherit;
  font: inherit;
}

.minutes {
  width: 3ch;
  text-align: right;
}

.seconds {
  width: 5ch;
}
</style>
