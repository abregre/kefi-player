import { onBeforeUnmount, watch } from 'vue'

const HOLD_MS = 450
const MOVE_CANCEL_PX = 10

export function useLongPress(container, { selector, ignore, isBlocked, onLongPress }) {
  let timer = null
  let startX = 0
  let startY = 0
  let swallowClick = false

  function cancel() {
    clearTimeout(timer)
    timer = null
  }

  function onStart(event) {
    cancel()
    swallowClick = false
    if (event.touches.length !== 1 || isBlocked?.()) return
    if (ignore && event.target.closest?.(ignore)) return
    const row = event.target.closest?.(selector)
    if (!row) return
    startX = event.touches[0].clientX
    startY = event.touches[0].clientY
    timer = setTimeout(() => {
      timer = null
      swallowClick = true
      onLongPress(row)
    }, HOLD_MS)
  }

  function onMove(event) {
    if (timer === null) return
    const touch = event.touches[0]
    if (
      Math.abs(touch.clientX - startX) > MOVE_CANCEL_PX ||
      Math.abs(touch.clientY - startY) > MOVE_CANCEL_PX
    ) {
      cancel()
    }
  }

  function onClick(event) {
    if (!swallowClick) return
    swallowClick = false
    event.stopPropagation()
    event.preventDefault()
  }

  function attach(element) {
    element.addEventListener('touchstart', onStart, { passive: true })
    element.addEventListener('touchmove', onMove, { passive: true })
    element.addEventListener('touchend', cancel, { passive: true })
    element.addEventListener('touchcancel', cancel, { passive: true })
    element.addEventListener('click', onClick, { capture: true })
  }

  function detach(element) {
    cancel()
    element.removeEventListener('touchstart', onStart)
    element.removeEventListener('touchmove', onMove)
    element.removeEventListener('touchend', cancel)
    element.removeEventListener('touchcancel', cancel)
    element.removeEventListener('click', onClick, { capture: true })
  }

  watch(
    container,
    (element, previous) => {
      if (previous) detach(previous)
      if (element) attach(element)
    },
    { immediate: true, flush: 'post' },
  )

  onBeforeUnmount(() => {
    if (container.value) detach(container.value)
  })
}
