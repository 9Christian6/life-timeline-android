import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { adjustedEndForStart } from '../src/event-duration.js'

const date = value => new Date(value)
test('moves the end by the original elapsed duration when the start passes it', () => {
  assert.equal(adjustedEndForStart(date('2026-03-01T10:00:00Z'), date('2026-03-05T10:00:00Z'), date('2026-03-01T11:30:00Z')).toISOString(), '2026-03-05T11:30:00.000Z')
})
test('moves the end when the new start equals the old end', () => {
  assert.equal(adjustedEndForStart(date('2026-03-01T10:00:00Z'), date('2026-03-01T11:00:00Z'), date('2026-03-01T11:00:00Z')).toISOString(), '2026-03-01T12:00:00.000Z')
})
test('leaves valid or incomplete ranges alone', () => {
  const start = date('2026-03-01T10:00:00Z'), end = date('2026-03-01T12:00:00Z')
  assert.equal(adjustedEndForStart(start, date('2026-03-01T11:00:00Z'), end), null)
  assert.equal(adjustedEndForStart(null, start, end), null)
  assert.equal(adjustedEndForStart(end, end, start), null)
})

test('all-day ranges preserve their number of calendar days across daylight saving', async () => {
  const { adjustedAllDayEnd, addCalendarDays } = await import('../src/event-duration.js')
  const start = new Date(2026, 2, 27), end = new Date(2026, 2, 29)
  const shifted = adjustedAllDayEnd(start, new Date(2026, 3, 5), end)
  assert.deepEqual([shifted.getFullYear(), shifted.getMonth(), shifted.getDate()], [2026, 3, 7])
  assert.equal(addCalendarDays(end, 1).getDate(), 30)
  assert.equal(adjustedAllDayEnd(start, end, end), null)
})
