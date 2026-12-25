// Return editable simple rules; leave other iCalendar rules intact.
export function simpleRecurrence(rule) {
  const fields = rule.toUpperCase().split(';').map(part => part.split('='))
  if (fields.some(part => part.length !== 2) || new Set(fields.map(part => part[0])).size !== fields.length) return null
  const values = Object.fromEntries(fields)
  if (Object.keys(values).some(key => !['FREQ', 'INTERVAL', 'COUNT', 'UNTIL'].includes(key))) return null
  if (!['DAILY', 'WEEKLY', 'MONTHLY', 'YEARLY'].includes(values.FREQ)) return null
  if (values.INTERVAL && (!/^\d+$/.test(values.INTERVAL) || Number(values.INTERVAL) < 1 || Number(values.INTERVAL) > 999)) return null
  if (values.COUNT && (!/^\d+$/.test(values.COUNT) || Number(values.COUNT) < 1 || Number(values.COUNT) > 99999)) return null
  if (values.COUNT && values.UNTIL) return null
  if (values.UNTIL && !/^\d{8}(?:T\d{6}Z?)?$/.test(values.UNTIL)) return null
  return { frequency: values.FREQ, interval: values.INTERVAL || '1', count: values.COUNT || '', until: values.UNTIL || '' }
}
