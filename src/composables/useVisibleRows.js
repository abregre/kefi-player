import { computed, onBeforeUnmount, ref, watch } from 'vue'

const OVERSCAN = 16
const STEP = 8
const ESTIMATED_ROW_PX = 64

export function useVisibleRows(container, { rowCount, pinned = () => null }) {
  const rowHeight = ref(ESTIMATED_ROW_PX)
  const first = ref(0)
  const last = ref(OVERSCAN * 2)
  let scroller = null
  let observer = null

  const range = computed(() => {
    const count = rowCount()
    let start = Math.max(0, first.value - OVERSCAN)
    let end = last.value + OVERSCAN
    const held = pinned()
    if (held !== null) {
      start = Math.min(start, held)
      end = Math.max(end, held + 1)
    }
    end = Math.min(count, end)
    start = Math.min(start, Math.max(0, end - 1))
    return { start, end }
  })

  const padding = computed(() => ({
    paddingTop: `${range.value.start * rowHeight.value}px`,
    paddingBottom: `${(rowCount() - range.value.end) * rowHeight.value}px`,
  }))

  function update() {
    const list = container.value
    if (!list || !scroller) return
    const height = list.querySelector('[data-row-index]')?.getBoundingClientRect().height
    if (height && Math.abs(height - rowHeight.value) > 0.01) rowHeight.value = height
    const above = scroller.getBoundingClientRect().top - list.getBoundingClientRect().top
    const top = Math.max(0, Math.floor(above / rowHeight.value))
    const bottom = Math.ceil((above + scroller.clientHeight) / rowHeight.value)
    first.value = Math.floor(top / STEP) * STEP
    last.value = Math.max(0, Math.ceil(bottom / STEP) * STEP)
  }

  function detach() {
    scroller?.removeEventListener('scroll', update)
    observer?.disconnect()
    scroller = null
    observer = null
  }

  watch(
    container,
    (list) => {
      detach()
      if (!list) return
      scroller = list.closest('.content')
      scroller.addEventListener('scroll', update, { passive: true })
      observer = new ResizeObserver(update)
      observer.observe(scroller)
      observer.observe(list)
      update()
    },
    { immediate: true, flush: 'post' },
  )

  watch(rowCount, update, { flush: 'post' })

  onBeforeUnmount(detach)

  return { range, padding }
}
