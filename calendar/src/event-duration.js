// Preserve elapsed duration when a changed start would otherwise invalidate the event.
export function adjustedEndForStart(previousStart, nextStart, end) {
  if (!previousStart || !nextStart || !end || nextStart < end || end <= previousStart) return null
  return new Date(nextStart.getTime() + end.getTime() - previousStart.getTime())
}

export function addCalendarDays(date, days) {
  const result = new Date(date)
  result.setDate(result.getDate() + days)
  return result
}

export function adjustedAllDayEnd(previousStart, nextStart, end) {
  if (!previousStart || !nextStart || !end || nextStart <= end || end < previousStart) return null
  const dayNumber = date => Date.UTC(date.getFullYear(), date.getMonth(), date.getDate()) / 86400000
  return addCalendarDays(nextStart, dayNumber(end) - dayNumber(previousStart))
}
