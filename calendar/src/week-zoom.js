const weekBody = '.fc-timeGridWeek-view .fc-timegrid-body'
const minScale = 1 / 3
const maxScale = 3
const touchDistance = (first, second) => Math.hypot(first.clientX - second.clientX, first.clientY - second.clientY)
const touchCenterY = (first, second) => (first.clientY + second.clientY) / 2

export function enableWeekZoom(element, calendar, { onStart, onEnd }) {
  let scale = 1
  let pinch
  let pending

  function getGrid(target) {
    const body = target.closest(weekBody)
    if (!body) return null
    return { slots: body.querySelector('.fc-timegrid-slots'), scroller: body.closest('.fc-scroller') }
  }

  function anchorAt({ slots }, y) {
    const { top, height } = slots.getBoundingClientRect()
    return Math.max(0, Math.min(1, (y - top) / height))
  }

  function scheduleZoom(grid, nextScale, anchor, y) {
    if (!pending) requestAnimationFrame(applyZoom)
    pending = { grid, scale: Math.max(minScale, Math.min(maxScale, nextScale)), anchor, y }
  }

  function applyZoom() {
    const { grid: { slots, scroller }, scale: nextScale, anchor, y } = pending
    pending = null
    if (!element.contains(slots) || !slots.getBoundingClientRect().height) return
    if (scale !== nextScale) {
      scale = nextScale
      element.style.setProperty('--week-slot-scale', scale)
      element.classList.toggle('week-zoom-compact', scale < 0.6)
      // Rebuild FullCalendar's slot measurements while keeping the hourly labels.
      calendar.setOption('slotLabelInterval', { hours: 1 })
    }
    const { top, height } = slots.getBoundingClientRect()
    scroller.scrollTop += top + height * anchor - y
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
    requestAnimationFrame(onEnd)
  }

  element.addEventListener('touchend', finishPinch, true)
  element.addEventListener('touchcancel', finishPinch, true)
}
