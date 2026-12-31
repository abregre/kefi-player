<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { useI18n } from '../i18n'
import { useListMode } from '../composables/useListMode'
import { usePlayer } from '../composables/usePlayer'
import { usePlaylists } from '../composables/usePlaylists'

const { t } = useI18n()
const { scope, selecting, selected, sheetOpen, selectAll, startReorder, dropSelected, exitListMode } = useListMode()
const player = usePlayer()
const {
  playlists,
  isFavorite,
  setFavorites,
  createPlaylist,
  addToPlaylist,
  removeFromPlaylist,
  deleteFromDevice,
  errorMessage,
} = usePlaylists()

const step = ref('menu')
const creating = ref(false)
const newName = ref('')
const nameInput = ref(null)
const busy = ref(false)
const notice = ref('')

const tracks = computed(() => [...selected.values()])
const libraryTracks = computed(() => tracks.value.filter((track) => track.displayName !== undefined))
const inQueue = computed(() => scope.value?.kind === 'queue')
const allFavourite = computed(() => libraryTracks.value.length > 0 && libraryTracks.value.every(isFavorite))
const countLabel = computed(() =>
  selected.size === 1 ? t('selection.countOne') : t('selection.count', { count: selected.size }),
)
const title = computed(() => {
  if (step.value === 'playlist') return t('trackMenu.addToPlaylist')
  if (step.value === 'confirmDelete') return t('trackMenu.deleteFromDevice')
  return countLabel.value
})

function openStep(next) {
  step.value = next
  creating.value = false
  newName.value = ''
  notice.value = ''
}

watch(sheetOpen, (open) => {
  if (open) openStep('menu')
})

watch(creating, async (showing) => {
  if (!showing) return
  await nextTick()
  nameInput.value?.focus()
})

async function run(action) {
  if (busy.value) return
  busy.value = true
  notice.value = ''
  try {
    const problem = await action()
    if (problem) notice.value = problem
    else exitListMode()
  } catch {
    notice.value = t('trackMenu.actionFailed')
  } finally {
    busy.value = false
  }
}

const failure = () => (errorMessage.value ? t('trackMenu.actionFailed') : '')

function onFavourite() {
  run(async () => {
    await setFavorites(libraryTracks.value, !allFavourite.value)
    return failure()
  })
}

function onQueueAction(action) {
  run(async () => ((await player[action](tracks.value)) ? '' : t('trackMenu.actionFailed')))
}

function onRemoveFromQueue() {
  run(async () =>
    (await player.removeQueueItems([...selected.keys()])) ? '' : t('trackMenu.actionFailed'),
  )
}

function onRemoveFromPlaylist() {
  run(async () => {
    await removeFromPlaylist(scope.value.playlistId, tracks.value)
    return failure()
  })
}

function onAddTo(playlist) {
  run(async () => {
    await addToPlaylist(playlist.id, libraryTracks.value)
    return failure()
  })
}

function onCreateAndAdd() {
  const name = newName.value.trim()
  if (!name) return
  run(async () => {
    const id = await createPlaylist(name)
    if (id !== null) await addToPlaylist(id, libraryTracks.value)
    return failure()
  })
}

function onDelete() {
  run(async () => {
    const total = tracks.value.length
    const { deleted, deletedUris, cancelled } = await deleteFromDevice(tracks.value)
    if (deleted === total) return ''
    const gone = new Set(deletedUris)
    dropSelected((key) => gone.has(selected.get(key).uri))
    if (deleted === 0 && cancelled) return t('trackMenu.deleteCancelled')
    return t('selection.deletePartial', { done: deleted, count: total })
  })
}
</script>

<template>
  <button v-if="selecting" type="button" class="pill" @click="sheetOpen = true">
    <span>{{ countLabel }}</span>
    <span class="pill-action">{{ t('selection.actions') }}</span>
  </button>

  <Transition name="selection-menu">
    <div v-if="selecting && sheetOpen" class="backdrop" @click.self="sheetOpen = false">
      <div class="sheet" role="dialog" aria-modal="true" :aria-label="title">
        <div class="sheet-header">
          <button
            v-if="step !== 'menu'"
            type="button"
            class="icon-button"
            :aria-label="t('trackMenu.back')"
            @click="openStep('menu')"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9">
              <path d="m16 5-7 7 7 7" />
            </svg>
          </button>
          <p class="sheet-title">{{ title }}</p>
          <button
            type="button"
            class="icon-button"
            :aria-label="t('trackMenu.close')"
            @click="sheetOpen = false"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9">
              <path d="M6 6l12 12M18 6 6 18" />
            </svg>
          </button>
        </div>

        <div v-if="step === 'menu'" class="menu-tiles">
            <button
              type="button"
              class="option"
              :disabled="busy || libraryTracks.length === 0"
              @click="onFavourite"
            >
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z" /></svg>
              </span>
              <span class="option-label">{{ allFavourite ? t('trackMenu.unfavourite') : t('trackMenu.favourite') }}</span>
            </button>

            <button
              type="button"
              class="option"
              :disabled="busy || libraryTracks.length === 0"
              @click="openStep('playlist')"
            >
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M4 6h11M4 12h11M4 18h6M17 15v6M14 18h6" /></svg>
              </span>
              <span class="option-label">{{ t('trackMenu.addToPlaylist') }}</span>
            </button>

            <button
              v-if="!inQueue"
              type="button"
              class="option"
              :disabled="busy"
              @click="onQueueAction('playNext')"
            >
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M4 7h9M4 12h9M4 17h9M16 9v8M12 13h8" /></svg>
              </span>
              <span class="option-label">{{ t('trackMenu.playNext') }}</span>
            </button>

            <button
              v-if="!inQueue"
              type="button"
              class="option"
              :disabled="busy"
              @click="onQueueAction('addToQueue')"
            >
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M4 7h11M4 12h11M4 17h11M18 14v7M14.5 17.5h7" /></svg>
              </span>
              <span class="option-label">{{ t('trackMenu.addToQueue') }}</span>
            </button>

            <button
              type="button"
              class="option"
              :disabled="busy"
              @click="selectAll"
            >
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="m3 12 4 4L15 7M12 15l1.5 1.5L22 7" /></svg>
              </span>
              <span class="option-label">{{ t('selection.all') }}</span>
            </button>

            <button v-if="scope?.canReorder" type="button" class="option" :disabled="busy" @click="startReorder">
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                  <path d="M3 7h10M3 12h10M3 17h10M18.5 5v14M16 7.5 18.5 5 21 7.5M16 16.5l2.5 2.5 2.5-2.5" />
                </svg>
              </span>
              <span class="option-label">{{ t('reorder.action') }}</span>
            </button>

            <button
              v-if="inQueue"
              type="button"
              class="option danger-option"
              :disabled="busy"
              @click="onRemoveFromQueue"
            >
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M5 7h14M9 7V5h6v2M8 7l1 12h6l1-12M11 11v4M13 11v4" /></svg>
              </span>
              <span class="option-label">{{ t('trackMenu.removeFromQueue') }}</span>
            </button>

            <button
              v-if="scope?.playlistId"
              type="button"
              class="option danger-option"
              :disabled="busy"
              @click="onRemoveFromPlaylist"
            >
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M4 6h11M4 12h11M4 18h6M14 18h6" /></svg>
              </span>
              <span class="option-label">{{ t('trackMenu.removeFromPlaylist') }}</span>
            </button>

            <button
              v-if="!inQueue"
              type="button"
              class="option danger-option"
              :disabled="busy"
              @click="openStep('confirmDelete')"
            >
              <span class="option-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M4 7h16M9 7V5a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2m2 0-.867 12.142A2 2 0 0 1 14.138 21H9.862a2 2 0 0 1-1.995-1.858L7 7" /></svg>
              </span>
              <span class="option-label">{{ t('trackMenu.deleteFromDevice') }}</span>
            </button>
        </div>

        <div v-else-if="step === 'confirmDelete'" class="confirm-delete">
          <p class="confirm-message">
            {{
              tracks.length === 1
                ? t('trackMenu.confirmDelete', { name: tracks[0].title })
                : t('selection.confirmDelete', { count: tracks.length })
            }}
          </p>
          <div class="confirm-actions">
            <button type="button" class="text-button" :disabled="busy" @click="openStep('menu')">
              {{ t('trackMenu.cancel') }}
            </button>
            <button type="button" class="text-button danger" :disabled="busy" @click="onDelete">
              {{ t('trackMenu.delete') }}
            </button>
          </div>
        </div>

        <template v-else>
          <button
            v-for="playlist in playlists"
            :key="playlist.id"
            type="button"
            class="option"
            :disabled="busy"
            @click="onAddTo(playlist)"
          >
            <span class="option-label">{{ playlist.name }}</span>
            <span class="option-meta">
              {{ t('trackMenu.playlistTrackCount', { count: playlist.count }) }}
            </span>
          </button>

          <button v-if="!creating" type="button" class="option" :disabled="busy" @click="creating = true">
            <span class="option-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
                <path d="M12 5v14M5 12h14" />
              </svg>
            </span>
            <span class="option-label">{{ t('trackMenu.newPlaylist') }}</span>
          </button>

          <form v-else class="new-playlist-form" @submit.prevent="onCreateAndAdd">
            <input
              ref="nameInput"
              v-model="newName"
              type="text"
              class="new-playlist-input"
              :placeholder="t('trackMenu.newPlaylistPlaceholder')"
              :aria-label="t('trackMenu.newPlaylistPlaceholder')"
              :disabled="busy"
            />
            <div class="new-playlist-actions">
              <button type="button" class="text-button" :disabled="busy" @click="creating = false">
                {{ t('trackMenu.cancel') }}
              </button>
              <button type="submit" class="text-button primary" :disabled="busy || !newName.trim()">
                {{ t('trackMenu.createAndAdd') }}
              </button>
            </div>
          </form>
        </template>

        <p v-if="notice" class="notice" role="status">{{ notice }}</p>
      </div>
    </div>
  </Transition>
</template>

<style scoped>
.pill {
  position: absolute;
  left: 50%;
  bottom: 0.9rem;
  z-index: 10;
  translate: -50%;
  display: flex;
  align-items: center;
  gap: 0.9rem;
  padding: 0.75rem 1.2rem;
  border: 0;
  border-radius: 999px;
  background: var(--accent);
  color: var(--on-accent);
  font-size: 0.88rem;
  font-weight: 600;
  white-space: nowrap;
  box-shadow: 0 8px 24px rgb(0 0 0 / 40%);
}

.pill-action {
  padding-left: 0.9rem;
  border-left: 1px solid color-mix(in srgb, var(--on-accent) 35%, transparent);
}

.sheet {
  width: 100%;
  max-height: 80vh;
  overflow-y: auto;
  background: var(--surface-1);
  border-top: 1px solid var(--border);
  border-radius: 0.9rem 0.9rem 0 0;
  padding: 0.5rem 0 calc(var(--safe-bottom) + 0.5rem);
  transition: transform 0.22s ease;
}

.selection-menu-enter-active,
.selection-menu-leave-active {
  transition: opacity 0.2s ease;
}

.selection-menu-enter-from,
.selection-menu-leave-to {
  opacity: 0;
}

.selection-menu-enter-from .sheet,
.selection-menu-leave-to .sheet {
  transform: translateY(100%);
}

@media (prefers-reduced-motion: reduce) {
  .backdrop,
  .sheet {
    transition: none;
  }
}

.backdrop {
  position: fixed;
  inset: 0;
  z-index: 50;
  display: flex;
  align-items: flex-end;
  background: rgb(8 10 10 / 55%);
}

.sheet-header {
  display: flex;
  align-items: center;
  gap: 0.4rem;
  padding: 0.4rem 0.5rem 0.6rem;
}

.sheet-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  padding: 0 0.2rem;
  font-size: 0.95rem;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.icon-button {
  flex-shrink: 0;
  width: 2.4rem;
  height: 2.4rem;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
}

.icon-button svg {
  width: 1.3rem;
  height: 1.3rem;
}

.option {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  width: 100%;
  min-height: 2.6rem;
  padding: 0.75rem 1rem;
  background: transparent;
  border: 0;
  text-align: left;
  font-size: 0.92rem;
}

.option:active {
  background: var(--surface-2);
}

.option:disabled {
  opacity: 0.5;
}

.option-icon {
  flex-shrink: 0;
  display: grid;
  place-items: center;
  width: 1.5rem;
  height: 1.5rem;
  color: var(--text-muted);
}

.option-icon svg {
  width: 100%;
  height: 100%;
}

.option-label {
  flex: 1;
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.option-meta {
  flex-shrink: 0;
  font-size: 0.78rem;
  color: var(--text-muted);
}

.menu-tiles {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0.5rem;
  padding: 0.25rem 0.75rem 0.45rem;
}

.menu-tiles .option {
  min-height: 5.9rem;
  padding: 0.6rem 0.35rem;
  flex-direction: column;
  justify-content: center;
  gap: 0.45rem;
  border: 1px solid var(--border);
  border-radius: 0.65rem;
  background: var(--surface-2);
  text-align: center;
}

.menu-tiles .option:active {
  background: var(--accent-soft);
}

.menu-tiles .option-icon {
  width: 1.65rem;
  height: 1.65rem;
}

.menu-tiles .option-label {
  flex: initial;
  width: 100%;
  min-height: 2.15em;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  white-space: normal;
  font-size: 0.74rem;
  line-height: 1.15;
}

.menu-tiles .danger-option {
  color: var(--danger);
  border-color: color-mix(in srgb, var(--danger) 35%, var(--border));
}

.menu-tiles .danger-option .option-icon {
  color: var(--danger);
}

.confirm-delete {
  padding: 0.5rem 1rem 0.25rem;
}

.confirm-message {
  margin: 0 0 0.6rem;
  font-size: 0.9rem;
  line-height: 1.4;
}

.confirm-actions {
  display: flex;
  justify-content: flex-end;
  gap: 0.5rem;
}

.new-playlist-form {
  padding: 0.5rem 1rem 0.25rem;
}

.new-playlist-input {
  width: 100%;
  padding: 0.6rem 0.75rem;
  background: var(--surface-2);
  border: 1px solid var(--border);
  border-radius: 0.6rem;
  color: var(--text);
  font: inherit;
  font-size: 0.9rem;
  user-select: text;
  -webkit-user-select: text;
}

.new-playlist-input:focus {
  outline: none;
  border-color: var(--accent);
}

.new-playlist-actions {
  display: flex;
  justify-content: flex-end;
  gap: 0.5rem;
  margin-top: 0.6rem;
}

.text-button {
  padding: 0.5rem 0.75rem;
  border-radius: 0.5rem;
  border: 0;
  background: transparent;
  color: var(--text-muted);
  font-size: 0.85rem;
}

.text-button.primary {
  color: var(--on-accent);
  background: var(--accent);
}

.text-button.danger {
  color: var(--danger);
  background: var(--danger-soft);
}

.text-button:disabled {
  opacity: 0.5;
}

.notice {
  color: var(--danger);
  background: var(--danger-soft);
  margin: 0.4rem 1rem 0.2rem;
  padding: 0.55rem 0.7rem;
  border-radius: 0.5rem;
  font-size: 0.8rem;
  line-height: 1.4;
}
</style>
