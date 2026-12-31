import { computed, readonly, ref, toRaw } from 'vue'
import { Ytdlp } from '../plugins/ytdlp'
import { useLibrary } from './useLibrary'
import { usePlaylists } from './usePlaylists'

/**
 * @typedef {import('../plugins/ytdlp').Bitrate} Bitrate
 * @typedef {import('../plugins/ytdlp').StorageLocationInfo} StorageLocationInfo
 * @typedef {import('../plugins/ytdlp').VideoInfo} VideoInfo
 * @typedef {import('../plugins/ytdlp').DownloadResult} DownloadResult
 * @typedef {import('../plugins/ytdlp').ListInfo} ListInfo
 * @typedef {import('../plugins/ytdlp').ListTrack} ListTrack
 */

/**
 * @typedef {'queued' | 'downloading' | 'converting' | 'done' | 'failed' | 'cancelled'} JobStatus
 */

/**
 * @typedef {Object} Job
 * @property {string} id
 * @property {string} url
 * @property {string} title
 * @property {string | null} thumbnail
 * @property {JobStatus} status
 * @property {number} progress
 * @property {number} etaSeconds
 * @property {number} [durationSeconds] Source media duration, used by the native conversion meter.
 * @property {string} [error]
 * @property {string} [code]
 * @property {string} [displayName]
 * @property {number} [size]
 * @property {string} [uri] content:// (or FileProvider) URI of the saved file, for playback.
 * @property {string} [location] Where it was saved, e.g. "Music/YTMP3".
 * @property {string} [line] Latest raw yt-dlp line, shown in the detail row.
 */

/**
 * @typedef {Job & { position: number }} ListItem
 */

/**
 * @typedef {Object} ListJob
 * @property {string} id
 * @property {'list'} kind
 * @property {string} title
 * @property {string | null} thumbnail
 * @property {Bitrate} bitrate
 * @property {ListItem[]} items
 * @property {number | null} playlistId
 */

// Module-level state: declared OUTSIDE the exported function so every component that
// mounts the (hidden) downloader tab shares one instance instead of each
// `useDownloads()` call getting its own private copy. Mirrors
// `src/composables/usePlayer.js:12-35`.
/** @type {import('vue').Ref<Array<Job | ListJob>>} */
const jobs = ref([])
const listSheetOpen = ref(false)
/** @type {Set<string>} */
const unsettledLists = new Set()
let libraryRefresh = Promise.resolve()
const engineVersion = ref('')
const isPreparing = ref(false)
const engineError = ref('')
const isUpdating = ref(false)
const isCheckingUpdate = ref(false)
const updateAvailable = ref(false)
/** @type {import('vue').Ref<string | null>} */
const latestVersion = ref(null)
/** True when the check itself could not run (offline, GitHub rate limit). */
const updateCheckFailed = ref(false)
/** @type {import('vue').Ref<StorageLocationInfo>} */
const storageLocation = ref({
  label: 'Music/YTMP3',
  isCustom: false,
  uri: null,
  cancelled: false,
})

// This app namespaces every localStorage/preferences key `kefi.*` (see
// `src/i18n/index.js:7`) — ytmp3 used the bare key `ytmp3.ytdlpUpdatedAt`, which would
// collide in spirit (though not literally, different origin) with this app's own
// naming convention, so it is renamed rather than copied verbatim.
const LAST_UPDATE_KEY = 'kefi.downloader.ytdlpUpdatedAt'
const UPDATE_INTERVAL_MILLIS = 24 * 60 * 60 * 1000

/** @returns {boolean} */
function shouldAutoUpdate() {
  const last = Number(localStorage.getItem(LAST_UPDATE_KEY) ?? 0)
  return !Number.isFinite(last) || Date.now() - last > UPDATE_INTERVAL_MILLIS
}

let listenersReady = false

/**
 * @param {string} id
 * @returns {Job | undefined}
 */
function findJob(id) {
  return jobs.value.flatMap((job) => (job.kind === 'list' ? job.items : [job])).find((job) => job.id === id)
}

/**
 * @param {string} listId
 * @returns {ListJob | undefined}
 */
function findList(listId) {
  return jobs.value.find((job) => job.kind === 'list' && job.id === listId)
}

/**
 * @param {string} itemId
 * @returns {ListJob | undefined}
 */
function findOwner(itemId) {
  return jobs.value.find((job) => job.kind === 'list' && job.items.some((item) => item.id === itemId))
}

/**
 * @param {JobStatus} status
 * @returns {boolean}
 */
function isActive(status) {
  return status === 'queued' || status === 'downloading' || status === 'converting'
}

function refreshLibrary() {
  libraryRefresh = libraryRefresh.then(async () => {
    const library = useLibrary()
    await library.load()
    await library.reload()
    await usePlaylists().initializePlaylists()
  })
}

/** @param {string} itemId */
function settleOwner(itemId) {
  const list = findOwner(itemId)
  if (!list || !unsettledLists.has(list.id) || list.items.some((item) => isActive(item.status))) return
  unsettledLists.delete(list.id)
  if (list.items.some((item) => item.status === 'done')) refreshLibrary()
}

async function askForPermissions() {
  try {
    const { notifications, storage } = await Ytdlp.checkPermissions()
    const permissions = []
    if (notifications === 'prompt') permissions.push('notifications')
    if (storage?.startsWith('prompt')) permissions.push('storage')
    if (permissions.length) await Ytdlp.requestPermissions({ permissions })
  } catch {}
}

/**
 * @param {Job} job
 * @param {Bitrate} bitrate
 * @param {{ id: string, name: string, position: number }} [list]
 * @returns {Promise<void>}
 */
async function runDownload(job, bitrate, list) {
  const { id, url, durationSeconds = 0 } = job
  try {
    await Ytdlp.download({
      url,
      jobId: id,
      bitrate,
      durationSeconds,
      embedThumbnail: true,
      ...(list && { list }),
    })
    // Terminal state is applied by the 'completed' listener.
  } catch (err) {
    // The 'failed'/'cancelled' listeners normally cover this. This catch is for
    // rejections that never emit an event, such as argument validation.
    const current = findJob(id)
    if (!current || !isActive(current.status)) return
    if (err?.code === 'CANCELLED') {
      current.status = 'cancelled'
    } else {
      current.status = 'failed'
      current.error = errorMessage(err)
      current.code = err?.code
    }
    settleOwner(id)
  }
}

/**
 * @param {unknown} err
 * @returns {string}
 */
function errorMessage(err) {
  if (err instanceof Error) return err.message
  if (typeof err === 'string') return err
  return 'Something went wrong'
}

/**
 * Registered once for the app's lifetime. Progress and terminal states arrive as events
 * rather than only via the download() promise, so a download still reports correctly if
 * the promise is lost. Mirrors the attach-once guard in `usePlayer.js:125-135`.
 */
async function attachListeners() {
  if (listenersReady) return
  listenersReady = true

  await Ytdlp.addListener('progress', (event) => {
    const job = findJob(event.jobId)
    if (!job || !isActive(job.status)) return
    // yt-dlp reports -1 until the first bytes land. During conversion the native layer
    // samples the MP3 that ffmpeg is really writing, so this is a second, independent
    // 0–100 curve rather than the download percentage carried over into the next phase.
    job.line = event.line
    if (event.phase === 'converting') {
      // The last downloader callback is normally 100%. It describes received bytes,
      // not encoded audio, so never carry it into the conversion bar.
      if (job.status !== 'converting') {
        job.status = 'converting'
        job.progress = 0
        job.etaSeconds = 0
      }
      if (event.measured) {
        job.progress = event.progress < 0 ? job.progress : event.progress
        job.etaSeconds = event.etaSeconds
      }
    } else {
      job.progress = event.progress < 0 ? job.progress : event.progress
      job.etaSeconds = event.etaSeconds
      job.status = 'downloading'
    }
  })

  await Ytdlp.addListener('completed', (event) => {
    const job = findJob(event.jobId)
    if (!job) return
    const list = findOwner(job.id)
    if (list) {
      if (job.status !== 'done') unsettledLists.add(list.id)
      if (event.playlistId != null) list.playlistId = event.playlistId
    }
    job.status = 'done'
    job.progress = 100
    job.displayName = event.displayName
    job.size = event.size
    job.uri = event.uri
    job.location = event.location
    job.title = event.title || job.title
    settleOwner(job.id)
  })

  await Ytdlp.addListener('failed', (event) => {
    const job = findJob(event.jobId)
    // Only act if the job is still active: a stale event for a job the user already
    // cleared (or that already reached a terminal state some other way) must not
    // resurrect it.
    if (!job || !isActive(job.status)) return
    job.status = 'failed'
    job.error = event.error
    job.code = event.code
    settleOwner(job.id)
  })

  await Ytdlp.addListener('cancelled', (event) => {
    const job = findJob(event.jobId)
    if (!job || !isActive(job.status)) return
    job.status = 'cancelled'
    settleOwner(job.id)
  })
}

export function useDownloads() {
  /**
   * Call once when the (hidden) downloader screen mounts: unpacks yt-dlp/ffmpeg and
   * wires up events. Deliberately NOT called at app start — a user who never unlocks
   * the hidden tab must generate zero network traffic, so the once-per-24h nightly
   * auto-update below only ever runs from here, triggered by the downloader screen's
   * own mount, not by app start.
   * @returns {Promise<void>}
   */
  async function initialize() {
    isPreparing.value = true
    engineError.value = ''
    try {
      await attachListeners()
      const { version } = await Ytdlp.prepare()
      engineVersion.value = version
      storageLocation.value = await Ytdlp.getStorageLocation()

      // The yt-dlp bundled in the APK is a stable release, and as of 2026-08 stable
      // cannot download YouTube at all -- so the very first time the downloader screen
      // is opened, this installs nightly outright rather than waiting for the user to
      // notice a broken download. Later opens only check and offer (see
      // refreshUpdateStatus below).
      if (shouldAutoUpdate()) {
        isUpdating.value = true
        try {
          await updateEngine('nightly')
        } catch {
          // Offline, or GitHub unreachable. The existing binary still works for other
          // sites, and the Update button can retry.
        } finally {
          isUpdating.value = false
        }
      }

      await refreshUpdateStatus()
    } catch (err) {
      engineError.value = errorMessage(err)
    } finally {
      isPreparing.value = false
    }
  }

  /**
   * Asks whether a newer yt-dlp exists, so the UI can hide the Update button when there
   * is nothing to install.
   * @returns {Promise<void>}
   */
  async function refreshUpdateStatus() {
    isCheckingUpdate.value = true
    updateCheckFailed.value = false
    try {
      const result = await Ytdlp.checkForUpdate({ channel: 'nightly' })
      updateAvailable.value = result.updateAvailable
      latestVersion.value = result.latest
      if (result.installed) engineVersion.value = result.installed
    } catch {
      // Cannot prove the engine is current, so leave the button reachable rather than
      // hiding a working action behind a failed network call.
      updateCheckFailed.value = true
      updateAvailable.value = false
    } finally {
      isCheckingUpdate.value = false
    }
  }

  /**
   * @param {string} url
   * @returns {Promise<VideoInfo>}
   */
  async function lookup(url) {
    return Ytdlp.getInfo({ url })
  }

  /**
   * @param {string} url
   * @param {VideoInfo | null} info
   * @param {Bitrate} bitrate
   * @returns {Promise<void>}
   */
  async function start(url, info, bitrate) {
    await askForPermissions()
    const id = crypto.randomUUID()
    jobs.value.unshift({
      id,
      url,
      title: info?.title ?? url,
      thumbnail: info?.thumbnail ?? null,
      durationSeconds: info?.duration ?? 0,
      status: 'queued',
      progress: 0,
      etaSeconds: 0,
    })

    await runDownload(findJob(id), bitrate)
  }

  /**
   * @param {string} url
   * @returns {Promise<ListInfo>}
   */
  async function lookupList(url) {
    return Ytdlp.getList({ url })
  }

  /**
   * @param {ListInfo} list
   * @param {ListTrack[]} tracks
   * @param {Bitrate} bitrate
   * @returns {Promise<void>}
   */
  async function startList(list, tracks, bitrate) {
    await askForPermissions()
    const id = crypto.randomUUID()
    const originals = list.tracks.map((track) => toRaw(track))
    jobs.value.unshift({
      id,
      kind: 'list',
      title: list.title,
      thumbnail: list.thumbnail,
      bitrate,
      items: tracks.map((track) => ({
        id: crypto.randomUUID(),
        url: track.url,
        title: track.title,
        thumbnail: track.thumbnail,
        durationSeconds: track.duration,
        position: originals.indexOf(toRaw(track)),
        status: 'queued',
        progress: 0,
        etaSeconds: 0,
      })),
      playlistId: null,
    })
    unsettledLists.add(id)

    await Promise.all(
      findList(id).items.map((item) =>
        runDownload(item, bitrate, { id, name: list.title, position: item.position }),
      ),
    )
  }

  /**
   * @param {string} listId
   * @param {string} itemId
   * @returns {Promise<void>}
   */
  async function retry(listId, itemId) {
    const list = findList(listId)
    const item = list?.items.find((candidate) => candidate.id === itemId)
    if (!item || (item.status !== 'failed' && item.status !== 'cancelled')) return
    Object.assign(item, {
      id: crypto.randomUUID(),
      status: 'queued',
      progress: 0,
      etaSeconds: 0,
      error: undefined,
      code: undefined,
      line: undefined,
    })
    unsettledLists.add(listId)
    await askForPermissions()
    await runDownload(item, list.bitrate, { id: listId, name: list.title, position: item.position })
  }

  /**
   * @param {string} id
   * @returns {Promise<void>}
   */
  async function cancelList(id) {
    const list = findList(id)
    if (!list) return
    for (const item of [...list.items].reverse()) {
      if (isActive(item.status)) await cancel(item.id)
    }
  }

  /**
   * @param {ListJob} list
   * @returns {number}
   */
  function listProgress(list) {
    const total = list.items.reduce((sum, { status, progress }) => {
      if (status === 'queued') return sum
      if (status === 'downloading') return sum + progress / 2
      if (status === 'converting') return sum + 50 + progress / 2
      return sum + 100
    }, 0)
    return total / list.items.length
  }

  /** @returns {Promise<void>} */
  function waitForLibrary() {
    return libraryRefresh
  }

  /**
   * @param {string} id
   * @returns {Promise<void>}
   */
  async function cancel(id) {
    await Ytdlp.cancel({ jobId: id })
    const job = findJob(id)
    if (job && isActive(job.status)) {
      job.status = 'cancelled'
      settleOwner(id)
    }
  }

  /** @param {string} id */
  function remove(id) {
    const index = jobs.value.findIndex((job) => job.id === id)
    if (index !== -1) jobs.value.splice(index, 1)
  }

  function markCropped(id, size) {
    const job = findJob(id)
    if (job) job.size = size
    refreshLibrary()
  }

  /**
   * Opens a finished download in the device's audio player.
   * @param {Job} job
   * @returns {Promise<void>}
   */
  async function play(job) {
    if (!job.uri) throw new Error('That download has no file to play')
    await Ytdlp.openFile({ uri: job.uri })
  }

  /**
   * @param {'nightly' | 'stable' | 'master'} [channel]
   * @returns {Promise<string>}
   */
  async function updateEngine(channel = 'nightly') {
    const { status, version } = await Ytdlp.updateYtdlp({ channel })
    engineVersion.value = version
    latestVersion.value = version
    updateAvailable.value = false
    updateCheckFailed.value = false
    localStorage.setItem(LAST_UPDATE_KEY, String(Date.now()))
    return status
  }

  return {
    jobs: readonly(jobs),
    engineVersion: readonly(engineVersion),
    isPreparing: readonly(isPreparing),
    isUpdating: readonly(isUpdating),
    isCheckingUpdate: readonly(isCheckingUpdate),
    updateAvailable: readonly(updateAvailable),
    latestVersion: readonly(latestVersion),
    updateCheckFailed: readonly(updateCheckFailed),
    engineError: readonly(engineError),
    storageLocation: readonly(storageLocation),
    listSheetOpen,
    activeCount: computed(
      () =>
        jobs.value.filter((job) =>
          job.kind === 'list' ? job.items.some((item) => isActive(item.status)) : isActive(job.status),
        ).length,
    ),
    initialize,
    lookup,
    start,
    lookupList,
    startList,
    retry,
    cancel,
    cancelList,
    listProgress,
    waitForLibrary,
    remove,
    findJob,
    markCropped,
    updateEngine,
    play,
    refreshUpdateStatus,
  }
}
