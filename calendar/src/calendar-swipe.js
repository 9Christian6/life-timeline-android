import { eventHoldMs } from './event-hold.js'
import { releaseVelocity, settleMotion } from './page-motion.js'

const EDGE_GUARD = 14
const TOUCH_SLOP = 2.1
const AXIS_RATIO = 1.15
const FLICK_SPEED = .32
const VELOCITY_WINDOW = 100
const VERTICAL_SLOP = 9
const UNPREPARED_TRAVEL = 120
const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)')

function translate(x) {
  return `translate3d(${x}px, 0, 0)`
}

function calendarScrollers(element) {
  return [...element.querySelectorAll('.fc-scroller')]
}

export function attachCalendarSwipe(element, {
  navigate, renderPreview, previewKey, depth = 4, canPage = () => true, eventLongPressDelay = eventHoldMs,
}) {
  let gesture
  let settling = false
  let interrupt
  let revision = 0
  let dataRevision = 0
  let scrollTimer
  let preparePending = false
  let heading = 1
  let refilling = false
  const maxPreviews = depth * 2 + 1
  const blocked = () => reducedMotion.matches || gesture || (settling && !refilling) || scrollTimer
  const previews = new Map()
  element.classList.add('calendar-pager')

  function schedulePreviews() {
    if (preparePending || blocked()) return
    preparePending = true
    const prepare = () => {
      preparePending = false
      if (blocked()) return
      const grid = element.querySelector(':scope > .fc-view-harness')
      if (!grid?.clientWidth) return
      // Fill the closest gaps first, favoring continued travel on a tie.
      const sides = [heading, -heading, 0]
      for (let i = 2; i <= depth; i++) sides.push(i * heading, -i * heading)
      const pages = sides.map(side => [side, previewKey(side)]).filter(([, key]) => key !== null)
      // A view change can invalidate the layout during a transition. Never
      // recycle or refetch an animation layer until its owner releases it.
      const free = preview => !preview.host.classList.contains('calendar-swipe-visible')
      for (const [direction, key] of pages) {
        const previous = previews.get(key)
        if (previous && !free(previous)) continue
        if (previous?.revision === revision) continue
        if (previous) removePreview(key)
        if (previews.size >= maxPreviews) {
          const unused = [...previews.keys()].find(candidate =>
            !pages.some(([, wanted]) => wanted === candidate) && free(previews.get(candidate)))
          if (unused === undefined) return
          const spare = previews.get(unused)
          if (spare.revision === revision && spare.canReuse?.()) {
            previews.delete(unused)
            spare.reuse(direction)
            spare.dataRevision = dataRevision
            previews.set(key, spare)
            schedulePreviews()
            return
          }
          removePreview(unused)
        }
        const host = document.createElement('div')
        host.className = 'calendar-swipe-preview'
        host.inert = true
        host.setAttribute('aria-hidden', 'true')
        host.style.top = `${grid.offsetTop}px`
        host.style.height = `${grid.offsetHeight}px`
        element.append(host)
        previews.set(key, { host, revision, dataRevision, ...renderPreview(host, direction) })
        schedulePreviews()
        return
      }
      for (const [, key] of pages) {
        const preview = previews.get(key)
        if (!preview || !free(preview) || preview.dataRevision === dataRevision) continue
        preview.dataRevision = dataRevision
        preview.refresh()
        schedulePreviews()
        return
      }
    }
    if (typeof requestIdleCallback === 'function') requestIdleCallback(prepare, { timeout: 90 })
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
    if (side === 0 && (preview.dataRevision !== dataRevision || !preview.ready())) return null
    // Keep recently used weeks when the user changes directions.
    previews.delete(key)
    previews.set(key, preview)
    return preview.host
  }

  function refreshPreviews() {
    revision++
    schedulePreviews()
  }

  function refreshRange(range) {
    for (const preview of previews.values()) {
      if (preview.matches(range)) preview.dataRevision = -1
    }
    schedulePreviews()
  }

  function refreshEvents() {
    dataRevision++
    schedulePreviews()
  }

  // Avoid building FullCalendar views during vertical momentum scrolling.
  element.addEventListener('scroll', event => {
    if (settling || event.target.closest('.calendar-swipe-preview')) return
    clearTimeout(scrollTimer)
    scrollTimer = setTimeout(() => {
      scrollTimer = undefined
      schedulePreviews()
    }, 100)
  }, { capture: true, passive: true })

  new ResizeObserver(refreshPreviews).observe(element)
  reducedMotion.addEventListener('change', refreshPreviews)

  function move(page) {
    page.surface.style.transform = translate(page.offset)
    for (const [direction, host] of page.previews) {
      host.style.transform = translate(page.offset + direction * page.width)
    }
  }

  function finish(page, direction) {
    const target = direction ? -direction * page.width : 0
    const from = page.offset
    const hasDestination = page.previews.some(([side]) => side === direction)
    const animations = []
    let committed = false
    const commit = () => {
      if (!direction || committed) return
      committed = true
      heading = direction
      navigate(direction)
      calendarScrollers(page.grid).forEach((scroller, i) => { scroller.scrollTop = page.scroll[i] ?? 0 })
      refilling = true
      schedulePreviews()
    }

    // Only the owner may retire its layers. A new touch can finish this page
    // synchronously, before FullCalendar receives the next pointer sequence.
    const complete = () => {
      if (interrupt !== complete) return
      interrupt = undefined
      try {
        commit()
      } finally {
        animations.forEach(animation => animation.cancel())
        page.surface.style.removeProperty('transform')
        page.surface.classList.remove('calendar-swipe-visible')
        page.grid.classList.remove('calendar-swipe-live-hidden')
        for (const [, host] of page.previews) host.classList.remove('calendar-swipe-visible')
        element.classList.remove('calendar-swiping')
        refilling = false
        settling = false
        schedulePreviews()
      }
    }
    interrupt = complete
    if (reducedMotion.matches || !page.moving || from === target || (direction && !hasDestination)) {
      complete()
      return
    }

    // Track on the actual grid, so starting a drag never swaps the content
    // under the finger. Only a committed page turn needs a stand-in.
    const middle = direction && previewFor(0)
    if (middle) {
      calendarScrollers(middle).forEach((scroller, i) => { scroller.scrollTop = page.scroll[i] ?? 0 })
      page.surface = middle
      middle.style.transform = translate(from)
      middle.classList.add('calendar-swipe-visible')
      page.grid.classList.add('calendar-swipe-live-hidden')
      page.grid.style.removeProperty('transform')
    }
    const { duration, easing } = settleMotion(!direction, Math.abs(target - from), Math.sign(target - from) * (page.velocity || 0))
    try {
      for (const [side, node] of [[0, page.surface], ...page.previews]) {
        const shift = side * page.width
        animations.push(node.animate([
          { transform: translate(from + shift) }, { transform: translate(target + shift) },
        ], { duration, easing, fill: 'both' }))
      }
      Promise.allSettled(animations.map(animation => animation.finished)).then(complete)
      if (direction && page.surface !== page.grid) {
        // Prepare the live grid before the next touch can target its events.
        animations[0].ready.then(() => requestAnimationFrame(() => {
          if (interrupt === complete) commit()
        }), complete)
      }

    } catch (error) {
      complete()
      throw error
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
    finish(page, 0)
  }

  function cancelPaging() {
    cancel()
    interrupt?.()
  }

  element.addEventListener('pointerdown', () => interrupt?.(), { capture: true, passive: true })
  element.addEventListener('touchstart', event => {
    interrupt?.()
    if (gesture) cancel()
    const grid = event.target.closest('.fc-view-harness')
    if (settling || !canPage() || event.touches.length !== 1 || !grid
        || event.target.closest('button, input, select, textarea')) return
    const finger = event.changedTouches[0]
    // Leave the screen edges free for system navigation.
    if (finger.clientX < EDGE_GUARD || finger.clientX > innerWidth - EDGE_GUARD) return
    gesture = {
      grid, surface: grid, finger, onEvent: Boolean(event.target.closest('.fc-event')), x: finger.clientX, y: finger.clientY, time: event.timeStamp,
      samples: [{ x: finger.clientX, time: event.timeStamp }], offset: 0, previews: [],
    }
  }, { capture: true, passive: true })

  // WebView delivers pointer moves before the touch scroll threshold is crossed.
  function track(event) {
    if (!gesture || event.timeStamp < gesture.lastMove) return
    if (gesture.lastX === event.clientX && gesture.lastY === event.clientY) return
    gesture.lastMove = event.timeStamp
    gesture.lastX = event.clientX
    gesture.lastY = event.clientY
    const dx = event.clientX - gesture.x
    const dy = event.clientY - gesture.y
    if (!gesture.locked) {
      if (!canPage()) {
        cancel()
        return
      }
      if (Math.abs(dy) >= VERTICAL_SLOP && Math.abs(dy) > Math.abs(dx) * AXIS_RATIO) {
        cancel()
        return
      }
      if (Math.abs(dx) < TOUCH_SLOP || Math.abs(dx) < Math.abs(dy) * AXIS_RATIO) return
      // An existing long press belongs to FullCalendar's selection or event editing.
      if (event.timeStamp - gesture.time >= (gesture.onEvent ? eventLongPressDelay : 500)) {
        cancel()
        return
      }
      gesture.locked = true
      // Hand the gesture off from FullCalendar's pending tap or long press.
      const { finger } = gesture
      finger.target.dispatchEvent(new TouchEvent('touchcancel', { changedTouches: [finger] }))
      gesture.width = gesture.grid.clientWidth
      gesture.scroll = calendarScrollers(gesture.grid).map(scroller => scroller.scrollTop)
      if (!reducedMotion.matches) {
        gesture.previews = [-1, 1].map(side => [side, previewFor(side)]).filter(([, host]) => host)
        for (const [, host] of gesture.previews) {
          calendarScrollers(host).forEach((scroller, i) => {
            const top = gesture.scroll[i] ?? 0
            if (scroller.scrollTop !== top) scroller.scrollTop = top
          })
        }
        for (const [, host] of gesture.previews) host.classList.add('calendar-swipe-visible')
        element.classList.add('calendar-swiping')
        gesture.moving = true
      }
    }
    if (event.timeStamp - gesture.samples.at(-1).time >= 8) {
      gesture.samples.push({ x: event.clientX, time: event.timeStamp })
      while (gesture.samples.length > 1 && event.timeStamp - gesture.samples[0].time > VELOCITY_WINDOW) gesture.samples.shift()
    }
    // Start tracking the finger even before the neighboring page is ready.
    const available = gesture.previews.some(([side]) => side === -Math.sign(dx))
    gesture.offset = available
      ? Math.max(-gesture.width, Math.min(dx, gesture.width))
      : dx / (1 + Math.abs(dx) / UNPREPARED_TRAVEL)
    if (gesture.moving) move(gesture)
  }

  // WebView can deliver raw samples before its frame-aligned pointermove.
  // Never replay an older coalesced position over a newer raw sample.
  function pointerMotion(event) {
    if (event.pointerType === 'touch' && event.isPrimary) track(event)
  }
  const motionOptions = { capture: true, passive: true }
  if ('onpointerrawupdate' in element) element.addEventListener('pointerrawupdate', pointerMotion, motionOptions)
  element.addEventListener('pointermove', pointerMotion, motionOptions)

  element.addEventListener('touchmove', event => {
    if (!gesture) return
    if (event.touches.length !== 1 || event.touches[0].identifier !== gesture.finger.identifier) {
      cancel()
      return
    }
    const finger = event.touches[0]
    track({ clientX: finger.clientX, clientY: finger.clientY, timeStamp: event.timeStamp })
    if (!gesture?.locked) return
    if (event.cancelable) event.preventDefault()
    event.stopPropagation()
  }, { capture: true, passive: false })

  element.addEventListener('pointercancel', event => {
    if (event.pointerType === 'touch' && event.isPrimary && gesture) cancel()
  }, { capture: true, passive: true })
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
    page.velocity = speed
    const flick = Math.abs(dx) >= 16 && Math.sign(dx) * speed >= FLICK_SPEED
    const farEnough = Math.abs(dx) >= Math.min(76, page.width * .22)
    const direction = !event.touches.length && finger.identifier === page.finger.identifier && (flick || farEnough)
      ? (dx < 0 ? 1 : -1) : 0
    settling = true
    if (event.cancelable) event.preventDefault()
    // WebView can coalesce the last few touch moves into the lift event.
    if (page.moving && direction && page.previews.some(([side]) => side === direction)) {
      page.offset = -direction * Math.min(page.width, Math.abs(dx))
      move(page)
    }
    // Finish FullCalendar's touch handlers before swapping out the view.
    queueMicrotask(() => finish(page, direction))
  }, { capture: true })

  return { isPaging: () => settling || Boolean(gesture?.locked), cancelPaging, schedulePreviews, refreshPreviews, refreshEvents, refreshRange }
}
