const map = L.map('map', {maxZoom:19, attributionControl:false});
L.control.attribution({prefix:false}).addTo(map);
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
  attribution:'© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
  maxZoom:19
}).addTo(map);
const layers = L.layerGroup().addTo(map);
let bounds;
const fit = L.control({position:'topright'});
fit.onAdd = () => {
  const button = L.DomUtil.create('button');
  button.textContent = 'Whole day';
  L.DomEvent.disableClickPropagation(button);
  button.onclick = () => bounds && frame(bounds);
  return button;
};
fit.addTo(map);
function frame(points) {
  map.fitBounds(points, {padding:[22,22],maxZoom:17});
}
function focusPart(points) { frame(points); }
function drawDay(parts) {
  layers.clearLayers();
  bounds = L.latLngBounds([]);
  for (const [label,color,points,stop] of parts) {
    bounds.extend(L.latLngBounds(points));
    const mark = stop || points.length === 1
      ? L.circleMarker(stop || points[0], {radius:7,color:'white',weight:2,fillColor:color,fillOpacity:1})
      : L.polyline(points,{color,weight:5,opacity:.88});
    const text = document.createElement('span');
    text.textContent = label;
    mark.addTo(layers).bindPopup(text);
  }
  if(bounds.isValid()) frame(bounds);
}
