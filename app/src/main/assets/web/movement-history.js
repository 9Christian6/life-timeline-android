export function attachMovementHistory(get, renderDay, loadPhotos) {
  const panel = document.getElementById('movement-history');
  const date = document.getElementById('movement-date');
  const places = document.getElementById('movement-places');
  const status = document.getElementById('movement-status');
  const content = document.getElementById('movement-map');
  const dateFormat = new Intl.DateTimeFormat(undefined, {
    weekday: 'short', year: 'numeric', month: 'short', day: 'numeric', timeZone: 'UTC',
  });
  let map;
  let generation = 0;

  function showStatus(message = '') {
    status.textContent = message;
    status.hidden = !message;
  }

  function clearMap() {
    map?.remove();
    map = undefined;
    content.replaceChildren();
  }

  function draw(day, parts, photos, recenter) {
    const center = recenter ? null : map?.getCenter();
    const zoom = map?.getZoom();
    const walk = content.querySelector('.walk-picker select')?.value;
    const position = content.querySelector('.walk-scrubber input')?.value;
    clearMap();
    if (!parts.length) {
      showStatus('No walks or destinations for this date.');
      return;
    }
    map = renderDay(content, day, parts, photos);
    const picker = content.querySelector('.walk-picker select');
    const range = content.querySelector('.walk-scrubber input');
    if (!recenter && picker && [...picker.options].some(option => option.value === walk)) {
      picker.value = walk;
      picker.dispatchEvent(new Event('change'));
    }
    if (!recenter && range && position !== undefined && (!picker || picker.value === walk)) {
      range.value = position;
      range.dispatchEvent(new Event('input'));
    }
    if (center) map.stop().setView(center, zoom, { animate: false });
    showStatus();
  }

  async function loadDay(recenter = true) {
    if (panel.hidden || !date.value) return;
    const request = ++generation;
    const day = date.value;
    if (recenter) {
      clearMap();
      showStatus('Loading activities…');
    }
    try {
      const { parts } = await get('/api/movement/' + encodeURIComponent(day));
      if (request !== generation || panel.hidden) return;
      const photos = day !== 'undated' && parts.some(part => part.routeId)
        ? await loadPhotos(day).catch(() => []) : [];
      if (request === generation && !panel.hidden) draw(day, parts, photos, recenter);
    } catch (error) {
      if (request === generation && !panel.hidden) showStatus(error.message);
    }
  }

  async function loadDates(recenter = true) {
    const request = ++generation;
    const previous = date.value;
    if (recenter) {
      date.disabled = true;
      showStatus('Loading recorded dates…');
    }
    try {
      const { dates, hasUndated } = await get('/api/movement');
      if (panel.hidden || request !== generation) return;
      const options = dates.map(day => new Option(dateFormat.format(new Date(day)), day));
      if (hasUndated) options.push(new Option('Undated walks', 'undated'));
      date.replaceChildren(...options);
      if (!options.length) {
        date.disabled = true;
        clearMap();
        showStatus('No walks or destinations recorded yet.');
        return;
      }
      if (options.some(option => option.value === previous)) date.value = previous;
      date.disabled = false;
      await loadDay(recenter || previous !== date.value);
    } catch (error) {
      if (!panel.hidden && request === generation) showStatus(error.message);
    }
  }

  function setVisible(visible) {
    if (visible === !panel.hidden) return;
    panel.hidden = !visible;
    if (visible) {
      loadDates();
      return;
    }
    generation++;
    clearMap();
  }

  date.onchange = () => loadDay();
  places.onclick = () => AndroidTimeline.movementPlaces();
  window.refreshMovementHistory = () => loadDay(false);
  window.focusMovementPart = points => {
    const bounds = L.latLngBounds(points);
    if (map && bounds.isValid()) map.fitBounds(bounds, { padding: [24, 24], maxZoom: 17 });
  };
  return { setVisible, refreshDates: () => { if (!panel.hidden) loadDates(false); } };
}
