<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

const LENS_SECONDS = 12
const BAR = 4
const EDGE = 8

const props = defineProps({
  peaks: { type: Array, required: true },
  duration: { type: Number, required: true },
  start: { type: Number, required: true },
  end: { type: Number, required: true },
  position: { type: Number, required: true },
  lens: { type: String, default: null },
  height: { type: Number, required: true },
  label: { type: String, required: true },
})
const emit = defineEmits(['move'])

const canvas = ref(null)
let observer = null
let held = null

function windowOf() {
  if (!props.lens) return { from: 0, span: props.duration }
  return { from: props[props.lens] - LENS_SECONDS / 2, span: LENS_SECONDS }
}

function level(from, to) {
  const perSecond = props.peaks.length / props.duration
  const last = Math.min(props.peaks.length, Math.max(Math.ceil(to * perSecond), Math.floor(from * perSecond) + 1))
  let loudest = 0
  for (let at = Math.max(0, Math.floor(from * perSecond)); at < last; at++) loudest = Math.max(loudest, props.peaks[at])
  return loudest / 100
}

function draw() {
  const element = canvas.value
  const width = element?.clientWidth
  if (!width) return
  const height = props.height
  const ratio = window.devicePixelRatio || 1
  if (element.width !== Math.round(width * ratio)) element.width = Math.round(width * ratio)
  if (element.height !== Math.round(height * ratio)) element.height = Math.round(height * ratio)
  const context = element.getContext('2d')
  context.setTransform(ratio, 0, 0, ratio, 0, 0)
  context.clearRect(0, 0, width, height)

  const styles = getComputedStyle(element)
  const color = (name) => styles.getPropertyValue(name).trim()
  const { from, span } = windowOf()
  const x = (seconds) => ((seconds - from) / span) * width
  const kept = context.createLinearGradient(x(0), 0, x(props.duration), 0)
  kept.addColorStop(0, color('--accent'))
  kept.addColorStop(0.55, color('--accent-strong'))
  kept.addColorStop(1, color('--accent-deep'))

  const step = (span / width) * BAR
  for (let bar = Math.floor(from / step); bar * step < from + span; bar++) {
    const time = bar * step
    if (time < 0 || time >= props.duration) continue
    const size = Math.max(2, level(time, time + step) * (height - 6))
    const middle = time + step / 2
    context.fillStyle = middle >= props.start && middle <= props.end ? kept : color('--border')
    context.beginPath()
    context.roundRect(x(time), (height - size) / 2, BAR - 1.4, size, 1.3)
    context.fill()
  }

  context.fillStyle = color('--text')
  if (props.position >= from && props.position <= from + span) context.fillRect(x(props.position) - 0.75, 0, 1.5, height)
  if (props.lens) {
    context.fillRect(width / 2 - 1.5, 0, 3, height)
    context.beginPath()
    context.moveTo(width / 2 - 7, 0)
    context.lineTo(width / 2 + 7, 0)
    context.lineTo(width / 2, 9)
    context.fill()
  } else {
    for (const at of [handleX('start', width), handleX('end', width)]) {
      context.fillStyle = color('--text')
      context.fillRect(at - 1.5, 0, 3, height)
      context.beginPath()
      context.roundRect(at - 8, height / 2 - 17, 16, 34, 8)
      context.fill()
      context.fillStyle = color('--bg')
      context.fillRect(at - 3, height / 2 - 6, 1.5, 12)
      context.fillRect(at + 1.5, height / 2 - 6, 1.5, 12)
    }
  }
}

function handleX(edge, width) {
  return Math.min(width - EDGE, Math.max(EDGE, (props[edge] / props.duration) * width))
}

function onDown(event) {
  const box = canvas.value.getBoundingClientRect()
  const at = event.clientX - box.left
  let edge = props.lens
  if (!edge) {
    const toStart = Math.abs(at - handleX('start', box.width))
    const toEnd = Math.abs(at - handleX('end', box.width))
    if (toStart === toEnd) edge = at < handleX('start', box.width) ? 'start' : 'end'
    else edge = toStart < toEnd ? 'start' : 'end'
  }
  canvas.value.setPointerCapture(event.pointerId)
  held = { edge, x: event.clientX, value: props[edge], width: box.width }
}

function onMove(event) {
  if (!held) return
  const moved = event.clientX - held.x
  if (moved === 0) return
  const seconds = props.lens ? (-moved / held.width) * LENS_SECONDS : (moved / held.width) * props.duration
  emit('move', held.edge, held.value + seconds)
}

function onUp() {
  held = null
}

function onKey(event) {
  const direction = { ArrowLeft: -1, ArrowRight: 1 }[event.key]
  if (!direction || !props.lens) return
  event.preventDefault()
  emit('move', props.lens, props[props.lens] + direction * (event.shiftKey ? 1 : 0.1))
}

watch(() => [props.peaks, props.start, props.end, props.position], draw)

onMounted(() => {
  observer = new ResizeObserver(draw)
  observer.observe(canvas.value)
})
onBeforeUnmount(() => observer.disconnect())
</script>

<template>
  <canvas
    ref="canvas"
    :class="{ lens }"
    :style="{ height: `${height}px` }"
    :role="lens ? 'slider' : 'img'"
    :tabindex="lens ? 0 : null"
    :aria-label="label"
    :aria-valuemin="lens ? 0 : null"
    :aria-valuemax="lens ? duration : null"
    :aria-valuenow="lens ? props[lens] : null"
    @pointerdown="onDown"
    @pointermove="onMove"
    @pointerup="onUp"
    @pointercancel="onUp"
    @keydown="onKey"
  />
</template>

<style scoped>
canvas {
  display: block;
  width: 100%;
  touch-action: pan-y;
}

.lens {
  border-radius: 0.5rem;
  background: var(--surface-1);
}

.lens:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}
</style>
