/**
 * THE single place `folder + '/' + displayName` is computed. Every other file (the
 * options menu, the playlist detail screen, drag-to-reorder) must import this rather than
 * re-deriving the join: a second derivation that disagreed by one slash would silently
 * orphan every favourite and playlist entry it touched, since the native side keys
 * membership off the exact string.
 *
 * `folder` is `''` when MediaStore reports no path (see the `PlayerTrack` typedef in
 * `player.js`) — in that case the result is just `displayName`, with no leading slash.
 * @param {import('../plugins/player').PlayerTrack} track
 * @returns {string}
 */
export function pathOf(track) {
  return track.folder === '' ? track.displayName : track.folder + '/' + track.displayName
}
