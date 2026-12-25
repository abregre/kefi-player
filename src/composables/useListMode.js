import { computed, readonly, ref, shallowReactive } from 'vue'

const mode = ref(null)
const scope = ref(null)
const sheetOpen = ref(false)
const selected = shallowReactive(new Map())
let listAll = () => []

const selecting = computed(() => mode.value === 'select')
const reordering = computed(() => mode.value === 'reorder')

function exitListMode() {
  mode.value = null
  scope.value = null
  sheetOpen.value = false
  selected.clear()
  listAll = () => []
}

function startSelect({ scope: nextScope, key, track, all }) {
  exitListMode()
  mode.value = 'select'
  scope.value = nextScope
  listAll = all
  selected.set(key, track)
}

function startReorder() {
  exitListMode()
  mode.value = 'reorder'
}

function toggleSelected(key, track) {
  if (selected.has(key)) selected.delete(key)
  else selected.set(key, track)
  if (selected.size === 0) exitListMode()
}

function selectAll() {
  for (const [key, track] of listAll()) selected.set(key, track)
}

function dropSelected(shouldDrop) {
  for (const key of [...selected.keys()]) if (shouldDrop(key)) selected.delete(key)
  if (selecting.value && selected.size === 0) exitListMode()
}

export function useListMode() {
  return {
    mode: readonly(mode),
    scope: readonly(scope),
    selecting,
    reordering,
    selected,
    sheetOpen,
    startSelect,
    startReorder,
    toggleSelected,
    selectAll,
    dropSelected,
    exitListMode,
  }
}
