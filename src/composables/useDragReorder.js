import { computed, onBeforeUnmount, ref, watch } from 'vue'

/**
 * How close (CSS px) the carried row's finger must come to the scroller's top or bottom edge
 * before the list starts scrolling itself. Roughly one row height, so the band is reachable
 * without the finger having to leave the screen, and small enough that an ordinary drag in the
 * middle of a short list never triggers it.
 */
const EDGE_PX = 72

/**
 * Fastest the auto-scroll may run, in CSS px per animation frame (~840px/s at 60fps). Speed
 * ramps linearly from 0 at the edge band's inner boundary to this at the very edge, so easing
 * the finger toward the edge creeps and pinning it there travels fast — without which a long
 * queue either crawls or overshoots.
 */
const MAX_AUTO_SCROLL_PX = 14

export const HOLD_SLOP_PX = 10

/**
 * Wires a row-reorder gesture onto `container`. A touch that starts on `handle` picks the row
 * up on its first move, with no hold; a touch anywhere else on the row is left alone, so the
 * list keeps scrolling normally, until `useLongPress` calls `pickUp` for a finger that held still.
 *
 * Because the browser's own scrolling is suppressed for the duration, the gesture has to
 * provide its own: while a row is carried, holding the finger near the scroller's top or
 * bottom edge scrolls the list under it (see `EDGE_PX`). Without that, a row can only ever be
 * moved as far as one screenful — moving queue position 40 to position 2 is simply not
 * expressible as a gesture, which is the single biggest reason reordering feels unusable on a
 * long queue.
 *
 * @param {import('vue').Ref<HTMLElement | null>} container
 *   The list root. Rows are found by delegation, via the nearest `[data-row-index]`
 *   ancestor of the touched element — the caller decides which lists' rows carry that
 *   attribute (e.g. leaving it off for a non-reorderable list disables this gesture there
 *   for free, with no extra flag to thread through).
 * @param {{ rowCount: () => number, onDrop: (fromIndex: number, toIndex: number) => void, handle: string, minIndex?: () => number, canHold?: () => boolean }} options
 *   `rowCount` reads the current row count live (not captured once) so it stays correct if
 *   the list's length changes while unrelated to any drag in progress. `onDrop` fires once,
 *   only when a completed drag actually changed the target slot; the caller owns turning
 *   that index pair into a real reorder + persistence. `handle` is the CSS selector of the
 *   grip inside each row. `minIndex` is the first slot a row may land in (the queue's played
 *   and current rows never move). `canHold` says whether `pickUp` may lift a row right now.
 */
export function useDragReorder(container, { rowCount, onDrop, handle, minIndex = () => 0, canHold = () => false }) {
  const dragIndex = ref(null)
  const dragOffset = ref(0)
  // Measured once per gesture, from the actual row that was pressed — this assumes every
  // row in the list is the same height (true here: they're all one TrackRow), so a single
  // measurement is enough to convert `dragOffset` into "how many rows has it crossed".
  const rowHeight = ref(0)

  let startX = 0
  let startY = 0
  let startIndex = null
  /** The element that actually scrolls the list, resolved per gesture (see `scrollerFor`). */
  let scroller = null
  /** Its scrollTop when the row was picked up — `dragOffset` is measured against this. */
  let startScrollTop = 0
  /** Latest finger Y, kept because the auto-scroll loop runs between touchmove events. */
  let lastTouchY = 0
  let rafId = null
  /** 'idle' | 'armed' (finger down on the handle, waiting for the first move) | 'held'
   *  (lifted by `pickUp`, still within `HOLD_SLOP_PX`) | 'dragging' (committed, following the
   *  finger). */
  let phase = 'idle'

  const targetIndex = computed(() => {
    if (dragIndex.value === null || rowHeight.value === 0) return dragIndex.value
    const shift = Math.round(dragOffset.value / rowHeight.value)
    const max = rowCount() - 1
    return Math.min(max, Math.max(minIndex(), dragIndex.value + shift))
  })

  /**
   * The nearest ancestor that really scrolls. Resolved per gesture rather than passed in,
   * so the caller does not have to know or thread through the app's layout (today the list
   * sits inside `App.vue`'s `main.content`, which is the only `overflow-y: auto` box between
   * it and the document). The `scrollHeight > clientHeight` test skips ancestors that are
   * merely *allowed* to scroll but currently have nothing to scroll.
   */
  function scrollerFor(element) {
    let node = element?.parentElement ?? null
    while (node) {
      const overflowY = getComputedStyle(node).overflowY
      if ((overflowY === 'auto' || overflowY === 'scroll') && node.scrollHeight > node.clientHeight) {
        return node
      }
      node = node.parentElement
    }
    return document.scrollingElement ?? document.documentElement
  }

  /**
   * Px to scroll this frame: negative up, positive down, 0 outside the edge bands. Ramped
   * linearly across `EDGE_PX` so the speed is proportional to how far into the band the
   * finger is, which is what makes both a one-row nudge and a forty-row trip feel controlled.
   */
  function autoScrollStep() {
    if (!scroller) return 0
    const isDocument = scroller === document.scrollingElement || scroller === document.documentElement
    const top = isDocument ? 0 : scroller.getBoundingClientRect().top
    const bottom = isDocument ? window.innerHeight : scroller.getBoundingClientRect().bottom
    const fromTop = lastTouchY - top
    const fromBottom = bottom - lastTouchY
    if (fromTop < EDGE_PX) return -MAX_AUTO_SCROLL_PX * Math.min(1, (EDGE_PX - fromTop) / EDGE_PX)
    if (fromBottom < EDGE_PX) return MAX_AUTO_SCROLL_PX * Math.min(1, (EDGE_PX - fromBottom) / EDGE_PX)
    return 0
  }

  /**
   * Runs every frame for as long as a row is carried. It re-derives `dragOffset` from the
   * scroll it actually achieved rather than the scroll it asked for, so hitting the top or
   * bottom of the list simply stops the travel instead of letting the carried row drift away
   * from the finger.
   */
  function tickAutoScroll() {
    if (phase !== 'dragging') {
      rafId = null
      return
    }
    const step = autoScrollStep()
    if (step !== 0 && scroller) {
      const before = scroller.scrollTop
      scroller.scrollTop = before + step
      if (scroller.scrollTop !== before) {
        dragOffset.value = lastTouchY - startY + (scroller.scrollTop - startScrollTop)
      }
    }
    rafId = requestAnimationFrame(tickAutoScroll)
  }

  function stopAutoScroll() {
    if (rafId !== null) {
      cancelAnimationFrame(rafId)
      rafId = null
    }
  }

  function reset() {
    stopAutoScroll()
    scroller = null
    phase = 'idle'
    startIndex = null
    dragIndex.value = null
    dragOffset.value = 0
    rowHeight.value = 0
  }

  function onStart(event) {
    // Two fingers means a pinch/scroll, never a row pickup.
    if (event.touches.length !== 1) {
      reset()
      return
    }
    const touch = event.touches[0]
    startX = touch.clientX
    startY = touch.clientY
    lastTouchY = touch.clientY
    if (!event.target.closest?.(handle)) return
    const rowEl = event.target.closest?.('[data-row-index]')
    if (!rowEl) return
    grab(rowEl)
    phase = 'armed'
  }

  function grab(rowEl) {
    startIndex = Number(rowEl.dataset.rowIndex)
    scroller = scrollerFor(container.value)
    startScrollTop = scroller.scrollTop
    rowHeight.value = rowEl.getBoundingClientRect().height
  }

  function pickUp(element) {
    const rowEl = element.closest('[data-row-index]')
    if (phase !== 'idle' || !rowEl || !canHold()) return false
    grab(rowEl)
    dragIndex.value = startIndex
    phase = 'held'
    return true
  }

  function onMove(event) {
    if (phase === 'idle') return
    const touch = event.touches[0]
    if (!touch) return
    const dy = touch.clientY - startY

    const leftSlop = Math.abs(dy) > HOLD_SLOP_PX || Math.abs(touch.clientX - startX) > HOLD_SLOP_PX
    if (phase === 'armed' || (phase === 'held' && leftSlop)) {
      phase = 'dragging'
      dragIndex.value = startIndex
      // Only now, once the drag is real, does the list start scrolling itself — an armed
      // touch that is never moved must leave the list exactly as it found it.
      stopAutoScroll()
      rafId = requestAnimationFrame(tickAutoScroll)
    }

    // phase is 'held' or 'dragging' below this line. Even inside the slop the browser must not
    // start scrolling, or it cancels the touch.
    event.preventDefault()
    lastTouchY = touch.clientY
    // `dy` alone is how far the FINGER moved; the list may also have scrolled under it since
    // pickup. The carried row lives in the scrolling content, so its translate has to cover
    // both or it slides out from under the finger the moment auto-scroll starts.
    dragOffset.value = dy + (scroller ? scroller.scrollTop - startScrollTop : 0)
  }

  function onEnd(event) {
    if ((phase === 'held' || phase === 'dragging') && event.cancelable) event.preventDefault()
    if (phase === 'dragging' && dragIndex.value !== null) {
      const from = dragIndex.value
      const to = targetIndex.value
      if (to !== null && to !== from) onDrop(from, to)
    }
    // A release that never made it past 'armed' (a tap on the handle) never called
    // preventDefault above, so the browser's own click still fires normally.
    reset()
  }

  function shiftFor(index) {
    if (dragIndex.value === null || index === dragIndex.value) return 0
    const from = dragIndex.value
    const to = targetIndex.value
    // The carried row is conceptually "lifted out"; every row strictly between its start
    // and current target slides one row-height to close the gap it left (or open the gap
    // it's about to occupy), which is exactly the visual a reorder needs to be legible
    // while it's still in progress rather than only after release.
    if (to > from && index > from && index <= to) return -rowHeight.value
    if (to < from && index >= to && index < from) return rowHeight.value
    return 0
  }

  function attach(element) {
    element.addEventListener('touchstart', onStart, { passive: true })
    // Must be non-passive so the gated preventDefault() above is even allowed to do
    // anything — a passive listener silently ignores a later preventDefault() call, so
    // this can't be registered passively "just in case" and made conditional afterwards.
    element.addEventListener('touchmove', onMove, { passive: false })
    element.addEventListener('touchend', onEnd, { passive: false })
    // touchcancel (e.g. an incoming call, the OS taking the gesture for something else)
    // resets exactly like a plain reset — nothing was ever committed to `onDrop`, so
    // there is no write to undo and the rendered order was never touched, only the
    // in-progress transform offsets, which `reset()` zeroes.
    element.addEventListener('touchcancel', reset, { passive: true })
  }

  function detach(element) {
    reset()
    element.removeEventListener('touchstart', onStart)
    element.removeEventListener('touchmove', onMove)
    element.removeEventListener('touchend', onEnd)
    element.removeEventListener('touchcancel', reset)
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

  return { dragIndex, dragOffset, shiftFor, pickUp }
}
