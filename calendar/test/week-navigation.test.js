import test from 'node:test'
import assert from 'node:assert/strict'

// Use the real pager with motion enabled, including when previews are cold.
globalThis.matchMedia = () => ({ matches: false, addEventListener() {} })
globalThis.ResizeObserver = class { observe() {} }
globalThis.TouchEvent = class {}
globalThis.innerWidth = 400
globalThis.requestIdleCallback = () => {}
globalThis.CSS = { supports: () => false }
const { attachCalendarSwipe } = await import('../src/calendar-swipe.js')

function setup() {
  const listeners = {}
  const pages = []
  const animations = []
  let cancellations = 0
  const classList = { add() {}, remove() {} }
  const grid = {
    classList, clientWidth: 350,
    style: { removeProperty(key) { delete this[key] } },
    querySelectorAll: () => [],
    animate(frames) {
      animations.push(frames)
      return { finished: Promise.resolve(), cancel() {} }
    },
  }
  const target = {
    closest: selector => selector === '.fc-view-harness' ? grid : null,
    dispatchEvent() { cancellations++ },
  }
  const element = {
    closest: () => null,
    querySelector: () => grid,
    dispatchEvent() { listeners.touchcancel() },
    classList, onpointerrawupdate: null,
    addEventListener(name, fn) { listeners[name] = fn },
  }
  const pager = attachCalendarSwipe(element, { navigate: direction => pages.push(direction), previewKey: () => null })
  const finger = { clientX: 200, clientY: 200, target, identifier: 1 }
  return {
    pager, pages, animations, grid, cancellations: () => cancellations,
    start(onPreview = false) {
      finger.target = onPreview ? element : target
      listeners.pointerdown()
      listeners.touchstart({ target: finger.target, touches: [finger], changedTouches: [finger], timeStamp: 0 })
    },
    move(dx, timeStamp, dy = 0, type = 'pointerrawupdate') {
      listeners[type]({ pointerType: 'touch', isPrimary: true, clientX: 200 + dx, clientY: 200 + dy, timeStamp })
    },
    async end(dx, timeStamp) {
      listeners.touchend({ touches: [], changedTouches: [{ ...finger, clientX: 200 + dx }], timeStamp })
      await new Promise(resolve => setImmediate(resolve))
    },
    wheel(deltaX, deltaY, shiftKey = false) {
      let prevented = false
      listeners.wheel({ target, deltaX, deltaY, shiftKey, cancelable: true, preventDefault() { prevented = true } })
      return prevented
    },
  }
}

test('first fractional movement follows the finger without stealing a tap or vertical scroll', async () => {
  const s = setup()
  s.start()
  s.move(-.5, 1)
  assert.equal(s.grid.style.transform, 'translate3d(-0.5px, 0, 0)')
  assert.equal(s.pager.isPaging(), false)
  s.move(-1, 3, 5)
  assert.equal(s.grid.style.transform, undefined)
  s.move(-1, 8, 24)
  s.move(-100, 30, 30)
  await s.end(-100, 40)
  s.start()
  s.move(1, 4)
  await s.end(1, 10)
  assert.equal(s.grid.style.transform, undefined)
  assert.equal(s.cancellations(), 0)
  assert.deepEqual(s.pages, [])
})

test('cold grids track 1:1, ignore stale samples and animate short releases home', async () => {
  const s = setup()
  s.start()
  s.move(-1, 2)
  s.move(-12, 20)
  s.move(-4, 10, 0, 'pointermove')
  assert.equal(s.grid.style.transform, 'translate3d(-12px, 0, 0)')
  await s.end(-12, 40)
  assert.deepEqual(s.pages, [])
  assert.equal(s.animations[0][1].transform, 'translate3d(0px, 0, 0)')
  assert.equal(s.grid.style.transform, undefined)
})

test('slow drags and quick flicks advance once each in both directions', async () => {
  const s = setup()
  for (const sign of [-1, 1]) {
    s.start()
    s.move(sign * 5, 50)
    s.move(sign * 88, 800)
    await s.end(sign * 88, 990)
    s.start()
    s.move(sign * 18, 30)
    await s.end(sign * 24, 50)
  }
  assert.deepEqual(s.pages, [1, 1, -1, -1])
  assert.equal(s.cancellations(), 4)
})

test('wheel bursts page once and leave vertical scrolling alone', async () => {
  const s = setup()
  assert.equal(s.wheel(4, 60), false)
  assert.equal(s.wheel(45, 0), true)
  assert.equal(s.wheel(50, 0), true)
  await new Promise(resolve => setTimeout(resolve, 120))
  assert.equal(s.wheel(0, -100, true), true)
  await new Promise(resolve => setTimeout(resolve, 120))
  assert.deepEqual(s.pages, [1, -1])
})

test('swipes landing on the inert incoming week never cancel themselves', async () => {
  const s = setup()
  for (const dx of [-100, -100, -100, -100, 100, 100, 100, 100]) {
    s.start(s.pages.length > 0)
    s.move(dx, 80)
    assert.equal(s.pager.isPaging(), true)
    await s.end(dx, 110)
  }
  assert.deepEqual(s.pages, [1, 1, 1, 1, -1, -1, -1, -1])
  assert.equal(s.cancellations(), 1)
})

test('follow-up flick coalesced into lift turns once while taps and holds do not', async () => {
  const s = setup()
  s.start(true)
  await s.end(-100, 100)
  s.start(true)
  await s.end(2, 60)
  s.start(true)
  await s.end(100, 600)
  assert.deepEqual(s.pages, [1])
})
