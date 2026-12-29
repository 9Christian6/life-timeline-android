import ICAL from 'ical.js'

// Treat start/end as one edit. Keep server extensions, alarms and timezone definitions intact.
const groups = [['summary'], ['location'], ['description'], ['dtstart', 'dtend', 'duration'], ['color', 'x-onecal-categoryid', 'x-rustical-onecal-categoryid']]
const ignored = new Set(['dtstamp', 'last-modified', 'sequence', ...groups.flat()])
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b)

export function mergeEvent(before, phone, server) {
  if (!before || !phone || !server) return
  const documents = [before, phone, server].map(data => new ICAL.Component(ICAL.parse(data)))
  const events = documents.map(doc => doc.getAllSubcomponents('vevent'))
  if (events.some(list => list.length !== 1)) return
  const [base, local, remote] = events.map(list => list[0])
  if (!base.getFirstPropertyValue('uid')) return
  for (const [index, event] of [base, local, remote].entries()) {
    if (['rrule', 'recurrence-id', 'rdate', 'attendee', 'organizer'].some(name => event.hasProperty(name))) return
    const extra = item => item.jCal[1].filter(([name]) => !ignored.has(name))
    if (!same(extra(base), extra(event)) || !same(base.jCal[2], event.jCal[2])) return
    const zones = doc => doc.getAllSubcomponents('vtimezone').map(zone => zone.jCal)
    if (!same(zones(documents[0]), zones(documents[index]))) return
  }
  for (const group of groups) {
    const values = event => group.map(name => event.getAllProperties(name).map(prop => prop.jCal)
      .filter(prop => !(['location', 'description'].includes(name) && prop[3] === '')))
    if (same(values(base), values(local)) || same(values(remote), values(local))) continue
    if (!same(values(base), values(remote))) return
    for (const name of group) {
      remote.removeAllProperties(name)
      for (const prop of local.getAllProperties(name)) remote.addProperty(new ICAL.Property(prop.jCal))
    }
  }
  const now = ICAL.Time.now().convertToZone(ICAL.Timezone.utcTimezone)
  remote.updatePropertyWithValue('dtstamp', now)
  remote.updatePropertyWithValue('last-modified', now)
  remote.updatePropertyWithValue('sequence', Math.max(...[local, remote].map(e => e.getFirstPropertyValue('sequence') ?? 0)) + 1)
  return documents[2].toString()
}
