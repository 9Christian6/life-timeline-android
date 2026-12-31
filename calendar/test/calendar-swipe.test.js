import test from 'node:test'
import assert from 'node:assert/strict'

test('quick swipes page over events while holds, resizing and vertical scrolling keep their gesture', async () => {
  const saved = Object.fromEntries(['matchMedia', 'ResizeObserver', 'innerWidth', 'TouchEvent'].map(key => [key, globalThis[key]]))
  try {
    globalThis.matchMedia = () => ({ matches: true, addEventListener() {} })
    globalThis.ResizeObserver = class { observe() {} }
    globalThis.innerWidth = 400
    globalThis.TouchEvent = class { constructor(type) { this.type = type } }
    const { attachCalendarSwipe } = await import('../src/calendar-swipe.js')
    for (const scenario of [
      { kind: 'event', time: 50, pages: true },
      { kind: 'empty', time: 8, raw: true, dx: 3, pages: true },
      { kind: 'event', time: 8, raw: true, dx: 2, pages: false },
      { kind: 'empty', time: 8, touchOnly: true, dx: 3, pages: true },
      { kind: 'empty', time: 50, pages: true },
      { kind: 'empty', time: 50, wobble: true, pages: true },
      { kind: 'event', time: 350, pages: true },
      { kind: 'event', time: 600, pages: false },
      { kind: 'selected', time: 50, pages: true },
      { kind: 'resizer', time: 50, pages: true },
      { kind: 'event', time: 50, editing: true, pages: false },
      { kind: 'event', time: 50, vertical: true, pages: false },
    ]) {
      const { kind, time, pages } = scenario
      const listeners = new Map()
      let cancelled = false
      const grid = { clientWidth: 350, querySelectorAll: () => [] }
      const target = {
        closest(selector) {
          if (selector === '.fc-view-harness') return grid
          if (['event', 'selected', 'resizer'].includes(kind) && selector === '.fc-event') return this
          if (kind === 'selected' && selector.includes('.fc-event-selected')) return this
          if (kind === 'resizer' && selector.includes('.fc-event-resizer')) return this
          return null
        },
        dispatchEvent() { cancelled = true },
      }
      const element = {
        onpointerrawupdate: null,
        classList: { add() {} },
        addEventListener(name, callback) { listeners.set(name, callback) },
      }
      const pager = attachCalendarSwipe(element, {
        navigate() {}, renderPreview() {}, previewKey: () => null, canPage: () => !scenario.editing,
      })
      const finger = { clientX: 200, clientY: 200, target, identifier: 1 }
      listeners.get('touchstart')({ target, touches: [finger], changedTouches: [finger], timeStamp: 0 })
      if (scenario.wobble) listeners.get('pointermove')({
        pointerType: 'touch', isPrimary: true, clientX: 199, clientY: 205, timeStamp: 10,
      })
      const position = { clientX: scenario.vertical ? 200 : 200 - (scenario.dx ?? 50), clientY: scenario.vertical ? 250 : 200 }
      if (scenario.touchOnly) {
        listeners.get('touchmove')({ touches: [{ ...finger, ...position }], timeStamp: time, stopPropagation() {} })
      } else {
        const motion = { pointerType: 'touch', isPrimary: true, ...position, timeStamp: time }
        listeners.get(scenario.raw ? 'pointerrawupdate' : 'pointermove')(motion)
        if (scenario.raw) listeners.get('pointermove')({ ...motion, clientX: 120, timeStamp: time - 1 })
      }
      assert.equal(pager.isPaging(), pages, JSON.stringify(scenario))
      assert.equal(cancelled, pages, JSON.stringify(scenario))
    }
  } finally {
    for (const [key, value] of Object.entries(saved)) {
      if (value === undefined) delete globalThis[key]
      else globalThis[key] = value
    }
  }
})
