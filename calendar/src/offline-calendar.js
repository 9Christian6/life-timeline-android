function openCache() {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open('rustical-offline-calendar', 1)
    request.onupgradeneeded = () => request.result.createObjectStore('snapshots')
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
    request.onblocked = () => reject(new Error('Offline calendar storage is blocked'))
  })
}

async function useCache(mode, operation) {
  const db = await openCache()
  try {
    return await new Promise((resolve, reject) => {
      const transaction = db.transaction('snapshots', mode)
      const request = operation(transaction.objectStore('snapshots'))
      transaction.oncomplete = () => resolve(request.result)
      transaction.onabort = () => reject(transaction.error)
    })
  } finally { db.close() }
}

export const readOfflineCalendar = account => useCache('readonly', store => store.get(account))
export const saveOfflineCalendar = (account, snapshot) => useCache('readwrite', store => store.put(snapshot, account))
export const clearOfflineCalendar = account => useCache('readwrite', store => store.delete(account))
