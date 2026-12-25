import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import ICAL from 'ical.js'
import { applyScopedRecurrence } from '../src/scoped-recurrence.js'

const ics = `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:test\r\nDTSTAMP:20260101T000000Z\r\nDTSTART:20260101T100000Z\r\nDTEND:20260101T110000Z\r\nRRULE:FREQ=DAILY;COUNT=5\r\nSUMMARY:Original\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n`
const make = () => new ICAL.Component(ICAL.parse(ics))
const options = { occurrenceId: '2026-01-02T10:00:00Z', originalStart: new Date('2026-01-02T10:00:00Z'), originalEnd: new Date('2026-01-02T11:00:00Z'), start: new Date('2026-01-02T12:00:00Z'), end: new Date('2026-01-02T13:00:00Z'), allDay: false, changes: { summary: 'Changed' } }
const events = doc => {
  const master = doc.getAllSubcomponents('vevent').find(item => !item.hasProperty('recurrence-id'))
  const series = new ICAL.Event(master), iterator = series.iterator(), result = []
  let occurrence
  while ((occurrence = iterator.next())) { const d = series.getOccurrenceDetails(occurrence); result.push({ title: d.item.summary, start: d.startDate.toJSDate().toISOString() }) }
  return result
}
test('edits one occurrence while keeping the master rule', () => {
  const doc = make()
  applyScopedRecurrence(doc, { ...options, scope: 'one' })
  assert.deepEqual(events(doc).map(x => x.title), ['Original', 'Changed', 'Original', 'Original', 'Original'])
  assert.equal(events(doc)[1].start, '2026-01-02T12:00:00.000Z')
  assert.match(doc.toString(), /RRULE:FREQ=DAILY;COUNT=5/)
})
test('applies a range exception to this and following occurrences', () => {
  const doc = make()
  applyScopedRecurrence(doc, { ...options, scope: 'following' })
  assert.deepEqual(events(doc).map(x => x.title), ['Original', 'Changed', 'Changed', 'Changed', 'Changed'])
  assert.equal(events(doc)[4].start, '2026-01-05T12:00:00.000Z')
  assert.match(doc.toString(), /RECURRENCE-ID;RANGE=THISANDFUTURE/)
})
test('edits only occurrences in an inclusive date range', () => {
  const doc = make()
  applyScopedRecurrence(doc, { ...options, scope: 'range', from: '2026-01-02', to: '2026-01-03' })
  assert.deepEqual(events(doc).map(x => x.title), ['Original', 'Changed', 'Changed', 'Original', 'Original'])
})
test('does not silently overwrite later exceptions when editing following events', () => {
  const doc = make()
  applyScopedRecurrence(doc, { ...options, scope: 'one' })
  assert.throws(() => applyScopedRecurrence(doc, { ...options, scope: 'following' }), /existing exceptions/)
})

test('resizes selected occurrence without changing other durations', () => {
  const doc = make()
  applyScopedRecurrence(doc, { ...options, scope: 'one', start: options.originalStart, end: new Date('2026-01-02T12:30:00Z'), changes: {} })
  const exception = doc.getAllSubcomponents('vevent').find(item => item.hasProperty('recurrence-id'))
  assert.equal(new ICAL.Event(exception).endDate.toJSDate().toISOString(), '2026-01-02T12:30:00.000Z')
  assert.deepEqual(events(doc).map(x => x.title), Array(5).fill('Original'))
})

test('moves occurrences with an explicit time zone and preserves TZID', () => {
  const zoned = `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VTIMEZONE\r\nTZID:Test/Fixed\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:zoned\r\nDTSTAMP:20260101T000000Z\r\nDTSTART;TZID=Test/Fixed:20260101T110000\r\nDTEND;TZID=Test/Fixed:20260101T120000\r\nRRULE:FREQ=DAILY;COUNT=5\r\nSUMMARY:Original\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n`
  const doc = new ICAL.Component(ICAL.parse(zoned))
  applyScopedRecurrence(doc, { ...options, occurrenceId: '2026-01-02T11:00:00', scope: 'one' })
  const saved = doc.toString()
  assert.match(saved, /RECURRENCE-ID;TZID=Test\/Fixed:20260102T110000/)
  assert.match(saved, /DTSTART;TZID=Test\/Fixed:20260102T130000/)
  assert.match(saved, /DTEND;TZID=Test\/Fixed:20260102T140000/)
  assert.equal(events(new ICAL.Component(ICAL.parse(saved)))[1].start, '2026-01-02T12:00:00.000Z')
})

test('moving a date range keeps its wall-clock shift across daylight saving', () => {
  const zoned = `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VTIMEZONE\r\nTZID:Europe/Berlin\r\nBEGIN:STANDARD\r\nDTSTART:19701025T030000\r\nRRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU\r\nTZOFFSETFROM:+0200\r\nTZOFFSETTO:+0100\r\nEND:STANDARD\r\nBEGIN:DAYLIGHT\r\nDTSTART:19700329T020000\r\nRRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0200\r\nEND:DAYLIGHT\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:dst\r\nDTSTAMP:20260101T000000Z\r\nDTSTART;TZID=Europe/Berlin:20260328T100000\r\nDTEND;TZID=Europe/Berlin:20260328T110000\r\nRRULE:FREQ=DAILY;COUNT=3\r\nSUMMARY:Original\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n`
  const doc = new ICAL.Component(ICAL.parse(zoned))
  applyScopedRecurrence(doc, { ...options, scope: 'range', from: '2026-03-28', to: '2026-03-30', occurrenceId: '2026-03-28T10:00:00', originalStart: new Date('2026-03-28T09:00:00Z'), originalEnd: new Date('2026-03-28T10:00:00Z'), start: new Date('2026-03-28T10:00:00Z'), end: new Date('2026-03-28T11:00:00Z'), changes: {} })
  const reloaded = new ICAL.Component(ICAL.parse(doc.toString()))
  assert.deepEqual(events(reloaded).map(event => event.start), ['2026-03-28T10:00:00.000Z', '2026-03-29T09:00:00.000Z', '2026-03-30T09:00:00.000Z'])
})
