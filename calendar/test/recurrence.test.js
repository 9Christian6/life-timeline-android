import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import ICAL from 'ical.js'
import { simpleRecurrence } from '../src/recurrence.js'

test('reads simple recurrence rules produced by ical.js', () => {
  const rule = new ICAL.Recur({ freq: 'WEEKLY', interval: 2, count: 5 })
  assert.deepEqual(simpleRecurrence(rule.toString()), { frequency: 'WEEKLY', interval: '2', count: '5', until: '' })
  const component = new ICAL.Component('vevent')
  component.addPropertyWithValue('rrule', rule)
  assert.match(component.toString(), /RRULE:FREQ=WEEKLY/)
})
test('keeps complex recurrence rules out of the simple editor', () => {
  assert.equal(simpleRecurrence('FREQ=WEEKLY;BYDAY=MO,WE'), null)
  assert.equal(simpleRecurrence('FREQ=DAILY;UNTIL=20280101T000000Z').until, '20280101T000000Z')
  assert.equal(simpleRecurrence('FREQ=DAILY;COUNT=3;UNTIL=20280101T000000Z'), null)
  assert.equal(simpleRecurrence('FREQ=DAILY;INTERVAL=0'), null)
})

test('serializes an inclusive floating end date in the recurrence rule', () => {
  const until = ICAL.Time.fromJSDate(new Date(2028, 0, 1, 23, 59, 59), false)
  const rule = new ICAL.Recur({ freq: 'DAILY', until })
  assert.equal(rule.toString(), 'FREQ=DAILY;UNTIL=20280101T235959')
  assert.equal(simpleRecurrence(rule.toString()).until, '20280101T235959')
})

test('all-day event dates and recurrence ends use iCalendar DATE values', () => {
  const day = ICAL.Time.fromData({ year: 2028, month: 1, day: 1, isDate: true })
  const item = new ICAL.Component('vevent')
  item.addPropertyWithValue('dtstart', day)
  item.addPropertyWithValue('rrule', new ICAL.Recur({ freq: 'DAILY', until: day }))
  assert.match(item.toString(), /DTSTART;VALUE=DATE:20280101/)
  assert.match(item.toString(), /UNTIL=20280101/)
  assert.equal(simpleRecurrence('FREQ=DAILY;UNTIL=20280101').until, '20280101')
})
