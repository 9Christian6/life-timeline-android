export const eventHoldMs = 500

// FullCalendar 6.1 skips its touch delay on selected events and on resize
// handles. Set the delay after its pointerdown handlers, before startDelay.
export function withEventHold(plugin) {
  return {
    ...plugin,
    componentInteractions: plugin.componentInteractions.map(Interaction => class extends Interaction {
      constructor(settings) {
        super(settings)
        const { dragging, hitDragging } = this
        if (!dragging?.pointer?.selector?.startsWith('.fc-event-')) return
        hitDragging.emitter.on('pointerdown', event => {
          dragging.delay = event.isTouch ? eventHoldMs : null
        })
      }
    }),
  }
}
