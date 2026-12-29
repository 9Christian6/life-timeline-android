import test from 'node:test'
import assert from 'node:assert/strict'

test('event touches belong to editing while empty-grid touches can page', async () => {
  const saved = Object.fromEntries(['matchMedia', 'ResizeObserver', 'innerWidth', 'TouchEvent'].map(key => [key, globalThis[key]]))
  try {
    globalThis.matchMedia = () => ({ matches: true, addEventListener() {} })
    globalThis.ResizeObserver = class { observe() {} }
    globalThis.innerWidth = 400
    globalThis.TouchEvent = class { constructor(type) { this.type = type } }
    const { attachCalendarSwipe } = await import('../src/calendar-swipe.js')
    for (const kind of ['event', 'resizer', 'empty']) {
      const listeners = new Map()
      let cancelled = false
      const grid = { clientWidth: 350, querySelectorAll: () => [] }
      const target = {
        closest(selector) {
          if (selector === '.fc-view-harness') return grid
          if (kind === 'event' && selector.split(', ').includes('.fc-event')) return this
          if (kind === 'resizer' && selector.includes('.fc-event-resizer')) return this
          return null
        },
        dispatchEvent() { cancelled = true },
      }
      const element = {
        classList: { add() {} },
        addEventListener(name, callback) { listeners.set(name, callback) },
      }
      const pager = attachCalendarSwipe(element, {
        navigate() {}, renderPreview() {}, previewKey: () => null,
      })
      const finger = { clientX: 200, clientY: 200, target, identifier: 1 }
      listeners.get('touchstart')({ target, touches: [finger], changedTouches: [finger], timeStamp: 0 })
      listeners.get('pointermove')({ pointerType: 'touch', isPrimary: true, clientX: 150, clientY: 200, timeStamp: 50 })
      assert.equal(pager.isPaging(), kind === 'empty', kind)
      assert.equal(cancelled, kind === 'empty', kind)
    }
  } finally {
    for (const [key, value] of Object.entries(saved)) {
      if (value === undefined) delete globalThis[key]
      else globalThis[key] = value
    }
  }
})
