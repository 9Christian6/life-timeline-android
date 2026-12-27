export const HISTORY_LIMIT = 10 * 1024 * 1024
const encoder = new TextEncoder()
export const historySize = entries => encoder.encode(JSON.stringify(entries)).byteLength

export function appendHistory(entries, entry, limit = HISTORY_LIMIT) {
  const next = entries.filter(item => item.account !== entry.account || !item.undone)
  next.push({ ...entry, undone: false })
  while (next.length && historySize(next) > limit) next.shift()
  return next
}

export function historyTarget(entries, account, redo = false) {
  const candidates = entries.filter(entry => entry.account === account && entry.undone === redo)
  return redo ? candidates[0] : candidates.at(-1)
}

export function completeHistory(entries, id, redo, etag) {
  const index = entries.findIndex(entry => entry.id === id)
  if (index < 0) throw new Error('History changed in another tab')
  const entry = entries[index]
  if (entry.undone !== redo) throw new Error('History changed in another tab')
  entry.undone = !redo
  entry.etag = etag
  const content = redo ? entry.after : entry.before
  const candidates = redo ? entries.slice(index + 1) : entries.slice(0, index).reverse()
  const adjacent = candidates.find(item => item.account === entry.account && item.href === entry.href && item.undone === redo)
  if (adjacent && (redo ? adjacent.before : adjacent.after) === content) adjacent.etag = etag
  while (entries.length && historySize(entries) > HISTORY_LIMIT) entries.shift()
}

export function reconcileHistory(entries, account, href, content, etag) {
  const matching = entries.filter(entry => entry.account === account && entry.href === href)
  for (const entry of matching) entry.pending = false
  const applied = matching.findLast(entry => !entry.undone)
  const undone = matching.find(entry => entry.undone)
  if (applied?.after === content) applied.etag = etag
  if (undone?.before === content) undone.etag = etag
}

export function openHistory() {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open('rustical-event-history', 1)
    request.onupgradeneeded = () => request.result.createObjectStore('history')
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
    request.onblocked = () => reject(new Error('History database is blocked'))
  })
}

export async function changeHistory(callback) {
  const db = await openHistory()
  return new Promise((resolve, reject) => {
    const transaction = db.transaction('history', 'readwrite')
    const store = transaction.objectStore('history')
    const request = store.get('entries')
    let result
    request.onsuccess = () => {
      try {
        const entries = request.result || []
        result = callback(entries)
        store.put(entries, 'entries')
      } catch (error) { transaction.abort(); reject(error) }
    }
    transaction.oncomplete = () => { db.close(); resolve(result) }
    transaction.onabort = transaction.onerror = () => { db.close(); reject(transaction.error || new Error('Could not save history')) }
  })
}
