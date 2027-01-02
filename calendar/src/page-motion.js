// CSS pixels per millisecond. Ignore the old part of a drag after a pause.
export function releaseVelocity(samples, x, time) {
  const recent = samples.filter(sample => sample.time >= time - 100 && sample.time < time)
  if (!recent.length || time - recent.at(-1).time > 80) return 0
  // Prefer recent motion, but average over several frames to absorb touch jitter.
  const first = recent.find(sample => time - sample.time >= 16 && time - sample.time <= 65) ?? recent[0]
  // Chromium may report the last move again on lift. If that move
  // was recent, include the preceding frame instead of measuring zero.
  if (first.x === x && time - first.time <= 48) {
    const prior = recent[recent.indexOf(first) - 1]
    if (prior && first.time - prior.time >= 8) return (x - prior.x) / (time - prior.time)
  }
  const dt = time - first.time
  return dt < 8 ? 0 : (x - first.x) / dt
}

// Sample a decelerating curve once for the compositor.
export function progress(t) {
  return 1 - (1 - t) ** 5
}

// The last 30% of the original timeline moves less than one CSS pixel
// on a phone. Normalize the visible portion so it still ends exactly at 1.
const visible = .7
const curve = `linear(${Array.from({ length: 41 }, (_, i) => (progress(visible * i / 40) / progress(visible)).toFixed(6)).join(',')})`

// Week drags follow the finger immediately. Only release uses a distance
// threshold. Short intentional flicks can turn a page in either direction.
export function turnsWeek(dx, width, velocity, elapsed) {
  const distance = Math.abs(dx)
  if (distance >= width * .6) return true
  const forward = Math.sign(dx) * velocity
  // A coalesced lift can shift the last sample by a frame. For steady swipes
  // near the flick threshold use the whole gesture, never a hold or reversal.
  const steady = elapsed > 0 && elapsed <= 650 && forward >= .22 && forward <= .55
  return distance >= 25 && (steady ? distance / elapsed : forward) >= .4
}

export function settleMotion(returning, remaining, velocity, weekWidth) {
  const easing = globalThis.CSS?.supports('animation-timing-function', curve)
    ? curve : 'cubic-bezier(.22, 1, .36, 1)'
  // Pixel recordings show the same deceleration for turns and snap-backs:
  // about 60% of remaining travel in 100 ms and 97% in 300 ms.
  // Shorten the tail when only a few pixels remain.
  if (weekWidth) {
    const fraction = Math.min(1, remaining / weekWidth)
    return { duration: Math.round(420 * Math.min(1, Math.sqrt(4 * fraction))), easing }
  }
  // Start at the finger's final position, with no synthetic advance.
  // Short drags back to origin and quick flicks should finish sooner.
  const base = Math.min(returning ? 155 : 230, 90 + remaining * .48)
  const duration = Math.round(Math.max(85, base / (1 + Math.max(0, velocity) * .32)))
  return { duration, easing }
}
