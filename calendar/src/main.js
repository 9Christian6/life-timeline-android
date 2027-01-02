import { Calendar, createPlugin } from '@fullcalendar/core'
import enGbLocale from '@fullcalendar/core/locales/en-gb'
import dayGridPlugin from '@fullcalendar/daygrid'
import timeGridPlugin from '@fullcalendar/timegrid'
import baseInteractionPlugin from '@fullcalendar/interaction'
import { eventHoldMs, guardResizeSelection, withEventHold } from './event-hold.js'
import ICAL from 'ical.js'
import { mergeEvent } from './merge-event.js'
import { parseCalendar } from './ical-calendar.js'
import './style.css'
import { adjustedEndForStart, adjustedAllDayEnd, addCalendarDays } from './event-duration.js'
import { simpleRecurrence } from './recurrence.js'
import { copyEventCalendar } from './copy-event.js'
import { swipeEvents } from './swipe-events.js'
import { attachCalendarSwipe } from './calendar-swipe.js'
import { enableWeekZoom } from './week-zoom.js'
import { clearOfflineCalendar, readOfflineCalendar, saveOfflineCalendar, readPendingEvents, savePendingEvent, removePendingEvent } from './offline-calendar.js'
import { applyScopedRecurrence } from './scoped-recurrence.js'
import { syncedEventColor, oneCalendarColorChanges } from './onecalendar-colors.js'
import { appendHistory, changeHistory, completeHistory, historyTarget, reconcileHistory } from './history.js'
import {
  applyAccent, applyAppearance, calendarPreferencesKey, isAppearanceStorageKey,
  normalizeAccent, readAccentSettings, readAppearance, readCalendarPreferences, themeAccent, themeDefaults
} from '../../app/src/main/assets/web/appearance.js'

const $ = selector => document.querySelector(selector)
const status = $('#status')
const login = $('#login')
const loginError = $('#login-error')
const editor = $('#editor')
const form = $('#event-form')
const eventLocation = form.elements.location
const directions = $('#event-directions')
function updateDirectionsButton() {
  directions.disabled = !eventLocation.value.trim()
}
eventLocation.addEventListener('input', updateDirectionsButton)
directions.addEventListener('click', () => {
  const destination = eventLocation.value.trim()
  if (destination) AndroidTimeline.openEventDirections(destination)
})
const settings = $('#settings')
const preferencesForm = $('#preferences-form')
const settingsMessage = $('#settings-message')
const navigationApp = $('#event-navigation-app')

function renderNavigationApps() {
  const { selected, apps } = JSON.parse(AndroidTimeline.navigationSettings())
  navigationApp.replaceChildren(...apps.map(({ id, label }) => new Option(label, id)))
  if (!apps.some(({ id }) => id === selected)) {
    const unavailable = new Option('Previously selected app (unavailable)', selected)
    unavailable.disabled = true
    navigationApp.append(unavailable)
  }
  navigationApp.value = selected
}

navigationApp.addEventListener('change', () => {
  if (AndroidTimeline.setNavigationApp(navigationApp.value)) {
    settingsMessage.textContent = ''
  } else {
    renderNavigationApps()
    settingsMessage.textContent = 'That navigation app is no longer available.'
  }
})
const legacyCredentialsKey = 'calendarCredentials'
function calendarAccount() {
  const saved = JSON.parse(AndroidTimeline.savedCalendarAccount())
  try {
    return saved || JSON.parse(sessionStorage.getItem(legacyCredentialsKey) || 'null')
  } catch {
    return saved
  }
}
const serverKey = 'rustical-server'
const loginForm = $('#login-form')
$('#cancel-login').onclick = () => login.close()
const defaultPreferences = { firstDay: 1, hourCycle: '24', weekends: true, eventColors: true }
let preferences = { ...defaultPreferences, ...readCalendarPreferences(), ...readAccentSettings() }
if (![0, 1, 6].includes(preferences.firstDay)) preferences.firstDay = defaultPreferences.firstDay
if (!['12', '24'].includes(preferences.hourCycle)) preferences.hourCycle = defaultPreferences.hourCycle
if (typeof preferences.weekends !== 'boolean') preferences.weekends = defaultPreferences.weekends
if (typeof preferences.eventColors !== 'boolean') preferences.eventColors = defaultPreferences.eventColors
function applyCalendarAccent() {
  applyAccent(themeAccent(preferences))
}

applyCalendarAccent()
applyAppearance(readAppearance())
document.addEventListener('calendar-appearance-preview', event => applyAppearance(event.detail))
window.addEventListener('storage', event => {
  if (event.key === calendarPreferencesKey || event.key === null) {
    Object.assign(preferences, readAccentSettings())
    applyCalendarAccent()
  }
  if (isAppearanceStorageKey(event.key)) applyAppearance(readAppearance())
})
let auth = calendarAccount()
loginForm.elements.server.value = auth?.server || localStorage.getItem(serverKey) || ''
loginForm.elements.username.value = auth?.username || ''
const signIn = $('#calendar-sign-in')
const retryConnection = $('#retry-calendar')

function updateAccountActions() {
  signIn.hidden = Boolean(auth)
  for (const control of document.querySelectorAll('[data-requires-account]')) control.hidden = !auth
}

updateAccountActions()
let collections = []
let serverCollections = []
let selectedEvent = null
const draftThemeColors = new Map()
const offlineStatus = $('#offline-status')
const offlineRefreshInterval = 5 * 60_000
const writeMethods = new Set(['PUT', 'DELETE', 'PROPPATCH', 'MKCALENDAR', 'POST'])
const lastSyncFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' })
let connection = 'checking'
let offlineSnapshot
let loadedOfflineAccount
let displayedOfflineSnapshot
let offlineSyncTimer
let offlineSyncRevision = 0
let offlineSyncRunning = false
let pendingEvents = []
let uploadingEvent
let pendingSyncError = ''
let lastConnectionCheck = 0
let reconnectRequested = false
const pendingStatus = $('#pending-events-status')

function updatePendingStatus() {
  const countConflicts = eventConflicts().length
  $('#review-conflicts').hidden = !countConflicts
  $('#review-conflicts').textContent = 'Resolve conflicts (' + countConflicts + ')'
  pendingStatus.hidden = !pendingEvents.length
  const count = pendingEvents.length
  const calendarConflict = pendingEvents.some(draft => draft.kind === 'calendar' && draft.conflict)
  pendingStatus.textContent = calendarConflict ? 'An offline calendar change conflicts with the server. Review it in Calendar settings.'
    : pendingEvents.some(draft => draft.conflict) ? 'An offline event conflicts with the server.'
    : pendingSyncError || (count === 1 ? '1 change waiting to sync.' : `${count} changes waiting to sync.`)
}


function showOfflineStatus(message = '') {
  offlineStatus.textContent = message
  offlineStatus.hidden = !message
}

function setConnection(next) {
  connection = next
  $('#new-event').disabled = Boolean(auth) && !collections.length
  updateHistoryButtons()
}

function useOfflineCalendar() {
  if (connection === 'offline' && displayedOfflineSnapshot === offlineSnapshot) return
  displayedOfflineSnapshot = offlineSnapshot
  offlineSyncRevision++
  setConnection('offline')
  retryConnection.hidden = false
  renderCollections(offlineSnapshot?.calendars ?? [])
  showOfflineStatus(offlineSnapshot
    ? `Offline · Saved ${lastSyncFormat.format(offlineSnapshot.savedAt)}. Event changes sync when connected.`
    : 'Offline · Open Calendar while connected to save events on this phone.')
  refreshCalendars()
}

let historyBusy = false
let historyAvailable = true
function historyAccount() {
  return `${auth.server}/caldav/principal/${encodeURIComponent(auth.username)}/`
}

async function updateHistoryButtons() {
  if (!auth || historyBusy || !historyAvailable) {
    $('#undo-event').disabled = true; $('#redo-event').disabled = true
    return
  }
  try {
    const account = await historyAccount()
    const result = await changeHistory(entries => ({
      undo: Boolean(historyTarget(entries, account)),
      redo: Boolean(historyTarget(entries, account, true))
    }))
    $('#undo-event').disabled = !result.undo
    $('#redo-event').disabled = !result.redo
  } catch (error) {
    historyAvailable = false
    $('#undo-event').disabled = true; $('#redo-event').disabled = true
    status.textContent = `Event history unavailable: ${error.message}`
  }
}

async function recordEventChange(href, before, after, etag, pending = false) {
  try {
    const entry = { id: newId(), account: historyAccount(), href, before, after, etag, pending }
    const saved = await changeHistory(entries => {
      const next = appendHistory(entries, entry)
      entries.splice(0, entries.length, ...next)
      return next.some(item => item.id === entry.id)
    })
    await updateHistoryButtons()
    if (!saved) return 'This event change exceeds the history size limit and cannot be undone.'
    if (after !== null && !etag && !pending) return 'The server did not provide an event version; this change cannot be undone safely.'
    return ''
  } catch (error) {
    historyAvailable = false
    await updateHistoryButtons()
    return `Event change saved, but history could not be recorded: ${error.message}`
  }
}

async function applyEventHistory(redo) {
  if (historyBusy || !auth) return
  historyBusy = true
  await updateHistoryButtons()
  try {
    const account = await historyAccount()
    const entry = await changeHistory(entries => historyTarget(entries, account, redo))
    if (!entry) return
    const target = redo ? entry.after : entry.before
    const current = redo ? entry.before : entry.after
    const existing = pendingEvents.find(item => item.href === entry.href)
    const collection = existing?.collection ?? collections.find(item => {
      const prefix = new URL(item.href, auth.server).pathname.replace(/\/?$/, '/')
      const path = new URL(entry.href, auth.server).pathname
      return path.startsWith(prefix) && !path.slice(prefix.length).includes('/')
    })?.href
    if (!collection) throw new Error('The calendar is unavailable')
    const source = { href: entry.href, etag: entry.etag, data: current, pending: Boolean(existing) }
    const { etag } = await saveEventChange(source, collection, target, false)
    await changeHistory(entries => completeHistory(entries, entry.id, redo, etag))
    refreshCalendars()
    status.textContent = `${redo ? 'Redid' : 'Undid'} event change.`
  } catch (error) {
    status.textContent = `Could not ${redo ? 'redo' : 'undo'} event change: ${error.message}`
  } finally {
    historyBusy = false
    await updateHistoryButtons()
  }
}
$('#undo-event').addEventListener('click', () => applyEventHistory(false))
$('#redo-event').addEventListener('click', () => applyEventHistory(true))

function authorization() {
  return `Basic ${btoa(unescape(encodeURIComponent(`${auth.username}:${auth.token}`)))}`
}

const pendingRequests = new Map()
window.completeCalendarRequest = (id, result) => {
  const resolve = pendingRequests.get(id)
  if (resolve) resolve(result)
}

function serverAddress(value) {
  let url
  try { url = new URL(value.trim()) } catch { /* Report the same validation message below. */ }
  if (!url || url.protocol !== 'https:' || url.username || url.password || url.pathname !== '/' || url.search || url.hash) {
    throw new Error('Enter the HTTPS address of your RustiCal server without a path.')
  }
  return url.origin
}

async function request(path, options = {}) {
  const url = new URL(path, auth.server)
  if (url.origin !== auth.server) throw new Error('Invalid calendar address')
  const method = options.method || 'GET'
  const account = historyAccount()
  if (writeMethods.has(method) && connection !== 'online') throw new Error('Connect to RustiCal to make changes.')
  const id = crypto.randomUUID()
  const headers = new Headers(options.headers || {})
  if (auth.token) headers.set('Authorization', authorization())
  try {
    const result = await new Promise(resolve => {
      pendingRequests.set(id, resolve)
      AndroidTimeline.calendarRequest(id, auth.server, url.pathname + url.search, method,
        JSON.stringify(Object.fromEntries(headers)), options.body || '')
    })
    if (result.unavailable || [502, 503, 504].includes(result.status)) {
      if (auth && account === historyAccount() && connection === 'online') useOfflineCalendar()
      const error = new Error(result.error || 'RustiCal is temporarily unavailable.')
      error.unavailable = true
      throw error
    }
    if (result.error) throw new Error(result.error)
    if (result.status < 200 || result.status >= 300) {
      const error = new Error(`Calendar server returned ${result.status}`)
      error.status = result.status
      throw error
    }
    const responseHeaders = new Headers(result.headers)
    if (auth && account === historyAccount() && writeMethods.has(method) && method !== 'POST' && !options.syncing) {
      updateOfflineSnapshot(account, method, url.pathname, options.body, responseHeaders.get('ETag'))
      scheduleOfflineSync()
    }
    return { text: async () => result.body, headers: responseHeaders }
  } finally {
    pendingRequests.delete(id)
  }
}

function elements(node, namespace, name) {
  return Array.from(node.getElementsByTagNameNS(namespace, name))
}
const dav = 'DAV:'
const caldav = 'urn:ietf:params:xml:ns:caldav'

async function loadCalendars() {
  const user = encodeURIComponent(auth.username)
  const response = await request(`/caldav/principal/${user}/`, {
    method: 'PROPFIND', headers: { Depth: '1', 'Content-Type': 'application/xml' },
    body: '<?xml version="1.0"?><d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:prop><d:displayname/><d:resourcetype/></d:prop></d:propfind>'
  })
  const xml = calendarXml(await response.text())
  const calendars = elements(xml, dav, 'response').filter(item => elements(item, caldav, 'calendar').length).map(item => {
    const href = elements(item, dav, 'href')[0].textContent
    const older = href.includes('/recovered-57e7dc08/')
    return { href, name: elements(item, dav, 'displayname')[0]?.textContent || (older ? 'Older calendar copy' : href.includes('/recovered-2250e733/') ? 'Personal (recovered)' : decodeURIComponent(href.split('/').filter(Boolean).at(-1))), enabled: !older }
  })
  renderCollections(calendars)
}

function renderCollections(calendars) {
  serverCollections = calendars
  const previous = new Map(collections.map(collection => [collection.href, collection.enabled]))
  const visible = new Map(calendars.map(collection => [collection.href, { ...collection }]))
  for (const draft of pendingEvents.filter(item => item.kind === 'calendar')) {
    if (draft.before === null) visible.set(draft.href, { href: draft.href, name: draft.name, enabled: true, localOnly: true })
    else if (draft.conflict && !visible.has(draft.href)) visible.set(draft.href, { href: draft.href, name: draft.name, enabled: false, localOnly: true })
    else if (!draft.conflict && visible.has(draft.href)) visible.get(draft.href).name = draft.name
  }
  collections = [...visible.values()].map(collection => ({ ...collection, enabled: previous.get(collection.href) ?? collection.enabled }))
  const list = $('#calendars')
  list.replaceChildren()
  const selectedCalendar = form.elements.calendar.value
  form.elements.calendar.replaceChildren()
  for (const collection of collections) {
    const label = document.createElement('label')
    const checkbox = document.createElement('input')
    checkbox.type = 'checkbox'; checkbox.checked = collection.enabled
    checkbox.addEventListener('change', () => { collection.enabled = checkbox.checked; refreshCalendars() })
    label.append(checkbox, document.createTextNode(collection.name))
    list.append(label)
    form.elements.calendar.add(new Option(collection.name, collection.href))
  }
  if (collections.some(({ href }) => href === selectedCalendar)) form.elements.calendar.value = selectedCalendar
  $('#new-event').disabled = Boolean(auth) && !collections.length
  renderSettingsCalendars()
}

function calendarXml(data) {
  const xml = new DOMParser().parseFromString(data, 'application/xml')
  if (xml.documentElement.namespaceURI !== dav || xml.documentElement.localName !== 'multistatus') {
    throw new Error('RustiCal returned an invalid calendar response.')
  }
  return xml
}

function toIcalUtc(date) {
  return date.toISOString().replace(/[-:]/g, '').replace(/\.\d{3}Z$/, 'Z')
}

// Canvas resolves iCalendar color names to opaque RGB values for contrast calculation.
const colorContext = document.createElement('canvas').getContext('2d')
function normalizeEventColor(value) {
  if (typeof value !== 'string' || !colorContext) return null
  const color = value.trim()
  if (!/^(?:[a-z]+|#[0-9a-f]{6}|#[0-9a-f]{3})$/i.test(color) || !CSS.supports('color', color) || color.toLowerCase() === 'transparent') return null
  colorContext.fillStyle = '#000000'
  colorContext.fillStyle = color
  const normalized = colorContext.fillStyle
  return /^#[0-9a-f]{6}$/i.test(normalized) ? normalized : null
}

function componentColor(component, fallback) {
  const value = name => component.getFirstPropertyValue(name) ?? fallback?.getFirstPropertyValue(name)
  return syncedEventColor(value('color'), value('x-onecal-categoryid'), value('x-rustical-onecal-categoryid'))
}

function eventColor(component, fallback) {
  if (!preferences.eventColors) return {}
  const normalized = normalizeEventColor(componentColor(component, fallback))
  if (!normalized) return {}
  return { backgroundColor: `color-mix(in srgb, ${normalized} var(--event-fill-strength), var(--theme-surface))`, borderColor: normalized }
}

async function loadEventRecords(href, range) {
  const timeRange = range ? `<c:time-range start="${toIcalUtc(range.start)}" end="${toIcalUtc(range.end)}"/>` : ''
  const query = `<?xml version="1.0"?><c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:prop><d:getetag/><c:calendar-data/></d:prop><c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VEVENT">${timeRange}</c:comp-filter></c:comp-filter></c:filter></c:calendar-query>`
  const response = await request(href, { method: 'REPORT', headers: { Depth: '1', 'Content-Type': 'application/xml' }, body: query })
  return elements(calendarXml(await response.text()), dav, 'response').flatMap(item => {
    const data = elements(item, caldav, 'calendar-data')[0]?.textContent
    const href = elements(item, dav, 'href')[0]?.textContent
    const etag = elements(item, dav, 'getetag')[0]?.textContent
    return data && href ? [{ href, etag, data }] : []
  })
}

function scheduleOfflineSync(delay = 1200) {
  const revision = ++offlineSyncRevision
  clearTimeout(offlineSyncTimer)
  if (connection === 'online' && !offlineSyncRunning) {
    offlineSyncTimer = setTimeout(() => syncOfflineCalendar(revision), delay)
  }
}

let manualAccount
function manualSync() {
  if (!auth) {
    AndroidTimeline.syncNotice('Sign in to Calendar to merge events.')
    return
  }
  manualAccount = historyAccount()
  AndroidTimeline.syncNotice('Checking calendar changes…')
  restoreCalendar(true)
}
window.addEventListener('calendar-manual-sync', manualSync)
$('#merge-events').onclick = () => { setSidebarOpen(false); manualSync() }
$('#sync-all').onclick = () => { setSidebarOpen(false); AndroidTimeline.syncAll() }
for (const button of document.querySelectorAll('[data-app-view]')) {
  button.onclick = () => {
    setSidebarOpen(false)
    parent.document.querySelector('nav [data-view="' + button.dataset.appView + '"]')?.click()
  }
}

async function syncOfflineCalendar(revision) {
  if (!auth || connection !== 'online' || revision !== offlineSyncRevision) return
  const account = historyAccount()
  const current = () => auth && account === historyAccount() && revision === offlineSyncRevision && connection === 'online'
  offlineSyncRunning = true
  if (!offlineSnapshot) showOfflineStatus('Saving your calendar for offline use…')
  try {
    const manual = manualAccount === account
    await syncPendingEvents(account, manual)
    if (!current()) return
    const calendars = serverCollections.map(collection => ({
      ...collection, enabled: collections.find(item => item.href === collection.href)?.enabled ?? collection.enabled,
    }))
    const records = new Map()
    for (const { href } of calendars) {
      if (!current()) return
      records.set(href, await loadEventRecords(href))
    }
    if (!current()) return
    const snapshot = { calendars, records, savedAt: Date.now() }
    await saveOfflineCalendar(account, snapshot)
    if (current()) {
      offlineSnapshot = snapshot
      AndroidTimeline.snapshotFinished?.(!pendingSyncError)
      showOfflineStatus()
      if (manual && manualAccount === account) {
        manualAccount = undefined
        refreshCalendars()
        AndroidTimeline.syncNotice(pendingEvents.length
          ? 'Calendar refreshed. Check remaining changes in Calendar.'
          : 'Calendar events synced.')
      }
    }
  } catch (error) {
    AndroidTimeline.snapshotFinished?.(false)
    if (current() && manualAccount === account) {
      manualAccount = undefined
      AndroidTimeline.syncNotice('Calendar sync incomplete. Check Calendar.')
    }
    if (current()) showOfflineStatus(offlineSnapshot
      ? 'Could not refresh the offline copy. Previously saved events remain available.'
      : 'Could not save an offline copy. Open Calendar again while connected to retry.')
  } finally {
    offlineSyncRunning = false
    if (auth && connection === 'online' && revision !== offlineSyncRevision) scheduleOfflineSync()
  }
}

function updateOfflineSnapshot(account, method, path, data, etag) {
  if (!offlineSnapshot || (method !== 'PUT' && method !== 'DELETE')) return
  for (const [collection, records] of offlineSnapshot.records) {
    const prefix = new URL(collection, auth.server).pathname.replace(/\/?$/, '/')
    if (!path.startsWith(prefix) || path.slice(prefix.length).includes('/')) continue
    const updated = records.filter(record => new URL(record.href, auth.server).pathname !== path)
    if (method === 'PUT') updated.push({ href: path, etag, data })
    offlineSnapshot.records.set(collection, updated)
    return saveOfflineCalendar(account, offlineSnapshot).catch(() => {
      if (connection === 'online') showOfflineStatus('Could not update the offline copy.')
    })
  }
}

function writeEvent(draft, syncing = false) {
  if (draft.data === null) {
    return request(draft.href, { method: 'DELETE', headers: { 'If-Match': draft.etag }, syncing })
  }
  const condition = draft.etag ? { 'If-Match': draft.etag } : { 'If-None-Match': '*' }
  return request(draft.href, {
    method: 'PUT', headers: { 'Content-Type': 'text/calendar; charset=utf-8', ...condition },
    body: draft.data, syncing,
  })
}

async function keepPendingEvent(draft) {
  await savePendingEvent(draft)
  if (auth && historyAccount() === draft.account) {
    pendingEvents = [...pendingEvents.filter(item => item.href !== draft.href), draft]
    updatePendingStatus()
  }
}

async function forgetPendingEvent(draft) {
  await removePendingEvent(draft.account, draft.href)
  if (auth && historyAccount() === draft.account) {
    pendingEvents = pendingEvents.filter(item => item.href !== draft.href)
    updatePendingStatus()
  }
}

async function readServerEvent(href) {
  try {
    const response = await request(href)
    return { data: await response.text(), etag: response.headers.get('ETag') }
  } catch (error) {
    if (error.status !== 404) throw error
  }
}

function sameEventData(remote, local) {
  if (local === null) return !remote
  return remote && parseCalendar(remote.data).toString() === parseCalendar(local).toString()
}

async function finishSyncedEvent(draft, current, etag) {
  if (!current()) return
  const path = new URL(draft.href, auth.server).pathname
  await updateOfflineSnapshot(draft.account, draft.data === null ? 'DELETE' : 'PUT', path, draft.data, etag)
  await forgetPendingEvent(draft)
  if (!current()) return
  if (draft.merged) {
    // Undo must restore the desktop version, never the older phone snapshot.
    await changeHistory(entries => {
      const kept = entries.filter(entry => entry.account !== draft.account || entry.href !== draft.href)
      entries.splice(0, entries.length, ...kept)
    })
    if (draft.before !== draft.data) await recordEventChange(draft.href, draft.before, draft.data, etag)
  } else {
    await changeHistory(entries => reconcileHistory(entries, draft.account, draft.href, draft.data, etag))
  }
  await updateHistoryButtons()
  refreshCalendars()
}

async function syncEvent(draft, current) {
  if (draft.attempted !== undefined && draft.attempted !== draft.data) {
    // Rebase over an earlier unacknowledged write only when its result is still current.
    const remote = await readServerEvent(draft.href)
    if (!current()) return
    if (sameEventData(remote, draft.attempted)) {
      if (remote && !remote.etag) throw new Error('The server did not provide an event version')
      draft = { ...draft, etag: remote?.etag ?? null }
    }
  }
  if (draft.data === null && !draft.etag) {
    const remote = await readServerEvent(draft.href)
    if (!current()) return
    if (!remote) return finishSyncedEvent(draft, current, null)
    await keepPendingEvent({ ...draft, conflict: true })
    refreshCalendars()
    return
  }
  draft = { ...draft, attempted: draft.data }
  await keepPendingEvent(draft)
  if (!current()) return
  let etag
  try {
    const response = await writeEvent(draft, true)
    etag = draft.data === null ? null : response.headers.get('ETag')
  } catch (error) {
    if (error.status !== 412 && !(error.status === 404 && draft.etag)) throw error
    if (!current()) return
    const remote = await readServerEvent(draft.href)
    if (!current()) return
    if (!sameEventData(remote, draft.data)) {
      await keepPendingEvent({ ...draft, conflict: true })
      refreshCalendars()
      return
    }
    etag = remote?.etag ?? null
  }
  await finishSyncedEvent(draft, current, etag)
}

async function mergePendingEvent(draft, current) {
  if (!draft.before || !draft.data) return draft
  const remote = await readServerEvent(draft.href)
  if (!current() || !remote?.etag || remote.etag === draft.etag || sameEventData(remote, draft.data)) return draft
  const data = mergeEvent(draft.before, draft.data, remote.data)
  if (!data) return draft
  // Save the rebased draft before PUT so a lost response can be reconciled on retry.
  const rebased = { ...draft, data, before: remote.data, etag: remote.etag,
    attempted: undefined, conflict: false, merged: true }
  await keepPendingEvent(rebased)
  return rebased
}

async function syncPendingEvents(account, manual) {
  const current = () => auth && historyAccount() === account && connection === 'online'
  pendingSyncError = ''
  const ordered = [...pendingEvents.filter(item => item.kind === 'calendar'), ...pendingEvents.filter(item => item.kind !== 'calendar')]
  for (const { href } of ordered) {
    if (!current()) return
    const draft = pendingEvents.find(item => item.href === href)
    if (!draft || (draft.conflict && (review.open || !manual || draft.kind === 'calendar')) || (editor.open && selectedEvent?.extendedProps.href === draft.href)
        || (scopeDialog.open && pendingScopedEvent?.extendedProps.href === draft.href)) continue
    uploadingEvent = draft.href
    try {
      if (draft.kind === 'calendar') await syncCalendarChange(draft, current)
      else if (!pendingEvents.some(item => item.kind === 'calendar' && item.href === draft.collection && item.before === null)) {
        const next = manual ? await mergePendingEvent(draft, current) : draft
        if (current() && !next.conflict) await syncEvent(next, current)
      }
    } catch (error) {
      if (!current()) return
      pendingSyncError = `Some pending events could not sync. ${error.message}`
      retryConnection.hidden = false
    } finally {
      uploadingEvent = undefined
    }
  }
  updatePendingStatus()
}

async function saveEventChange(source, collection, data, recordHistory = true) {
  const account = historyAccount()
  const href = source?.href ?? `${collection.replace(/\/?$/, '/')}${newId()}.ics`
  if (href === uploadingEvent) throw new Error('This event is syncing. Try again in a moment')
  const existing = pendingEvents.find(item => item.href === href)
  if (source?.pending && !existing) throw new Error('This event just synced. Reopen it to edit the synced version')
  const before = existing ? existing.data : source?.data ?? null
  if (!existing && before !== null && !source.etag) throw new Error('The server did not provide an event version')
  const draft = existing ? { ...existing, data } : {
    account, collection, href, data, pending: true, etag: source?.etag, before,
  }
  if (!existing && connection === 'online' && !collections.find(item => item.href === collection)?.localOnly) {
    try {
      const response = await writeEvent(draft)
      const etag = data === null ? null : response.headers.get('ETag')
      const message = recordHistory ? await recordEventChange(href, before, data, etag) : ''
      return { etag, message }
    } catch (error) {
      if (!error.unavailable) throw error
      draft.attempted = data
    }
  }
  if (existing && data === (draft.before ?? null) && draft.attempted === undefined) {
    await forgetPendingEvent(draft)
  } else {
    await keepPendingEvent(draft)
    if (connection === 'online') scheduleOfflineSync()
  }
  const etag = data === (draft.before ?? null) ? draft.etag ?? null : null
  const message = recordHistory ? await recordEventChange(href, before, data, etag, true) : ''
  return { etag, message }
}

async function saveEditedEvent(event, collection, data) {
  const result = await saveEventChange(event?.extendedProps, collection, data)
  return result.message
}

const parsedEvents = new WeakMap()
function parseEventRecord(record) {
  if (parsedEvents.has(record)) return parsedEvents.get(record)
  const subevents = parseCalendar(record.data).getAllSubcomponents('vevent')
  const master = subevents.find(event => !event.hasProperty('recurrence-id'))
  if (!master) return null
  const event = new ICAL.Event(master)
  for (const exception of subevents.filter(value => value.hasProperty('recurrence-id'))) event.relateException(new ICAL.Event(exception))
  const parsed = { master, event, recurring: event.isRecurring() }
  parsedEvents.set(record, parsed)
  return parsed
}

async function getEvents(range, search = false) {
  try {
    return await calendarEvents(range, search)
  } catch (error) {
    if (error.unavailable && connection === 'offline') return calendarEvents(range, search)
    throw error
  }
}

function visibleEventRecords(collection, records) {
  const path = href => new URL(href, auth.server).pathname
  const visible = new Map(records.map(record => [path(record.href), record]))
  for (const draft of pendingEvents.filter(item => item.collection === collection)) {
    const key = path(draft.href)
    if (draft.data !== null) visible.set(key, draft)
    else if (!draft.conflict) visible.delete(key)
    else if (visible.has(key)) visible.set(key, { ...visible.get(key), pending: true, conflict: true, deletion: true })
  }
  return visible.values()
}

async function calendarEvents(range, search) {
  const events = []
  const online = connection === 'online'
  const account = auth && historyAccount()
  let deadline = performance.now() + 6
  async function yieldToInput() {
    if (globalThis.scheduler?.yield) await globalThis.scheduler.yield()
    else await new Promise(resolve => setTimeout(resolve, 0))
    deadline = performance.now() + 6
    return auth && historyAccount() === account
  }
  for (const collection of collections.filter(c => c.enabled)) {
    const records = online && !collection.localOnly ? await loadEventRecords(collection.href, range) : offlineSnapshot?.records.get(collection.href) ?? []
    if (!auth) return []
    for (const record of visibleEventRecords(collection.href, records)) {
      // Large offline libraries and old recurring series can otherwise block
      // touch input for the entire range expansion.
      if (performance.now() >= deadline && !await yieldToInput()) return []
      const { href, etag, data } = record
      try {
        const parsed = parseEventRecord(record)
        if (!parsed) continue
        const { master, event, recurring } = parsed
        const add = (start, end, source = master, occurrenceId = null) => {
          const from = start.toJSDate(), to = end.toJSDate()
          if ((!online || record.pending) && range && (from >= range.end || (from < range.start && to <= range.start))) return
          events.push({ ...eventColor(source, master), title: source.getFirstPropertyValue('summary') ?? event.summary ?? '(No title)', start: from, end: to, allDay: start.isDate, editable: !record.conflict && Boolean(etag || record.pending) && !start.isDate, extendedProps: { pending: record.pending, conflict: record.conflict, deletion: record.deletion, href, etag, data, recurring, occurrenceId, eventColor: componentColor(source, master), collection: collection.href, location: source.getFirstPropertyValue('location') ?? event.location ?? '', description: source.getFirstPropertyValue('description') ?? event.description ?? '' } })
        }
        if (recurring && !search) {
          const iterator = event.iterator()
          let occurrence, count = 0
          while ((occurrence = iterator.next()) && count++ < 50000) {
            if (occurrence.toJSDate() >= range.end) break
            if (count % 64 === 0 && performance.now() >= deadline && !await yieldToInput()) return []
            const details = event.getOccurrenceDetails(occurrence)
            if (details.endDate.toJSDate() > range.start) add(details.startDate, details.endDate, details.item.component, occurrence.toString())
          }
        } else if (event.startDate && event.endDate) add(event.startDate, event.endDate)
      } catch (error) { console.error('Unable to display a calendar event', error) }
    }
  }
  return events
}

const narrowCalendar = matchMedia('(max-width: 800px)')
const fullToolbar = { left: 'prev,next today', center: 'title', right: 'dayGridMonth,timeGridWeek,timeGridDay' }
const dateButton = $('#calendar-date')
const viewButtons = [...document.querySelectorAll('[data-calendar-view]')]
const shortDate = new Intl.DateTimeFormat(undefined, { month: 'short', day: 'numeric', year: 'numeric' })
const weekDate = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short' })
const calendarMonth = new Intl.DateTimeFormat(undefined, { month: 'long', year: 'numeric' })

function updateCalendarNavigation(view) {
  const date = view.calendar.getDate()
  if (view.type === 'timeGridWeek') {
    const end = addCalendarDays(view.currentEnd, -1)
    const start = view.currentStart
    const first = start.getMonth() === end.getMonth() ? start.getDate() : weekDate.format(start)
    dateButton.textContent = first + '–' + weekDate.format(end) + ' ' + end.getFullYear()
  } else {
    dateButton.textContent = (view.type === 'dayGridMonth' ? calendarMonth : shortDate).format(date)
  }
  dateButton.setAttribute('aria-label', 'Choose date. ' + view.title)
  for (const button of viewButtons) button.setAttribute('aria-pressed', String(button.dataset.calendarView === view.type))
}

function calendarPage(source, direction) {
  const view = source.view
  const date = new Date(view.currentStart)
  if (view.type === 'dayGridMonth') date.setMonth(date.getMonth() + direction)
  else if (view.type === 'timeGridWeek') date.setDate(date.getDate() + 7 * direction)
  else {
    const step = Math.sign(direction)
    for (let i = 0; i < Math.abs(direction); i++) {
      do {
        date.setDate(date.getDate() + step)
      } while (!source.getOption('weekends') && (date.getDay() === 0 || date.getDay() === 6))
    }
  }
  return date
}

function previewKey(source, direction) {
  return `${source.view.type}/${calendarPage(source, direction).getTime()}`
}

function renderSwipePreview(host, direction, source, options, events, markDays) {
  const view = source.view
  const date = calendarPage(source, direction)
  const now = new Date()
  let loading = true
  const preview = new Calendar(host, {
    loading: busy => { loading = busy },
    ...options,
    // These pages are inert. Only the live calendar needs gesture handlers.
    plugins: options.plugins.filter(plugin => plugin !== interactionPlugin),
    initialDate: date,
    initialView: view.type,
    firstDay: source.getOption('firstDay'),
    weekends: source.getOption('weekends'),
    nowIndicator: view.type !== 'dayGridMonth' && date <= now && now < addCalendarDays(date, view.type === 'timeGridWeek' ? 7 : 1),
    eventTimeFormat: source.getOption('eventTimeFormat'),
    slotLabelFormat: source.getOption('slotLabelFormat'),
    headerToolbar: false,
    scrollTime: source.getOption('scrollTime'),
    events: (range, success, failure) => events.load(range).then(success).catch(failure),
    eventsSet: markDays ? () => queueMicrotask(() => updateMonthPreview(host, preview.getEvents())) : undefined,
  })
  preview.render()
  return {
    ready: () => !loading,
    destroy: () => preview.destroy(),
    refresh: () => preview.refetchEvents(),
    matches: range => +preview.view.activeStart === +range.start && +preview.view.activeEnd === +range.end,
    canReuse: () => source.view.type === view.type,
    reuse(direction) {
      const next = calendarPage(source, direction)
      const today = new Date()
      const showNow = view.type !== 'dayGridMonth' && next <= today &&
        today < addCalendarDays(next, view.type === 'timeGridWeek' ? 7 : 1)
      preview.batchRendering(() => {
        if (preview.getOption('nowIndicator') !== showNow) preview.setOption('nowIndicator', showNow)
        preview.gotoDate(next)
      })
    },
  }
}

function pageEvents(source, pager) {
  return swipeEvents(getEvents, range => {
    const live = source()
    if (live && +live.view.activeStart === +range.start && +live.view.activeEnd === +range.end) {
      live.refetchEvents()
    }
    pager().refreshRange(range)
  }, error => { status.textContent = error.message })
}
const calendarSwipeEvents = pageEvents(() => calendar, () => calendarSwipe)
const monthSwipeEvents = pageEvents(() => monthPreview, () => monthSwipe)
const slotMinutes = 30
const slotMilliseconds = slotMinutes * 60_000
const interactionPlugin = withEventHold(baseInteractionPlugin)
const eventLongPressDelay = eventHoldMs
let draggingEvent = false
let dragSnapOffset = 0

const eventDragSnap = createPlugin({
  name: 'timeline-event-drag-snap',
  eventDragMutationMassagers: [(mutation, from, to) => {
    // FullCalendar snaps the pointer to slots but applies their delta to the original start.
    if (dragSnapOffset && !from.dateSpan.allDay && !to.dateSpan.allDay
        && +from.dateSpan.range.start !== +to.dateSpan.range.start) {
      mutation.datesDelta.milliseconds += dragSnapOffset
    }
  }],
})
const weekdayFormat = new Intl.DateTimeFormat('en-GB', { weekday: 'short' })
const calendarGridOptions = {
  slotDuration: { minutes: slotMinutes },
  allDayContent: () => '',
  slotLabelInterval: { hours: 1 },
  plugins: [dayGridPlugin, timeGridPlugin, interactionPlugin],
  locale: enGbLocale,
  views: { timeGridWeek: { eventMinHeight: 10, dayHeaderContent: ({ date }) => {
    const weekday = weekdayFormat.format(date)
    const day = String(date.getDate()).padStart(2, '0')
    const label = document.createElement('span')
    label.className = 'week-heading'
    label.textContent = weekday
    const number = document.createElement('strong')
    number.textContent = day
    label.append(number)
    return { domNodes: [label] }
  } } },
  height: '100%',
}
const monthGridOptions = {
  plugins: [dayGridPlugin, interactionPlugin], initialView: 'dayGridMonth', locale: enGbLocale,
  height: 'auto', fixedWeekCount: false, eventDisplay: 'none',
}

let liveEventsReady
const calendarSwipe = attachCalendarSwipe($('#calendar'), {
  navigate: direction => {
    if (direction > 0) calendar.next()
    else calendar.prev()
    return liveEventsReady
  },
  renderPreview: (host, direction) => renderSwipePreview(host, direction, calendar, calendarGridOptions, calendarSwipeEvents),
  previewKey: direction => previewKey(calendar, direction),
  canPage: () => !draggingEvent,
  eventLongPressDelay,
})
const monthSwipe = attachCalendarSwipe($('#month-preview'), {
  depth: 2,
  navigate: direction => direction > 0 ? monthPreview.next() : monthPreview.prev(),
  renderPreview: (host, direction) => renderSwipePreview(host, direction, monthPreview, monthGridOptions, monthSwipeEvents, true),
  previewKey: direction => previewKey(monthPreview, direction),
})

function openNewCalendarEvent(start, end, allDay) {
  if (calendarSwipe.isPaging() || document.querySelector('dialog:modal')) return
  // Let the pointer sequence finish before the editor starts handling outside clicks.
  requestAnimationFrame(() => {
    if (!calendarSwipe.isPaging() && !document.querySelector('dialog:modal')) {
      openEditor(null, start, end, allDay)
    }
  })
}

let monthPreview
let pendingMonthPreviewDate
const calendar = new Calendar($('#calendar'), {
  ...calendarGridOptions, initialView: 'timeGridWeek', firstDay: preferences.firstDay,
  weekends: preferences.weekends, eventTimeFormat: { hour: 'numeric', minute: '2-digit', hour12: preferences.hourCycle === '12' },
  slotLabelFormat: { hour: 'numeric', minute: '2-digit', hour12: preferences.hourCycle === '12' },
  plugins: [...calendarGridOptions.plugins, eventDragSnap],
  nowIndicator: true, selectable: true, editable: true,
  eventLongPressDelay,
  eventDragStart: ({ event, view }) => {
    draggingEvent = true
    if (!view.type.startsWith('timeGrid') || event.allDay) return
    const start = event.start
    const offset = (start.getMinutes() * 60_000 + start.getSeconds() * 1000 + start.getMilliseconds()) % slotMilliseconds
    dragSnapOffset = Math.round(offset / slotMilliseconds) * slotMilliseconds - offset
  },
  eventDragStop: () => {
    draggingEvent = false
    dragSnapOffset = 0
  },
  eventResizeStart: () => { draggingEvent = true },
  eventResizeStop: () => { draggingEvent = false },
  navLinks: true,
  navLinkDayClick: date => { if (!calendarSwipe.isPaging()) calendar.changeView('timeGridDay', date) },
  eventAllow: (dropInfo, event) => event.extendedProps.href !== uploadingEvent && !event.extendedProps.conflict && !calendarSwipe.isPaging() && !dropInfo.allDay && !event.allDay,
  dateClick: ({ date, allDay, jsEvent }) => {
    if (!dismissingResize() && jsEvent?.type !== 'touchcancel') openNewCalendarEvent(date, null, allDay)
  },
  select: ({ start, end, allDay, jsEvent }) => {
    calendar.unselect()
    if (dismissingResize() || jsEvent?.type === 'touchcancel') return
    // A single time slot uses the editor default. A dragged range keeps its end time.
    const selectedEnd = allDay || end - start > slotMilliseconds ? end : null
    openNewCalendarEvent(start, selectedEnd, allDay)
  },
  eventDrop: saveEventDates, eventResize: saveEventDates,
  datesSet: info => {
    calendarSwipe.schedulePreviews()
    updateCalendarNavigation(info.view)
    pendingMonthPreviewDate = info.view.calendar.getDate()
    if (monthPreview && !$('#calendar-sidebar').hidden) syncMonthPreview()
  },
  headerToolbar: narrowCalendar.matches ? false : fullToolbar,
  events: (range, success, failure) => {
    liveEventsReady = calendarSwipeEvents.load(range).then(success).catch(error => {
      status.textContent = error.message
      failure(error)
    })
  },
  eventClick: info => {
    if (calendarSwipe.isPaging() || document.querySelector('dialog:modal')) return
    const { href, pending, etag } = info.event.extendedProps
    if (href === uploadingEvent || (!pending && !etag && connection !== 'online')) return showOfflineEvent(info.event)
    if (info.event.extendedProps.recurring) chooseRecurrenceScope(info.event)
    else openEditor(info.event)
  }
})
const dismissingResize = guardResizeSelection($('#calendar'), calendar)
calendar.render()
enableWeekZoom($('#calendar'), calendar, {
  onStart: calendarSwipe.cancelPaging,
  onEnd: calendarSwipe.refreshPreviews,
})
monthPreview = new Calendar($('#month-preview'), {
  ...monthGridOptions, firstDay: preferences.firstDay,
  headerToolbar: { left: 'prev', center: 'title', right: 'next' },
  dateClick: info => {
    if (monthSwipe.isPaging()) return
    calendar.gotoDate(info.date)
    setSidebarOpen(false)
  },
  events: (range, success, failure) => monthSwipeEvents.load(range).then(success).catch(failure),
  eventsSet: () => queueMicrotask(updateMonthPreview),
  datesSet: () => {
    monthSwipe.schedulePreviews()
    queueMicrotask(updateMonthPreview)
  }
})
monthPreview.render()

const sidebarToggle = $('#toggle-calendar-sidebar')
const sidebar = $('#calendar-sidebar')
const workActions = $('.calendar-work-actions')
const accountActions = $('#calendar-account-actions')

function syncMonthPreview() {
  if (!pendingMonthPreviewDate) return
  const date = pendingMonthPreviewDate
  pendingMonthPreviewDate = undefined
  monthPreview.gotoDate(date)
  updateMonthPreview()
}

function setSidebarOpen(open) {
  sidebar.hidden = narrowCalendar.matches && !open
  $('#calendar-backdrop').hidden = !narrowCalendar.matches || !open
  for (const button of [sidebarToggle, dateButton]) {
    button.setAttribute('aria-expanded', String(!sidebar.hidden))
  }
  if (!sidebar.hidden) {
    syncMonthPreview()
    monthPreview.updateSize()
  }
}

function positionCalendarControls() {
  const preview = $('#month-preview')
  if (narrowCalendar.matches) {
    sidebar.querySelector('.calendar-mobile-options').after(preview)
    sidebar.querySelector('.sidebar-actions').before(accountActions)
  } else {
    sidebar.before(preview)
    workActions.append(accountActions)
  }
  setSidebarOpen(false)
  calendar.setOption('headerToolbar', narrowCalendar.matches ? false : fullToolbar)
}

positionCalendarControls()
narrowCalendar.addEventListener('change', positionCalendarControls)
for (const button of [sidebarToggle, dateButton]) {
  button.addEventListener('click', () => setSidebarOpen(sidebar.hidden))
}
$('#calendar-previous').onclick = () => calendar.prev()
$('#calendar-next').onclick = () => calendar.next()
$('#calendar-today').onclick = () => { calendar.today(); focusEvents() }
for (const button of viewButtons) {
  button.onclick = () => { calendar.changeView(button.dataset.calendarView); focusEvents() }
}
$('#calendar-appearance').onclick = () => {
  setSidebarOpen(false)
  parent.document.getElementById('appearance-button')?.click()
}
$('#calendar-backdrop').onclick = () => setSidebarOpen(false)

// FullCalendar can create an event on touchend, before an outside click
// dismisses its overflow list. Consume the entire dismissing gesture.
for (const type of ['touchstart', 'mousedown']) {
  document.addEventListener(type, event => {
    const popup = $('#calendar .fc-popover')
    if (!popup || popup.contains(event.target) || document.querySelector('dialog:modal')) return
    event.preventDefault()
    event.stopPropagation()
    popup.querySelector('.fc-popover-close')?.click()
  }, { capture: true, passive: false })
}

function focusEvents() {
  setSidebarOpen(false)
  if (!document.querySelector('dialog:modal')) $('#calendar').focus({ preventScroll: true })
}

document.addEventListener('calendar-tab-entered', () => {
  if (calendar.view.type !== 'timeGridWeek') calendar.changeView('timeGridWeek')
  focusEvents()
  if (auth && !auth.token && !document.querySelector('dialog:modal')) restoreCalendar()
})
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && auth) restoreCalendar()
})
window.addEventListener('offline', () => { if (auth && !auth.token) useOfflineCalendar() })
window.addEventListener('online', reconnectCalendar)
window.addEventListener('calendar-network-restored', reconnectCalendar)
function reconnectCalendar() { restoreCalendar(true) }
setInterval(() => {
  const interval = connection === 'online' ? offlineRefreshInterval : 30_000
  if (!document.hidden && auth && Date.now() - lastConnectionCheck >= interval) restoreCalendar()
}, 30_000)
function dismissPanel(escape = false) {
  const modal = document.activeElement?.closest('dialog:modal')
    ?? [...document.querySelectorAll('dialog:modal')].at(-1)
  if (escape && modal === editor && eventOptions.open) {
    eventOptions.open = false
    eventOptions.querySelector('summary').focus()
  } else if (modal) {
    if (modal.requestClose) modal.requestClose()
    else modal.close()
  } else if (narrowCalendar.matches && !sidebar.hidden) {
    setSidebarOpen(false)
    if (escape) sidebarToggle.focus()
  } else {
    return false
  }
  return true
}

document.addEventListener('keydown', event => {
  if (event.key === 'Escape' && dismissPanel(true)) event.preventDefault()
}, { capture: true })
document.addEventListener('calendar-dismiss-panel', event => {
  if (dismissPanel()) event.preventDefault()
})

function refreshCalendars(keepDisplayed = false) {
  for (const cache of [calendarSwipeEvents, monthSwipeEvents]) {
    if (keepDisplayed) cache.expire()
    else cache.clear()
  }
  calendar.refetchEvents()
  if (monthPreview) monthPreview.refetchEvents()
  calendarSwipe.refreshEvents()
  monthSwipe.refreshEvents()
}

function updateMonthPreview(host = $('#month-preview'), events = monthPreview?.getEvents()) {
  if (!events) return
  const focus = calendar.getDate()
  const weekStart = new Date(focus.getFullYear(), focus.getMonth(), focus.getDate())
  weekStart.setDate(weekStart.getDate() - (weekStart.getDay() - preferences.firstDay + 7) % 7)
  const weekEnd = new Date(weekStart)
  weekEnd.setDate(weekEnd.getDate() + 7)
  for (const cell of host.querySelectorAll(':scope > .fc-view-harness .fc-daygrid-day[data-date]')) {
    const [year, month, day] = cell.dataset.date.split('-').map(Number)
    const date = new Date(year, month - 1, day)
    const nextDay = new Date(year, month - 1, day + 1)
    cell.classList.toggle('preview-focused-week', date >= weekStart && date < weekEnd)
    const hasEvent = events.some(event => {
      if (event.allDay) {
        const dayKey = cell.dataset.date
        return event.startStr.slice(0, 10) <= dayKey && (event.endStr ? event.endStr.slice(0, 10) > dayKey : event.startStr.slice(0, 10) === dayKey)
      }
      return event.start < nextDay && (event.end || event.start) > date
    })
    cell.classList.toggle('preview-has-event', hasEvent)
    cell.title = hasEvent ? 'Events on this day' : ''
  }
}

$('#search-form').addEventListener('submit', async event => {
  event.preventDefault()
  const query = $('#search-query').value.trim().toLocaleLowerCase()
  if (!query) return
  const results = $('#search-results')
  results.textContent = 'Searching…'
  try {
    const events = await getEvents(null, true)
    const matches = events.filter(item => [item.title, item.extendedProps.location, item.extendedProps.description].some(value => value.toLocaleLowerCase().includes(query)))
    results.replaceChildren()
    if (!matches.length) results.textContent = 'No events found.'
    for (const item of matches) {
      const button = document.createElement('button')
      button.type = 'button'
      button.textContent = `${item.title} — ${displayDateTime(item.start)}${item.extendedProps.recurring ? ' (recurring)' : ''}`
      button.addEventListener('click', () => {
        calendar.gotoDate(item.start)
        if (!item.allDay && calendar.view.type.startsWith('timeGrid')) {
          const hour = String(item.start.getHours()).padStart(2, '0')
          const minute = String(item.start.getMinutes()).padStart(2, '0')
          calendar.scrollToTime(`${hour}:${minute}:00`)
        }
      })
      results.append(button)
    }
  } catch (error) { results.textContent = `Search failed: ${error.message}` }
})

async function saveEventDates(info) {
  if (info.jsEvent?.type === 'touchcancel') {
    info.revert()
    return
  }
  if (info.event.extendedProps.recurring) {
    if (historyBusy) { info.revert(); status.textContent = 'Wait for the current event change to finish.'; return }
    chooseRecurrenceScope(info.event, info)
    return
  }
  if (historyBusy) { info.revert(); status.textContent = 'Wait for the current event change to finish.'; return }
  historyBusy = true; updateHistoryButtons()
  try {
    const event = info.event
    const doc = parseCalendar(event.extendedProps.data)
    const item = doc.getFirstSubcomponent('vevent')
    const sequence = item.getFirstPropertyValue('sequence')
    item.updatePropertyWithValue('sequence', Number.isInteger(sequence) && sequence >= 0 ? sequence + 1 : 1)
    item.updatePropertyWithValue('dtstamp', ICAL.Time.fromJSDate(new Date(), true))
    item.updatePropertyWithValue('last-modified', ICAL.Time.fromJSDate(new Date(), true))
    item.removeAllProperties('duration')
    // Updating the value keeps its existing parameters, including any old TZID.
    item.updatePropertyWithValue('dtstart', ICAL.Time.fromJSDate(event.start, true)).removeParameter('tzid')
    item.updatePropertyWithValue('dtend', ICAL.Time.fromJSDate(event.end, true)).removeParameter('tzid')
    status.textContent = await saveEditedEvent(event, event.extendedProps.collection, doc.toString())
    refreshCalendars()
  } catch (error) {
    info.revert()
    status.textContent = `Could not update event: ${error.message}. Refresh and try again.`
  } finally { historyBusy = false; updateHistoryButtons() }
}

function escapeXml(value) {
  return value.replace(/[<>&"']/g, char => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', '"': '&quot;', "'": '&apos;' })[char])
}

function newId() {
  if (crypto.randomUUID) return crypto.randomUUID()
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}

function calendarNameBody(name) {
  return `<d:set><d:prop><d:displayname>${escapeXml(name)}</d:displayname></d:prop></d:set>`
}

async function writeCalendarName(draft, creating) {
  const body = calendarNameBody(draft.name)
  const response = await request(draft.href, {
    method: creating ? 'MKCALENDAR' : 'PROPPATCH', headers: { 'Content-Type': 'application/xml' },
    body: creating ? `<c:mkcalendar xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">${body}</c:mkcalendar>`
      : `<d:propertyupdate xmlns:d="DAV:">${body}</d:propertyupdate>`, syncing: true,
  })
  if (creating) return
  const xml = new DOMParser().parseFromString(await response.text(), 'application/xml')
  const propertyStatus = elements(xml, dav, 'propstat').find(item => elements(item, dav, 'displayname').length)
  const code = propertyStatus && elements(propertyStatus, dav, 'status')[0]?.textContent
  if (!code || !/\s2\d\d\s/.test(code)) throw new Error('The server did not accept the calendar name.')
}

async function syncCalendarChange(draft, current) {
  await loadCalendars()
  if (!current()) return
  const remote = serverCollections.find(item => item.href === draft.href)
  if (remote?.name !== draft.name) {
    const compatible = remote ? remote.name === draft.before || remote.name === draft.attemptedName : draft.before === null
    if (!compatible) {
      await keepPendingEvent({ ...draft, conflict: true })
      renderCollections(serverCollections)
      return
    }
    await keepPendingEvent({ ...draft, attemptedName: draft.name })
    if (!current()) return
    await writeCalendarName(draft, !remote)
    await loadCalendars()
    if (!current()) return
  }
  if (offlineSnapshot) {
    const saved = serverCollections.find(item => item.href === draft.href)
    if (saved) {
      offlineSnapshot.calendars = [...offlineSnapshot.calendars.filter(item => item.href !== draft.href), saved]
      if (!offlineSnapshot.records.has(draft.href)) offlineSnapshot.records.set(draft.href, [])
      await saveOfflineCalendar(draft.account, offlineSnapshot)
    }
  }
  await forgetPendingEvent(draft)
  if (!current()) return
  renderCollections(serverCollections)
  refreshCalendars()
}

async function queueCalendarName(href, name, before) {
  if (href === uploadingEvent) throw new Error('This calendar is syncing. Try again in a moment.')
  const existing = pendingEvents.find(draft => draft.kind === 'calendar' && draft.href === href)
  if (existing?.conflict) throw new Error('Discard the conflicting offline change before renaming this calendar.')
  if (existing && name === existing.before && existing.attemptedName === undefined) await forgetPendingEvent(existing)
  else if (existing || name !== before) {
    await keepPendingEvent(existing ? { ...existing, name } : { kind: 'calendar', account: historyAccount(), href, name, before })
  }
  renderCollections(serverCollections)
  refreshCalendars()
  if (connection === 'online') scheduleOfflineSync()
}

function exportCachedCalendar(collection, records) {
  const result = new ICAL.Component('vcalendar')
  result.addPropertyWithValue('version', '2.0')
  result.addPropertyWithValue('prodid', '-//Life Timeline//EN')
  result.addPropertyWithValue('x-wr-calname', collection.name)
  const timezones = new Set()
  for (const { data } of visibleEventRecords(collection.href, records)) {
    const source = parseCalendar(data)
    for (const zone of source.getAllSubcomponents('vtimezone')) {
      const id = zone.getFirstPropertyValue('tzid')
      if (timezones.has(id)) continue
      result.addSubcomponent(zone)
      timezones.add(id)
    }
    for (const event of source.getAllSubcomponents('vevent')) result.addSubcomponent(event)
  }
  return result.toString()
}

function renderSettingsCalendars() {
  const list = $('#settings-calendars')
  list.replaceChildren()
  for (const collection of collections) {
    const row = document.createElement('form')
    row.className = 'settings-calendar-row'
    const name = document.createElement('input')
    name.value = collection.name
    name.required = true
    name.maxLength = 120
    name.setAttribute('aria-label', `Name of ${collection.name}`)
    const rename = document.createElement('button')
    rename.type = 'submit'
    rename.textContent = 'Rename'
    const exportButton = document.createElement('button')
    exportButton.type = 'button'
    exportButton.textContent = 'Export .ics'
    exportButton.addEventListener('click', async () => {
      exportButton.disabled = true
      try {
        const filename = `${collection.name.replace(/[\\/\x00-\x1f]/g, '_')}.ics`
        const hasPending = pendingEvents.some(draft => draft.collection === collection.href)
        const records = offlineSnapshot?.records.get(collection.href)
        let data
        if (connection === 'online' && !collection.localOnly) {
          try {
            data = hasPending ? exportCachedCalendar(collection, await loadEventRecords(collection.href)) : await (await request(collection.href)).text()
          } catch (error) {
            if (!error.unavailable) throw error
          }
        }
        if (data === undefined) {
          if (!records && !collection.localOnly) throw new Error('Open Calendar while connected to save a copy first.')
          data = exportCachedCalendar(collection, records ?? [])
        }
        AndroidTimeline.exportCalendar(filename, data)
        settingsMessage.textContent = 'Choose where to save the calendar export.'
      } catch (error) {
        settingsMessage.textContent = `Export failed. ${error.message}`
      } finally {
        exportButton.disabled = false
      }
    })
    row.addEventListener('submit', async event => {
      event.preventDefault()
      const newName = name.value.trim()
      if (!newName) { name.setCustomValidity('Enter a calendar name.'); name.reportValidity(); return }
      name.setCustomValidity('')
      rename.disabled = true
      try {
        await queueCalendarName(collection.href, newName, collection.name)
        settingsMessage.textContent = 'Calendar name saved. It will sync automatically.'
      } catch (error) {
        settingsMessage.textContent = `Rename failed. ${error.message}`
      } finally {
        rename.disabled = false
      }
    })
    name.addEventListener('input', () => name.setCustomValidity(''))
    row.append(name, rename, exportButton)
    const conflict = pendingEvents.find(draft => draft.kind === 'calendar' && draft.href === collection.href && draft.conflict)
    if (conflict?.before) {
      const discard = document.createElement('button')
      discard.type = 'button'
      discard.textContent = 'Discard offline name'
      discard.addEventListener('click', async () => {
        try {
          await forgetPendingEvent(conflict)
          renderCollections(serverCollections)
        } catch (error) { settingsMessage.textContent = error.message }
      })
      row.append(discard)
    }
    list.append(row)
  }
}

$('#open-settings').addEventListener('click', () => {
  draftThemeColors.clear()
  preferencesForm.elements.theme.value = preferences.theme
  updateThemeColorControls()
  preferencesForm.elements.firstDay.value = String(preferences.firstDay)
  preferencesForm.elements.hourCycle.value = preferences.hourCycle
  preferencesForm.elements.weekends.checked = preferences.weekends
  preferencesForm.elements.eventColors.checked = preferences.eventColors
  $('#caldav-url').value = auth ? historyAccount() : ''
  settingsMessage.textContent = ''
  renderSettingsCalendars()
  renderNavigationApps()
  settings.showModal()
})
$('#close-settings').addEventListener('click', () => settings.close())
function updateThemeColorControls() {
  const theme = preferencesForm.elements.theme.value
  const color = draftThemeColors.has(theme)
    ? draftThemeColors.get(theme) ?? themeDefaults[theme]
    : themeAccent({ theme, themeColors: preferences.themeColors })
  preferencesForm.elements.themeColorPicker.value = color
  preferencesForm.elements.themeColorHex.value = color
  preferencesForm.elements.themeColorHex.setCustomValidity('')
}

preferencesForm.elements.theme.addEventListener('change', updateThemeColorControls)
preferencesForm.elements.themeColorPicker.addEventListener('input', event => {
  const color = event.target.value.toLowerCase()
  draftThemeColors.set(preferencesForm.elements.theme.value, color)
  preferencesForm.elements.themeColorHex.value = color
  preferencesForm.elements.themeColorHex.setCustomValidity('')
})
preferencesForm.elements.themeColorHex.addEventListener('input', event => {
  const color = normalizeAccent(event.target.value.trim())
  event.target.setCustomValidity(color ? '' : 'Enter a hex color in the form #RRGGBB.')
  if (color && event.target.validity.valid) {
    draftThemeColors.set(preferencesForm.elements.theme.value, color)
    preferencesForm.elements.themeColorPicker.value = color
  }
})
$('#reset-theme-color').addEventListener('click', () => {
  draftThemeColors.set(preferencesForm.elements.theme.value, null)
  updateThemeColorControls()
})
preferencesForm.addEventListener('submit', event => {
  event.preventDefault()
  const accent = readAccentSettings()
  for (const [theme, color] of draftThemeColors) {
    if (color) accent.themeColors[theme] = color
    else delete accent.themeColors[theme]
  }
  draftThemeColors.clear()
  preferences = {
    ...accent,
    theme: preferencesForm.elements.theme.value,
    firstDay: Number(preferencesForm.elements.firstDay.value),
    hourCycle: preferencesForm.elements.hourCycle.value,
    weekends: preferencesForm.elements.weekends.checked,
    eventColors: preferencesForm.elements.eventColors.checked
  }
  localStorage.setItem(calendarPreferencesKey, JSON.stringify(preferences))
  applyCalendarAccent()
  calendarSwipe.refreshPreviews()
  monthSwipe.refreshPreviews()
  calendar.setOption('firstDay', preferences.firstDay)
  monthPreview.setOption('firstDay', preferences.firstDay)
  updateMonthPreview()
  calendar.setOption('weekends', preferences.weekends)
  calendar.setOption('eventTimeFormat', { hour: 'numeric', minute: '2-digit', hour12: preferences.hourCycle === '12' })
  calendar.setOption('slotLabelFormat', { hour: 'numeric', minute: '2-digit', hour12: preferences.hourCycle === '12' })
  refreshCalendars()
  settingsMessage.textContent = 'Display settings saved in this browser.'
})
$('#sync-existing-colors').addEventListener('click', async event => {
  if (historyBusy) { settingsMessage.textContent = 'Wait for the current event change to finish.'; return }
  historyBusy = true; updateHistoryButtons()
  const button = event.currentTarget
  button.disabled = true
  let updated = 0, failed = 0, historyWarnings = 0
  try {
    settingsMessage.textContent = 'Finding colored events…'
    const events = await getEvents(null, true)
    for (const event of events) {
      const { collection, data, deletion } = event.extendedProps
      try {
        const doc = parseCalendar(data)
        let changed = false
        for (const item of doc.getAllSubcomponents('vevent')) {
          if (item.hasProperty('x-onecal-categoryid')) continue
          const color = normalizeEventColor(item.getFirstPropertyValue('color'))
          if (!color) continue
          const properties = oneCalendarColorChanges(color)
          item.updatePropertyWithValue('x-onecal-categoryid', properties['x-onecal-categoryid'])
          item.updatePropertyWithValue('x-rustical-onecal-categoryid', properties['x-rustical-onecal-categoryid'])
          const sequence = item.getFirstPropertyValue('sequence')
          item.updatePropertyWithValue('sequence', Number.isInteger(sequence) && sequence >= 0 ? sequence + 1 : 1)
          item.updatePropertyWithValue('dtstamp', ICAL.Time.fromJSDate(new Date(), true))
          item.updatePropertyWithValue('last-modified', ICAL.Time.fromJSDate(new Date(), true))
          changed = true
        }
        if (!changed) continue
        if (deletion) continue
        if ((await saveEventChange(event.extendedProps, collection, doc.toString())).message) historyWarnings++
        updated++
        settingsMessage.textContent = `Updated ${updated} calendar item${updated === 1 ? '' : 's'}…`
      } catch (error) { failed++; console.error('Unable to sync an event color', error) }
    }
    refreshCalendars()
    settingsMessage.textContent = `Updated ${updated} calendar item${updated === 1 ? '' : 's'}.${failed ? ` ${failed} could not be updated; refresh and try again.` : ''}${historyWarnings ? ' Some updates could not be added to undo history.' : ''} Changes synchronize automatically when RustiCal is reachable.`
  } catch (error) { settingsMessage.textContent = `Color sync failed: ${error.message}` }
  finally { button.disabled = false; historyBusy = false; updateHistoryButtons() }
})

$('#create-calendar-form').addEventListener('submit', async event => {
  event.preventDefault()
  const name = event.target.elements.name.value.trim()
  if (!name) { event.target.elements.name.setCustomValidity('Enter a calendar name.'); event.target.elements.name.reportValidity(); return }
  const button = event.target.querySelector('button')
  button.disabled = true
  try {
    const href = `/caldav/principal/${encodeURIComponent(auth.username)}/${newId()}/`
    await queueCalendarName(href, name, null)
    event.target.reset()
    settingsMessage.textContent = 'Calendar saved. It will sync automatically.'
  } catch (error) {
    settingsMessage.textContent = `Creation failed. ${error.message}`
  } finally {
    button.disabled = false
  }
})
$('#create-calendar-form').elements.name.addEventListener('input', event => event.target.setCustomValidity(''))

function nativeDateValue(date) {
  const shifted = new Date(date.getTime() - date.getTimezoneOffset() * 60000)
  return shifted.toISOString().slice(0, 10)
}

function displayDateTime(date) {
  const pad = number => String(number).padStart(2, '0')
  return `${pad(date.getDate())}.${pad(date.getMonth() + 1)}.${date.getFullYear()} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

function parseDateTime(value) {
  const match = /^(\d{2})\.(\d{2})\.(\d{4}) (\d{2}):(\d{2})$/.exec(value.trim())
  if (!match) return null
  const [, day, month, year, hour, minute] = match.map(Number)
  if (year < 1) return null
  const date = new Date(0)
  date.setFullYear(year, month - 1, day)
  date.setHours(hour, minute, 0, 0)
  if (date.getFullYear() !== year || date.getMonth() !== month - 1 || date.getDate() !== day || date.getHours() !== hour || date.getMinutes() !== minute) return null
  return date
}

function eventDateTime(name) {
  return parseDateTime(`${form.elements[`${name}Date`].value} ${form.elements.allDay.checked ? '00:00' : form.elements[`${name}Time`].value}`)
}

let previousStart = null

function startDateChanged() {
  const start = eventDateTime('start')
  if (!start) return
  const currentEnd = eventDateTime('end')
  const end = form.elements.allDay.checked ? adjustedAllDayEnd(previousStart, start, currentEnd) : adjustedEndForStart(previousStart, start, currentEnd)
  if (end) {
    form.elements.endDate.value = displayDateTime(end).slice(0, 10)
    form.elements.endTime.value = displayDateTime(end).slice(11)
    form.elements.endPicker.value = nativeDateValue(end)
    form.elements.endDate.setCustomValidity('')
    form.elements.endTime.setCustomValidity('')
  }
  previousStart = start
}

for (const name of ['start', 'end']) {
  const dateInput = form.elements[`${name}Date`]
  const timeInput = form.elements[`${name}Time`]
  const picker = form.elements[`${name}Picker`]
  dateInput.addEventListener('input', () => {
    dateInput.setCustomValidity('')
    const date = parseDateTime(`${dateInput.value} 00:00`)
    picker.value = date ? nativeDateValue(date) : ''
  })
  dateInput.addEventListener('change', () => { if (name === 'start') startDateChanged() })
  timeInput.addEventListener('input', () => {
    timeInput.setCustomValidity('')
    if (name === 'start') previousStart = eventDateTime('start') || previousStart
  })
  picker.addEventListener('change', () => {
    if (!picker.value) return
    const [year, month, day] = picker.value.split('-')
    dateInput.value = `${day}.${month}.${year}`
    dateInput.setCustomValidity('')
    if (name === 'start') startDateChanged()
  })
}

const clockDialog = $('#clock-dialog')
const clockFace = $('#clock-face')
let clockTarget, clockDate, clockStage

function renderClock() {
  const hours = clockDate.getHours(), minutes = clockDate.getMinutes()
  $('#clock-hours').textContent = String(hours).padStart(2, '0')
  $('#clock-minutes').textContent = String(minutes).padStart(2, '0')
  $('#clock-hours').classList.toggle('clock-active', clockStage === 'hours')
  $('#clock-minutes').classList.toggle('clock-active', clockStage === 'minutes')
  $('#clock-hours').setAttribute('aria-pressed', String(clockStage === 'hours'))
  $('#clock-minutes').setAttribute('aria-pressed', String(clockStage === 'minutes'))
  $('#clock-minute-input').value = minutes
  $('#clock-instructions').textContent = clockStage === 'hours' ? 'Choose an hour' : 'Choose minutes, or enter an exact minute below'
  clockFace.setAttribute('aria-label', clockStage === 'hours' ? 'Choose hour' : 'Choose minutes')
  clockFace.replaceChildren()
  const values = clockStage === 'hours' ? Array.from({ length: 24 }, (_, i) => i) : Array.from({ length: 12 }, (_, i) => i * 5)
  for (const value of values) {
    const button = document.createElement('button')
    const index = clockStage === 'hours' ? value % 12 : value / 5
    const angle = index * Math.PI / 6
    const radius = clockStage === 'hours' && value >= 1 && value <= 12 ? 39 : clockStage === 'hours' ? 25 : 39
    button.type = 'button'
    button.className = 'clock-number'
    button.style.left = `${50 + radius * Math.sin(angle)}%`
    button.style.top = `${50 - radius * Math.cos(angle)}%`
    button.textContent = String(value).padStart(2, '0')
    const selected = clockStage === 'hours' ? value === hours : value === minutes
    button.classList.toggle('clock-selected', selected)
    button.setAttribute('aria-pressed', String(selected))
    button.setAttribute('aria-label', clockStage === 'hours' ? `${value} hours` : `${value} minutes`)
    button.addEventListener('click', () => {
      if (clockStage === 'hours') { clockDate.setHours(value); clockStage = 'minutes' }
      else clockDate.setMinutes(value)
      renderClock()
    })
    clockFace.append(button)
  }
}

function openClock(target, date) {
  clockTarget = target
  clockDate = date
  clockStage = 'hours'
  $('#clock-title').textContent = `Choose ${clockTarget} time`
  renderClock()
  clockDialog.showModal()
}
for (const button of document.querySelectorAll('.open-clock')) {
  button.addEventListener('click', () => {
    const target = button.dataset.clockFor
    const input = form.elements[`${target}Time`]
    const date = parseDateTime(`01.01.2000 ${input.value}`) || new Date(2000, 0, 1, 0, 0)
    input.setCustomValidity('')
    openClock(target, date)
  })
}
$('#clock-hours').addEventListener('click', () => { clockStage = 'hours'; renderClock() })
$('#clock-minutes').addEventListener('click', () => { clockStage = 'minutes'; renderClock() })
$('#clock-minute-input').addEventListener('input', event => {
  if (event.target.value !== '' && event.target.validity.valid) {
    clockDate.setMinutes(Number(event.target.value))
    $('#clock-minutes').textContent = String(clockDate.getMinutes()).padStart(2, '0')
  }
})
$('#clock-cancel').addEventListener('click', () => clockDialog.close())
$('#clock-apply').addEventListener('click', () => {
  const minuteInput = $('#clock-minute-input')
  if (minuteInput.value === '' || !minuteInput.reportValidity()) { minuteInput.focus(); return }
  clockDate.setMinutes(Number(minuteInput.value))
  const input = form.elements[`${clockTarget}Time`]
  input.value = displayDateTime(clockDate).slice(11)
  input.setCustomValidity('')
  if (clockTarget === 'start') previousStart = eventDateTime('start') || previousStart
  clockDialog.close()
})

let eventColorChanged = false
let eventColorCleared = false
let recurrenceChanged = false
let originalSeriesStart = null
let originalSeriesEnd = null
let seriesHasExceptions = false
let seriesTimezoneRestricted = false
let seriesFloating = false
let originalSeriesAllDay = false

function updateRecurrenceControls() {
  const enabled = form.elements.repeatEnabled.checked
  const custom = form.elements.recurrence.value === 'custom'
  const end = form.elements.repeatEnd.value
  $('#recurrence-details').hidden = !enabled
  $('#repeat-until-label').hidden = end !== 'date' || custom
  $('#repeat-count-label').hidden = end !== 'count' || custom
  form.elements.recurrence.disabled = !enabled
  form.elements.repeatInterval.disabled = !enabled || custom
  form.elements.repeatEnd.disabled = !enabled || custom
  form.elements.repeatUntil.disabled = !enabled || custom || end !== 'date'
  form.elements.repeatUntil.required = enabled && !custom && end === 'date'
  form.elements.repeatCount.disabled = !enabled || custom || end !== 'count'
  form.elements.repeatCount.required = enabled && !custom && end === 'count'
  $('#recurrence-note').textContent = custom
    ? 'This series has a custom recurrence rule. It will be preserved unless you choose another frequency.'
    : selectedEvent?.extendedProps.recurring ? 'Changes apply to the entire series.' : ''
}
for (const name of ['repeatEnabled', 'recurrence', 'repeatInterval', 'repeatEnd', 'repeatUntil', 'repeatCount']) {
  form.elements[name].addEventListener('change', () => { recurrenceChanged = true; updateRecurrenceControls() })
}

form.elements.eventColor.addEventListener('input', () => { eventColorChanged = true; eventColorCleared = false })
$('#reset-event-color').addEventListener('click', () => {
  form.elements.eventColor.value = themeAccent(preferences)
  eventColorChanged = true
  eventColorCleared = true
})

function updateAllDayControls() {
  const allDay = form.elements.allDay.checked
  for (const element of form.querySelectorAll('.event-time')) element.hidden = allDay
  for (const name of ['startTime', 'endTime']) form.elements[name].disabled = allDay
  previousStart = eventDateTime('start')
}
form.elements.allDay.addEventListener('change', updateAllDayControls)

let copyDraft = null
const eventOptions = $('#event-options')
$('#event-menu-copy').addEventListener('click', () => {
  const event = selectedEvent
  if (!event) return
  eventOptions.open = false
  editor.close()
  pendingScope = null
  openEditor(event, undefined, null, false, true)
})
$('#event-menu-timer').addEventListener('click', async event => {
  eventOptions.open = false
  const selected = selectedEvent
  if (!selected?.start) return
  if (selected.start.getTime() <= Date.now()) {
    $('#editor-error').textContent = 'The event must start in the future to start a timer.'
    return
  }
  const button = event.currentTarget
  button.disabled = true
  try {
    await request('/api/desktop-timer', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ start: selected.start.toISOString(), message: selected.title })
    })
    $('#editor-error').textContent = ''
    status.textContent = `Timer started for ${selected.title}.`
    editor.close()
  } catch (error) { $('#editor-error').textContent = `Could not start the desktop timer. ${error.message}` }
  finally { button.disabled = false }
})
editor.addEventListener('click', event => {
  if (!eventOptions.open || eventOptions.contains(event.target)) return
  event.preventDefault()
  event.stopPropagation()
  eventOptions.open = false
}, { capture: true })

let pendingScope = null
let pendingScopedEvent = null
let pendingDrag = null
const scopeDialog = $('#recurrence-scope-dialog')
const scopeForm = $('#recurrence-scope-form')
function chooseRecurrenceScope(event, drag = null) {
  pendingScopedEvent = event
  pendingDrag = drag
  scopeForm.reset()
  const originalDate = drag ? drag.oldEvent.start : event.start
  scopeForm.elements.from.value = nativeDateValue(originalDate)
  scopeForm.elements.to.value = nativeDateValue(originalDate)
  $('#scope-series').hidden = Boolean(drag)
  scopeForm.elements.scope.value = 'one'
  $('#recurrence-scope-title').textContent = drag ? 'Apply time change to' : 'Apply changes to'
  scopeForm.querySelector('button[type=submit]').textContent = drag ? 'Apply' : 'Continue'
  $('#scope-dates').hidden = true
  $('#scope-error').textContent = ''
  scopeDialog.showModal()
}
scopeForm.addEventListener('change', () => { $('#scope-dates').hidden = scopeForm.elements.scope.value !== 'range' })
$('#scope-cancel').addEventListener('click', () => scopeDialog.close())
scopeDialog.addEventListener('close', () => {
  if (pendingDrag) { pendingDrag.revert(); pendingDrag = null }
})
scopeForm.addEventListener('submit', event => {
  event.preventDefault()
  const scope = scopeForm.elements.scope.value
  const from = scopeForm.elements.from.value, to = scopeForm.elements.to.value
  if (scope === 'range' && (!from || !to || from > to)) { $('#scope-error').textContent = 'Choose a valid date range.'; return }
  const drag = pendingDrag
  pendingDrag = null
  pendingScope = scope === 'series' ? null : { scope, from, to }
  scopeDialog.close()
  if (drag) saveRecurringDrag(drag, pendingScope)
  else openEditor(pendingScopedEvent)
})

async function saveRecurringDrag(info, scope) {
  if (historyBusy) { info.revert(); status.textContent = 'Wait for the current event change to finish.'; return }
  historyBusy = true; updateHistoryButtons()
  try {
    const event = info.event
    const doc = parseCalendar(event.extendedProps.data)
    applyScopedRecurrence(doc, { ...scope, occurrenceId: event.extendedProps.occurrenceId, originalStart: info.oldEvent.start, originalEnd: info.oldEvent.end, start: event.start, end: event.end, allDay: event.allDay, changes: {} })
    status.textContent = await saveEditedEvent(event, event.extendedProps.collection, doc.toString())
    refreshCalendars()
  } catch (error) {
    info.revert()
    status.textContent = `Could not update recurring event: ${error.message}`
  } finally { historyBusy = false; updateHistoryButtons() }
}

function openEditor(event, date = new Date(), selectedEnd = null, selectedAllDay = false, copying = false) {
  setSidebarOpen(false)
  if (!auth) {
    login.showModal()
    return
  }
  if (!collections.length) return
  copyDraft = copying ? { data: event.extendedProps.data, uid: newId() } : null
  selectedEvent = event
  if (!event?.extendedProps.recurring) pendingScope = null
  form.reset(); $('#editor-error').textContent = ''
  eventColorChanged = false
  eventColorCleared = false
  recurrenceChanged = false
  originalSeriesStart = null; originalSeriesEnd = null
  seriesHasExceptions = false; seriesTimezoneRestricted = false; seriesFloating = false; originalSeriesAllDay = false
  form.elements.eventColor.value = themeAccent(preferences)
  $('#editor-title').textContent = event ? 'Edit event' : 'New event'
  const source = event?.extendedProps
  $('#delete-event').hidden = !event || Boolean(source.conflict)
  $('#event-menu-timer').hidden = connection !== 'online' || Boolean(source?.pending)
  $('#editor-pending').hidden = !source?.pending || copying
  const conflictMessage = source?.deletion
    ? 'The server version changed before this deletion could sync. Discard the offline deletion before editing or deleting the current event.'
    : 'The server version changed. Use Copy event to keep your changes separately, or discard the offline changes to show the server version.'
  $('#editor-pending').textContent = source?.conflict ? conflictMessage : 'Saved on this phone. Waiting to sync.'
  $('#discard-offline-edit').hidden = !source?.conflict || copying
  eventOptions.open = false
  eventOptions.hidden = !event || copying
  $('#event-menu-copy').textContent = event?.extendedProps.recurring ? '⧉ Copy event series' : '⧉ Copy event'
  let start = event?.start || date
  const allDay = event ? event.allDay : selectedAllDay
  form.elements.allDay.checked = allDay
  let end = event?.end || selectedEnd || (allDay ? addCalendarDays(start, 1) : new Date(start.getTime() + 3600000))
  if (event?.extendedProps.recurring && !pendingScope) {
    const doc = parseCalendar(event.extendedProps.data)
    const master = doc.getAllSubcomponents('vevent').find(item => !item.hasProperty('recurrence-id'))
    const series = new ICAL.Event(master)
    start = series.startDate.toJSDate(); end = series.endDate.toJSDate()
    originalSeriesStart = start.getTime(); originalSeriesEnd = end.getTime(); originalSeriesAllDay = allDay
    seriesHasExceptions = doc.getAllSubcomponents('vevent').length > 1 || master.hasProperty('exdate') || master.hasProperty('rdate') || master.getAllProperties('rrule').length !== 1
    const dtstart = master.getFirstProperty('dtstart')
    seriesTimezoneRestricted = Boolean(dtstart.getParameter('tzid'))
    seriesFloating = series.startDate.zone.tzid !== 'UTC' && !seriesTimezoneRestricted
    const rule = master.getFirstPropertyValue('rrule')?.toString() || ''
    const parsed = simpleRecurrence(rule)
    form.elements.repeatEnabled.checked = true
    form.elements.recurrence.value = parsed ? parsed.frequency : 'custom'
    if (parsed) {
      form.elements.repeatInterval.value = parsed.interval
      form.elements.repeatCount.value = parsed.count
      form.elements.repeatEnd.value = parsed.count ? 'count' : parsed.until ? 'date' : 'never'
      if (parsed.until) form.elements.repeatUntil.value = nativeDateValue(master.getFirstPropertyValue('rrule').until.toJSDate())
    }
    $('#editor-title').textContent = 'Edit event series'
  }
  $('#recurrence-fieldset').hidden = Boolean(pendingScope)
  form.elements.allDay.disabled = Boolean(pendingScope)
  if (pendingScope) $('#editor-title').textContent = 'Edit recurring event'
  updateRecurrenceControls()
  if (allDay) end = addCalendarDays(end, -1)
  form.elements.startDate.value = displayDateTime(start).slice(0, 10)
  form.elements.startTime.value = displayDateTime(start).slice(11)
  form.elements.endDate.value = displayDateTime(end).slice(0, 10)
  form.elements.endTime.value = displayDateTime(end).slice(11)
  form.elements.startPicker.value = nativeDateValue(start)
  form.elements.endPicker.value = nativeDateValue(end)
  updateAllDayControls()
  for (const name of ['startDate', 'startTime', 'endDate', 'endTime']) form.elements[name].setCustomValidity('')
  if (event) {
    const component = parseCalendar(event.extendedProps.data).getFirstSubcomponent('vevent')
    const source = pendingScope ? event.extendedProps : null
    const color = source ? source.eventColor : componentColor(component)
    form.elements.eventColor.value = normalizeEventColor(color) || form.elements.eventColor.value
    form.elements.summary.value = source ? event.title : component.getFirstPropertyValue('summary') || ''
    form.elements.location.value = source ? source.location : component.getFirstPropertyValue('location') || ''
    form.elements.description.value = source ? source.description : component.getFirstPropertyValue('description') || ''
    form.elements.calendar.value = event.extendedProps.collection
  }
  if (copying) {
    copyDraft.start = eventDateTime('start')
    const displayedEnd = eventDateTime('end')
    copyDraft.end = form.elements.allDay.checked ? addCalendarDays(displayedEnd, 1) : displayedEnd
    copyDraft.allDay = form.elements.allDay.checked
    copyDraft.fields = Object.fromEntries(['summary', 'location', 'description'].map(name => [name, form.elements[name].value]))
    selectedEvent = null
    $('#editor-title').textContent = event.extendedProps.recurring ? 'Copy event series' : 'Copy event'
    $('#delete-event').hidden = true
  }
  form.elements.calendar.disabled = Boolean(event) && !copying
  updateDirectionsButton()
  editor.showModal()
}

form.addEventListener('submit', async event => {
  event.preventDefault()
  const start = eventDateTime('start'), displayedEnd = eventDateTime('end')
  const allDay = form.elements.allDay.checked
  const end = allDay && displayedEnd ? addCalendarDays(displayedEnd, 1) : displayedEnd
  if (!start || !end) { $('#editor-error').textContent = allDay ? 'Enter valid dates as DD.MM.YYYY.' : 'Enter a valid date and time as DD.MM.YYYY HH:MM.'; return }
  if (end <= start) { $('#editor-error').textContent = 'The end must be after the start.'; return }
  const copyDatesChanged = Boolean(copyDraft && (start.getTime() !== copyDraft.start.getTime() || end.getTime() !== copyDraft.end.getTime() || allDay !== copyDraft.allDay))
  const seriesDatesChanged = originalSeriesStart !== null && (copyDraft ? copyDatesChanged : start.getTime() !== originalSeriesStart || end.getTime() !== originalSeriesEnd || allDay !== originalSeriesAllDay)
  if (originalSeriesStart !== null && allDay !== originalSeriesAllDay && !recurrenceChanged) {
    $('#editor-error').textContent = 'Change the repetition settings when converting a series between timed and all-day.'; return
  }
  if (seriesHasExceptions && (seriesDatesChanged || recurrenceChanged)) {
    $('#editor-error').textContent = 'This series has exceptions or additional recurrence dates. Edit its schedule in a CalDAV client to preserve them.'; return
  }
  if (seriesTimezoneRestricted && seriesDatesChanged) {
    $('#editor-error').textContent = 'Edit the schedule of this time-zone-based series in a CalDAV client to preserve its time zone.'; return
  }
  if (historyBusy) { $('#editor-error').textContent = 'Wait for the current event change to finish.'; return }
  if (selectedEvent?.extendedProps.deletion) {
    $('#editor-error').textContent = 'Discard the offline deletion before making changes to this event.'
    return
  }
  if (selectedEvent && !selectedEvent.extendedProps.pending && !selectedEvent.extendedProps.etag) {
    $('#editor-error').textContent = 'The server did not provide an event version.'
    return
  }
  historyBusy = true; updateHistoryButtons()
  try {
    const doc = copyDraft ? copyEventCalendar(copyDraft.data, copyDraft.uid) : selectedEvent ? parseCalendar(selectedEvent.extendedProps.data) : new ICAL.Component(['vcalendar', [], []])
    if (pendingScope) {
      const changes = {}
      for (const name of ['summary', 'location', 'description']) {
        const original = name === 'summary' ? selectedEvent.title : selectedEvent.extendedProps[name]
        if (form.elements[name].value !== original) changes[name] = form.elements[name].value
      }
      if (eventColorChanged) Object.assign(changes, oneCalendarColorChanges(eventColorCleared ? null : form.elements.eventColor.value))
      applyScopedRecurrence(doc, { ...pendingScope, occurrenceId: selectedEvent.extendedProps.occurrenceId, originalStart: selectedEvent.start, originalEnd: selectedEvent.end, start, end, allDay, changes })
      const message = await saveEditedEvent(selectedEvent, form.elements.calendar.value, doc.toString())
      editor.close(); refreshCalendars(); status.textContent = message
      return
    }
    let item = doc.getFirstSubcomponent('vevent')
    if (!item) {
      doc.addPropertyWithValue('version', '2.0'); doc.addPropertyWithValue('prodid', '-//Standalone Calendar//EN')
      item = new ICAL.Component('vevent'); doc.addSubcomponent(item)
      item.addPropertyWithValue('uid', newId()); item.addPropertyWithValue('dtstamp', ICAL.Time.fromJSDate(new Date(), true))
    } else if (!copyDraft) {
      const sequence = item.getFirstPropertyValue('sequence')
      item.updatePropertyWithValue('sequence', Number.isInteger(sequence) && sequence >= 0 ? sequence + 1 : 1)
      item.updatePropertyWithValue('dtstamp', ICAL.Time.fromJSDate(new Date(), true))
    }
    item.updatePropertyWithValue('last-modified', ICAL.Time.fromJSDate(new Date(), true))
    for (const name of ['summary', 'location', 'description']) {
      if (!copyDraft || form.elements[name].value !== copyDraft.fields[name]) item.updatePropertyWithValue(name, form.elements[name].value)
    }
    if (eventColorChanged) {
      for (const [name, value] of Object.entries(oneCalendarColorChanges(eventColorCleared ? null : form.elements.eventColor.value))) {
        if (value) item.updatePropertyWithValue(name, value)
        else item.removeAllProperties(name)
      }
    }
    if (copyDraft ? copyDatesChanged : originalSeriesStart === null || seriesDatesChanged) {
      item.removeAllProperties('duration')
      const floating = seriesFloating || (!selectedEvent && form.elements.repeatEnabled.checked)
      item.removeAllProperties('dtstart'); item.removeAllProperties('dtend')
      const icalDate = date => ICAL.Time.fromData({ year: date.getFullYear(), month: date.getMonth() + 1, day: date.getDate(), isDate: true })
      item.addPropertyWithValue('dtstart', allDay ? icalDate(start) : ICAL.Time.fromJSDate(start, !floating))
      item.addPropertyWithValue('dtend', allDay ? icalDate(end) : ICAL.Time.fromJSDate(end, !floating))
    }
    if (recurrenceChanged && (!form.elements.repeatEnabled.checked || form.elements.recurrence.value !== 'custom')) {
      item.removeAllProperties('rrule')
      const frequency = form.elements.recurrence.value
      if (form.elements.repeatEnabled.checked) {
        const interval = Number(form.elements.repeatInterval.value)
        const count = form.elements.repeatEnd.value === 'count' ? Number(form.elements.repeatCount.value) : null
        if (!Number.isInteger(interval) || interval < 1 || interval > 999 || (count !== null && (!Number.isInteger(count) || count < 1 || count > 99999))) throw new Error('Enter a valid recurrence interval and occurrence count')
        const rule = { freq: frequency, interval }
        if (count !== null) rule.count = count
        if (form.elements.repeatEnd.value === 'date') {
          const untilValue = form.elements.repeatUntil.value
          if (!untilValue || untilValue < nativeDateValue(start)) throw new Error('The repetition end date must be on or after the start date')
          if (seriesTimezoneRestricted) throw new Error('Edit the end date of this time-zone-based series in a CalDAV client')
          const [year, month, day] = untilValue.split('-').map(Number)
          const endOfDay = new Date(year, month - 1, day, 23, 59, 59)
          const floating = seriesFloating || (!selectedEvent && form.elements.repeatEnabled.checked)
          rule.until = allDay ? ICAL.Time.fromData({ year, month, day, isDate: true }) : ICAL.Time.fromJSDate(endOfDay, !floating)
        }
        item.addPropertyWithValue('rrule', new ICAL.Recur(rule))
      }
    }
    const message = await saveEditedEvent(selectedEvent, form.elements.calendar.value, doc.toString())
    editor.close(); refreshCalendars(); status.textContent = message
  } catch (error) { $('#editor-error').textContent = `${error.message}. Refresh and try again.` }
  finally { historyBusy = false; updateHistoryButtons() }
})
const deleteDialog = $('#delete-dialog')
const deleteConfirm = $('#delete-confirm')
const deleteCancel = $('#delete-cancel')
$('#delete-event').addEventListener('click', () => {
  if (selectedEvent) {
    $('#delete-question').textContent = selectedEvent.extendedProps.recurring ? 'Delete the entire event series and all its occurrences?' : 'Are you sure you want to delete this event?'
    deleteDialog.showModal()
  }
})
deleteCancel.addEventListener('click', () => deleteDialog.close())
deleteDialog.addEventListener('cancel', event => { if (deleteConfirm.disabled) event.preventDefault() })
deleteConfirm.addEventListener('click', async () => {
  if (!selectedEvent || historyBusy) return
  historyBusy = true; updateHistoryButtons()
  deleteConfirm.disabled = true
  deleteCancel.disabled = true
  try {
    const message = await saveEditedEvent(selectedEvent, selectedEvent.extendedProps.collection, null)
    deleteDialog.close(); editor.close(); refreshCalendars(); status.textContent = message
  } catch (error) {
    deleteDialog.close()
    $('#editor-error').textContent = error.message.includes('403') ? 'Event deletion is disabled on the server.' : error.message
  } finally {
    deleteConfirm.disabled = false
    deleteCancel.disabled = false
    historyBusy = false; updateHistoryButtons()
  }
})
const review = $('#conflict-review')
const picker = $('#conflict-picker')
const reviewMessage = $('#conflict-message')
const applyChoice = $('#apply-conflict')
const choices = [...review.querySelectorAll('input[name="version"]')]
let reviewed
let savingChoice = false
let reviewRevision = 0

function eventDescription(data) {
  if (!data) return 'Deleted'
  try {
    return parseCalendar(data).getAllSubcomponents('vevent').map(item => {
      const field = name => item.getFirstPropertyValue(name)
      const time = name => {
        const value = field(name)
        if (!value) return ''
        return value.isDate ? value.toString() : value.toString().replace('T', ' ') +
          (item.getFirstProperty(name).getParameter('tzid') ? ' ' + item.getFirstProperty(name).getParameter('tzid') : '')
      }
      return [field('summary') || '(No title)', [time('dtstart'), time('dtend')].filter(Boolean).join(' → '),
        field('location'), field('description'), field('rrule')?.toString()].filter(Boolean).join('\n')
    }).join('\n\n')
  } catch { return data }
}

function showVersion(side, data) {
  $('#' + side + '-summary').textContent = eventDescription(data)
  $('#' + side + '-raw').textContent = data || ''
  $('#' + side + '-raw').parentElement.hidden = !data
}

function eventConflicts() {
  return pendingEvents.filter(item => item.kind !== 'calendar' && item.conflict)
}

async function compareVersions() {
  const revision = ++reviewRevision
  const draft = eventConflicts().find(item => item.href === picker.value)
  reviewed = undefined
  applyChoice.disabled = true
  applyChoice.textContent = 'Apply'
  for (const details of review.querySelectorAll('details')) details.open = false
  for (const input of choices) { input.checked = false; input.disabled = true }
  if (!draft) return review.close()
  showVersion('phone', draft.data)
  if (!draft.data && draft.before) $('#phone-summary').textContent = 'Deleted on phone\n' + eventDescription(draft.before)
  showVersion('server', null)
  $('#server-summary').textContent = 'Checking server…'
  reviewMessage.textContent = ''
  try {
    if (connection !== 'online') await restoreCalendar(true)
    if (revision !== reviewRevision || !review.open) return
    if (!auth || historyAccount() !== draft.account || connection !== 'online') throw new Error('Reconnect and tap Reload to compare versions.')
    if (uploadingEvent === draft.href) throw new Error('Sync in progress. Tap Reload when it finishes.')
    const remote = await readServerEvent(draft.href)
    if (revision !== reviewRevision || !review.open) return
    if (!pendingEvents.includes(draft)) return openReview()
    showVersion('server', remote?.data)
    reviewed = { draft, remote }
    choices[0].disabled = Boolean(remote && !remote.etag)
    choices[1].disabled = false
    reviewMessage.textContent = choices[0].disabled ? 'Server version tag missing. Phone changes cannot be applied safely.'
      : 'Choose the complete version to keep. This includes all occurrences of a repeating event.'
  } catch (error) {
    if (revision !== reviewRevision) return
    $('#server-summary').textContent = 'Unavailable'
    reviewMessage.textContent = error.message
  }
}

function openReview() {
  setSidebarOpen(false)
  const conflicts = eventConflicts()
  if (!conflicts.length) { review.close(); return }
  picker.replaceChildren(...conflicts.map((item, index) => {
    const title = eventDescription(item.data || item.before).split('\n')[0]
    const calendarName = collections.find(c => c.href === item.collection)?.name
    return new Option([index + 1 + '. ' + title, calendarName].filter(Boolean).join(' · '), item.href)
  }))
  if (!review.open) review.showModal()
  compareVersions()
}

$('#review-conflicts').onclick = openReview
picker.onchange = compareVersions
$('#reload-conflict').onclick = compareVersions
$('#close-conflict').onclick = () => review.close()
review.oncancel = event => { if (savingChoice) event.preventDefault() }
review.onclose = () => { reviewRevision++; reviewed = undefined }
for (const input of choices) input.onchange = () => {
  if (!reviewed) return
  const phone = choices[0].checked
  applyChoice.textContent = phone ? (reviewed.draft.data ? 'Save phone version' : 'Delete on server')
    : (reviewed.remote ? 'Keep server version' : 'Accept server deletion')
  reviewMessage.textContent = phone ? 'This replaces the server version with the phone version.'
    : 'This discards the offline change on this phone.'
  applyChoice.disabled = false
}

applyChoice.onclick = async () => {
  if (!reviewed || savingChoice || historyBusy) return
  const { draft, remote } = reviewed
  const phone = choices[0].checked
  const current = () => auth && historyAccount() === draft.account
  savingChoice = historyBusy = true
  for (const control of review.querySelectorAll('button, input, select')) control.disabled = true
  reviewMessage.textContent = 'Saving…'
  try {
    if (!current() || !pendingEvents.includes(draft)) throw new Error('Reload to check the latest changes.')
    const latest = await readServerEvent(draft.href)
    if (!current() || !pendingEvents.includes(draft) || latest?.etag !== remote?.etag || latest?.data !== remote?.data) {
      throw new Error('The event changed. Reload and compare again.')
    }
    const data = phone ? draft.data : remote?.data ?? null
    const resolved = { ...draft, data, before: remote?.data ?? null, etag: remote?.etag,
      merged: true, conflict: false }
    let etag = remote?.etag
    if (phone && data !== resolved.before) {
      const response = await writeEvent(resolved, true)
      etag = response.headers.get('ETag')
    }
    await finishSyncedEvent(resolved, current, etag)
    scheduleOfflineSync(0)
    if (eventConflicts().length) openReview()
    else { review.close(); AndroidTimeline.syncNotice('Event conflicts resolved.') }
  } catch (error) {
    reviewMessage.textContent = error.status === 412 ? 'The server version changed. Reload and compare again.' : error.message
  } finally {
    savingChoice = historyBusy = false
    for (const control of [picker, $('#reload-conflict'), $('#close-conflict')]) control.disabled = false
    updateHistoryButtons()
  }
}

$('#discard-offline-edit').addEventListener('click', async () => {
  const draft = pendingEvents.find(item => item.href === selectedEvent?.extendedProps.href)
  if (!draft?.conflict || historyBusy) return
  try {
    historyBusy = true
    await forgetPendingEvent(draft)
    await changeHistory(entries => {
      const remaining = entries.filter(entry => entry.account !== draft.account || entry.href !== draft.href || !entry.pending)
      entries.splice(0, entries.length, ...remaining)
    })
    editor.close()
    refreshCalendars()
  } catch (error) {
    $('#editor-error').textContent = error.message
  } finally { historyBusy = false; updateHistoryButtons() }
})
editor.addEventListener('close', () => {
  if (!editor.open && connection === 'online' && pendingEvents.some(draft => !draft.conflict)) scheduleOfflineSync()
})
scopeDialog.addEventListener('close', () => {
  if (connection === 'online' && pendingEvents.some(draft => !draft.conflict)) scheduleOfflineSync()
})
$('#cancel-event').addEventListener('click', () => editor.close())
$('#new-event').addEventListener('click', () => openEditor(null))
function rememberSignIn() {
  if (!auth.token) return ''
  if (!AndroidTimeline.rememberCalendarAccount(auth.server, auth.username, auth.token)) {
    return 'Connected for this session. Android could not save the sign-in.'
  }
  sessionStorage.removeItem(legacyCredentialsKey)
  auth = { server: auth.server, username: auth.username }
  return ''
}

function showOfflineEvent(event) {
  const { location, description } = event.extendedProps
  $('#offline-event-title').textContent = event.title
  $('#offline-event-pending').hidden = !event.extendedProps.pending
  const end = event.allDay && event.end ? addCalendarDays(event.end, -1) : event.end
  const format = date => event.allDay ? displayDateTime(date).slice(0, 10) : displayDateTime(date)
  const dates = [format(event.start)]
  if (end && format(end) !== dates[0]) dates.push(format(end))
  $('#offline-event-time').textContent = dates.join(' – ')
  $('#offline-event-location').textContent = location
  $('#offline-event-location').hidden = !location
  $('#offline-event-description').textContent = description
  $('#offline-event-description').hidden = !description
  $('#offline-event').showModal()
}

async function accountConnected(forceSync = false) {
  const account = historyAccount()
  if (loadedOfflineAccount !== account) await loadLocalCalendar(account)
  if (!auth || account !== historyAccount()) return
  const reconnected = connection !== 'online'

  status.textContent = rememberSignIn() || (collections.length ? '' : 'No calendars found. Create one in Calendar settings.')
  setConnection('online')
  retryConnection.hidden = true
  showOfflineStatus()
  updateAccountActions()
  refreshCalendars(!reconnected && !forceSync)
  if (reconnected || forceSync || pendingEvents.some(draft => !draft.conflict) || !offlineSnapshot || Date.now() - offlineSnapshot.savedAt >= offlineRefreshInterval) {
    scheduleOfflineSync(manualAccount === account ? 0 : 1200)
  }
}

async function loadLocalCalendar(account) {
  const [snapshot, drafts] = await Promise.all([
    readOfflineCalendar(account).catch(() => undefined),
    readPendingEvents(account).catch(() => []),
  ])
  if (!auth || account !== historyAccount()) return
  loadedOfflineAccount = account
  offlineSnapshot = snapshot
  pendingEvents = drafts
  pendingSyncError = ''
  updatePendingStatus()
}

async function restoreCalendar(forceSync = false) {
  if (!auth) return
  if (retryConnection.disabled) {
    reconnectRequested ||= forceSync === true
    return
  }
  retryConnection.disabled = true
  lastConnectionCheck = Date.now()
  try {
    const account = historyAccount()
    if (loadedOfflineAccount !== account) {
      await loadLocalCalendar(account)
      if (!auth || account !== historyAccount()) return
      if (offlineSnapshot) {
        renderCollections(offlineSnapshot.calendars)
        showOfflineStatus('Showing saved events while checking the connection…')
        refreshCalendars()
      }
    }
    if (forceSync !== true && !navigator.onLine) {
      useOfflineCalendar()
      return
    }
    await loadCalendars()
    await accountConnected(forceSync === true)
  } catch (error) {
    AndroidTimeline.snapshotFinished?.(false)
    if (manualAccount) {
      manualAccount = undefined
      AndroidTimeline.syncNotice('Calendar unavailable. Saved changes remain on this phone.')
    }
    if (error.status === 401 && !pendingEvents.length && AndroidTimeline.forgetCalendarAccount()) {
      const account = historyAccount()
      sessionStorage.removeItem(legacyCredentialsKey)
      auth = null
      offlineSnapshot = undefined
      loadedOfflineAccount = undefined
      pendingEvents = []
      updatePendingStatus()
      offlineSyncRevision++
      await clearOfflineCalendar(account).catch(() => {})
      renderCollections([])
      setConnection('checking')
      refreshCalendars()
      showOfflineStatus()
      updateAccountActions()
      status.textContent = 'Your RustiCal sign-in expired. Sign in again to sync your calendars.'
      retryConnection.hidden = true
    } else if (error.unavailable) {
      useOfflineCalendar()
      status.textContent = error.message
    } else {
      status.textContent = error.message
      retryConnection.hidden = false
    }
  } finally {
    retryConnection.disabled = false
    if (reconnectRequested) {
      reconnectRequested = false
      reconnectCalendar()
    }
  }
}

retryConnection.addEventListener('click', async () => {
  retryConnection.textContent = 'Connecting…'
  status.textContent = ''
  try {
    await restoreCalendar(true)
    if (connection === 'online' && retryConnection.hidden) {
      AndroidTimeline.syncNotice('Calendar connected. Syncing events…')
    } else {
      AndroidTimeline.syncNotice('Calendar connection failed. Check the message above Retry.')
    }
  } finally {
    retryConnection.textContent = 'Retry connection'
  }
})
$('#disconnect').addEventListener('click', async () => {
  if (!AndroidTimeline.forgetCalendarAccount()) {
    settingsMessage.textContent = 'Could not clear the saved sign-in. Try again.'
    return
  }
  const account = historyAccount()
  auth = null
  offlineSnapshot = undefined
  offlineSyncRevision++
  sessionStorage.removeItem(legacyCredentialsKey)
  await clearOfflineCalendar(account).catch(() => {})
  location.reload()
})
signIn.addEventListener('click', () => login.showModal())
const usbSignIn = $('#usb-sign-in')
const usbSignInStatus = $('#usb-sign-in-status')
let usbSetupTimer
function endUsbSetup() {
  if (usbSetupTimer === undefined) return
  clearInterval(usbSetupTimer)
  usbSetupTimer = undefined
  AndroidTimeline.cancelCalendarUsbSetup()
  usbSignIn.disabled = false
  loginForm.querySelector('button[type=submit]').disabled = false
}
usbSignIn.addEventListener('click', () => {
  loginError.hidden = true
  if (!AndroidTimeline.beginCalendarUsbSetup()) {
    loginError.textContent = 'Could not start USB setup. Try again.'
    loginError.hidden = false
    return
  }
  usbSignIn.disabled = true
  loginForm.querySelector('button[type=submit]').disabled = true
  usbSignInStatus.hidden = false
  usbSignInStatus.textContent = 'Waiting for USB calendar setup from your computer…'
  usbSetupTimer = setInterval(async () => {
    const result = AndroidTimeline.calendarUsbSetupStatus()
    if (result === 'waiting') return
    endUsbSetup()
    usbSignInStatus.hidden = true
    if (result === 'connected') {
      auth = calendarAccount()
      loginForm.elements.server.value = auth.server
      loginForm.elements.username.value = auth.username
      localStorage.setItem(serverKey, auth.server)
      login.close()
      await restoreCalendar()
      focusEvents()
    } else {
      loginError.textContent = result === 'expired' ? 'USB setup timed out. Try again.' : 'Could not import the USB sign-in.'
      loginError.hidden = false
    }
  }, 1000)
})
login.addEventListener('close', () => {
  endUsbSetup()
  usbSignInStatus.hidden = true
  loginForm.elements.token.value = ''
})
loginForm.addEventListener('submit', async event => {
  event.preventDefault()
  const connect = loginForm.querySelector('button[type=submit]')
  connect.disabled = true
  loginError.hidden = true
  try {
    const server = serverAddress(loginForm.elements.server.value)
    auth = { server, username: loginForm.elements.username.value.trim(), token: loginForm.elements.token.value }
    await loadCalendars()
    localStorage.setItem(serverKey, server)
    await accountConnected()
    loginForm.elements.token.value = ''
    if (login.open) {
      login.close()
      focusEvents()
    }
  } catch (error) {
    auth = null
    loginError.textContent = error.status === 401 ? 'Check your username and app token.' : error.message
    loginError.hidden = false
  } finally {
    connect.disabled = false
  }
})
setConnection('checking')
if (auth?.server) restoreCalendar(location.search === '?wifi-sync')
