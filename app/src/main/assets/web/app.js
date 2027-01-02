import {
  appearanceColorKey, appearanceColors, applyAccent, applyAppearance, calendarPreferencesKey,
  colorContrast, isAppearanceStorageKey, readAccentSettings, readAppearance,
  readCalendarPreferences, themeAccent, themeFontKey, themeModeKey,
} from './appearance.js';
import { attachMovementHistory } from './movement-history.js';

const byId = id => document.getElementById(id);
const timeline = byId('timeline');
const monthStart = byId('month-start');
const monthEnd = byId('month-end');
const monthScrubber = byId('month-scrubber');
const monthRange = byId('month-range');
const monthPreview = byId('month-preview');
const monthSections = new Map();
const detail = byId('detail');
const viewer = byId('viewer');
const select = byId('month-select');
const sort = byId('sort-select');
const photoFolders = byId('photo-folders');
for (const dialog of document.querySelectorAll('dialog[closedby="any"]')) {
  if ('closedBy' in dialog) continue;
  let outside;
  const onBackdrop = event => {
    const box = dialog.getBoundingClientRect();
    return event.target === dialog && (event.clientX < box.left || event.clientX > box.right
      || event.clientY < box.top || event.clientY > box.bottom);
  };
  dialog.addEventListener('pointerdown', event => { outside = onBackdrop(event); });
  dialog.addEventListener('click', event => { if (outside && onBackdrop(event)) dialog.close(); });
}
const timelinePanel = byId('timeline-panel');
const calendarPanel = byId('calendar-panel');
const calendarFrame = byId('calendar-frame');
const calendarTab = byId('calendar-tab');
const viewButtons = [...document.querySelectorAll('nav button[data-view]')];
const dayData = new Map();
const walkData = new Map();
const inlineWalkMaps = new Map();
const dateFormat = new Intl.DateTimeFormat(undefined, { weekday: 'long', month: 'long', day: 'numeric', timeZone: 'UTC' });
const monthFormat = new Intl.DateTimeFormat(undefined, { month: 'long', year: 'numeric', timeZone: 'UTC' });
const formatDay = date => dateFormat.format(new Date(date));
const labels = { timeline: 'Timeline', photos: 'Photos', journal: 'Journal', walks: 'Walks' };
const dailyThumbnailLimit = 6;
let swipeStart;
const mediaDisplay = byId('media-display');
mediaDisplay.addEventListener('touchstart', event => {
  swipeStart = event.touches.length === 1 ? event.touches[0] : null;
}, { passive: true });
mediaDisplay.addEventListener('touchend', event => {
  if (!swipeStart || event.touches.length) return;
  const end = event.changedTouches[0];
  const dx = end.clientX - swipeStart.clientX;
  const dy = end.clientY - swipeStart.clientY;
  swipeStart = null;
  if (Math.abs(dx) >= 48 && Math.abs(dx) > Math.abs(dy) * 1.5) stepMedia(dx < 0 ? 1 : -1);
}, { passive: true });

let library;
let currentView = new URLSearchParams(location.search).get('view') === 'walks' ? 'walks' : 'timeline';
let months = [];
let walkStops = [];
let firstMonth = 0;
let nextMonth = 0;
let scrollingFrame = 0;
let previewTimer;
let scrubbing = false;
let selection;
let loading = false;
let detailHash;
let routeMap;
let timelineScroll = 0;
const storedFolders = JSON.parse(localStorage.getItem('photo-folders') || '{}');
let excludedFolders = new Set(storedFolders.excluded ?? []);
let hideWhatsApp = storedFolders.hideWhatsApp ?? true;
sort.value = localStorage.getItem('timeline-order') === 'oldest' ? 'oldest' : 'newest';
const oldestFirst = () => currentView === 'timeline' && sort.value === 'oldest';
const monthLabel = month => monthFormat.format(new Date(month + '-01'));

function element(tag, text, className) {
  const node = document.createElement(tag);
  if (text) node.textContent = text;
  if (className) node.className = className;
  return node;
}

async function get(path) {
  const response = await fetch(path);
  if (!response.ok) throw new Error('Could not load this item.');
  return response.json();
}

function loadDay(date) {
  if (!dayData.has(date)) {
    dayData.set(date, get('/api/day/' + date).catch(error => {
      dayData.delete(date);
      throw error;
    }));
  }
  return dayData.get(date);
}

function loadWalks(date) {
  if (!walkData.has(date)) {
    walkData.set(date, get('/api/day/' + date + '/walks').catch(error => {
      walkData.delete(date);
      throw error;
    }));
  }
  return walkData.get(date);
}

function link(label, hash) {
  const anchor = element('a', label);
  anchor.href = '#' + hash;
  return anchor;
}

function visibleMedia(day) {
  return { ...day, photos: day.photos.filter(media =>
    !excludedFolders.has(media.folder) && !(hideWhatsApp && media.whatsapp)
  ) };
}

function visiblePhotoCount(day) {
  if (!day.photo_folders) return day.photos;
  return day.photo_folders.reduce((total, folder) => {
    if (excludedFolders.has(folder.folder)) return total;
    return total + folder.count - (hideWhatsApp ? folder.whatsapp : 0);
  }, 0);
}

function viewDays(days) {
  switch (currentView) {
    case 'photos': return days.filter(day => day.photos);
    case 'journal': return days.filter(day => day.journal);
    case 'walks': return [];
    default: return days.filter(day => day.photos || day.journal || day.routes);
  }
}

const photoStreak = byId('photo-streak');
let loadingPhotoStreak = false;

async function updatePhotoStreak() {
  if (currentView !== 'timeline' || timelinePanel.hidden || document.hidden || !library || loadingPhotoStreak) return;
  loadingPhotoStreak = true;
  try {
    const { days } = await get('/api/photo-streak');
    const label = Number.isInteger(days) ? 'Photostreak · ' + quantity(days, 'day', 'days') : '';
    if (photoStreak.textContent !== label) photoStreak.textContent = label;
    photoStreak.hidden = !label || currentView !== 'timeline';
  } catch {
    // Timeline stays available if the streak cannot be refreshed.
  } finally {
    loadingPhotoStreak = false;
  }
}

setInterval(updatePhotoStreak, 60_000);
document.addEventListener('visibilitychange', updatePhotoStreak);

const walkTracking = byId('walk-tracking');
const walkTrackingStatus = byId('walk-tracking-status');
const walkTrackingToggle = byId('toggle-walk-tracking');
const movementHistory = attachMovementHistory({
  get, renderDay: renderMovementDay, loadPhotos: loadMovementPhotos, monthLabel,
  onScrollStops: updateWalkStops, viewportLine: viewportMonthLine,
});
window.updateWalkTracking = () => {
  const { enabled, busy, status } = JSON.parse(AndroidTimeline.walkTracking());
  if (walkTrackingStatus.textContent !== status) walkTrackingStatus.textContent = status;
  walkTrackingToggle.textContent = enabled ? 'Stop daily location tracking' : 'Enable daily location tracking';
  walkTrackingToggle.disabled = Boolean(busy);
};
walkTrackingToggle.onclick = () => AndroidTimeline.toggleWalkTracking();
byId('walk-merge').onclick = () => AndroidTimeline.mergeWalks();
byId('walk-calendar-options').onclick = () => AndroidTimeline.walkCalendarOptions();
window.openWalks = () => {
  if (detail.open) detail.close();
  selectTimelineView('walks');
};

function updateWalkView(isCalendar = location.hash === '#calendar') {
  const daily = currentView === 'walks';
  walkTracking.hidden = !daily;
  timeline.hidden = daily;
  byId('counts').hidden = daily;
  if (!isCalendar && !walkTracking.hidden) window.updateWalkTracking();
  movementHistory.setVisible(!isCalendar && daily && Boolean(library));
}

function renderView(preferredMonth) {
  photoStreak.hidden = currentView !== 'timeline' || !photoStreak.textContent;
  updatePhotoStreak();
  const visible = library.days.map(day => ({ ...day, photos: visiblePhotoCount(day) }));
  const view = viewDays(visible);
  const days = oldestFirst() ? view.reverse() : view;
  const grouped = new Map();
  for (const day of days) {
    const month = day.date.slice(0, 7);
    if (!grouped.has(month)) grouped.set(month, []);
    grouped.get(month).push(day);
  }
  months = [...grouped];
  select.replaceChildren(...months.map(([month]) => {
    const option = element('option', monthLabel(month));
    option.value = month;
    return option;
  }));
  byId('page-title').textContent = labels[currentView];
  byId('jump').hidden = !months.length;
  byId('sort').hidden = currentView !== 'timeline';
  updateMonthScrubber();
  const counts = [
    ['photo or video', 'photos and videos', visible.reduce((count, day) => count + day.photos, 0)],
    ['journal entry', 'journal entries', library.journals],
    ['walk', 'walks', library.routes],
  ];
  byId('counts').textContent = counts.map(([one, plural, number]) =>
    number.toLocaleString() + ' ' + (number === 1 ? one : plural)
  ).join(' · ');
  const messages = [...library.warnings];
  if (currentView === 'journal' && !days.length) messages.push('Import a journal in Library sources or sync it from the desktop over USB.');
  if (!days.length && (currentView === 'timeline' || currentView === 'photos')) messages.push('No entries in this view.');
  byId('status').textContent = messages.join('\n');
  byId('status').hidden = !messages.length;
  startAt(Math.max(0, months.findIndex(([month]) => month === preferredMonth)));
}

function startAt(index) {
  dayObserver.disconnect();
  for (const map of inlineWalkMaps.values()) map.remove();
  inlineWalkMaps.clear();
  monthSections.clear();
  timeline.replaceChildren();
  firstMonth = index;
  nextMonth = index;
  if (months[index]) {
    timeline.append(buildMonth(index));
    nextMonth++;
    setCurrentMonth(index);
  }
  watchMonthBoundaries();
}

function buildMonth(index) {
  const [month, days] = months[index];
  const section = element('section', '', 'month');
  section.append(element('h2', monthLabel(month)));
  for (const day of days) {
    const node = element('article', '', 'day');
    node.dataset.date = day.date;
    if (currentView === 'timeline') node.classList.add('timeline-day');
    if (oldestFirst()) node.dataset.oldestFirst = '';
    if (currentView === 'journal') node.classList.add('has-journal');
    if (day.photos && (currentView === 'timeline' || currentView === 'photos')) {
      node.classList.add('has-photos');
    }
    node.append(makeDayHeader(day));
    section.append(node);
    if (node.classList.contains('has-photos')) {
      const grid = element('div', '', 'grid');
      grid.setAttribute('aria-busy', 'true');
      const count = currentView === 'timeline' ? Math.min(day.photos, dailyThumbnailLimit) : day.photos;
      for (let i = 0; i < count; i++) grid.append(element('div', '', 'tile'));
      node.append(grid);
    }
    if (node.classList.contains('has-journal')) {
      const entries = element('div', '', 'journal-entries');
      entries.setAttribute('aria-busy', 'true');
      node.append(entries);
    }
    if (currentView === 'timeline' && (day.journal || day.routes)) {
      const overview = element('div', '', 'day-overview');
      overview.setAttribute('aria-busy', 'true');
      node.append(overview);
    }
    if (node.classList.contains('has-photos') || node.classList.contains('has-journal') || node.querySelector('.day-overview')) {
      dayObserver.observe(node);
    }
  }
  monthSections.set(index, section);
  return section;
}


const monthBoundaries = new IntersectionObserver(entries => {
  let changed = false;
  for (const entry of entries) {
    if (!entry.isIntersecting) continue;
    if (entry.target === monthStart && firstMonth > 0) {
      const anchor = monthSections.get(firstMonth);
      const offset = anchor.getBoundingClientRect().top;
      anchor.before(buildMonth(--firstMonth));
      window.scrollBy(0, anchor.getBoundingClientRect().top - offset);
      changed = true;
    } else if (entry.target === monthEnd && nextMonth < months.length) {
      timeline.append(buildMonth(nextMonth++));
      changed = true;
    }
  }
  // Observe the new positions, including short months that leave a boundary in view.
  if (changed) watchMonthBoundaries();
}, { rootMargin: '350px 0px 450px' });

function watchMonthBoundaries() {
  monthBoundaries.disconnect();
  monthStart.hidden = firstMonth === 0;
  monthEnd.hidden = nextMonth >= months.length;
  if (!monthStart.hidden) monthBoundaries.observe(monthStart);
  if (!monthEnd.hidden) monthBoundaries.observe(monthEnd);
}

function viewportMonthLine() {
  return document.querySelector('.app-header').getBoundingClientRect().bottom + 18;
}

const scrubberStops = () => currentView === 'walks' ? walkStops : months;

function updateWalkStops(stops) {
  walkStops = stops;
  if (currentView === 'walks') updateMonthScrubber();
}

function updateMonthScrubber() {
  const walks = currentView === 'walks';
  const total = scrubberStops().length;
  monthScrubber.classList.toggle('walk-scrollbar', walks);
  monthRange.setAttribute('aria-label', walks ? 'Jump through walks' : 'Scroll to month');
  monthScrubber.hidden = total < 2 || !['timeline', 'photos', 'walks'].includes(currentView);
  monthRange.max = Math.max(0, total - 1);
  if (walks && total) setCurrentMonth(visibleWalkStop());
}

function visibleWalkStop() {
  if (window.scrollY > 0 && document.documentElement.scrollHeight - window.scrollY - innerHeight <= 2) {
    return walkStops.length - 1;
  }
  const line = viewportMonthLine() + 1;
  for (let index = walkStops.length - 1; index > 0; index--) {
    if (walkStops[index][1].getBoundingClientRect().top <= line) return index;
  }
  return 0;
}

function scrubberLabel(stop) {
  return currentView === 'walks' ? stop[0] : monthLabel(stop[0]);
}

function previewMonth(index) {
  const stops = scrubberStops();
  if (!stops[index]) return;
  monthPreview.textContent = scrubberLabel(stops[index]);
  const fraction = index / Math.max(1, stops.length - 1);
  monthPreview.style.setProperty('--month-position', fraction * 100 + '%');
}

function setCurrentMonth(index) {
  const stop = scrubberStops()[index];
  if (!stop) return;
  if (currentView !== 'walks') select.selectedIndex = index;
  monthRange.value = index;
  monthRange.setAttribute('aria-valuetext', scrubberLabel(stop));
  previewMonth(index);
}

function revealMonthPreview() {
  monthScrubber.classList.add('previewing');
  clearTimeout(previewTimer);
  previewTimer = setTimeout(() => monthScrubber.classList.remove('previewing'), 900);
}

function jumpToMonth(index) {
  if (!scrubberStops()[index]) return;
  if (currentView !== 'walks' && !monthSections.has(index)) startAt(index);
  const section = currentView === 'walks' ? walkStops[index][1] : monthSections.get(index);
  window.scrollBy(0, section.getBoundingClientRect().top - viewportMonthLine());
  setCurrentMonth(index);
}

function previewScrolledMonth() {
  scrollingFrame = 0;
  if (monthScrubber.hidden || scrubbing) return;
  if (currentView === 'walks') {
    setCurrentMonth(visibleWalkStop());
    revealMonthPreview();
    return;
  }
  if (!monthSections.size) return;
  const line = viewportMonthLine() + 1;
  let visible = firstMonth;
  while (visible + 1 < nextMonth && monthSections.get(visible + 1).getBoundingClientRect().top <= line) {
    visible++;
  }
  setCurrentMonth(visible);
  revealMonthPreview();
}

function makeDayHeader(day) {
  const header = element('header', '', 'day-header');
  const links = element('div', '', 'day-links');
  if (currentView === 'timeline') {
    if (day.photos) links.append(element('span', quantity(day.photos, 'photo or video', 'photos and videos')));
  } else {
    if (day.journal && currentView !== 'journal') links.append(link('Journal', 'journal=' + day.date));
    if (day.routes) links.append(link(quantity(day.routes, 'walk route', 'walks'), 'walks=' + day.date));
  }
  header.append(element('h3', formatDay(day.date)), links);
  return header;
}

const dayObserver = new IntersectionObserver(entries => {
  for (const entry of entries) {
    if (!entry.isIntersecting) continue;
    const node = entry.target;
    dayObserver.unobserve(node);
    if (node.classList.contains('has-photos')) fillPhotos(node);
    if (node.classList.contains('has-journal')) fillJournal(node);
    if (node.querySelector('.walk-preview')) fillWalks(node);
    if (node.querySelector('.day-overview')) fillDayOverview(node);
  }
}, { rootMargin: '350px' });

function journalParagraphs(entries) {
  return entries.map(text => element('p', text, 'entry'));
}

function quantity(count, singular, plural) {
  return count.toLocaleString() + ' ' + (count === 1 ? singular : plural);
}

function dayDisclosure(label, excerpt) {
  const disclosure = element('details', '', 'day-disclosure');
  const summary = element('summary', label);
  if (excerpt) summary.append(element('span', excerpt, 'day-excerpt'));
  disclosure.append(summary);
  return disclosure;
}

async function fillDayOverview(node) {
  const overview = node.querySelector('.day-overview');
  try {
    const day = await loadDay(node.dataset.date);
    if (day.journal.length) {
      const text = day.journal[0].replace(/\s+/g, ' ').trim();
      const excerpt = text.length > 150 ? text.slice(0, 149).trimEnd() + '…' : text;
      const journal = dayDisclosure(quantity(day.journal.length, 'journal entry', 'journal entries'), excerpt);
      journal.append(...journalParagraphs(day.journal));
      overview.append(journal);
    }
    if (day.routes.length) {
      const names = day.routes.slice(0, 2).map(route => route.name);
      if (day.routes.length > 2) names.push('+' + (day.routes.length - 2) + ' more');
      const walks = dayDisclosure(quantity(day.routes.length, 'walk', 'walks'), names.join(' · '));
      const preview = element('div', '', 'walk-preview');
      walks.append(preview);
      overview.append(walks);
      walks.addEventListener('toggle', () => {
        if (!walks.open) return;
        const map = inlineWalkMaps.get(node);
        if (map) map.invalidateSize({ pan: false });
        else fillWalks(node);
      });
    }
  } catch (error) {
    overview.replaceChildren(element('p', error.message));
  } finally {
    overview.removeAttribute('aria-busy');
  }
}

async function fillJournal(node) {
  const entries = node.querySelector('.journal-entries');
  try {
    const day = visibleMedia(await loadDay(node.dataset.date));
    entries.replaceChildren(...journalParagraphs(day.journal));
    if (day.photos.length) {
      const strip = element('div', '', 'journal-photos');
      strip.setAttribute('role', 'group');
      strip.setAttribute('aria-label', 'Photos and videos');
      strip.append(...day.photos.map((media, index) => {
        const tile = mediaTile('a', media);
        tile.href = mediaSource(media);
        tile.addEventListener('click', event => {
          if (event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
          event.preventDefault();
          openMedia(node.dataset.date, day, index);
        });
        return tile;
      }));
      entries.append(strip);
    }
  } catch (error) {
    entries.replaceChildren(element('p', error.message));
  } finally {
    entries.removeAttribute('aria-busy');
  }
}

function mediaTile(tag, media) {
  const tile = element(tag, '', 'tile');
  const image = element('img');
  image.alt = '';
  image.decoding = 'async';
  image.loading = 'lazy';
  image.src = '/thumb/' + media.id;
  image.addEventListener('error', () => {
    image.hidden = true;
    tile.append(element('span', 'Preview unavailable', 'failure'));
  });
  tile.title = media.name;
  tile.setAttribute('aria-label', media.name);
  tile.append(image);
  if (media.video) tile.append(element('span', '▶', 'play'));
  return tile;
}

function renderPhotoTiles(grid, date, data, first = 0, last = data.photos.length) {
  const tiles = data.photos.slice(first, last).map((media, index) => {
    const tile = mediaTile('button', media);
    tile.type = 'button';
    tile.onclick = () => openMedia(date, data, first + index);
    return tile;
  });
  grid.replaceChildren(...tiles);
  grid.removeAttribute('aria-busy');
  return tiles;
}

async function fillPhotos(node) {
  const grid = node.querySelector('.grid');
  try {
    const stored = visibleMedia(await loadDay(node.dataset.date));
    const data = Object.hasOwn(node.dataset, 'oldestFirst') ? { ...stored, photos: [...stored.photos].reverse() } : stored;
    const limit = node.classList.contains('timeline-day') ? dailyThumbnailLimit : data.photos.length;
    renderPhotoTiles(grid, node.dataset.date, data, 0, limit);
    if (data.photos.length > limit) {
      const more = dayDisclosure(quantity(data.photos.length - limit, 'more photo or video', 'more photos and videos'));
      const extra = element('div', '', 'grid');
      more.append(extra);
      more.addEventListener('toggle', () => {
        if (more.open && !extra.hasChildNodes()) renderPhotoTiles(extra, node.dataset.date, data, limit);
      });
      grid.after(more);
    }
  } catch (error) {
    grid.replaceChildren(element('p', error.message));
    grid.removeAttribute('aria-busy');
  }
}

function showWalkPhoto(date, data, index) {
  if (detail.open) detail.close();
  selectTimelineView('photos', date.slice(0, 7));
  const day = timeline.querySelector(`.has-photos[data-date="${CSS.escape(date)}"]`);
  if (day) {
    dayObserver.unobserve(day);
    const tile = renderPhotoTiles(day.querySelector('.grid'), date, data)[index];
    window.scrollBy(0, tile.getBoundingClientRect().top - viewportMonthLine());
    tile.focus({ preventScroll: true });
  }
  openMedia(date, data, index);
}

function openMedia(date, data, index) {
  selection = { date, data, index };
  if (!viewer.open) viewer.showModal();
  showMedia();
}

function mediaSource(media) {
  return (media.converted ? '/preview/' : '/media/') + media.id;
}

function stopViewerMedia() {
  const display = byId('media-display');
  display.replaceChildren();
}

function showVideo(display, item) {
  const play = mediaTile('button', item);
  play.type = 'button';
  play.classList.add('video-preview');
  play.setAttribute('aria-label', 'Play ' + item.name);
  play.onclick = () => AndroidTimeline.playVideo(item.id);
  display.append(play);
}

function showMedia() {
  const { date, data, index } = selection;
  const item = data.photos[index];
  byId('viewer-title').textContent = item.name + ' · ' + (index + 1) + ' / ' + data.photos.length;
  const original = byId('media-original');
  original.href = '/media/' + item.id;
  original.download = item.name;
  const display = byId('media-display');
  stopViewerMedia();
  if (item.video) {
    showVideo(display, item);
  } else {
    const media = element('img');
    media.alt = item.name;
    media.addEventListener('error', () => {
      if (media.parentElement === display) {
        display.replaceChildren(element('p', 'This file could not be displayed. Use Original to open it separately.'));
      }
    });
    display.append(media);
    media.src = mediaSource(item);
  }
  byId('previous').disabled = index === 0;
  byId('next').disabled = index === data.photos.length - 1;
  const links = [];
  if (data.journal.length) links.push(link('Journal · ' + formatDay(date), 'journal=' + date));
  if (data.routes.length) links.push(link('Walk routes', 'walks=' + date));
  byId('viewer-links').replaceChildren(...links);
}

function stepMedia(delta) {
  const next = selection.index + delta;
  if (next >= 0 && next < selection.data.photos.length) {
    selection.index = next;
    showMedia();
  }
}

const walkColors = ['#226046', '#285bb5', '#a13f6c', '#9c4c08', '#7043aa', '#007184', '#aa3630', '#4b671e'];
const walkColor = index => walkColors[index] ?? `hsl(${Math.round(index * 137.508) % 360} 70% 35%)`;
const walkMeters = new Intl.NumberFormat(undefined, { style: 'unit', unit: 'meter', maximumFractionDigits: 0 });
const walkKilometers = new Intl.NumberFormat(undefined, { style: 'unit', unit: 'kilometer', maximumFractionDigits: 2 });
const walkSpeed = new Intl.NumberFormat(undefined, {
  style: 'unit', unit: 'kilometer-per-hour', minimumFractionDigits: 1, maximumFractionDigits: 1,
});

function walkTrack(path, timestamps, map) {
  const samples = path.flatMap((segment, segmentIndex) => segment.map((point, index) => {
    const time = timestamps?.[segmentIndex]?.[index];
    return { point, time: typeof time === 'number' ? time : Date.parse(time), startsSegment: index === 0 };
  }));
  const first = samples[0];
  const last = samples.at(-1);
  const hasTiming = samples.length > 1 && samples.every(({ time }, index) =>
    Number.isFinite(time) && (index === 0 || time >= samples[index - 1].time));
  const timed = hasTiming && last.time > first.time;

  let distance = 0;
  let duration = 0;
  samples.forEach((sample, index) => {
    if (!sample.startsSegment) {
      const previous = samples[index - 1];
      distance += map.distance(previous.point, sample.point);
      if (hasTiming) duration += sample.time - previous.time;
    }
    sample.progress = timed ? sample.time - first.time : distance;
  });
  // A route may consist entirely of stationary samples or isolated points.
  if (!last.progress) samples.forEach((sample, index) => { sample.progress = index; });

  function positionAt(fraction) {
    if (fraction <= 0) return first.point;
    if (fraction >= 1) return last.point;
    const target = fraction * last.progress;
    let low = 0;
    let high = samples.length - 1;
    while (low < high) {
      const middle = Math.floor((low + high) / 2);
      if (samples[middle].progress <= target) low = middle + 1;
      else high = middle;
    }
    const before = samples[Math.max(0, low - 1)];
    const after = samples[low];
    // Hold at the last known point during a gap between track segments.
    if (after.startsSegment) return before.point;
    const offset = (target - before.progress) / (after.progress - before.progress);
    return before.point.map((coordinate, index) => coordinate + offset * (after.point[index] - coordinate));
  }
  return { positionAt, distance, duration: hasTiming ? duration : null };
}

function formatWalkDuration(milliseconds) {
  if (milliseconds === null) return 'Unavailable';
  const seconds = Math.floor(milliseconds / 1000);
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  const remainder = String(seconds % 60).padStart(2, '0');
  return hours ? `${hours}:${String(minutes).padStart(2, '0')}:${remainder}` : `${minutes}:${remainder}`;
}

function drawRoutes(container, status, walks, reset, photos, destinations) {
  const frame = container.parentElement;
  const header = element('div', '', 'walk-map-header');
  const stats = element('dl', '', 'walk-stats');
  const values = ['Distance', 'Duration', 'Average speed'].map(label => {
    const stat = element('div');
    const value = element('dd');
    stat.append(element('dt', label), value);
    stats.append(stat);
    return value;
  });
  const [distanceValue, durationValue, speedValue] = values;
  stats.setAttribute('aria-live', 'polite');
  if (walks.length) header.append(stats);
  frame.before(header);
  const choices = walks[0]?.choices ?? walks;
  const picker = choices.length ? element('select') : null;
  const scrubber = element('div', '', 'walk-scrubber');
  const range = element('input');
  range.type = 'range';
  range.min = '0';
  range.max = '1000';
  range.value = '0';
  range.setAttribute('aria-orientation', 'vertical');
  scrubber.append(element('span', 'Start'), range, element('span', 'End'));
  if (walks.length) frame.append(scrubber);
  const touch = matchMedia('(any-pointer: coarse)').matches;
  const map = L.map(container, {
    dragging: !touch,
    touchZoom: !touch,
    renderer: L.canvas({ tolerance: 5 }),
    scrollWheelZoom: !touch,
    wheelPxPerZoomLevel: 110,
    zoomSnap: 0.25,
    zoomDelta: 0.5,
    maxZoom: 19,
  });
  if (touch) {
    const toggle = element('button', 'Pan and zoom map', 'map-interaction');
    toggle.type = 'button';
    toggle.setAttribute('aria-pressed', 'false');
    header.append(toggle);
    toggle.addEventListener('click', () => {
      const active = toggle.getAttribute('aria-pressed') === 'false';
      toggle.setAttribute('aria-pressed', String(active));
      toggle.textContent = active ? 'Done moving map' : 'Pan and zoom map';
      map.dragging[active ? 'enable' : 'disable']();
      map.touchZoom[active ? 'enable' : 'disable']();
    });
  }
  map.attributionControl.setPrefix(false);
  const tiles = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
    referrerPolicy: 'origin',
  });
  let loaded = false;
  tiles.on('loading', () => { loaded = false; });
  tiles.on('tileload', () => {
    loaded = true;
    status.hidden = true;
  });
  tiles.on('load', () => { status.hidden = loaded; });
  tiles.addTo(map);
  const bounds = L.latLngBounds([]);
  const paths = walks.map(walk => walk.segments.map(segment => segment.map(([lon, lat]) => [lat, lon])));
  for (const path of paths) {
    L.polyline(path, { color: '#ffffff', weight: 8, opacity: 0.92, interactive: false }).addTo(map);
  }
  const layers = walks.map(({ name, color, control, timestamps, recording_stats: recordingStats }, index) => {
    const path = paths[index];
    const line = L.polyline(path, { color, weight: 4, opacity: 1 }).addTo(map);
    const start = L.circleMarker(path[0][0],
      { radius: 5, color: '#fff', weight: 2, fillColor: color, fillOpacity: 1 }).addTo(map);
    const end = L.circleMarker(path.at(-1).at(-1),
      { radius: 5, color: '#fff', weight: 2, fillColor: control ? color : '#9e5337', fillOpacity: 1 }).addTo(map);
    bounds.extend(line.getBounds());
    return { name, line, start, end, control, path, timestamps, recordingStats };
  });
  for (const { position, color, control, open } of destinations) {
    const destinationBounds = L.latLngBounds([position]);
    bounds.extend(destinationBounds);
    const visit = () => {
      if (reset) reset.disabled = false;
      focusBounds(destinationBounds);
      open();
    };
    L.circleMarker(position, { radius: 7, color: '#fff', weight: 2, fillColor: color, fillOpacity: 1 })
      .addTo(map).on('click', visit);
    control?.addEventListener('click', visit);
  }
  for (const { position: [lon, lat], media, estimated, open } of photos) {
    const label = media.name + (estimated ? ' (estimated location)' : '');
    const icon = L.divIcon({
      className: 'walk-photo-marker',
      html: mediaTile('span', media),
      iconSize: [42, 42],
      iconAnchor: [21, 21],
    });
    L.marker([lat, lon], { icon, title: label })
      .on('add', event => event.target.getElement().setAttribute('aria-label', label))
      .on('click', open)
      .addTo(map);
  }
  const fitOptions = { padding: [24, 24], maxZoom: 17 };
  const positionMarker = L.marker([0, 0], {
    icon: L.divIcon({ className: 'walk-position-marker', iconSize: [18, 18] }),
    interactive: false,
    keyboard: false,
    zIndexOffset: 1000,
  });
  let activeWalk;
  let positionAt;
  function showPosition(follow = false) {
    const fraction = range.valueAsNumber / Number(range.max);
    const point = positionAt(fraction);
    positionMarker.setLatLng(point);
    range.setAttribute('aria-valuetext', fraction === 0 ? 'Start of walk'
      : fraction === 1 ? 'End of walk' : (fraction * 100).toFixed(1) + '% of walk');
    if (follow) {
      map.stop();
      map.panInside(point, { padding: [18, 18], animate: false });
    }
  }
  function selectWalk(walk) {
    if (walk === activeWalk) return;
    activeWalk = walk;
    if (picker) picker.selectedIndex = choices === walks ? layers.indexOf(walk)
      : choices.findIndex(choice => choice.id === walks[0].id);
    for (const layer of layers) {
      const active = layer === walk;
      layer.line.setStyle({ weight: active ? 6 : 4 });
      layer.control?.setAttribute('aria-pressed', String(active));
    }
    walk.line.bringToFront();
    walk.start.bringToFront();
    walk.end.bringToFront();
    const track = walkTrack(walk.path, walk.timestamps, map);
    positionAt = track.positionAt;
    distanceValue.textContent = walk.recordingStats?.distance ?? (track.distance < 1000
      ? walkMeters.format(track.distance) : walkKilometers.format(track.distance / 1000));
    durationValue.textContent = walk.recordingStats?.duration ?? formatWalkDuration(track.duration);
    speedValue.textContent = walk.recordingStats?.speed ?? (track.duration > 0
      ? walkSpeed.format(track.distance * 3600 / track.duration) : 'Unavailable');
    range.setAttribute('aria-label', walks.length > 1 ? 'Position along ' + walk.name : 'Position along the walk');
    range.value = '0';
    showPosition();
  }
  range.addEventListener('input', () => showPosition(true));

  function focusWalk(selected, reveal = false) {
    if (selected) selectWalk(selected);
    if (reset) reset.disabled = !selected;
    if (reveal) {
      const stickyHeader = container.closest('dialog')?.querySelector('.detail-header')
        ?? document.querySelector('.app-header');
      header.style.scrollMarginTop = stickyHeader.offsetHeight + 6 + 'px';
      header.scrollIntoView({ block: 'nearest', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' });
    }
    focusBounds(selected ? selected.line.getBounds() : bounds);
  }

  function focusBounds(target) {
    map.stop();
    if (matchMedia('(prefers-reduced-motion: reduce)').matches) {
      map.fitBounds(target, { ...fitOptions, animate: false });
    } else {
      map.flyToBounds(target, { ...fitOptions, duration: 0.55 });
    }
  }
  for (const layer of layers) {
    const focus = () => focusWalk(layer);
    layer.line.on('click', focus);
    layer.start.on('click', focus);
    layer.end.on('click', focus);
    layer.control?.addEventListener('click', () => focusWalk(layer, true));
  }
  if (picker) {
    const nameCounts = new Map();
    for (const walk of choices) nameCounts.set(walk.name, (nameCounts.get(walk.name) ?? 0) + 1);
    choices.forEach(({ name }, index) => {
      picker.append(element('option', nameCounts.get(name) > 1 ? name + ' (' + (index + 1) + ')' : name));
    });
    const label = element('label', '', 'walk-picker');
    picker.disabled = choices.length === 1;
    label.append(element('span', 'Walk'), picker);
    header.append(label);
    picker.addEventListener('change', () => {
      if (choices === walks) focusWalk(layers[picker.selectedIndex]);
      else location.hash = 'route=' + encodeURIComponent(choices[picker.selectedIndex].id);
    });
  }
  reset?.addEventListener('click', () => focusWalk(null, true));
  map.fitBounds(bounds, fitOptions);
  if (layers.length) {
    selectWalk(layers[0]);
    positionMarker.addTo(map);
  }
  return map;
}

function renderWalkMap(content, walks, footer, reset = null, photos = [], destinations = []) {
  const map = element('div', '', 'route-map');
  map.setAttribute('aria-label', destinations.length ? 'Daily activity map' : 'Walking routes map');
  map.setAttribute('role', 'region');
  const status = element('p', 'Map tiles unavailable.', 'map-status');
  status.hidden = true;
  const frame = element('div', '', 'walk-map-frame');
  frame.append(map);
  content.replaceChildren(frame, status, ...footer);
  return drawRoutes(map, status, walks, reset, photos, destinations);
}

function walkMarkers(date, day, photos) {
  const visible = visibleMedia(day);
  const indices = new Map(visible.photos.map((media, index) => [media.id, index]));
  return photos.flatMap(({ id, position, estimated }) => {
    const index = indices.get(id);
    if (index === undefined) return [];
    return [{ position, media: visible.photos[index], estimated,
      open: () => showWalkPhoto(date, visible, index) }];
  });
}

function renderDayRoutes(content, routes, photos, destinations = []) {
  const legend = element('ul', '', 'walk-legend');
  legend.setAttribute('aria-label', destinations.length ? 'Walks and destinations' : 'Walks');
  const walks = routes.map((route, index) => {
    const row = element('li');
    const color = walkColor(index);
    const control = element('button', route.name, 'walk-focus');
    control.type = 'button';
    control.setAttribute('aria-pressed', 'false');
    const swatch = element('span', '', 'walk-swatch');
    swatch.setAttribute('aria-hidden', 'true');
    swatch.style.backgroundColor = color;
    control.prepend(swatch);
    const details = route.id ? link('Details', 'route=' + encodeURIComponent(route.id)) : element('button', 'Edit activity');
    if (!route.id) {
      details.type = 'button';
      details.onclick = route.edit;
    }
    details.setAttribute('aria-label', 'Details for ' + route.name);
    row.append(control, details);
    legend.append(row);
    return { ...route, color, control };
  });
  for (const destination of destinations) {
    const row = element('li');
    const control = element('button', destination.name, 'walk-focus');
    control.type = 'button';
    const swatch = element('span', '', 'walk-swatch');
    swatch.style.backgroundColor = destination.color;
    swatch.setAttribute('aria-hidden', 'true');
    control.prepend(swatch);
    row.append(control);
    legend.append(row);
    destination.control = control;
  }
  if (!walks.length && !destinations.length) {
    content.replaceChildren(element('p', 'No walks available for this date.'));
    return;
  }
  const reset = walks.length + destinations.length > 1
    ? element('button', destinations.length ? 'Whole day' : 'Show all walks', 'walk-reset') : null;
  if (reset) {
    reset.type = 'button';
    reset.disabled = true;
  }
  const footer = reset ? [reset, legend] : [legend];
  return renderWalkMap(content, walks, footer, reset, photos, destinations);
}

function renderDayWalks(content, date, day, { routes, photos }) {
  return renderDayRoutes(content, routes, walkMarkers(date, day, photos));
}

function renderMovementDay(content, date, parts, photos, activate) {
  const walks = [], destinations = [];
  for (const part of parts) {
    const edit = () => {
      activate();
      AndroidTimeline.movementActivity(date, part.start, part.end);
    };
    if (part.stop) {
      destinations.push({ name: part.title, position: part.stop, color: part.color, open: edit });
    } else {
      walks.push({ id: part.routeId, name: part.title, edit, timestamps: part.timestamps,
        segments: part.segments.map(segment => segment.map(([lat, lon]) => [lon, lat])) });
    }
  }
  return renderDayRoutes(content, walks, photos, destinations);
}

async function loadMovementPhotos(date) {
  const [day, walks] = await Promise.all([loadDay(date), loadWalks(date)]);
  return walkMarkers(date, day, walks.photos);
}

async function fillWalks(node) {
  const preview = node.querySelector('.walk-preview');
  preview.setAttribute('aria-busy', 'true');
  const { date } = node.dataset;
  try {
    const data = await Promise.all([loadDay(date), loadWalks(date)]);
    if (!node.isConnected || inlineWalkMaps.has(node)) return;
    if (timelinePanel.hidden) return;
    if (!preview.getClientRects().length) return;
    const map = renderDayWalks(preview, date, ...data);
    if (map) inlineWalkMaps.set(node, map);
  } catch (error) {
    preview.replaceChildren(element('p', error.message));
  } finally {
    preview.removeAttribute('aria-busy');
  }
}

async function showDetail() {
  if (!library || loading) return;
  const hash = location.hash.slice(1);
  const [kind, value] = hash.split('=');
  routeMap?.remove();
  routeMap = undefined;
  if (!value || !['journal', 'walks', 'route'].includes(kind)) {
    if (detail.open) detail.close();
    return;
  }
  detailHash = hash;
  if (viewer.open) viewer.close();
  const content = byId('detail-content');
  const title = byId('detail-title');
  title.textContent = kind === 'journal' ? 'Journal' : 'Walk routes';
  content.replaceChildren(element('p', 'Loading…'));
  if (!detail.open) detail.showModal();
  try {
    if (kind === 'route') {
      const route = await get('/api/route/' + encodeURIComponent(value));
      if (location.hash.slice(1) !== hash || !detail.open) return;
      title.textContent = route.name;
      const downloads = (route.parts ?? [route]).map(recording => {
        const label = route.parts ? 'Download ' + recording.name : 'Download original route';
        const download = element('a', label);
        download.href = '/route-file/' + recording.id;
        download.download = recording.filename;
        const paragraph = element('p');
        paragraph.append(download);
        return paragraph;
      });
      if (route.recording_stats?.estimated) {
        downloads.unshift(element('p', 'Duration and average speed use estimated timing for older recordings.'));
      }
      if (route.recording_stats?.canAddToCalendar) {
        const calendar = element('button', 'Add to calendar');
        calendar.type = 'button';
        calendar.onclick = () => AndroidTimeline.addWalkToCalendar(route.id);
        downloads.unshift(calendar);
      }
      if (route.visits?.length) {
        const places = element('details');
        places.append(element('summary', 'Visited places (' + route.visits.length + ')'));
        const list = element('ol');
        const date = new Intl.DateTimeFormat(undefined, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
        for (const stop of route.visits.sort((a, b) => a.arrival - b.arrival)) {
          const coordinates = stop.lat.toFixed(5) + ', ' + stop.lon.toFixed(5);
          const item = element('li');
          const title = [stop.name, stop.description].filter(Boolean).join(' · ') || coordinates;
          item.append(element('strong', title),
            element('div', date.formatRange(new Date(stop.arrival), new Date(stop.departure))
              + ' · ' + Math.round(stop.duration / 60000) + ' min'),
            element('small', (title === coordinates ? '' : coordinates + ' · ') + '±' + Math.round(stop.accuracy) + ' m'));
          list.append(item);
        }
        places.append(list);
        downloads.unshift(places);
      }
      if (route.visitWarning) downloads.unshift(element('p', route.visitWarning));
      routeMap = renderWalkMap(content, [{ ...route, color: walkColor(0) }], downloads);
      return;
    }
    const day = await loadDay(encodeURIComponent(value));
    if (location.hash.slice(1) !== hash || !detail.open) return;
    title.textContent += ' · ' + formatDay(value);
    if (kind === 'journal') {
      content.replaceChildren(...journalParagraphs(day.journal));
    } else if (day.routes.length === 1) {
      location.replace('#route=' + day.routes[0].id);
    } else if (day.routes.length) {
      const walks = await loadWalks(value);
      if (location.hash.slice(1) !== hash || !detail.open) return;
      routeMap = renderDayWalks(content, value, day, walks);
    } else {
      content.replaceChildren(element('p', 'No walks for this date.'));
    }
  } catch (error) {
    if (location.hash.slice(1) === hash) content.replaceChildren(element('p', error.message));
  }
}

function focusCalendar() {
  if (!calendarPanel.hidden) {
    calendarFrame.contentDocument?.dispatchEvent(new Event('calendar-tab-entered'));
  }
}

calendarFrame.addEventListener('load', focusCalendar);
window.timelineNetworkAvailable = () => {
  if (calendarFrame.hasAttribute('src')) {
    calendarFrame.contentWindow?.dispatchEvent(new Event('calendar-network-restored'));
  } else if (JSON.parse(AndroidTimeline.savedCalendarAccount())) {
    calendarFrame.src = '/calendar/';
  }
};
function dismissCalendarPanel() {
  if (calendarPanel.hidden) return false;
  return calendarFrame.contentDocument?.dispatchEvent(new Event('calendar-dismiss-panel', { cancelable: true })) === false;
}

document.addEventListener('click', event => {
  if (document.querySelector('dialog:modal')) return;
  for (const section of timeline.querySelectorAll('.day-disclosure[open]')) {
    if (!section.contains(event.target)) section.open = false;
  }
  if (!calendarPanel.hidden && !calendarPanel.contains(event.target)) {
    dismissCalendarPanel();
  }
}, { capture: true });
document.addEventListener('keydown', event => {
  if (event.key !== 'Escape') return;
  const modal = document.activeElement?.closest('dialog:modal')
    ?? [...document.querySelectorAll('dialog:modal')].at(-1);
  const section = document.activeElement?.closest('.day-disclosure[open]');
  if (modal) {
    if (modal.requestClose) modal.requestClose();
    else modal.close();
  } else if (section) {
    section.open = false;
    section.querySelector('summary').focus();
  } else if (!dismissCalendarPanel()) {
    return;
  }
  event.preventDefault();
}, { capture: true });

function updatePanel() {
  const isCalendar = location.hash === '#calendar';
  const activeTab = isCalendar ? 'Calendar' : labels[currentView];
  document.title = activeTab === 'Timeline' ? 'Life Timeline' : `${activeTab} · Life Timeline`;
  for (const control of [...viewButtons, calendarTab]) {
    const active = isCalendar ? control === calendarTab : control.dataset.view === currentView;
    if (active) control.setAttribute('aria-current', 'page');
    else control.removeAttribute('aria-current');
  }
  updateWalkView(isCalendar);
  if (timelinePanel.hidden === isCalendar) return;
  if (isCalendar) timelineScroll = window.scrollY;
  timelinePanel.hidden = isCalendar;
  calendarPanel.hidden = !isCalendar;
  document.body.classList.toggle('calendar-active', isCalendar);
  if (isCalendar) {
    if (calendarFrame.hasAttribute('src')) {
      focusCalendar();
    } else {
      calendarFrame.src = '/calendar/';
    }
  } else {
    window.scrollTo(0, timelineScroll);
    updatePhotoStreak();
    for (const map of inlineWalkMaps.values()) map.invalidateSize({ pan: false });
    for (const preview of timeline.querySelectorAll('.day-disclosure[open] .walk-preview:empty')) {
      fillWalks(preview.closest('.timeline-day'));
    }
  }
}

function selectTimelineView(view, preferredMonth) {
  const changedView = currentView !== view;
  currentView = view;
  if (location.hash === '#calendar') history.replaceState(null, '', location.pathname);
  updatePanel();
  if (library && (changedView || preferredMonth)) renderView(preferredMonth);
  if (changedView) window.scrollTo(0, 0);
}

for (const button of viewButtons) {
  button.addEventListener('click', () => selectTimelineView(button.dataset.view));
}
select.addEventListener('change', () => jumpToMonth(select.selectedIndex));
sort.addEventListener('change', () => {
  localStorage.setItem('timeline-order', sort.value);
  if (library) renderView();
  window.scrollTo(0, 0);
});
window.addEventListener('scroll', () => {
  if (!scrollingFrame && !monthScrubber.hidden) {
    scrollingFrame = requestAnimationFrame(previewScrolledMonth);
  }
}, { passive: true });
monthRange.addEventListener('input', () => {
  const index = Number(monthRange.value);
  const stop = scrubberStops()[index];
  if (stop) monthRange.setAttribute('aria-valuetext', scrubberLabel(stop));
  previewMonth(index);
});
monthRange.addEventListener('change', () => jumpToMonth(Number(monthRange.value)));
monthRange.addEventListener('pointerdown', () => {
  scrubbing = true;
  monthScrubber.classList.add('scrubbing');
});
function finishScrubbing() {
  if (!scrubbing) return;
  scrubbing = false;
  monthScrubber.classList.remove('scrubbing');
  monthRange.blur();
  revealMonthPreview();
}
window.addEventListener('pointerup', finishScrubbing);
window.addEventListener('pointercancel', finishScrubbing);
monthRange.addEventListener('pointermove', event => {
  if (scrubbing || event.pointerType !== 'mouse') return;
  const track = monthRange.getBoundingClientRect();
  const fraction = Math.max(0, Math.min(1, (event.clientY - track.top) / track.height));
  previewMonth(Math.round(fraction * (scrubberStops().length - 1)));
});
monthRange.addEventListener('pointerleave', () => previewMonth(Number(monthRange.value)));
byId('photo-folders-button').addEventListener('click', () => {
  if (!library) return;
  const folders = new Set(library.days.flatMap(day => (day.photo_folders ?? []).map(row => row.folder)));
  const rows = [...folders].sort((a, b) => a.localeCompare(b)).map(folder => {
    const row = element('label', '', 'folder-row');
    const checkbox = element('input');
    checkbox.type = 'checkbox';
    checkbox.value = folder;
    checkbox.checked = !excludedFolders.has(folder);
    row.append(checkbox, element('span', folder));
    return row;
  });
  byId('folder-list').replaceChildren(...rows);
  byId('folder-search').value = '';
  byId('hide-whatsapp').checked = hideWhatsApp;
  photoFolders.returnValue = '';
  photoFolders.showModal();
});
byId('folder-search').addEventListener('input', event => {
  const match = event.currentTarget.value.toLowerCase();
  for (const row of byId('folder-list').children) {
    row.hidden = !row.textContent.toLowerCase().includes(match);
  }
});
for (const [id, checked] of [['select-folders', true], ['clear-folders', false]]) {
  byId(id).addEventListener('click', () => {
    for (const checkbox of photoFolders.querySelectorAll('#folder-list input')) checkbox.checked = checked;
  });
}
photoFolders.addEventListener('close', () => {
  if (photoFolders.returnValue !== 'apply') return;
  const keepMonth = select.value;
  for (const checkbox of photoFolders.querySelectorAll('#folder-list input')) {
    if (checkbox.checked) excludedFolders.delete(checkbox.value);
    else excludedFolders.add(checkbox.value);
  }
  hideWhatsApp = byId('hide-whatsapp').checked;
  localStorage.setItem('photo-folders', JSON.stringify({ excluded: [...excludedFolders], hideWhatsApp }));
  window.scrollTo(0, 0);
  renderView(keepMonth);
});
viewer.addEventListener('keydown', event => {
  if (event.target.tagName === 'VIDEO') return;
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault();
    stepMedia(event.key === 'ArrowLeft' ? -1 : 1);
  }
});
viewer.addEventListener('close', () => {
  if (!viewer.open) stopViewerMedia();
});
byId('previous').onclick = () => stepMedia(-1);
byId('next').onclick = () => stepMedia(1);
detail.addEventListener('close', () => {
  if (detail.open) return;
  routeMap?.remove();
  routeMap = undefined;
  if (location.hash.slice(1) === detailHash) history.replaceState(null, '', location.pathname);
});
window.addEventListener('hashchange', () => {
  updatePanel();
  showDetail();
});

const appearance = byId('appearance');
const themeMode = byId('theme-mode');
const darkMode = byId('dark-mode-button');

window.handleAndroidBack = () => {
  const dismiss = doc => {
    const modal = doc.activeElement?.closest('dialog:modal') ?? [...doc.querySelectorAll('dialog:modal')].at(-1);
    if (!modal) return false;
    if (modal.requestClose) modal.requestClose();
    else modal.close();
    return true;
  };
  if (dismiss(document)) return true;
  if (calendarPanel.hidden) {
    if (currentView === 'timeline') return false;
    selectTimelineView('timeline');
    return true;
  }
  const calendar = calendarFrame.contentDocument;
  if (calendar && dismiss(calendar)) return true;
  if (dismissCalendarPanel()) return true;
  selectTimelineView(currentView);
  return true;
};
const accentField = byId('theme-accent');
const contrastMessage = byId('appearance-contrast');
const colorFields = appearanceColors.map(field => [field, byId(field.key)]);
const fontField = byId(themeFontKey);

function loadAppearanceFields() {
  const saved = readAppearance();
  themeMode.value = saved.mode;
  darkMode.setAttribute('aria-pressed', String(saved.mode === 'dark'));
  fontField.value = saved.font;
  for (const [field, input] of colorFields) input.value = saved.colors[field.key];
  previewAppearance();
}

function previewAppearance() {
  const colors = Object.fromEntries(colorFields.map(([field, input]) => [field.key, input.value]));
  const appearance = { mode: themeMode.value, font: fontField.value, colors };
  applyAppearance(appearance);
  calendarFrame.contentDocument?.dispatchEvent(new CustomEvent('calendar-appearance-preview', { detail: appearance }));
  AndroidTimeline.theme(colors['theme-background'], colorContrast(colors['theme-background'], '#ffffff') > colorContrast(colors['theme-background'], '#000000'));
  contrastMessage.hidden = ['theme-background', 'theme-panel'].every(
    key => colorContrast(colors['theme-text'], colors[key]) >= 4.5,
  );
}

function updateAccent() {
  accentField.value = themeAccent(readAccentSettings());
  applyAccent(accentField.value);
}

function saveAccent(color) {
  const accent = readAccentSettings();
  if (color) accent.themeColors[accent.theme] = color;
  else delete accent.themeColors[accent.theme];
  localStorage.setItem(calendarPreferencesKey, JSON.stringify({ ...readCalendarPreferences(), ...accent }));
  updateAccent();
}

accentField.addEventListener('input', () => applyAccent(accentField.value));
accentField.addEventListener('change', () => saveAccent(accentField.value));
window.addEventListener('storage', event => {
  if (event.key === calendarPreferencesKey || event.key === null) updateAccent();
  if (isAppearanceStorageKey(event.key)) loadAppearanceFields();
});
updateAccent();

for (const [field, input] of colorFields) {
  input.addEventListener('input', previewAppearance);
  input.addEventListener('change', () => localStorage.setItem(appearanceColorKey(field, themeMode.value), input.value));
}
fontField.addEventListener('input', previewAppearance);
fontField.addEventListener('change', () => localStorage.setItem(themeFontKey, fontField.value.trim()));
function saveThemeMode() {
  localStorage.setItem(themeModeKey, themeMode.value);
  loadAppearanceFields();
}

themeMode.addEventListener('change', saveThemeMode);
darkMode.addEventListener('click', () => {
  themeMode.value = themeMode.value === 'dark' ? 'light' : 'dark';
  saveThemeMode();
});
loadAppearanceFields();
byId('appearance-button').addEventListener('click', () => appearance.showModal());
byId('reset-appearance').addEventListener('click', () => {
  for (const [field] of colorFields) localStorage.removeItem(appearanceColorKey(field, themeMode.value));
  localStorage.removeItem(themeFontKey);
  saveAccent();
  loadAppearanceFields();
});

byId('sync-all').onclick = () => AndroidTimeline.syncAll();
window.syncCalendarNow = () => {
  if (!calendarFrame.hasAttribute('src')) {
    if (!JSON.parse(AndroidTimeline.savedCalendarAccount())) {
      AndroidTimeline.syncNotice('Sign in to Calendar to merge events.');
      return;
    }
    calendarFrame.src = '/calendar/';
  }
  const request = () => calendarFrame.contentWindow.dispatchEvent(new Event('calendar-manual-sync'));
  if (calendarFrame.contentDocument?.getElementById('merge-events') &&
      calendarFrame.contentDocument.readyState === 'complete') request();
  else calendarFrame.addEventListener('load', request, { once: true });
};
byId('library-sources').addEventListener('click', () => AndroidTimeline.sources());

document.addEventListener('click', event => {
  const original = event.target.closest('a[download]');
  if (!original) return;
  event.preventDefault();
  AndroidTimeline.download(original.href);
});

let refreshTimer;
window.refreshTimeline = start;

async function start() {
  clearTimeout(refreshTimer);
  loading = true;
  try {
    const summary = await get('/api/summary');
    if (summary.loading) {
      refreshTimer = setTimeout(start, 1000);
      return;
    }
    const position = timelinePanel.hidden ? timelineScroll : window.scrollY;
    dayData.clear();
    walkData.clear();
    const alreadyLoaded = Boolean(library);
    library = summary;
    if (alreadyLoaded) movementHistory.refreshDates();
    else updateWalkView();
    renderView(select.value);
    if (!timelinePanel.hidden) window.scrollTo(0, position);
    loading = false;
    showDetail();
  } catch {
    byId('status').textContent = 'Could not load the timeline. Retrying…';
    refreshTimer = setTimeout(start, 3000);
  }
}
updatePanel();
if (!calendarFrame.hasAttribute('src')) window.timelineNetworkAvailable();
start();
