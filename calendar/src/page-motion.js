// CSS pixels per millisecond. Ignore the old part of a drag after a pause.
export function releaseVelocity(samples, x, time) {
  const recent = samples.filter(sample => sample.time >= time - 100 && sample.time < time)
  if (!recent.length || time - recent.at(-1).time > 80) return 0
  // Prefer recent motion, but average over several frames to absorb touch jitter.
  const first = recent.find(sample => time - sample.time <= 65) ?? recent[0]
  const dt = time - first.time
  return dt < 8 ? 0 : (x - first.x) / dt
}

export function settleMotion(delta, width, velocity) {
  const distance = Math.abs(delta)
  const speed = Math.max(0, Math.sign(delta) * velocity)
  const fraction = Math.min(1, distance / width)
  const glide = 115 + 240 * Math.sqrt(fraction)
  const duration = Math.max(95, Math.min(glide / (1 + .26 * speed), speed ? 3 * distance / speed : glide))
  // Match the initial derivative to release speed. A horizontal final tangent
  // stops both pages at the same instant without overshoot.
  const slope = Math.min(3, speed * duration / Math.max(distance, 1))
  return { duration, easing: `cubic-bezier(.30, ${.30 * slope}, .36, 1)` }
}
