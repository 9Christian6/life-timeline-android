import test from 'node:test'
import assert from 'node:assert/strict'
import { withEventHold } from '../src/event-hold.js'

test('selected event moves and resizes wait for a hold without delaying mouse input', () => {
  class Interaction {
    constructor(selector) {
      this.dragging = { pointer: { selector }, delay: null }
      this.hitDragging = { emitter: { on: (name, handler) => {
        assert.equal(name, 'pointerdown')
        this.down = handler
      } } }
    }
  }
  const [Guarded] = withEventHold({ componentInteractions: [Interaction] }).componentInteractions
  for (const selector of ['.fc-event-draggable, .fc-event-resizable', '.fc-event-resizer']) {
    const interaction = new Guarded(selector)
    interaction.down({ isTouch: true })
    assert.equal(interaction.dragging.delay, 500)
    interaction.down({ isTouch: false })
    assert.equal(interaction.dragging.delay, null)
  }
  assert.equal(new Guarded('.fc-day').down, undefined)
})
