export function attachMovementHistory(get) {
  const panel = document.getElementById('movement-history');
  const date = document.getElementById('movement-date');
  const places = document.getElementById('movement-places');
  const fit = document.getElementById('movement-fit');
  const pan = document.getElementById('movement-pan');
  const status = document.getElementById('movement-status');
  const mapElement = document.getElementById('movement-map');
  const activities = document.getElementById('movement-activities');
  const dateFormat = new Intl.DateTimeFormat(undefined, {
    weekday: 'short', year: 'numeric', month: 'short', day: 'numeric', timeZone: 'UTC',
  });
  const touch = matchMedia('(pointer: coarse)');
  let map, layers, bounds;
  let generation = 0;

  function showStatus(message = '') {
    status.textContent = message;
    status.hidden = !message;
  }

  function frame(target) {
    if (map && target?.isValid()) map.fitBounds(target, { padding: [20, 20], maxZoom: 17 });
  }

  function setPan(enabled) {
    pan.setAttribute('aria-pressed', String(enabled));
    pan.textContent = enabled ? 'Done moving map' : 'Pan and zoom map';
    if (!map) return;
    map.dragging[enabled ? 'enable' : 'disable']();
    map.touchZoom[enabled ? 'enable' : 'disable']();
  }

  function draw(parts, recenter) {
    activities.replaceChildren();
    mapElement.hidden = parts.length === 0;
    fit.disabled = mapElement.hidden;
    pan.hidden = !touch.matches || mapElement.hidden;
    if (!parts.length) {
      layers?.clearLayers();
      showStatus('No walks or destinations for this date.');
      return;
    }
    if (!map) {
      map = L.map(mapElement, { maxZoom: 19, scrollWheelZoom: false });
      map.attributionControl.setPrefix(false);
      L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
        attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
        maxZoom: 19,
      }).addTo(map);
      layers = L.layerGroup().addTo(map);
      if (touch.matches) setPan(false);
      recenter = true;
    }
    map.invalidateSize({ pan: false });
    layers.clearLayers();
    bounds = L.latLngBounds([]);
    for (const part of parts) {
      const points = part.stop ? [part.stop] : part.segments.flat();
      const partBounds = L.latLngBounds(points);
      bounds.extend(partBounds);
      const selectPart = () => {
        frame(partBounds);
        if (part.routeId) location.hash = 'route=' + encodeURIComponent(part.routeId);
        else AndroidTimeline.movementActivity(date.value, part.start, part.end);
      };
      const layer = points.length === 1
        ? L.circleMarker(points[0], { radius: 7, color: '#fff', weight: 2, fillColor: part.color, fillOpacity: 1 })
        : L.polyline(part.segments, { color: part.color, weight: 5 });
      layer.addTo(layers).on('click', selectPart);
      const item = document.createElement('li');
      const button = document.createElement('button');
      const dot = document.createElement('span');
      dot.className = 'walk-swatch';
      dot.style.backgroundColor = part.color;
      button.type = 'button';
      button.append(dot, part.title);
      button.onclick = selectPart;
      item.append(button);
      activities.append(item);
    }
    if (recenter) frame(bounds);
    showStatus();
  }

  async function loadDay(recenter = true) {
    if (panel.hidden || !date.value) return;
    const request = ++generation;
    if (recenter) {
      activities.replaceChildren();
      layers?.clearLayers();
      fit.disabled = true;
      showStatus('Loading activities…');
    }
    try {
      const { parts } = await get('/api/movement/' + encodeURIComponent(date.value));
      if (request === generation && !panel.hidden) draw(parts, recenter);
    } catch (error) {
      if (request === generation && !panel.hidden) showStatus(error.message);
    }
  }

  async function loadDates(recenter = true) {
    const request = ++generation;
    const previous = date.value;
    date.disabled = true;
    if (recenter) showStatus('Loading recorded dates…');
    try {
      const { dates } = await get('/api/movement');
      if (panel.hidden || request !== generation) return;
      date.replaceChildren(...dates.map(day => new Option(dateFormat.format(new Date(day)), day)));
      if (!dates.length) {
        showStatus('No walks or destinations recorded yet.');
        return;
      }
      if (dates.includes(previous)) date.value = previous;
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
    map?.remove();
    map = layers = bounds = undefined;
    activities.replaceChildren();
    mapElement.hidden = true;
    fit.disabled = true;
    pan.hidden = true;
  }

  date.onchange = () => loadDay();
  places.onclick = () => AndroidTimeline.movementPlaces();
  fit.onclick = () => frame(bounds);
  pan.onclick = () => setPan(pan.getAttribute('aria-pressed') === 'false');
  window.refreshMovementHistory = () => loadDay(false);
  window.focusMovementPart = points => frame(L.latLngBounds(points));
  return { setVisible, refreshDates: () => { if (!panel.hidden) loadDates(false); } };
}
