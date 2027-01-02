const weekBody = '.fc-timeGridWeek-view .fc-timegrid-body'
const unscaledSlotHeight = 30
const maxScale = 3
const touchDistance = (first, second) => Math.hypot(first.clientX - second.clientX, first.clientY - second.clientY)
const touchCenterY = (first, second) => (first.clientY + second.clientY) / 2

export function enableWeekZoom(element, calendar, { onStart, onEnd }) {
  let scale = 1
  let fitted = false
  let pinch
  let pending
  let observedScroller
  let zoomedSlots

  const resizeObserver = new ResizeObserver(() => {
    const grid = observedScroller && getGrid(observedScroller.querySelector(weekBody))
    if (!grid || !grid.scroller.clientHeight || pinch) return
    if (fitted || scale < fitScale(grid)) scheduleZoom(grid, fitScale(grid), 0, 0)
  })

  function getGrid(target) {
    const body = target?.closest(weekBody)
    if (!body) return null
    return { slots: body.querySelector('.fc-timegrid-slots'), scroller: body.closest('.fc-scroller') }
  }

  function fitScale({ slots, scroller }) {
    const rows = slots.querySelector('table').rows.length
    return Math.min(maxScale, scroller.clientHeight / (rows * unscaledSlotHeight))
  }

  function anchorAt({ slots }, y) {
    const { top, height } = slots.getBoundingClientRect()
    return Math.max(0, Math.min(1, (y - top) / height))
  }

  function scheduleZoom(grid, nextScale, anchor, y) {
    if (!pending) requestAnimationFrame(applyZoom)
    pending = { grid, scale: nextScale, anchor, y }
  }

  function applyZoom() {
    const { grid, scale: requestedScale, anchor, y } = pending
    pending = null
    const { slots, scroller } = grid
    if (!element.contains(slots) || !slots.getBoundingClientRect().height) return
    const minimum = fitScale(grid)
    fitted = requestedScale <= minimum
    const nextScale = Math.max(minimum, Math.min(maxScale, requestedScale))
    // Discard overshoot at either limit so reversing the pinch responds
    // immediately, even after the whole day fits on screen.
    if (pinch && requestedScale !== nextScale && requestedScale > 0) {
      pinch.distance *= requestedScale / pinch.scale
      pinch.scale = nextScale
    }
    if (scale !== nextScale) {
      scale = nextScale
      // During a pinch, only the visible grid needs layout. The cached
      // swipe pages inherit the final scale once the fingers lift.
      if (pinch || zoomedSlots === slots) {
        zoomedSlots = slots
        slots.style.setProperty('--week-slot-scale', scale)
      } else {
        element.style.setProperty('--week-slot-scale', scale)
      }
      element.classList.toggle('week-zoom-sparse', scale * 2 * unscaledSlotHeight < 13)
      // Refresh event positions using the new slot measurements.
      calendar.setOption('slotLabelInterval', { hours: 1 })
    }
    const { top, height } = slots.getBoundingClientRect()
    if (fitted) scroller.scrollTop = 0
    else scroller.scrollTop += top + height * anchor - y
    if (pinch && requestedScale !== nextScale) pinch.anchor = anchorAt(grid, y)
  }

  const capture = { capture: true, passive: false }
  element.addEventListener('touchstart', event => {
    if (event.touches.length !== 2) return
    const [first, second] = event.touches
    const grid = getGrid(first.target)
    if (!grid || getGrid(second.target)?.slots !== grid.slots) return
    const distance = touchDistance(first, second)
    if (distance === 0) return

    event.preventDefault()
    event.stopPropagation()
    onStart()
    if (observedScroller !== grid.scroller) {
      resizeObserver.disconnect()
      observedScroller = grid.scroller
      resizeObserver.observe(observedScroller)
    }
    // End the single-finger interaction before FullCalendar can select or move an event.
    first.target.dispatchEvent(new TouchEvent('touchcancel', { changedTouches: [first] }))
    pinch = { grid, distance, scale, anchor: anchorAt(grid, touchCenterY(first, second)) }
  }, capture)

  element.addEventListener('touchmove', event => {
    if (!pinch || event.touches.length !== 2) return
    event.preventDefault()
    event.stopPropagation()
    const [first, second] = event.touches
    const nextScale = pinch.scale * touchDistance(first, second) / pinch.distance
    scheduleZoom(pinch.grid, nextScale, pinch.anchor, touchCenterY(first, second))
  }, capture)

  function finishPinch() {
    if (!pinch) return
    pinch = null
    requestAnimationFrame(() => {
      if (pinch) return
      if (zoomedSlots) {
        element.style.setProperty('--week-slot-scale', scale)
        zoomedSlots.style.removeProperty('--week-slot-scale')
        zoomedSlots = null
      }
      onEnd()
    })
  }

  element.addEventListener('touchend', finishPinch, true)
  element.addEventListener('touchcancel', finishPinch, true)
}
