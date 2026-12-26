import test from 'node:test'
import assert from 'node:assert/strict'
import { releaseVelocity, settleMotion } from '../src/page-motion.js'

test('release uses recent motion and stops after a hold', () => {
  const samples = [{ time: 0, x: 100 }, { time: 55, x: 20 }, { time: 84, x: 49 }]
  assert.equal(releaseVelocity(samples, 65, 100), 1)
  assert.equal(releaseVelocity(samples, 49, 180), 0)
})

test('short returns and fast flicks settle sooner with a bounded release slope', () => {
  const slow = settleMotion(300, 400, 0)
  const fast = settleMotion(300, 400, 2)
  assert.ok(fast.duration < slow.duration)
  assert.ok(settleMotion(30, 400, 0).duration < slow.duration)
  assert.deepEqual(settleMotion(-300, 400, -2), fast)
  assert.deepEqual(settleMotion(300, 400, -2), slow)
  assert.equal(slow.easing, 'cubic-bezier(.30, 0, .36, 1)')
  assert.ok(settleMotion(1, 400, 9).duration >= 95)
})
