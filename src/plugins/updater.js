import { registerPlugin } from '@capacitor/core'

export const Updater = registerPlugin('Updater', {
  web: () => import('./updater.web').then((m) => new m.UpdaterWeb()),
})
