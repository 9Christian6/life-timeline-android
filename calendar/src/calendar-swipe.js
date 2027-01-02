import { eventHoldMs } from './event-hold.js'
import { releaseVelocity, settleMotion, turnsWeek } from './page-motion.js'

const EDGE_GUARD = 14
const TAP_TOLERANCE = 2.1
const AXIS_RATIO = 1.15
const FLICK_SPEED = .32
const VELOCITY_WINDOW = 100
const VERTICAL_SLOP = 9
const WHEEL_END_MS = 90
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
  const maxPreviews = depth * 2 + 1
  const blocked = () => reducedMotion.matches || gesture || settling || scrollTimer
  const previews = new Map()
  element.classList.add('calendar-pager')

  // Keep the two neighboring weeks composited just outside the clip.
  // Align their vertical offsets at idle, before the next finger lands.
  function stageNeighbors(grid, pages) {
    if (!grid.querySelector('.fc-timeGridWeek-view')) return
    const scroll = calendarScrollers(grid).map(node => node.scrollTop)
    for (const [key, { host, revision: version }] of previews) {
      const side = pages.find(([, wanted]) => wanted === key)?.[0]
      if (version !== revision || Math.abs(side) !== 1) {
        host.classList.remove('calendar-swipe-staged')
        continue
      }
      calendarScrollers(host).forEach((node, i) => {
        if (node.scrollTop !== scroll[i]) node.scrollTop = scroll[i] ?? 0
      })
      host.style.transform = `translate3d(${side * 100}%, 0, 0)`
      host.classList.add('calendar-swipe-staged')
    }
  }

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
      stageNeighbors(grid, pages)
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
    for (const { host } of previews.values()) host.classList.remove('calendar-swipe-staged')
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
    let handoffTimer
    let committed = false
    const commit = () => {
      if (!direction || committed) return
      committed = true
      heading = direction
      const ready = navigate(direction)
      calendarScrollers(page.grid).forEach((scroller, i) => { scroller.scrollTop = page.scroll[i] ?? 0 })
      return ready
    }

    // Only the owner may retire its layers. A new touch can finish this page
    // synchronously, before FullCalendar receives the next pointer sequence.
    const complete = () => {
      if (interrupt !== complete) return
      interrupt = undefined
      clearTimeout(handoffTimer)
      try {
        commit()
      } finally {
        animations.forEach(animation => animation.cancel())
        page.surface.style.removeProperty('transform')
        page.surface.classList.remove('calendar-swipe-visible')
        page.grid.classList.remove('calendar-swipe-live-hidden')
        for (const [, host] of page.previews) host.classList.remove('calendar-swipe-visible', 'calendar-swipe-staged')
        if (direction) {
          for (const { host } of previews.values()) host.classList.remove('calendar-swipe-staged')
        }
        element.classList.remove('calendar-swiping')
        settling = false
        schedulePreviews()
      }
    }
    interrupt = complete
    if (reducedMotion.matches || !page.moving || from === target || (direction && !hasDestination)) {
      complete()
      return
    }

    // Keep the live week on its existing compositor layer through release.
    // Swapping in the center preview here stalled the first settling frames.
    // Other views keep their existing early handoff.
    const middle = direction && !page.week && previewFor(0)
    if (middle) {
      calendarScrollers(middle).forEach((scroller, i) => { scroller.scrollTop = page.scroll[i] ?? 0 })
      page.surface = middle
      middle.style.transform = translate(from)
      middle.classList.add('calendar-swipe-visible')
      page.grid.classList.add('calendar-swipe-live-hidden')
      page.grid.style.removeProperty('transform')
    }
    const speed = Math.sign(target - from) * (page.velocity || 0)
    const { duration, easing } = settleMotion(!direction, Math.abs(target - from), speed, page.week && page.width)
    try {
      for (const [side, node] of [[0, page.surface], ...page.previews]) {
        const shift = side * page.width
        animations.push(node.animate([
          { transform: translate(from + shift) }, { transform: translate(target + shift) },
        ], { duration, easing, fill: 'both' }))
      }
      Promise.allSettled(animations.map(animation => animation.finished)).then(() => {
        if (interrupt !== complete) return
        if (!page.week || !direction) return complete()
        // The arriving layer stays painted while the live grid loads events.
        // Restore its hit area immediately so a second swipe can interrupt.
        animations[0].cancel()
        page.grid.style.removeProperty('transform')
        handoffTimer = setTimeout(complete, 800)
        Promise.resolve(commit()).then(() => requestAnimationFrame(complete), complete)
      })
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

  // A hint moves only the already composited live grid. Keep taps, long
  // presses and native scrolling eligible until horizontal intent is clear.
  function hint(page, dx) {
    if (reducedMotion.matches || page.hint === dx) return
    page.hint = dx
    if (dx) page.grid.style.transform = translate(dx)
    else page.grid.style.removeProperty('transform')
  }

  function cancel() {
    const page = gesture
    gesture = undefined
    if (!page?.locked) {
      if (page?.hint) hint(page, 0)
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

  // Trackpad horizontal scrolling and Shift+mouse wheel. Treat a momentum
  // burst as one drag, leaving vertical wheels and browser zoom alone.
  let wheelTimer
  element.addEventListener('wheel', event => {
    if (event.ctrlKey || event.buttons || !event.cancelable || !canPage()
        || settling || (gesture && !gesture.wheel)) return
    const grid = event.target.closest('.fc-view-harness')
    const delta = event.deltaX || (event.shiftKey && event.deltaY)
    if (!grid || !delta || (!event.shiftKey && Math.abs(delta) < Math.abs(event.deltaY) * AXIS_RATIO)) return
    event.preventDefault()
    if (!gesture) {
      gesture = { wheel: true, locked: true, grid, surface: grid, previews: [], offset: 0, distance: 0 }
      prepareDrag(gesture)
    }
    const page = gesture
    const unit = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? page.width : 1
    page.distance -= delta * unit
    dragTo(page, page.distance)
    clearTimeout(wheelTimer)
    wheelTimer = setTimeout(() => {
      if (gesture !== page) return
      gesture = undefined
      settling = true
      finish(page, Math.abs(page.distance) >= Math.min(76, page.width * .22) ? -Math.sign(page.distance) : 0)
    }, WHEEL_END_MS)
  }, { passive: false })

  element.addEventListener('pointerdown', () => {
    if (gesture?.wheel) cancel()
    interrupt?.()
  }, { capture: true, passive: true })
  element.addEventListener('touchstart', event => {
    interrupt?.()
    if (gesture) cancel()
    // During a turn the inert incoming page passes touches to the pager.
    const grid = event.target.closest('.fc-view-harness')
      ?? (event.target === element && element.querySelector(':scope > .fc-view-harness'))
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
    if (!gesture || gesture.wheel || event.timeStamp < gesture.lastMove) return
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
      if (event.timeStamp - gesture.time >= (gesture.onEvent ? eventLongPressDelay : 500)) {
        cancel()
        return
      }
      if (!dx || Math.abs(dx) < Math.abs(dy) * AXIS_RATIO) {
        if (gesture.hint) hint(gesture, 0)
        return
      }
      if (Math.abs(dx) < TAP_TOLERANCE) {
        hint(gesture, dx)
        return
      }
      gesture.locked = true
      // Read layout before cancelling FullCalendar's pending interaction.
      prepareDrag(gesture)
      const { finger } = gesture
      // A touch on the inert arriving week targets the pager itself. No
      // FullCalendar handler started there. Cancelling it would instead
      // invoke our own touchcancel listener and discard the new swipe.
      if (finger.target !== element) {
        finger.target.dispatchEvent(new TouchEvent('touchcancel', { changedTouches: [finger] }))
      }
    }
    if (event.timeStamp - gesture.samples.at(-1).time >= 8) {
      gesture.samples.push({ x: event.clientX, time: event.timeStamp })
      while (gesture.samples.length > 1 && event.timeStamp - gesture.samples[0].time > VELOCITY_WINDOW) gesture.samples.shift()
    }
    dragTo(gesture, dx)
  }

  function prepareDrag(page) {
    page.width = page.grid.clientWidth
    page.week = Boolean(page.grid.querySelector?.('.fc-timeGridWeek-view'))
    page.scroll = calendarScrollers(page.grid).map(scroller => scroller.scrollTop)
    page.moving = !reducedMotion.matches
  }

  function dragTo(page, dx) {
    if (!page.moving) return
    const direction = -Math.sign(dx)
    // Align only the exposed neighbor, once per direction. Never render a
    // calendar, measure layout or recompute dates on subsequent samples.
    if (direction && page.side !== direction) {
      page.side = direction
      if (!page.previews.some(([side]) => side === direction)) {
        const host = previewFor(direction)
        if (host) {
          const scrollers = calendarScrollers(host)
          const positions = scrollers.map(scroller => scroller.scrollTop)
          scrollers.forEach((scroller, i) => {
            const top = page.scroll[i] ?? 0
            if (positions[i] !== top) scroller.scrollTop = top
          })
          page.previews.push([direction, host])
          host.classList.add('calendar-swipe-visible')
        }
      }
      element.classList.add('calendar-swiping')
    }
    page.offset = Math.max(-page.width, Math.min(dx, page.width))
    move(page)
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
    if (!gesture || gesture.wheel) return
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
    if (gesture?.wheel) return
    // A very fast follow-up can be coalesced entirely into touchend while
    // FullCalendar updates the date. Give that last sample the same axis,
    // editing and hold checks as a normal move.
    const last = event.changedTouches[0]
    if (gesture && !gesture.locked && !event.touches.length &&
        last?.identifier === gesture.finger.identifier && Math.abs(last.clientX - gesture.x) >= 25) {
      track({ clientX: last.clientX, clientY: last.clientY, timeStamp: event.timeStamp })
    }
    const page = gesture
    gesture = undefined
    if (!page?.locked) {
      if (page?.hint) hint(page, 0)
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
    const advance = page.week ? turnsWeek(dx, page.width, speed, elapsed) : flick || farEnough
    const direction = !event.touches.length && finger.identifier === page.finger.identifier && advance
      ? (dx < 0 ? 1 : -1) : 0
    settling = true
    if (event.cancelable) event.preventDefault()
    // WebView can coalesce the last few touch moves into the lift event.
    if (page.moving && direction) dragTo(page, dx)
    // Finish FullCalendar's touch handlers before swapping out the view.
    queueMicrotask(() => finish(page, direction))
  }, { capture: true })

  return { isPaging: () => settling || Boolean(gesture?.locked), cancelPaging, schedulePreviews, refreshPreviews, refreshEvents, refreshRange }
}
