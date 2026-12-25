import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { appendHistory, completeHistory, historySize, historyTarget } from '../src/history.js'

const entry = (id, before, after, account = 'a') => ({ id, account, href: '/event', before, after, etag: id, undone: false })
test('undo and redo propagate event versions through consecutive changes', () => {
  const entries = [entry('1', null, 'one'), entry('2', 'one', 'two')]
  completeHistory(entries, '2', false, 'restored-one')
  assert.equal(historyTarget(entries, 'a').id, '1')
  assert.equal(historyTarget(entries, 'a', true).id, '2')
  assert.equal(entries[0].etag, 'restored-one')
  completeHistory(entries, '1', false, null)
  assert.equal(historyTarget(entries, 'a', true).id, '1')
  completeHistory(entries, '1', true, 'recreated')
  assert.equal(entries[1].etag, 'recreated')
  completeHistory(entries, '2', true, 'redone')
  assert.equal(historyTarget(entries, 'a').id, '2')
})
test('new changes discard redo for the same account only', () => {
  const entries = [entry('1', null, 'x'), { ...entry('2', 'x', 'y'), undone: true }, { ...entry('3', null, 'z', 'b'), undone: true }]
  assert.deepEqual(appendHistory(entries, entry('4', 'x', 'new')).map(item => item.id), ['1', '3', '4'])
})
test('rolling history drops oldest entries and respects UTF-8 byte limit', () => {
  const entries = [entry('1', null, '😀'), entry('2', null, 'a')]
  const added = entry('3', null, 'b')
  const limit = historySize([entries[1], added]) + 20
  const result = appendHistory(entries, added, limit)
  assert.deepEqual(result.map(item => item.id), ['2', '3'])
  assert.ok(historySize(result) <= limit)
  assert.deepEqual(appendHistory([], entry('huge', null, '😀'.repeat(100)), 100), [])
})
