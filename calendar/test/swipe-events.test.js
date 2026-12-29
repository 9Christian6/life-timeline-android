import test from 'node:test'
import assert from 'node:assert/strict'
import { swipeEvents } from '../src/swipe-events.js'

const range = { startStr: '2026-12-28', endStr: '2027-01-04' }
function setup() {
  const requests = [], updates = [], errors = []
  const cache = swipeEvents(() => new Promise((resolve, reject) => requests.push({ resolve, reject })),
    page => updates.push(page), error => errors.push(error))
  return { cache, requests, updates, errors }
}

test('live calendar and previews share the old list until the refresh completes', async () => {
  const { cache, requests, updates } = setup()
  const first = cache.load(range)
  requests[0].resolve(['Holiday'])
  await first
  cache.expire()
  assert.equal(cache.load(range), first)
  assert.equal(cache.load(range), first)
  assert.equal(requests.length, 2)
  requests[1].resolve(['Changed'])
  await Promise.resolve()
  assert.deepEqual(updates, [range])
  assert.deepEqual(await cache.load(range), ['Changed'])
})

test('failed background requests leave a usable list for retry', async () => {
  const { cache, requests, errors } = setup()
  const first = cache.load(range)
  requests[0].resolve(['Holiday'])
  await first
  cache.expire()
  cache.load(range)
  requests[1].reject(new Error('offline'))
  await Promise.resolve()
  assert.equal(errors.length, 1)
  assert.equal(cache.load(range), first)
  assert.equal(requests.length, 3)
})

test('an edit or account change invalidates pending responses', async () => {
  const { cache, requests, updates } = setup()
  const first = cache.load(range)
  requests[0].resolve(['Holiday'])
  await first
  cache.expire()
  cache.load(range)
  cache.clear()
  const next = cache.load(range)
  requests[1].resolve(['Stale'])
  requests[2].resolve([])
  assert.deepEqual(await next, [])
  assert.deepEqual(updates, [])
  assert.deepEqual(await cache.load(range), [])
})
