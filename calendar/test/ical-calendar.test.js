import assert from 'node:assert/strict'
import test from 'node:test'
import ICAL from 'ical.js'
import { parseCalendar } from '../src/ical-calendar.js'

test('weekly events use all transitions in a timezone RDATE list', () => {
  const calendar = parseCalendar(`BEGIN:VCALENDAR
BEGIN:VTIMEZONE
TZID:Example
BEGIN:DAYLIGHT
DTSTART:20240331T020000
TZOFFSETFROM:+0100
TZOFFSETTO:+0200
RDATE:20250330T020000,20260329T020000
END:DAYLIGHT
BEGIN:STANDARD
DTSTART:20241027T030000
TZOFFSETFROM:+0200
TZOFFSETTO:+0100
RDATE:20251026T030000,20261025T030000
END:STANDARD
END:VTIMEZONE
BEGIN:VEVENT
UID:weekly-example
DTSTART;TZID=Example:20261020T140000
DTEND;TZID=Example:20261020T160000
RRULE:FREQ=WEEKLY
END:VEVENT
END:VCALENDAR`)
  const event = new ICAL.Event(calendar.getFirstSubcomponent('vevent'))
  const iterator = event.iterator()
  assert.equal(iterator.next().toJSDate().toISOString(), '2026-10-20T12:00:00.000Z')
  const details = event.getOccurrenceDetails(iterator.next())
  assert.equal(details.startDate.toJSDate().toISOString(), '2026-10-27T13:00:00.000Z')
  assert.equal(details.endDate.toJSDate().toISOString(), '2026-10-27T15:00:00.000Z')
})
