import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { ONECALENDAR_COLORS, nearestOneCalendarColor, oneCalendarColorChanges, syncedEventColor } from '../src/onecalendar-colors.js'

test('maps every OneCalendar palette color to its category', () => {
  for (const [id, color] of Object.entries(ONECALENDAR_COLORS)) assert.equal(nearestOneCalendarColor(color), id)
  assert.equal(nearestOneCalendarColor('#e25d33'), '107')
  assert.equal(nearestOneCalendarColor('invalid'), null)
})
test('writes and removes the event color and both category properties', () => {
  assert.deepEqual(oneCalendarColorChanges('#e25d33'), { color: '#e25d33', 'x-onecal-categoryid': '107', 'x-rustical-onecal-categoryid': '107' })
  assert.deepEqual(oneCalendarColorChanges(null), { color: null, 'x-onecal-categoryid': null, 'x-rustical-onecal-categoryid': null })
})
test('retains the exact color until OneCalendar changes or clears the category', () => {
  assert.equal(syncedEventColor('#e25d33', '107', '107'), '#e25d33')
  assert.equal(syncedEventColor('#e25d33', '103', '107'), ONECALENDAR_COLORS[103])
  assert.equal(syncedEventColor(null, '103', null), ONECALENDAR_COLORS[103])
  assert.equal(syncedEventColor('#e25d33', null, '107'), null)
})

test('scoped recurrence edits carry OneCalendar color metadata', async () => {
  const { default: ICAL } = await import('ical.js')
  const { applyScopedRecurrence } = await import('../src/scoped-recurrence.js')
  const input = 'BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:color-series\r\nDTSTAMP:20260101T000000Z\r\nDTSTART:20260101T100000Z\r\nDTEND:20260101T110000Z\r\nRRULE:FREQ=DAILY;COUNT=3\r\nSUMMARY:Event\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n'
  const doc = new ICAL.Component(ICAL.parse(input))
  const start = new Date('2026-01-02T10:00:00Z'), end = new Date('2026-01-02T11:00:00Z')
  applyScopedRecurrence(doc, { scope: 'one', occurrenceId: '2026-01-02T10:00:00Z', originalStart: start, originalEnd: end, start, end, allDay: false, changes: oneCalendarColorChanges('#e25d33') })
  const item = doc.getAllSubcomponents('vevent').find(component => component.hasProperty('recurrence-id'))
  assert.equal(item.getFirstPropertyValue('x-onecal-categoryid'), '107')
  assert.equal(item.getFirstPropertyValue('color'), '#e25d33')
})
