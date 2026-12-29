// CSS pixels per millisecond. Ignore the old part of a drag after a pause.
export function releaseVelocity(samples, x, time) {
  const recent = samples.filter(sample => sample.time >= time - 100 && sample.time < time)
  if (!recent.length || time - recent.at(-1).time > 80) return 0
  // Prefer recent motion, but average over several frames to absorb touch jitter.
  const first = recent.find(sample => time - sample.time >= 16 && time - sample.time <= 65) ?? recent[0]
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

export function settleMotion(returning, remaining, velocity) {
  const easing = CSS.supports('animation-timing-function', curve)
    ? curve : 'cubic-bezier(.22, 1, .36, 1)'
  // Start at the finger's final position, with no synthetic advance.
  // Short drags back to origin and quick flicks should finish sooner.
  const base = Math.min(returning ? 155 : 230, 90 + remaining * .48)
  const duration = Math.round(Math.max(85, base / (1 + Math.max(0, velocity) * .32)))
  return { duration, easing }
}
