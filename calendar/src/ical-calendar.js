import ICAL from 'ical.js'

export function parseCalendar(data) {
  const calendar = new ICAL.Component(ICAL.parse(data))
  for (const zone of calendar.getAllSubcomponents('vtimezone')) {
    for (const observance of zone.getAllSubcomponents()) {
      const properties = observance.getAllProperties('rdate')
      if (!properties.length) continue

      // ical.js reads only the first value of each timezone RDATE property.
      for (const property of properties) {
        const [first, ...rest] = property.getValues()
        if (!rest.length) continue
        property.setValue(first)
        for (const value of rest) {
          const date = new ICAL.Property('rdate')
          date.jCal[1] = { ...property.jCal[1] }
          date.setValue(value)
          observance.addProperty(date)
        }
      }

      // With RDATE and no RRULE, ical.js also skips the initial transition.
      const start = observance.getFirstPropertyValue('dtstart')
      if (start && !observance.hasProperty('rrule') &&
          !observance.getAllProperties('rdate').some(date => date.getFirstValue()?.toString() === start.toString())) {
        observance.addPropertyWithValue('rdate', start)
      }
    }
  }
  return calendar
}
