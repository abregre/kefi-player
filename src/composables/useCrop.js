import { ref } from 'vue'
import { Player } from '../plugins/player'
import { Ytdlp } from '../plugins/ytdlp'
import { useDownloads } from './useDownloads'
import { useLibrary } from './useLibrary'

const cropDialog = ref(null)
let ringtone = null

function openCrop(target) {
  ringtone = null
  cropDialog.value = null
  return Ytdlp.openCrop({ uri: target.uri, name: target.displayName })
}

async function saveCrop(job, range) {
  const { size } = await Ytdlp.saveCrop({ ...range, uri: job.uri })
  useDownloads().markCropped(job.id, size)
}

async function saveCropCopy(title, range) {
  await Ytdlp.saveCropCopy({ ...range, title })
  await useLibrary().reload()
}

async function applyRingtone() {
  const { granted } = await Player.setAsRingtone({ uri: ringtone.uri, type: 'ringtone' })
  cropDialog.value = granted ? 'ringtone' : 'permission'
}

async function cropRingtone(target, range) {
  if (ringtone?.start !== range.start || ringtone?.end !== range.end) {
    const { uri } = await Ytdlp.cropRingtone({ ...range, title: target.title })
    ringtone = { uri, start: range.start, end: range.end }
  }
  const { allowed } = await Ytdlp.canSetRingtone()
  if (allowed) await applyRingtone()
  else cropDialog.value = 'permission'
}

async function resumeRingtone() {
  if (cropDialog.value !== 'permission') return
  const { allowed } = await Ytdlp.canSetRingtone()
  if (allowed) await applyRingtone()
}

export function useCrop() {
  return { cropDialog, openCrop, saveCrop, saveCropCopy, cropRingtone, applyRingtone, resumeRingtone }
}
