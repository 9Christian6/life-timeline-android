// The live calendar and its inert previews must use the same event list
// throughout a handoff, even when a cached range needs revalidation.
export function swipeEvents(fetchRange, onUpdate, onError) {
  const ranges = new Map()
  function load(range) {
    const key = `${range.startStr}/${range.endStr}`
    const cached = ranges.get(key)
    if (cached) {
      ranges.delete(key)
      ranges.set(key, cached)
      if (cached.pending || Date.now() - cached.time < 30_000) return cached.events
    }
    const request = { pending: true, events: cached?.events }
    ranges.set(key, request)
    if (ranges.size > 12) ranges.delete(ranges.keys().next().value)
    const fresh = fetchRange(range)
    request.events ??= fresh
    fresh.then(() => {
      if (ranges.get(key) !== request) return
      request.events = fresh
      request.time = Date.now()
      request.pending = false
      if (cached) onUpdate(range)
    }, error => {
      if (ranges.get(key) !== request) return
      if (cached) {
        ranges.set(key, cached)
        onError(error)
      } else ranges.delete(key)
    })
    return request.events
  }
  return {
    load,
    clear: () => ranges.clear(),
    expire: () => { for (const entry of ranges.values()) entry.time = -Infinity },
  }
}
