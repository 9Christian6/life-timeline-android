export function attachMovementHistory(open, get, formatDay) {
  const dialog = document.getElementById('movement-history');
  const date = document.getElementById('movement-date');
  const places = document.getElementById('movement-places');
  const fit = document.getElementById('movement-fit');
  const status = document.getElementById('movement-status');
  const mapElement = document.getElementById('movement-map');
  const activities = document.getElementById('movement-activities');
  let map, layers, bounds;
  let generation = 0;

  function showStatus(message = '') {
    status.textContent = message;
    status.hidden = !message;
  }

  function frame(target) {
    if (map && target?.isValid()) map.fitBounds(target, { padding: [20, 20], maxZoom: 17 });
  }

  function draw(parts, recenter) {
    activities.replaceChildren();
    mapElement.hidden = parts.length === 0;
    fit.disabled = mapElement.hidden;
    if (!parts.length) {
      layers?.clearLayers();
      showStatus('No activities recorded for this date.');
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
      recenter = true;
    }
    map.invalidateSize({ pan: false });
    layers.clearLayers();
    bounds = L.latLngBounds([]);
    for (const part of parts) {
      bounds.extend(L.latLngBounds(part.points));
      const selectPart = () => {
        frame(L.latLngBounds(part.stop ? [part.stop] : part.points));
        AndroidTimeline.movementActivity(date.value, part.start, part.end);
      };
      const layer = part.stop || part.points.length === 1
        ? L.circleMarker(part.stop || part.points[0], { radius: 7, color: '#fff', weight: 2, fillColor: part.color, fillOpacity: 1 })
        : L.polyline(part.points, { color: part.color, weight: 5 });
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
    if (!dialog.open || !date.value) return;
    const request = ++generation;
    if (recenter) {
      activities.replaceChildren();
      layers?.clearLayers();
      fit.disabled = true;
      showStatus('Loading activities…');
    }
    try {
      const { parts } = await get('/api/movement/' + encodeURIComponent(date.value));
      if (request === generation && dialog.open) draw(parts, recenter);
    } catch (error) {
      if (request === generation && dialog.open) showStatus(error.message);
    }
  }

  open.onclick = async () => {
    if (dialog.open) return;
    const request = ++generation;
    const previous = date.value;
    date.disabled = true;
    date.replaceChildren();
    showStatus('Loading recorded dates…');
    dialog.showModal();
    try {
      const { dates } = await get('/api/movement');
      if (!dialog.open || request !== generation) return;
      date.replaceChildren(...dates.map(day => new Option(formatDay(day), day)));
      if (!dates.length) {
        showStatus('No locations recorded yet.');
        return;
      }
      if (dates.includes(previous)) date.value = previous;
      date.disabled = false;
      await loadDay();
    } catch (error) {
      if (dialog.open && request === generation) showStatus(error.message);
    }
  };
  date.onchange = () => loadDay();
  places.onclick = () => AndroidTimeline.movementPlaces();
  fit.onclick = () => frame(bounds);
  dialog.addEventListener('close', () => {
    if (dialog.open) return;
    generation++;
    map?.remove();
    map = layers = bounds = undefined;
    activities.replaceChildren();
    mapElement.hidden = true;
    fit.disabled = true;
  });
  window.refreshMovementHistory = () => loadDay(false);
  window.focusMovementPart = points => frame(L.latLngBounds(points));
}
