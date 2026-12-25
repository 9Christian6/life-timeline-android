import ICAL from 'ical.js'

// Keep the full calendar data, including time zones, recurrence exceptions and alarms.
// A separate UID is required so CalDAV clients treat the copy as a new event.
export function copyEventCalendar(data, uid, now = new Date()) {
  const doc = new ICAL.Component(ICAL.parse(data))
  const items = doc.getAllSubcomponents('vevent')
  if (!items.some(item => !item.hasProperty('recurrence-id'))) throw new Error('The event has no master component')
  for (const item of items) {
    item.updatePropertyWithValue('uid', uid)
    item.updatePropertyWithValue('sequence', 0)
    item.updatePropertyWithValue('dtstamp', ICAL.Time.fromJSDate(now, true))
    item.updatePropertyWithValue('last-modified', ICAL.Time.fromJSDate(now, true))
  }
  return doc
}
