// OneCalendar's modern event palette uses category IDs 101–111.
export const ONECALENDAR_COLORS = Object.freeze({
  101: '#3f51b5', 102: '#7b86cd', 103: '#039be5', 104: '#33b679',
  105: '#0b8043', 106: '#f6bf26', 107: '#f4511e', 108: '#e67c73',
  109: '#d50000', 110: '#8e24aa', 111: '#616161'
})

export function nearestOneCalendarColor(hex) {
  if (!/^#[0-9a-f]{6}$/i.test(hex)) return null
  const rgb = [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16))
  let nearest = null, best = Infinity
  for (const [id, color] of Object.entries(ONECALENDAR_COLORS)) {
    const distance = rgb.reduce((sum, channel, i) => sum + (channel - parseInt(color.slice(1 + i * 2, 3 + i * 2), 16)) ** 2, 0)
    if (distance < best) { best = distance; nearest = id }
  }
  return nearest
}

// The marker identifies the category last written by this calendar. A different
// category means OneCalendar changed the color, so its palette takes precedence.
export function syncedEventColor(color, category, marker) {
  const oneCalendar = ONECALENDAR_COLORS[String(category)]
  if (marker != null && !category) return null
  if (oneCalendar && (marker == null || String(category) !== String(marker) || !color)) return oneCalendar
  return color || oneCalendar || null
}

export function oneCalendarColorChanges(hex) {
  const category = hex && nearestOneCalendarColor(hex)
  return {
    color: hex || null,
    'x-onecal-categoryid': category || null,
    'x-rustical-onecal-categoryid': category || null
  }
}
