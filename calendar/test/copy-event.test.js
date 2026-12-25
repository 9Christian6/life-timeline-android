import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { copyEventCalendar } from '../src/copy-event.js'

const input = `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Test//EN\r\nBEGIN:VEVENT\r\nUID:original\r\nDTSTAMP:20260101T000000Z\r\nDTSTART:20260101T100000Z\r\nDTEND:20260101T110000Z\r\nRRULE:FREQ=DAILY;COUNT=3\r\nSUMMARY:Meeting\r\nLOCATION:Room\r\nCOLOR:red\r\nBEGIN:VALARM\r\nACTION:DISPLAY\r\nTRIGGER:-PT15M\r\nDESCRIPTION:Reminder\r\nEND:VALARM\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:original\r\nRECURRENCE-ID:20260102T100000Z\r\nDTSTAMP:20260101T000000Z\r\nDTSTART:20260102T120000Z\r\nDTEND:20260102T130000Z\r\nSUMMARY:Changed occurrence\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n`

test('copies the complete series with a new shared UID and fresh revision', () => {
  const doc = copyEventCalendar(input, 'new-uid', new Date('2026-12-19T12:00:00Z'))
  const events = doc.getAllSubcomponents('vevent')
  assert.equal(events.length, 2)
  assert.deepEqual(events.map(event => event.getFirstPropertyValue('uid')), ['new-uid', 'new-uid'])
  assert.equal(events[0].getFirstPropertyValue('rrule').toString(), 'FREQ=DAILY;COUNT=3')
  assert.equal(events[0].getFirstPropertyValue('location'), 'Room')
  assert.equal(events[0].getFirstPropertyValue('color'), 'red')
  assert.equal(events[0].getAllSubcomponents('valarm').length, 1)
  assert.equal(events[1].getFirstPropertyValue('summary'), 'Changed occurrence')
  assert.equal(events[1].getFirstPropertyValue('recurrence-id').toString(), '2026-01-02T10:00:00Z')
  assert.equal(events[0].getFirstPropertyValue('sequence'), 0)
  assert.equal(events[0].getFirstPropertyValue('dtstamp').toString(), '2026-12-19T12:00:00Z')
})

test('rejects a calendar without an event master', () => {
  assert.throws(() => copyEventCalendar('BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n', 'new-uid'), /no master/)
})
