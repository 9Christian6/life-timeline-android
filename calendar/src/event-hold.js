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

// FullCalendar can fire dateClick or select on release, before the browser
// sends click. Remember the selection from the start of this gesture.
export function guardResizeSelection(root, calendar) {
  let dismissing = false
  root.addEventListener('pointerdown', event => {
    if (!event.isPrimary) return
    const selected = root.querySelector('.fc-event-selected')
    dismissing = Boolean(selected && !event.target.closest('.fc-event-selected'))
    if (dismissing) calendar.dispatch({ type: 'UNSELECT_EVENT' })
  }, true)
  root.addEventListener('click', event => {
    if (!dismissing || !event.detail) return
    event.preventDefault()
    event.stopImmediatePropagation()
  }, true)
  return () => dismissing
}
