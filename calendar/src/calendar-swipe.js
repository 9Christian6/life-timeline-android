const TOUCH_SLOP = 10
const AXIS_RATIO = 1.25
const FLICK_SPEED = .45
const VELOCITY_WINDOW = 100
const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)')

function translate(x) {
  return `translate3d(${x}px, 0, 0)`
}

function nextFrame() {
  return new Promise(resolve => requestAnimationFrame(resolve))
}

function calendarScrollers(element) {
  return [...element.querySelectorAll('.fc-scroller')]
}

export function attachCalendarSwipe(element, navigate, renderPreview, canPage = () => true) {
  let gesture
  let settling = false
  let revision = 0
  let preparePending = false
  const previews = new Map()
  element.classList.add('calendar-pager')

  function schedulePreviews() {
    if (preparePending || reducedMotion.matches || gesture || settling) return
    preparePending = true
    const prepare = () => {
      preparePending = false
      if (reducedMotion.matches || gesture || settling) return
      const grid = element.querySelector(':scope > .fc-view-harness')
      if (!grid?.clientWidth) return
      for (const direction of [1, -1]) {
        const previous = previews.get(direction)
        if (previous?.revision === revision) continue
        previous?.destroy()
        previous?.host.remove()
        const host = document.createElement('div')
        host.className = 'calendar-swipe-preview'
        host.inert = true
        host.setAttribute('aria-hidden', 'true')
        host.style.top = `${grid.offsetTop}px`
        host.style.height = `${grid.offsetHeight}px`
        element.append(host)
        previews.set(direction, { host, revision, destroy: renderPreview(host, direction) })
        // Leave the next frame available between rendering neighboring views.
        schedulePreviews()
        break
      }
    }
    if (typeof requestIdleCallback === 'function') requestIdleCallback(prepare)
    else requestAnimationFrame(() => setTimeout(prepare, 0))
  }

  function refreshPreviews() {
    revision++
    schedulePreviews()
  }

  new ResizeObserver(refreshPreviews).observe(element)
  reducedMotion.addEventListener('change', refreshPreviews)

  function move(page) {
    page.frame = undefined
    page.paintedOffset = page.offset
    page.grid.style.transform = translate(page.offset)
    for (const [direction, host] of page.previews) {
      host.style.transform = translate(page.offset + direction * page.width)
    }
  }

  async function finish(page, direction, velocity = 0) {
    const target = direction ? -direction * page.width : 0
    const from = page.paintedOffset
    cancelAnimationFrame(page.frame)
    let animations = []
    try {
      if (!reducedMotion.matches && page.moving && from !== target) {
        const distance = Math.abs(target - from)
        const launchSpeed = Math.max(0, Math.sign(target - from) * velocity)
        const duration = Math.max(115, Math.min(280, 125 + distance * .36 - launchSpeed * 30))
        // Continue from the finger's release speed and ease to a stop.
        const initialSlope = Math.min(3.2, Math.max(.25, launchSpeed * duration / distance))
        const options = { duration, easing: `cubic-bezier(.22, ${.22 * initialSlope}, .32, 1)`, fill: 'forwards' }
        const slide = (node, shift) => node.animate([
          { transform: translate(from + shift) }, { transform: translate(target + shift) },
        ], options)
        animations = [
          slide(page.grid, 0),
          ...page.previews.map(([side, host]) => slide(host, side * page.width)),
        ]
        await Promise.allSettled(animations.map(animation => animation.finished))
      }
      if (direction) {
        const coversGrid = animations.length && page.previews.some(([side]) => side === direction)
        // Paint the final slide frame before replacing the live calendar beneath it.
        if (coversGrid) await nextFrame()
        navigate(direction)
        calendarScrollers(page.grid).forEach((scroller, i) => { scroller.scrollTop = page.scroll[i] ?? 0 })
        if (coversGrid) {
          animations[0].cancel()
          page.grid.style.removeProperty('transform')
          await nextFrame()
        }
      }
    } finally {
      animations.forEach(animation => animation.cancel())
      page.grid.style.removeProperty('transform')
      for (const [, host] of page.previews) host.classList.remove('calendar-swipe-visible')
      element.classList.remove('calendar-swiping')
      settling = false
      schedulePreviews()
    }
  }

  function cancel() {
    const page = gesture
    gesture = undefined
    if (!page?.locked) {
      schedulePreviews()
      return
    }
    settling = true
    void finish(page, 0)
  }

  element.addEventListener('touchstart', event => {
    if (gesture) cancel()
    const grid = event.target.closest('.fc-view-harness')
    if (settling || !canPage() || event.touches.length !== 1 || !grid
        || event.target.closest('button, input, select, textarea, .fc-event-selected, .fc-event-resizer')) return
    const finger = event.changedTouches[0]
    // Leave the screen edges free for system navigation.
    if (finger.clientX < TOUCH_SLOP || finger.clientX > innerWidth - TOUCH_SLOP) return
    gesture = {
      grid, id: finger.identifier, x: finger.clientX, y: finger.clientY, time: event.timeStamp,
      samples: [{ x: finger.clientX, time: event.timeStamp }], offset: 0, paintedOffset: 0, previews: [],
    }
  }, { passive: true })

  element.addEventListener('touchmove', event => {
    if (!gesture) return
    const finger = event.touches[0]
    if (event.touches.length !== 1 || finger.identifier !== gesture.id) {
      cancel()
      return
    }
    const dx = finger.clientX - gesture.x
    const dy = finger.clientY - gesture.y
    if (!gesture.locked) {
      if (!canPage()) {
        cancel()
        return
      }
      if (Math.abs(dy) >= TOUCH_SLOP && Math.abs(dy) > Math.abs(dx)) {
        cancel()
        return
      }
      if (Math.abs(dx) < TOUCH_SLOP || Math.abs(dx) < Math.abs(dy) * AXIS_RATIO) return
      // An existing long press belongs to FullCalendar's selection or event editing.
      if (event.timeStamp - gesture.time > 500) {
        cancel()
        return
      }
      gesture.locked = true
      gesture.width = gesture.grid.clientWidth
      gesture.scroll = calendarScrollers(gesture.grid).map(scroller => scroller.scrollTop)
      if (!reducedMotion.matches) {
        gesture.previews = [...previews]
          .filter(([, preview]) => preview.revision === revision)
          .map(([direction, preview]) => [direction, preview.host])
        for (const [direction, host] of gesture.previews) {
          calendarScrollers(host).forEach((scroller, i) => { scroller.scrollTop = gesture.scroll[i] ?? 0 })
          host.style.transform = translate(direction * gesture.width)
          host.classList.add('calendar-swipe-visible')
        }
        element.classList.add('calendar-swiping')
        gesture.moving = true
      }
    }
    if (event.cancelable) event.preventDefault()
    if (event.timeStamp - gesture.samples.at(-1).time >= 8) {
      gesture.samples.push({ x: finger.clientX, time: event.timeStamp })
      while (gesture.samples.length > 1 && event.timeStamp - gesture.samples[0].time > VELOCITY_WINDOW) gesture.samples.shift()
    }
    gesture.offset = Math.max(-gesture.width, Math.min(dx, gesture.width))
    if (!gesture.moving || gesture.frame !== undefined) return
    const page = gesture
    page.frame = requestAnimationFrame(() => move(page))
  }, { capture: true, passive: false })

  element.addEventListener('touchcancel', cancel, { passive: true })

  element.addEventListener('touchend', event => {
    const page = gesture
    gesture = undefined
    if (!page?.locked) {
      schedulePreviews()
      return
    }
    const finger = event.changedTouches[0]
    const dx = finger.clientX - page.x
    const sample = page.samples[0]
    const elapsed = event.timeStamp - sample.time
    const velocity = elapsed > 0 && elapsed <= VELOCITY_WINDOW ? (finger.clientX - sample.x) / elapsed : 0
    const flick = Math.abs(dx) >= 24 && Math.sign(dx) * velocity >= FLICK_SPEED
    const farEnough = Math.abs(dx) >= Math.min(100, page.width * .32)
    const direction = !event.touches.length && finger.identifier === page.id && (flick || farEnough)
      ? (dx < 0 ? 1 : -1) : 0
    settling = true
    if (event.cancelable) event.preventDefault()
    // Finish FullCalendar's touch handlers before swapping out the view.
    requestAnimationFrame(() => { void finish(page, direction, velocity) })
  }, { capture: true })

  return { isPaging: () => settling || Boolean(gesture?.locked), refreshPreviews }
}
