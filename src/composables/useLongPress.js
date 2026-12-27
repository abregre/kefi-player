import { onBeforeUnmount, watch } from 'vue'
import { HOLD_SLOP_PX } from './useDragReorder'

const HOLD_MS = 450

export function useLongPress(container, { selector, ignore, isBlocked, pickUp, onLongPress }) {
  let timer = null
  let heldRow = null
  let startX = 0
  let startY = 0
  let swallowClick = false

  function cancel() {
    clearTimeout(timer)
    timer = null
    heldRow = null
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
      if (pickUp?.(row)) heldRow = row
      else onLongPress(row)
    }, HOLD_MS)
  }

  function onMove(event) {
    if (timer === null && heldRow === null) return
    const touch = event.touches[0]
    if (
      Math.abs(touch.clientX - startX) > HOLD_SLOP_PX ||
      Math.abs(touch.clientY - startY) > HOLD_SLOP_PX
    ) {
      cancel()
    }
  }

  function onEnd(event) {
    const row = event.touches.length === 0 ? heldRow : null
    cancel()
    if (row) onLongPress(row)
  }

  function onContextMenu(event) {
    if (timer !== null || swallowClick) event.preventDefault()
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
    element.addEventListener('touchend', onEnd, { passive: true })
    element.addEventListener('touchcancel', cancel, { passive: true })
    element.addEventListener('contextmenu', onContextMenu)
    element.addEventListener('click', onClick, { capture: true })
  }

  function detach(element) {
    cancel()
    element.removeEventListener('touchstart', onStart)
    element.removeEventListener('touchmove', onMove)
    element.removeEventListener('touchend', onEnd)
    element.removeEventListener('touchcancel', cancel)
    element.removeEventListener('contextmenu', onContextMenu)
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
