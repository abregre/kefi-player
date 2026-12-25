import { WebPlugin } from '@capacitor/core'

const mockRelease = {
  tag_name: 'v99.0.0',
  body: '- **Faster library:** big lists scroll smoothly\n- Queue fixes\n\n## Ελληνικά\n- **Πιο γρήγορη βιβλιοθήκη:** οι μεγάλες λίστες κυλούν ομαλά\n- Διορθώσεις στην ουρά\n',
  assets: [
    {
      name: 'kefi-player-v99.0.0.apk',
      size: 61_406_914,
      digest: `sha256:${'0'.repeat(64)}`,
      browser_download_url: 'mock://update.apk',
    },
  ],
}

const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

export class UpdaterWeb extends WebPlugin {
  allowed = false
  run = 0

  async fetchLatest() {
    await delay(150)
    return mockRelease
  }

  async canInstall() {
    return { allowed: this.allowed }
  }

  async requestInstallPermission() {
    this.allowed = true
    return { allowed: true }
  }

  async download() {
    const run = ++this.run
    for (let percent = 5; percent <= 100; percent += 5) {
      await delay(60)
      if (run !== this.run) throw new Error('The download was cancelled')
      this.notifyListeners('progress', { percent })
    }
  }

  async cancel() {
    this.run += 1
  }

  async install() {}
}
