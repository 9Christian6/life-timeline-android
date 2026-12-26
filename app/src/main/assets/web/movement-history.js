export function attachMovementHistory({ get, renderDay, loadPhotos, monthLabel, onScrollStops, viewportLine }) {
  const panel = document.getElementById('movement-history');
  const places = document.getElementById('movement-places');
  const status = document.getElementById('movement-status');
  const list = document.getElementById('movement-days');
  const dateFormat = new Intl.DateTimeFormat(undefined, {
    weekday: 'long', year: 'numeric', month: 'long', day: 'numeric', timeZone: 'UTC',
  });
  const cards = new Map();
  const headings = new Map();
  let activeCard;
  let datesRequest = 0;

  const observer = new IntersectionObserver(entries => {
    if (panel.hidden) return;
    for (const entry of entries) {
      const card = cards.get(entry.target.dataset.movementDay);
      if (card?.node !== entry.target) continue;
      card.nearby = entry.isIntersecting;
      if (card.nearby) {
        if (!card.map && !card.request) loadCard(card);
      } else {
        releaseCard(card);
      }
    }
  }, { rootMargin: '350px 0px' });

  function showStatus(message = '') {
    status.textContent = message;
    status.hidden = !message;
  }

  function createCard(day) {
    const node = document.createElement('article');
    const header = document.createElement('header');
    const title = document.createElement('h3');
    const note = document.createElement('p');
    const content = document.createElement('div');
    node.className = 'day';
    node.dataset.movementDay = day;
    header.className = 'day-header';
    const label = day === 'undated' ? 'Undated walks' : dateFormat.format(new Date(day));
    title.textContent = label;
    note.className = 'movement-card-status';
    note.hidden = true;
    note.setAttribute('role', 'status');
    content.className = 'movement-card-content';
    content.setAttribute('aria-busy', 'true');
    header.append(title);
    node.append(header, note, content);
    return { day, label, node, note, content, nearby: false, map: null, request: null, view: null };
  }

  function saveView(card) {
    if (!card.map) return;
    card.view = {
      center: card.map.getCenter(),
      zoom: card.map.getZoom(),
      walk: card.content.querySelector('.walk-picker select')?.value,
      position: card.content.querySelector('.walk-scrubber input')?.value,
    };
  }

  function clearMap(card) {
    card.map?.remove();
    card.map = null;
    card.content.replaceChildren();
  }

  function releaseCard(card) {
    if (!card.map && !card.request) return;
    card.request = null;
    const height = card.content.getBoundingClientRect().height;
    if (height) card.content.style.minHeight = height + 'px';
    saveView(card);
    clearMap(card);
    // Keep the space occupied by offscreen maps so a long list does not jump.
    if (!card.content.style.minHeight && card.note.hidden) card.content.setAttribute('aria-busy', 'true');
  }

  function setCardNote(card, message = '') {
    card.note.textContent = message;
    card.note.hidden = !message;
  }

  function preserveScroll(card, update) {
    const anchor = card.node.getBoundingClientRect().bottom <= viewportLine()
      ? card.node.nextElementSibling : null;
    const top = anchor?.getBoundingClientRect().top;
    update();
    if (anchor) window.scrollBy(0, anchor.getBoundingClientRect().top - top);
  }

  function draw(card, parts, photos) {
    saveView(card);
    clearMap(card);
    card.content.removeAttribute('aria-busy');
    card.content.style.minHeight = '';
    if (!parts.length) {
      setCardNote(card, 'No walks or destinations for this date.');
      return;
    }
    card.map = renderDay(card.content, card.day, parts, photos, () => { activeCard = card; });
    const picker = card.content.querySelector('.walk-picker select');
    const range = card.content.querySelector('.walk-scrubber input');
    const view = card.view;
    if (view && picker && [...picker.options].some(option => option.value === view.walk)) {
      picker.value = view.walk;
      picker.dispatchEvent(new Event('change'));
    }
    if (view && range && view.position !== undefined && (!picker || picker.value === view.walk)) {
      range.value = view.position;
      range.dispatchEvent(new Event('input'));
    }
    if (view) card.map.stop().setView(view.center, view.zoom, { animate: false });
    setCardNote(card);
  }

  async function loadCard(card) {
    const request = {};
    card.request = request;
    card.content.setAttribute('aria-busy', 'true');
    const current = () => !panel.hidden && card.nearby && card.request === request;

    try {
      const { parts } = await get('/api/movement/' + encodeURIComponent(card.day));
      if (!current()) return;
      const photos = card.day !== 'undated' && parts.some(part => part.routeId)
        ? await loadPhotos(card.day).catch(() => []) : [];
      if (current()) preserveScroll(card, () => draw(card, parts, photos));
    } catch (error) {
      if (current()) {
        preserveScroll(card, () => {
          card.content.removeAttribute('aria-busy');
          if (!card.map) card.content.style.minHeight = '';
          setCardNote(card, error.message);
        });
      }
    } finally {
      if (card.request === request) {
        card.request = null;
        card.content.removeAttribute('aria-busy');
      }
    }
  }

  async function loadDates() {
    const request = ++datesRequest;
    if (!cards.size) showStatus('Loading recorded dates…');
    try {
      const { dates, hasUndated } = await get('/api/movement');
      if (panel.hidden || request !== datesRequest) return;
      const days = hasUndated ? [...dates, 'undated'] : dates;
      const remaining = new Set(days);
      for (const [day, card] of cards) {
        if (remaining.has(day)) continue;
        observer.unobserve(card.node);
        releaseCard(card);
        card.node.remove();
        cards.delete(day);
      }
      const months = new Map();
      const ordered = [];
      for (const day of days) {
        const month = day === 'undated' ? null : day.slice(0, 7);
        if (month && !months.has(month)) {
          let heading = headings.get(month);
          if (!heading) {
            heading = document.createElement('h3');
            heading.className = 'movement-month';
            heading.textContent = monthLabel(month);
            headings.set(month, heading);
          }
          months.set(month, heading);
          ordered.push(heading);
        }
        if (!cards.has(day)) cards.set(day, createCard(day));
        ordered.push(cards.get(day).node);
      }
      for (const [month, heading] of headings) {
        if (months.has(month)) continue;
        heading.remove();
        headings.delete(month);
      }
      let next = list.firstElementChild;
      for (const node of ordered) {
        if (node !== next) list.insertBefore(node, next);
        next = node.nextElementSibling;
      }
      for (const card of cards.values()) observer.observe(card.node);
      const stops = months.size > 1
        ? [...months.values()].map(heading => [heading.textContent, heading])
        : dates.map(day => {
          const { label, node } = cards.get(day);
          return [label, node];
        });
      if (hasUndated) {
        const { label, node } = cards.get('undated');
        stops.push([label, node]);
      }
      onScrollStops(stops);
      showStatus(days.length ? '' : 'No walks or destinations recorded yet.');
      refreshNearby();
    } catch (error) {
      if (!panel.hidden && request === datesRequest) showStatus(error.message);
    }
  }

  function refreshNearby() {
    if (panel.hidden) return;
    for (const card of cards.values()) {
      if (card.nearby) loadCard(card);
    }
  }

  function setVisible(visible) {
    if (visible === !panel.hidden) return;
    if (visible) {
      panel.hidden = false;
      loadDates();
      return;
    }
    datesRequest++;
    observer.disconnect();
    for (const card of cards.values()) {
      card.nearby = false;
      releaseCard(card);
    }
    panel.hidden = true;
  }

  function visibleCard() {
    return [...cards.values()].find(card => {
      if (!card.map) return false;
      const rect = card.node.getBoundingClientRect();
      return rect.bottom > 0 && rect.top < innerHeight;
    });
  }

  places.onclick = () => {
    activeCard = visibleCard();
    AndroidTimeline.movementPlaces();
  };
  window.refreshMovementHistory = refreshNearby;
  window.focusMovementPart = points => {
    const map = (activeCard?.map ? activeCard : visibleCard())?.map;
    const bounds = L.latLngBounds(points);
    if (map && bounds.isValid()) map.fitBounds(bounds, { padding: [24, 24], maxZoom: 17 });
  };
  return { setVisible, refreshDates: () => { if (!panel.hidden) loadDates(); } };
}
