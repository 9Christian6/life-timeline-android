const map = L.map('map', { maxZoom: 19, attributionControl: false });
const tiles = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
  attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
});
L.control.attribution({ prefix: false }).addTo(map);
const outline = L.polyline([], { color: '#ffffff', weight: 8, interactive: false });
const line = L.polyline([], { color: '#176752', weight: 4, interactive: false });
const start = L.circleMarker([0, 0], { radius: 5, color: '#ffffff', weight: 2, fillColor: '#176752', fillOpacity: 1 });
const finish = L.circleMarker([0, 0], { radius: 5, color: '#ffffff', weight: 2, fillColor: '#173e62', fillOpacity: 1 });
const position = L.circleMarker([0, 0], {
  radius: 8, color: '#ffffff', weight: 3, fillColor: '#142b23', fillOpacity: 1, interactive: false,
});
const scrubber = document.getElementById('walk-scrubber');
const range = document.getElementById('walk-position');
let initialized = false;
let positionAt;

const FitControl = L.Control.extend({
  options: { position: 'topright' },
  onAdd() {
    const button = L.DomUtil.create('button', 'fit-walk');
    button.type = 'button';
    button.textContent = 'Fit walk';
    L.DomEvent.disableClickPropagation(button);
    L.DomEvent.on(button, 'click', fitWalk);
    return button;
  },
});

function fitWalk() {
  map.fitBounds(line.getBounds(), { padding: [30, 30], maxZoom: 17 });
}

function walkPosition(segments) {
  // Start each recording where the previous recording ended in time or distance.
  const timed = segments.every(segment => segment[0][2] >= 0)
    && segments.some(segment => segment.at(-1)[2] > 0);
  let progress = 0;
  const samples = segments.flatMap(segment => segment.map(([latitude, longitude, seconds], index) => {
    const point = [latitude, longitude];
    if (index > 0) {
      const [previousLatitude, previousLongitude, previousSeconds] = segment[index - 1];
      progress += timed ? seconds - previousSeconds : map.distance([previousLatitude, previousLongitude], point);
    }
    return { point, progress, startsSegment: index === 0 };
  }));
  const first = samples[0];
  const last = samples.at(-1);
  if (!last.progress) samples.forEach((sample, index) => { sample.progress = index; });

  return fraction => {
    if (fraction <= 0) return first.point;
    if (fraction >= 1) return last.point;
    const target = fraction * last.progress;
    let low = 1;
    let high = samples.length - 1;
    while (low < high) {
      const middle = Math.floor((low + high) / 2);
      if (samples[middle].progress <= target) low = middle + 1;
      else high = middle;
    }
    const before = samples[low - 1];
    const after = samples[low];
    // Separate recordings have no route between them.
    if (after.startsSegment) return before.point;
    const offset = (target - before.progress) / (after.progress - before.progress);
    return before.point.map((coordinate, index) => coordinate + offset * (after.point[index] - coordinate));
  };
}

function showPosition(follow = false) {
  const fraction = range.valueAsNumber / Number(range.max);
  const point = positionAt(fraction);
  position.setLatLng(point);
  range.setAttribute('aria-valuetext', fraction === 0 ? 'Start of walk'
    : fraction === 1 ? 'End of walk' : (fraction * 100).toFixed(1) + '% of walk');
  if (follow) {
    map.stop();
    map.panInside(point, { padding: [18, 18], animate: false });
  }
}

range.addEventListener('input', () => showPosition(true));

function showWalk(segments, fit) {
  if (!segments.length) return;
  if (!initialized) {
    initialized = true;
    scrubber.hidden = false;
    tiles.addTo(map);
    outline.addTo(map);
    line.addTo(map);
    start.addTo(map);
    finish.addTo(map);
    position.addTo(map);
    new FitControl().addTo(map);
  }
  const path = segments.map(segment => segment.map(([latitude, longitude]) => [latitude, longitude]));
  outline.setLatLngs(path);
  line.setLatLngs(path);
  start.setLatLng(path[0][0]);
  const last = path.at(-1);
  finish.setLatLng(last[last.length - 1]);
  positionAt = walkPosition(segments);
  showPosition();
  if (fit) fitWalk();
}
