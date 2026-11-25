import { readonly, ref } from 'vue'
import { App } from '@capacitor/app'
import { Player } from '../plugins/player'

const outputTarget = ref('phone')
const haUrl = ref('')
const haToken = ref('')
const hasToken = ref(false)
const connected = ref(false)
const btConnected = ref(false)
const volume = ref(0)
const maxVolume = ref(0)
const castError = ref(null)
const haFolders = ref([])
const uploading = ref(false)
const uploadProgress = ref(null)
const testing = ref(false)

let listenersReady = false
let visibilityHandlerReady = false
let initPromise = null

function errorMessage(err) {
  if (err instanceof Error) return err.message
  if (typeof err === 'string') return err
  return 'Something went wrong'
}

function applyCastState(state) {
  if (!state) return
  outputTarget.value = state.outputTarget ?? 'phone'
  if (state.haUrl !== undefined) haUrl.value = state.haUrl ?? ''
  if (state.hasToken !== undefined) hasToken.value = Boolean(state.hasToken)
  connected.value = Boolean(state.connected)
  btConnected.value = Boolean(state.btConnected)
  volume.value = Number.isFinite(state.volume) ? state.volume : 0
  maxVolume.value = Number.isFinite(state.maxVolume) ? state.maxVolume : 0
  castError.value = state.error ?? null
}

async function attachListeners() {
  if (listenersReady) return
  listenersReady = true

  await Player.addListener('castState', (state) => {
    applyCastState(state)
  })
  await Player.addListener('haUploadProgress', (progress) => {
    uploadProgress.value = progress
  })
}

async function loadSettings() {
  try {
    const settings = await Player.getCastSettings()
    haUrl.value = settings?.haUrl ?? ''
    hasToken.value = Boolean(settings?.hasToken)
    haToken.value = settings?.haToken ?? ''
  } catch (err) {
    castError.value = errorMessage(err)
  }
}

async function refreshCastState() {
  try {
    const state = await Player.getCastState()
    applyCastState(state)
    return state
  } catch (err) {
    castError.value = errorMessage(err)
    return null
  }
}

function attachVisibilityHandler() {
  if (visibilityHandlerReady) return
  visibilityHandlerReady = true

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible') {
      refreshCastState()
    }
  })

  try {
    App.addListener('appStateChange', ({ isActive }) => {
      if (isActive) refreshCastState()
    })
  } catch {
  }
}

export async function initializeCast() {
  if (initPromise) return initPromise
  initPromise = (async () => {
    try {
      await attachListeners()
    } catch {
      listenersReady = false
    }
    attachVisibilityHandler()
    await Promise.allSettled([loadSettings(), refreshCastState()])
  })()
  return initPromise
}

async function saveAndTestSettings(urlOrOptions, tokenArg) {
  const payload = typeof urlOrOptions === 'object' && urlOrOptions !== null
    ? { haUrl: urlOrOptions.haUrl ?? '', haToken: urlOrOptions.haToken ?? '' }
    : { haUrl: urlOrOptions ?? '', haToken: tokenArg ?? '' }

  testing.value = true
  castError.value = null
  try {
    const result = await Player.saveAndTestCastSettings(payload)
    haUrl.value = payload.haUrl.trim()
    haToken.value = payload.haToken.trim()
    hasToken.value = Boolean(haToken.value)
    btConnected.value = Boolean(result.btConnected)
    if (Number.isFinite(result.volume)) volume.value = result.volume
    if (Number.isFinite(result.maxVolume)) maxVolume.value = result.maxVolume
    await refreshCastState()
    castError.value = result.error ?? null
    return result
  } catch (err) {
    const error = errorMessage(err)
    castError.value = error
    return {
      ok: false,
      haReachable: false,
      btConnected: false,
      volume: volume.value,
      maxVolume: maxVolume.value,
      error,
    }
  } finally {
    testing.value = false
  }
}

async function setOutputTarget(targetOrOptions) {
  const target = typeof targetOrOptions === 'object' && targetOrOptions !== null
    ? targetOrOptions.target
    : targetOrOptions
  try {
    const state = await Player.setOutputTarget({ target })
    applyCastState(state)
    return state
  } catch (err) {
    castError.value = errorMessage(err)
    return null
  }
}

async function toggleOutputTarget() {
  return setOutputTarget(outputTarget.value === 'h30' ? 'phone' : 'h30')
}

async function setVolume(level) {
  const numeric = Number(level)
  if (!Number.isFinite(numeric)) return null
  const clamped = Math.max(0, Math.min(1, numeric))
  try {
    const state = await Player.setCastVolume({ level: clamped })
    applyCastState(state)
    return state
  } catch (err) {
    castError.value = errorMessage(err)
    return null
  }
}

async function stepVolume(delta) {
  if (maxVolume.value <= 0) return null
  const level = Math.max(0, Math.min(1, (volume.value + delta) / maxVolume.value))
  return setVolume(level)
}

async function loadFolders() {
  try {
    const result = await Player.listHaFolders()
    const folders = Array.isArray(result?.folders) ? result.folders : []
    haFolders.value = folders
    return folders
  } catch (err) {
    castError.value = errorMessage(err)
    return []
  }
}

async function sendTrack(options, folderArg) {
  const payload = typeof folderArg === 'string'
    ? {
        uri: options?.uri ?? '',
        folder: folderArg,
        filename: options?.displayName ?? options?.filename ?? '',
      }
    : {
        uri: options?.uri ?? '',
        folder: options?.folder ?? '',
        filename: options?.filename ?? '',
      }

  uploading.value = true
  castError.value = null
  uploadProgress.value = {
    done: 0,
    total: 1,
    currentTitle: payload.filename,
    failed: 0,
  }
  try {
    return await Player.sendTrackToHa(payload)
  } catch (err) {
    castError.value = errorMessage(err)
    return null
  } finally {
    uploading.value = false
  }
}

async function sendPlaylist(options, folderArg) {
  const payload = typeof folderArg === 'string'
    ? {
        uris: Array.isArray(options)
          ? options.map((item) => (typeof item === 'string' ? item : item?.uri ?? '')).filter(Boolean)
          : [],
        folder: folderArg,
      }
    : {
        uris: Array.isArray(options?.uris) ? options.uris : [],
        folder: options?.folder ?? '',
      }

  uploading.value = true
  castError.value = null
  uploadProgress.value = {
    done: 0,
    total: payload.uris.length,
    currentTitle: '',
    failed: 0,
  }
  try {
    return await Player.sendPlaylistToHa(payload)
  } catch (err) {
    castError.value = errorMessage(err)
    return null
  } finally {
    uploading.value = false
  }
}

export function useCast() {
  return {
    outputTarget: readonly(outputTarget),
    haUrl: readonly(haUrl),
    haToken: readonly(haToken),
    hasToken: readonly(hasToken),
    connected: readonly(connected),
    btConnected: readonly(btConnected),
    volume: readonly(volume),
    maxVolume: readonly(maxVolume),
    castError: readonly(castError),
    haFolders: readonly(haFolders),
    uploading: readonly(uploading),
    uploadProgress: readonly(uploadProgress),
    testing: readonly(testing),
    saveAndTestSettings,
    setOutputTarget,
    toggleOutputTarget,
    setVolume,
    stepVolume,
    loadFolders,
    sendTrack,
    sendPlaylist,
    refreshCastState,
  }
}
