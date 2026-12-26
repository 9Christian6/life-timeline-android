function openCache() {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open('rustical-offline-calendar', 2)
    request.onupgradeneeded = event => {
      const db = request.result
      if (event.oldVersion === 0) db.createObjectStore('snapshots')
      db.createObjectStore('pendingEvents', { keyPath: ['account', 'href'] }).createIndex('account', 'account')
    }
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
    request.onblocked = () => reject(new Error('Offline calendar storage is blocked'))
  })
}

async function useCache(store, mode, operation) {
  const db = await openCache()
  try {
    return await new Promise((resolve, reject) => {
      const transaction = db.transaction(store, mode)
      const request = operation(transaction.objectStore(store))
      transaction.oncomplete = () => resolve(request.result)
      transaction.onabort = () => reject(transaction.error)
    })
  } finally { db.close() }
}

export const readOfflineCalendar = account => useCache('snapshots', 'readonly', store => store.get(account))
export const saveOfflineCalendar = (account, snapshot) => useCache('snapshots', 'readwrite', store => store.put(snapshot, account))
export const clearOfflineCalendar = account => useCache('snapshots', 'readwrite', store => store.delete(account))

export const readPendingEvents = account => useCache('pendingEvents', 'readonly', store => store.index('account').getAll(account))
export const savePendingEvent = event => useCache('pendingEvents', 'readwrite', store => store.put(event))
export const removePendingEvent = (account, href) => useCache('pendingEvents', 'readwrite', store => store.delete([account, href]))
