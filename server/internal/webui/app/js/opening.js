// Which portal is opened without being asked for, as the app starts. The
// rule is the Android app's (StartPortal.kt).

/**
 * The portal to open at the start, or null to show the list of them: the one
 * that was open last (`lastId`) if it is still among `profiles`; failing
 * that, the only one there is. With several and none of them the last, the
 * choice is the person's.
 */
export function opensAtStart(profiles, lastId) {
  const last = lastId ? profiles.find((p) => p.id === lastId) : undefined
  if (last) return last
  return profiles.length === 1 ? profiles[0] : null
}
