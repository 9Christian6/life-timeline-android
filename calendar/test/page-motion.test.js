import test from 'node:test'
import assert from 'node:assert/strict'
import { releaseVelocity, progress, turnsWeek, settleMotion } from '../src/page-motion.js'

test('release uses recent motion and stops after a hold', () => {
  const samples = [{ time: 0, x: 100 }, { time: 55, x: 20 }, { time: 84, x: 49 }]
  assert.equal(releaseVelocity(samples, 65, 100), 1)
  assert.equal(releaseVelocity(samples, 49, 180), 0)
})

test('page decelerates throughout the measured release and settles without overshoot', () => {
  for (const [ms, fraction] of [[0, 0], [100, .60], [200, .87], [300, .97], [400, .996], [600, 1]]) {
    assert.ok(Math.abs(progress(ms / 600) - fraction) < .01)
  }
  for (let i = 1; i < 100; i++) {
    assert.ok(progress(i / 100) < 1)
    assert.ok(progress(i / 100) > progress((i - 1) / 100))
  }
})

test('release ends at the destination without waiting for the imperceptible tail', async () => {
  const { settleMotion } = await import('../src/page-motion.js')
  const original = globalThis.CSS
  try {
    globalThis.CSS = { supports: () => true }
    for (const distance of [10, 90, 160, 340]) {
      const { duration, easing } = settleMotion(false, distance, 0)
      assert.ok(duration <= 230 && duration >= 85)
      assert.ok(settleMotion(false, distance, 2).duration < duration)
      assert.ok(settleMotion(true, distance, 0).duration <= 155)
      const samples = easing.slice(7, -1).split(',').map(Number)
      assert.equal(samples[0], 0)
      assert.equal(samples.at(-1), 1)
      assert.ok(Math.abs(samples[20] - progress(.35)) < .003)
    }
  } finally {
    if (original === undefined) delete globalThis.CSS
    else globalThis.CSS = original
  }
})

test('week release matches measured Pixel drag and flick outcomes in both directions', () => {
  const density = 2.625
  for (const sign of [-1, 1]) {
    for (const [pixels, ms, turn] of [
      [300, 600, false], [400, 400, false], [600, 900, false],
      [740, 1000, true], [540, 500, true], [100, 80, true], [180, 100, true],
    ]) {
      const dx = sign * pixels / density
      assert.equal(turnsWeek(dx, 1080 / density, dx / ms, ms), turn, String(pixels))
    }
    assert.equal(turnsWeek(sign * 205, 411, sign * .33, 500), true)
    assert.equal(turnsWeek(sign * 205, 411, 0, 500), false)
    assert.equal(turnsWeek(sign * 120, 400, -sign), false)
    assert.equal(turnsWeek(sign * 12, 400, sign), false)
  }
})

test('week turns and returns follow the measured release curve', () => {
  for (const returning of [false, true]) {
    const { duration } = settleMotion(returning, 200, 1, 400)
    assert.equal(duration, 420)
    for (const [ms, fraction] of [[100, .60], [300, .97]]) {
      assert.ok(Math.abs(progress(ms / duration * .7) - fraction) < .01)
    }
    assert.ok(settleMotion(returning, 8, 0, 400).duration < 150)
  }
})

test('a repeated final coordinate on lift retains motion for one delayed frame', () => {
  const samples = [{ time: 100, x: 120 }, { time: 140, x: 80 }]
  assert.equal(releaseVelocity(samples, 80, 180), -.5)
  assert.equal(releaseVelocity(samples, 80, 200), 0)
})
