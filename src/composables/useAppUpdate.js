import { readonly, ref } from 'vue'
import { App as CapacitorApp } from '@capacitor/app'
import { Capacitor } from '@capacitor/core'
import { Preferences } from '@capacitor/preferences'
import { Updater } from '../plugins/updater'

const TEST_FEED = import.meta.env.VITE_UPDATE_FEED
const FEED = TEST_FEED ?? 'https://api.github.com/repos/abregre/kefi-player/releases/latest'
const DAY_MS = 24 * 60 * 60 * 1000

const PREF_AUTO = 'kefi.update.auto'
const PREF_LAST_CHECK = 'kefi.update.lastCheck'
const PREF_RELEASE = 'kefi.update.release'
const PREF_DISMISSED = 'kefi.update.dismissed'

const autoCheck = ref(true)
const release = ref(null)
const step = ref('offer')
const percent = ref(0)
const sheetOpen = ref(false)
const checkState = ref('idle')
let downloadRun = 0
let initialized = false

function isNewer(version) {
  const next = version.split('.').map(Number)
  const current = __APP_VERSION__.split('.').map(Number)
  const at = next.findIndex((part, index) => part !== current[index])
  return at !== -1 && next[at] > current[at]
}

function highlights(text) {
  return text
    .split(/\r?\n/)
    .map((line) => /^\s*[-*]\s+(.+)$/.exec(line)?.[1])
    .filter(Boolean)
    .slice(0, 4)
    .map((line) => (/^\*\*(.+?):?\*\*/.exec(line)?.[1] ?? line).trim())
}

function parseRelease(data) {
  const version = /^v(\d+\.\d+\.\d+)$/.exec(data.tag_name ?? '')?.[1]
  const asset = data.assets?.find((item) => item.name.endsWith('.apk'))
  const sha256 = /^sha256:([0-9a-f]{64})$/.exec(asset?.digest ?? '')?.[1]
  if (!version || !sha256 || !isNewer(version)) return null
  const [en, el = en] = String(data.body ?? '').split(/^#+\s*Ελληνικά\s*$/m)
  return {
    version,
    sha256,
    size: asset.size,
    url: asset.browser_download_url,
    highlights: { en: highlights(en), el: highlights(el) },
  }
}

async function check() {
  release.value = parseRelease(await Updater.fetchLatest({ url: FEED }))
  await Preferences.set({ key: PREF_RELEASE, value: JSON.stringify(release.value) })
  await Preferences.set({ key: PREF_LAST_CHECK, value: String(Date.now()) })
}

async function checkNow() {
  checkState.value = 'checking'
  try {
    await check()
    checkState.value = release.value ? 'idle' : 'latest'
  } catch {
    checkState.value = 'failed'
  }
}

async function checksItself() {
  if (!Capacitor.isNativePlatform()) return false
  return Boolean(TEST_FEED) || !(await CapacitorApp.getInfo()).id.endsWith('.dev')
}

async function checkAutomatically() {
  if (!autoCheck.value || sheetOpen.value || step.value !== 'offer') return
  try {
    if (!(await checksItself())) return
    const last = await Preferences.get({ key: PREF_LAST_CHECK })
    if (Math.abs(Date.now() - Number(last.value)) >= DAY_MS) await check()
    const dismissed = await Preferences.get({ key: PREF_DISMISSED })
    if (release.value && release.value.version !== dismissed.value) sheetOpen.value = true
  } catch {}
}

async function setAutoCheck(enabled) {
  autoCheck.value = enabled
  await Preferences.set({ key: PREF_AUTO, value: String(enabled) })
}

async function start() {
  sheetOpen.value = true
  try {
    const { allowed } = await Updater.canInstall()
    if (allowed) await download()
    else step.value = 'permission'
  } catch {
    step.value = 'error'
  }
}

function needsPermission() {
  return step.value === 'permission' || step.value === 'denied'
}

async function continueIfAllowed() {
  if (!needsPermission()) return
  const { allowed } = await Updater.canInstall()
  if (allowed && needsPermission()) await download()
}

function fail(error) {
  step.value = error?.code === 'permission' ? 'permission' : 'error'
  sheetOpen.value = true
}

async function allowInstalls() {
  try {
    await continueIfAllowed()
    if (!needsPermission()) return
    const { allowed } = await Updater.requestInstallPermission()
    if (!needsPermission()) return
    if (allowed) await download()
    else step.value = 'denied'
  } catch {
    step.value = 'error'
  }
}

async function download() {
  const run = ++downloadRun
  percent.value = 0
  step.value = 'downloading'
  try {
    await Updater.download({ url: release.value.url, sha256: release.value.sha256 })
    if (run !== downloadRun) return
    step.value = 'ready'
    sheetOpen.value = true
    await Updater.install()
  } catch (error) {
    if (run === downloadRun) fail(error)
  }
}

async function install() {
  try {
    await Updater.install()
  } catch (error) {
    fail(error)
  }
}

function dismiss() {
  if (step.value === 'downloading') {
    downloadRun += 1
    void Updater.cancel()
  }
  if (step.value !== 'error') {
    void Preferences.set({ key: PREF_DISMISSED, value: release.value.version })
  }
  if (step.value !== 'ready') step.value = 'offer'
  sheetOpen.value = false
}

function closeSheet() {
  if (step.value === 'downloading') sheetOpen.value = false
  else dismiss()
}

function openSheet() {
  sheetOpen.value = true
}

async function initializeAppUpdate() {
  if (initialized) return
  initialized = true
  void Updater.addListener('progress', (event) => {
    percent.value = event.percent
  })
  void CapacitorApp.addListener('resume', () => {
    void continueIfAllowed().catch(fail)
    void checkAutomatically()
  })
  try {
    const [auto, stored] = await Promise.all([
      Preferences.get({ key: PREF_AUTO }),
      Preferences.get({ key: PREF_RELEASE }),
    ])
    autoCheck.value = auto.value !== 'false'
    const saved = JSON.parse(stored.value ?? 'null')
    if (saved && isNewer(saved.version)) release.value = saved
  } catch {}
  await checkAutomatically()
}

export function useAppUpdate() {
  return {
    autoCheck: readonly(autoCheck),
    release: readonly(release),
    step: readonly(step),
    percent: readonly(percent),
    sheetOpen: readonly(sheetOpen),
    checkState: readonly(checkState),
    initializeAppUpdate,
    checkNow,
    setAutoCheck,
    start,
    allowInstalls,
    install,
    dismiss,
    closeSheet,
    openSheet,
  }
}
