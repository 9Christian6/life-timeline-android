import ICAL from 'ical.js'

const dateKey = date => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`
const wallMillis = date => Date.UTC(date.getFullYear(), date.getMonth(), date.getDate(), date.getHours(), date.getMinutes(), date.getSeconds())
const fromWallMillis = value => {
  const date = new Date(value)
  return new Date(date.getUTCFullYear(), date.getUTCMonth(), date.getUTCDate(), date.getUTCHours(), date.getUTCMinutes(), date.getUTCSeconds())
}
const timeValue = (date, allDay, floating, zone) => allDay
  ? ICAL.Time.fromData({ year: date.getFullYear(), month: date.getMonth() + 1, day: date.getDate(), isDate: true })
  : zone ? ICAL.Time.fromJSDate(date, true).convertToZone(zone) : ICAL.Time.fromJSDate(date, !floating)
const zonedWallMillis = (date, zone) => {
  const time = ICAL.Time.fromJSDate(date, true).convertToZone(zone)
  return Date.UTC(time.year, time.month - 1, time.day, time.hour, time.minute, time.second)
}

// Create detached occurrences while leaving the series master and its rule untouched.
export function applyScopedRecurrence(doc, options) {
  const master = doc.getAllSubcomponents('vevent').find(item => !item.hasProperty('recurrence-id'))
  if (!master) throw new Error('The recurring event has no series master')
  const masterStart = master.getFirstProperty('dtstart')
  const tzid = masterStart.getParameter('tzid')
  const zone = tzid ? (doc.getTimeZoneByID(tzid) || ICAL.TimezoneService.get(tzid)) : null
  if (tzid && !zone) throw new Error(`The event time zone ${tzid} is not available`)
  const series = new ICAL.Event(master)
  const floating = !zone && series.startDate.zone.tzid !== 'UTC'
  const originalAllDay = series.startDate.isDate
  if (options.allDay !== originalAllDay) throw new Error('Changing all-day status for part of a series is not supported')
  const iterator = series.iterator()
  const selected = []
  let occurrence, examined = 0, selectedFound = false
  const allExceptions = doc.getAllSubcomponents('vevent').filter(item => item.hasProperty('recurrence-id'))
  while ((occurrence = iterator.next())) {
    if (++examined > 100000) throw new Error('The series is too long to edit safely')
    const details = series.getOccurrenceDetails(occurrence)
    const key = dateKey(details.startDate.toJSDate())
    const id = occurrence.toString()
    if (id === options.occurrenceId) selectedFound = true
    if ((options.scope === 'one' || options.scope === 'following') && id === options.occurrenceId || options.scope === 'range' && key >= options.from && key <= options.to) {
      selected.push({ occurrence: occurrence.clone(), details })
      if (selected.length > 5000) throw new Error('The date range contains too many occurrences to edit at once')
    }
    if ((options.scope === 'one' || options.scope === 'following') && id === options.occurrenceId || options.scope === 'range' && key > options.to) break
  }
  if (!selected.length || (options.scope !== 'range' && !selectedFound)) throw new Error('No matching occurrence was found')
  if (options.scope === 'following') {
    const first = selected[0].occurrence.toUnixTime()
    if (allExceptions.some(item => item.getFirstPropertyValue('recurrence-id').toUnixTime() >= first)) throw new Error('This series has existing exceptions at or after the selected event; edit it in a CalDAV client to preserve them')
  }
  const changedTime = options.start.getTime() !== options.originalStart.getTime() || options.end.getTime() !== options.originalEnd.getTime()
  const wall = zone ? date => zonedWallMillis(date, zone) : wallMillis
  const delta = zone || floating || originalAllDay ? wall(options.start) - wall(options.originalStart) : options.start - options.originalStart
  const duration = zone || floating || originalAllDay ? wall(options.end) - wall(options.start) : options.end - options.start
  for (const { occurrence: id, details } of selected) {
    const existing = allExceptions.find(item => item.getFirstPropertyValue('recurrence-id').toString() === id.toString())
    if (existing?.getFirstProperty('recurrence-id').getParameter('range')) throw new Error('A selected occurrence starts an existing range exception; edit it in a CalDAV client')
    const source = existing || details.item.component
    const item = new ICAL.Component(JSON.parse(JSON.stringify(source.toJSON())))
    for (const name of ['rrule', 'rdate', 'exdate', 'recurrence-id', 'dtstart', 'dtend', 'duration']) item.removeAllProperties(name)
    const rid = item.addPropertyWithValue('recurrence-id', id)
    if (tzid) rid.setParameter('tzid', tzid)
    if (options.scope === 'following') rid.setParameter('range', 'THISANDFUTURE')
    let start = details.startDate.toJSDate(), end = details.endDate.toJSDate()
    if (changedTime) {
      if (zone) {
        const localStart = details.startDate.convertToZone(zone)
        localStart.addDuration(ICAL.Duration.fromSeconds(delta / 1000))
        const localEnd = localStart.clone()
        localEnd.addDuration(ICAL.Duration.fromSeconds(duration / 1000))
        start = localStart.toJSDate(); end = localEnd.toJSDate()
      } else if (floating || originalAllDay) { start = fromWallMillis(wallMillis(start) + delta); end = fromWallMillis(wallMillis(start) + duration) }
      else { start = new Date(start.getTime() + delta); end = new Date(start.getTime() + duration) }
    }
    const startProperty = item.addPropertyWithValue('dtstart', timeValue(start, originalAllDay, floating, zone))
    const endProperty = item.addPropertyWithValue('dtend', timeValue(end, originalAllDay, floating, zone))
    if (tzid) { startProperty.setParameter('tzid', tzid); endProperty.setParameter('tzid', tzid) }
    for (const [name, value] of Object.entries(options.changes)) {
      if (value === null) item.removeAllProperties(name)
      else item.updatePropertyWithValue(name, value)
    }
    const sequence = item.getFirstPropertyValue('sequence')
    item.updatePropertyWithValue('sequence', Number.isInteger(sequence) && sequence >= 0 ? sequence + 1 : 1)
    item.updatePropertyWithValue('dtstamp', ICAL.Time.fromJSDate(new Date(), true))
    item.updatePropertyWithValue('last-modified', ICAL.Time.fromJSDate(new Date(), true))
    if (existing) doc.removeSubcomponent(existing)
    doc.addSubcomponent(item)
  }
  return selected.length
}
