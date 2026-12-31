import { WebPlugin } from '@capacitor/core'
import { mockLibrary } from './player.web'

const MAX_RUNNING = 2
const LIBRARY_FOLDER = 'Music/YTMP3'

const LIST_TRACKS = [
  ['Χάρις Αλεξίου - Όλα σε θυμίζουν', 204], ['Πυξ Λαξ - Μοναξιά μου όλα (Official Audio)', 305],
  ['Νίκος Παπάζογλου - Αύγουστος', 281], ['Τρύπες - Δεν χωράς πουθενά', 251],
  ['Ξύλινα Σπαθιά - Λιωμένο παγωτό', 240], ['Σωκράτης Μάλαμας - Πριγκιπέσσα', 245],
  ['Ελευθερία Αρβανιτάκη - Δυνατά (Live)', 268], ['Μη διαθέσιμο κομμάτι', 0],
  ['Διάφανα Κρίνα - Κάτω απ’ το ηφαίστειο', 322], ['Μελίνα Κανά - Της εξορίας', 226],
  ['Θανάσης Παπακωνσταντίνου - Διάφανος', 254], ['Αλκίνοος Ιωαννίδης - Ο προσκυνητής', 298],
  ['Active Member - Φύλακας άγγελος', 276], ['Γιάννης Αγγελάκας - Σιγά μην κλάψω', 233],
  ['Μίλτος Πασχαλίδης - Βυθισμένες άγκυρες', 262], ['Λένα Πλάτωνος - Μάρκος', 198],
  ['Κόρε. Ύδρο. - Όχι πια έρωτες', 247], ['Στέρεο Νόβα - Ταξίδι της φάλαινας', 341],
  ['Φοίβος Δεληβοριάς - Αυτή που περνάει', 215], ['Ορφέας Περίδης - Φεύγω', 229],
  ['Active Member - Σκιές στην άμμο (Remastered)', 288], ['Monika - Over the Hill', 212],
  ['Σταμάτης Κραουνάκης - Αυτή η νύχτα μένει', 256], ['Locomondo - Δεν κάνει κρύο στην Ελλάδα', 236],
].map(([title, duration], index) => {
  const id = `mocktrack${String(index + 1).padStart(2, '0')}`
  return { id, url: `https://www.youtube.com/watch?v=${id}`, title, duration, thumbnail: mockThumbnail(index) }
})

/**
 * Browser stand-in for the native `Ytdlp` plugin. There is no yt-dlp or ffmpeg here, so
 * it fakes plausible metadata and a progress curve. That is enough to build and style the
 * whole downloader UI with `npm run dev` — and the offline QA suite drives the entire flow
 * through this mock too, since it is forbidden from touching the network.
 * @implements {import('./ytdlp').YtdlpPlugin}
 */
export class YtdlpWeb extends WebPlugin {
  /** @type {Set<string>} jobIds requested to cancel mid-download. */
  cancelled = new Set()

  /** @type {Set<string>} */
  running = new Set()

  /** @type {Array<{ jobId: string, start: () => void, abort: (error: Error) => void }>} */
  waiting = []

  /** @type {Set<string>} */
  failedOnce = new Set()

  /** @type {Map<string, { playlistId: number, positions: Map<string, number> }>} */
  batches = new Map()

  /** @type {import('./ytdlp').StorageLocationInfo} */
  storage = {
    label: 'Music/YTMP3',
    isCustom: false,
    uri: null,
    cancelled: false,
  }

  async prepare() {
    await delay(400)
    return { ready: true, version: 'mock (browser)' }
  }

  async getInfo({ url }) {
    await delay(400)
    const id = extractVideoId(url) ?? 'dQw4w9WgXcQ'
    const track = findListTrack(id)
    return {
      id,
      title: track?.title ?? `Mock track ${id}`,
      uploader: 'Mock Channel',
      duration: track?.duration ?? 213,
      thumbnail: track?.thumbnail ?? mockThumbnail(0),
      webpageUrl: url,
    }
  }

  async getList({ url }) {
    await delay(600)
    const id = url.match(/[?&]list=([^&#]+)/)?.[1]
    if (!id) throw codedError('Not a playlist link', 'listUnavailable')
    return {
      id,
      title: 'Καλοκαίρι στο αμάξι',
      thumbnail: mockThumbnail(0),
      tracks: LIST_TRACKS.map((track) => ({ ...track })),
    }
  }

  async download(options) {
    const jobId = options.jobId ?? crypto.randomUUID()
    await this.acquireSlot(jobId)
    try {
      return await this.runDownload(jobId, options)
    } finally {
      this.releaseSlot(jobId)
    }
  }

  async cancel({ jobId }) {
    const index = this.waiting.findIndex((entry) => entry.jobId === jobId)
    if (index !== -1) {
      const [entry] = this.waiting.splice(index, 1)
      this.notifyListeners('cancelled', { jobId })
      entry.abort(codedError('Download cancelled', 'CANCELLED'))
      return { cancelled: true }
    }
    if (!this.running.has(jobId)) return { cancelled: false }
    this.cancelled.add(jobId)
    return { cancelled: true }
  }

  /** @param {string} jobId */
  acquireSlot(jobId) {
    if (this.running.size < MAX_RUNNING) {
      this.running.add(jobId)
      return Promise.resolve()
    }
    return new Promise((resolve, reject) => {
      this.waiting.push({ jobId, start: () => resolve(), abort: reject })
    })
  }

  /** @param {string} jobId */
  releaseSlot(jobId) {
    this.running.delete(jobId)
    this.cancelled.delete(jobId)
    const next = this.waiting.shift()
    if (!next) return
    this.running.add(next.jobId)
    next.start()
  }

  /**
   * @param {string} jobId
   * @param {import('./ytdlp').DownloadOptions} options
   */
  async runDownload(jobId, options) {
    const videoId = extractVideoId(options.url)
    const track = findListTrack(videoId)
    const title = track?.title ?? `Mock track ${videoId ?? 'audio'}`
    const failing = videoId === 'mocktrack13' && !this.failedOnce.has(videoId)

    // Deterministic, quick progress loop: reaches 100% in ~1s so the offline QA suite
    // (network-forbidden) can drive the whole downloader UI through this mock.
    for (const phase of ['downloading', 'converting']) {
      for (let progress = 0; progress <= 100; progress += 10) {
        await delay(45)
        this.throwIfCancelled(jobId)
        if (failing && progress === 30) {
          this.failedOnce.add(videoId)
          const error = codedError('This track is private', 'private')
          this.notifyListeners('failed', { jobId, error: error.message, code: error.code })
          throw error
        }
        this.notifyListeners('progress', {
          jobId,
          progress,
          etaSeconds: Math.round(((100 - progress) / 100) * 10),
          phase,
          measured: phase === 'converting',
          line: phase === 'converting' ? '[ExtractAudio] Converting to MP3' : `[download] ${progress}% of 3.40MiB`,
        })
      }
    }

    const seconds = track?.duration || options.durationSeconds || 213
    const saved = this.saveToLibrary(title, seconds, Number(options.bitrate ?? '192'))
    const result = {
      jobId,
      uri: saved.uri,
      displayName: saved.displayName,
      size: saved.size,
      title,
      location: this.storage.label,
    }
    if (options.list) {
      const playlistId = this.addToList(options.list, `${saved.folder}/${saved.displayName}`)
      if (playlistId != null) result.playlistId = playlistId
    }
    // Real plugin both resolves AND emits `completed` with the same payload; mirror that.
    this.notifyListeners('completed', result)
    return result
  }

  /** @param {string} jobId */
  throwIfCancelled(jobId) {
    if (!this.cancelled.has(jobId)) return
    this.notifyListeners('cancelled', { jobId })
    throw codedError('Download cancelled', 'CANCELLED')
  }

  /**
   * @param {string} title
   * @param {number} seconds
   * @param {number} kbps
   */
  saveToLibrary(title, seconds, kbps) {
    const taken = new Set(
      mockLibrary.tracks.filter((track) => track.folder === LIBRARY_FOLDER).map((track) => track.displayName),
    )
    let displayName = `${title}.mp3`
    for (let copy = 1; taken.has(displayName); copy++) displayName = `${title} (${copy}).mp3`
    const id = Math.max(0, ...mockLibrary.tracks.map((track) => Number(track.id))) + 1
    const saved = {
      id,
      uri: `mock://${id}`,
      title,
      artist: null,
      album: null,
      albumArtist: null,
      trackNumber: null,
      year: null,
      durationMs: seconds * 1000,
      size: seconds * kbps * 125,
      folder: LIBRARY_FOLDER,
      displayName,
      dateAdded: Math.floor(Date.now() / 1000),
      mimeType: 'audio/mpeg',
    }
    mockLibrary.tracks.push(saved)
    return saved
  }

  /**
   * @param {{ id: string, name: string, position: number }} list
   * @param {string} path
   * @returns {number | undefined}
   */
  addToList(list, path) {
    let batch = this.batches.get(list.id)
    if (!batch) {
      const name = list.name.trim()
      let playlist = mockLibrary.playlists.find((candidate) => candidate.name === name)
      if (!playlist) {
        playlist = { id: mockLibrary.nextPlaylistId++, name, paths: [] }
        mockLibrary.playlists.push(playlist)
      }
      batch = { playlistId: playlist.id, positions: new Map() }
      this.batches.set(list.id, batch)
    }
    const playlist = mockLibrary.playlists.find((candidate) => candidate.id === batch.playlistId)
    if (!playlist) return undefined
    batch.positions.set(path, list.position)
    if (!playlist.paths.includes(path)) {
      const after = playlist.paths.findIndex((other) => batch.positions.get(other) > list.position)
      playlist.paths.splice(after === -1 ? playlist.paths.length : after, 0, path)
    }
    return playlist.id
  }

  async updateYtdlp() {
    await delay(600)
    return { status: 'DONE', version: 'mock-nightly (browser)' }
  }

  async checkForUpdate() {
    await delay(400)
    return { installed: 'mock (browser)', latest: 'mock (browser)', updateAvailable: false }
  }

  async mintPoToken() {
    await delay(500)
    return { poToken: 'mock-po-token', visitorData: 'mock-visitor-data' }
  }

  async openFile({ uri }) {
    // No system chooser in a browser; surface it so the flow stays testable.
    console.info('[ytdlp mock] would open in an audio player:', uri)
  }

  async openCrop({ uri }) {
    const track = mockLibrary.tracks.find((candidate) => candidate.uri === uri)
    if (!track) throw new Error('Could not open the track')
    await delay(300)
    const duration = track.durationMs / 1000
    const levels = Array.from({ length: Math.ceil(duration * 20) }, (_, index) => mockLevel(index / 20))
    return { id: crypto.randomUUID(), path: mockAudio(levels), duration, peaks: levels }
  }

  async saveCrop({ uri, start, end }) {
    const track = mockLibrary.tracks.find((candidate) => candidate.uri === uri)
    await delay(300)
    track.size = Math.round((track.size * (end - start) * 1000) / track.durationMs)
    track.durationMs = Math.round((end - start) * 1000)
    return { size: track.size }
  }

  async saveCropCopy({ title, start, end }) {
    await delay(300)
    return { uri: this.saveToLibrary(title, end - start, 192).uri }
  }

  async cropRingtone() {
    await delay(300)
    return { uri: 'mock://ringtone' }
  }

  async canSetRingtone() {
    return { allowed: true }
  }

  async checkPermissions() {
    return { notifications: 'granted' }
  }

  async requestPermissions() {
    return { notifications: 'granted' }
  }

  async getStorageLocation() {
    // Fixed default: pickStorageLocation/clearStorageLocation are not ported (see ytdlp.js),
    // so this mock never has anything else to return.
    return this.storage
  }

  async consumeSharedUrl() {
    return { url: null }
  }

  async readClipboard() {
    // A real browser DOES grant readText() on a user gesture (unlike the Capacitor
    // WebView the native side works around), but this must never throw: the offline QA
    // suite drives the Paste button through this mock.
    try {
      const text = await navigator.clipboard.readText()
      return { text: text ?? '' }
    } catch {
      return { text: '' }
    }
  }
}

/** @param {number} ms */
function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function mockLevel(seconds) {
  if (seconds < 21) return Math.sin(seconds * 2.1) + Math.sin(seconds * 5.3) * 0.6 > 0.1 ? 30 : 4
  return Math.round(60 + 40 * Math.abs(Math.sin(seconds * 3)))
}

function mockAudio(levels) {
  const rate = 8000
  const samples = levels.length * (rate / 20)
  const bytes = new Uint8Array(44 + samples)
  const view = new DataView(bytes.buffer)
  const text = (at, value) => [...value].forEach((char, index) => view.setUint8(at + index, char.charCodeAt(0)))
  text(0, 'RIFF')
  view.setUint32(4, 36 + samples, true)
  text(8, 'WAVEfmt ')
  view.setUint32(16, 16, true)
  view.setUint16(20, 1, true)
  view.setUint16(22, 1, true)
  view.setUint32(24, rate, true)
  view.setUint32(28, rate, true)
  view.setUint16(32, 1, true)
  view.setUint16(34, 8, true)
  text(36, 'data')
  view.setUint32(40, samples, true)
  for (let at = 0; at < samples; at++) {
    const level = levels[Math.floor(at / (rate / 20))] / 100
    bytes[44 + at] = 128 + Math.round(Math.sin((at / rate) * 2 * Math.PI * 220) * 60 * level)
  }
  return URL.createObjectURL(new Blob([bytes], { type: 'audio/wav' }))
}

/** @param {string} url */
function extractVideoId(url) {
  const match = url.match(/(?:v=|youtu\.be\/|shorts\/)([A-Za-z0-9_-]{11})/)
  return match?.[1] ?? null
}

/**
 * @param {string} message
 * @param {string} code
 */
function codedError(message, code) {
  return Object.assign(new Error(message), { code })
}

/** @param {string | null} id */
function findListTrack(id) {
  return LIST_TRACKS.find((track) => track.id === id)
}

/** @param {number} index */
function mockThumbnail(index) {
  const hue = (index * 47 + 150) % 360
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="168" height="94"><rect width="168" height="94" fill="hsl(${hue} 45% 28%)"/></svg>`
  return `data:image/svg+xml,${encodeURIComponent(svg)}`
}
