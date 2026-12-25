const TOUCH_SLOP = 10
const AXIS_RATIO = 1.25
const FLICK_SPEED = .45
const VELOCITY_WINDOW = 100
const MAX_PREVIEWS = 5
// AndroidX ViewPager uses a quintic ease-out. Sample it for the compositor timing function.
const weekEaseOut = `linear(${Array.from({ length: 21 }, (_, step) =>
  (1 - (1 - step / 20) ** 5).toFixed(5)).join(', ')})`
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

export function attachCalendarSwipe(element, {
  navigate, renderPreview, previewKey, canPage = () => true,
}) {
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
      const pages = [1, -1, 0].map(side => [side, previewKey(side)]).filter(([, key]) => key !== null)
      const needed = new Set(pages.map(([, key]) => key))
      for (const [direction, key] of pages) {
        const previous = previews.get(key)
        if (previous?.revision === revision) continue
        if (previous) removePreview(key)
        if (previews.size >= MAX_PREVIEWS) {
          const unused = [...previews.keys()].find(candidate => !needed.has(candidate))
          removePreview(unused)
        }
        const host = document.createElement('div')
        host.className = 'calendar-swipe-preview'
        host.inert = true
        host.setAttribute('aria-hidden', 'true')
        host.style.top = `${grid.offsetTop}px`
        host.style.height = `${grid.offsetHeight}px`
        element.append(host)
        previews.set(key, { host, revision, destroy: renderPreview(host, direction) })
        schedulePreviews()
        break
      }
    }
    if (typeof requestIdleCallback === 'function') requestIdleCallback(prepare)
    else requestAnimationFrame(() => setTimeout(prepare, 0))
  }

  function removePreview(key) {
    const preview = previews.get(key)
    preview.destroy()
    preview.host.remove()
    previews.delete(key)
  }

  function previewFor(side) {
    const key = previewKey(side)
    const preview = previews.get(key)
    if (preview?.revision !== revision) return null
    // Keep recently used weeks when the user changes directions.
    previews.delete(key)
    previews.set(key, preview)
    return preview.host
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
    page.surface.style.transform = translate(page.offset)
    for (const [direction, host] of page.previews) {
      host.style.transform = translate(page.offset + direction * page.width)
    }
  }

  async function finish(page, direction, velocity = 0) {
    const target = direction ? -direction * page.width : 0
    const from = page.paintedOffset
    cancelAnimationFrame(page.frame)
    let animations = []
    let committed = false
    const hasDestination = page.previews.some(([side]) => side === direction)
    const commit = () => {
      navigate(direction)
      calendarScrollers(page.grid).forEach((scroller, i) => { scroller.scrollTop = page.scroll[i] ?? 0 })
      committed = true
    }
    try {
      if (!reducedMotion.matches && page.moving && from !== target) {
        const distance = Math.abs(target - from)
        const launchSpeed = Math.max(0, Math.sign(target - from) * velocity)
        const nativeWeek = page.surface !== page.grid && CSS.supports('animation-timing-function', weekEaseOut)
        const duration = nativeWeek
          ? Math.max(110, Math.min(280, launchSpeed > .4 ? 5 * distance / launchSpeed : 95 + distance / page.width * 135))
          : Math.max(115, Math.min(280, 125 + distance * .36 - launchSpeed * 30))
        // Continue from the finger's release speed and ease to a stop.
        const initialSlope = Math.min(3.2, Math.max(.25, launchSpeed * duration / distance))
        const easing = nativeWeek ? weekEaseOut : `cubic-bezier(.22, ${.22 * initialSlope}, .32, 1)`
        const options = { duration, easing, fill: 'forwards' }
        const slide = (node, shift) => node.animate([
          { transform: translate(from + shift) }, { transform: translate(target + shift) },
        ], options)
        animations = [
          slide(page.surface, 0),
          ...page.previews.map(([side, host]) => slide(host, side * page.width)),
        ]
        if (direction && page.surface !== page.grid && hasDestination) {
          // Start the compositor animation before rendering the new active week behind it.
          await nextFrame()
          commit()
        }
        await Promise.allSettled(animations.map(animation => animation.finished))
      }
      if (direction && !committed) {
        if (animations.length && hasDestination) await nextFrame()
        commit()
        if (animations.length && hasDestination) {
          animations[0].cancel()
          page.surface.style.removeProperty('transform')
          await nextFrame()
        }
      }
    } finally {
      animations.forEach(animation => animation.cancel())
      page.surface.style.removeProperty('transform')
      page.surface.classList.remove('calendar-swipe-visible')
      page.grid.classList.remove('calendar-swipe-live-hidden')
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
      grid, surface: grid, id: finger.identifier, x: finger.clientX, y: finger.clientY, time: event.timeStamp,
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
        gesture.previews = [-1, 1].map(side => [side, previewFor(side)]).filter(([, host]) => host)
        const middle = previewFor(0)
        if (middle && gesture.previews.length) {
          gesture.surface = middle
          gesture.grid.classList.add('calendar-swipe-live-hidden')
        }
        const surfaces = [[0, gesture.surface], ...gesture.previews]
        for (const [direction, host] of surfaces) {
          calendarScrollers(host).forEach((scroller, i) => { scroller.scrollTop = gesture.scroll[i] ?? 0 })
          host.style.transform = translate(direction * gesture.width)
          if (host !== gesture.grid) host.classList.add('calendar-swipe-visible')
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

  return { isPaging: () => settling || Boolean(gesture?.locked), schedulePreviews, refreshPreviews }
}
