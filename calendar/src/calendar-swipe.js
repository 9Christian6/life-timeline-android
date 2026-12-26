import { releaseVelocity, settleMotion } from './page-motion.js'

const TOUCH_SLOP = 14
const AXIS_RATIO = 1.25
const FLICK_SPEED = .40
const VELOCITY_WINDOW = 100
const MAX_PREVIEWS = 5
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
    page.surface.style.transform = translate(page.offset)
    for (const [direction, host] of page.previews) {
      host.style.transform = translate(page.offset + direction * page.width)
    }
  }

  async function finish(page, direction) {
    const target = direction ? -direction * page.width : 0
    const from = page.offset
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
        const { duration, easing, lead } = settleMotion(!direction, Math.abs(from) / page.width)
        // Paint the initial progress at release instead of repeating the last touch frame
        // while the compositor starts. A quintic tail is itself a scaled quintic.
        const first = from + (target - from) * lead
        const options = { duration, easing, fill: 'both' }
        const slide = (node, shift) => node.animate([
          { transform: translate(first + shift) }, { transform: translate(target + shift) },
        ], options)
        animations = [
          slide(page.surface, 0),
          ...page.previews.map(([side, host]) => slide(host, side * page.width)),
        ]
        if (direction && page.surface !== page.grid && hasDestination) {
          // Give the compositor a frame before FullCalendar lays out the new grid.
          await animations[0].ready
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
      samples: [{ x: finger.clientX, time: event.timeStamp }], offset: 0, previews: [],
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
    // Do not uncover an empty page while the idle preview cache is warming.
    const available = gesture.previews.some(([side]) => side === -Math.sign(dx))
    const travel = Math.sign(dx) * Math.max(0, Math.abs(dx) - TOUCH_SLOP)
    gesture.offset = available ? Math.max(-gesture.width, Math.min(travel, gesture.width)) : 0
    // Touch moves are already frame-coalesced in WebView. Write only transforms here.
    if (gesture.moving) move(gesture)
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
    const velocity = releaseVelocity(page.samples, finger.clientX, event.timeStamp)
    const elapsed = event.timeStamp - page.time
    const speed = elapsed > 0 && elapsed <= 130 ? dx / elapsed : velocity
    const flick = Math.abs(dx) >= 24 && Math.sign(dx) * speed >= FLICK_SPEED
    const farEnough = Math.abs(dx) >= Math.min(100, page.width * .32)
    const direction = !event.touches.length && finger.identifier === page.id && (flick || farEnough)
      ? (dx < 0 ? 1 : -1) : 0
    settling = true
    if (event.cancelable) event.preventDefault()
    // WebView can coalesce the last few touch moves into the lift event.
    if (page.moving && direction && page.previews.some(([side]) => side === direction)) {
      page.offset = -direction * Math.min(page.width, Math.max(0, Math.abs(dx) - TOUCH_SLOP))
      move(page)
    }
    // Finish FullCalendar's touch handlers before swapping out the view.
    queueMicrotask(() => { void finish(page, direction) })
  }, { capture: true })

  return { isPaging: () => settling || Boolean(gesture?.locked), schedulePreviews, refreshPreviews }
}
