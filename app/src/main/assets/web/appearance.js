export const calendarPreferencesKey = 'calendarPreferences';
export const themeModeKey = 'theme-mode';
export const themeFontKey = 'theme-font';
export const themeDefaults = { blue: '#2563eb', violet: '#7048a5', forest: '#26734d', dark: '#246eb5' };
export const appearanceColors = [
  { key: 'theme-background', property: '--background-color-01', light: '#f5f7fa', dark: '#121929' },
  { key: 'theme-panel', property: '--background-color-03', light: '#ffffff', dark: '#181f31' },
  { key: 'theme-text', property: '--text', light: '#111827', dark: '#e2e8f0' },
];

export function appearanceColorKey(field, mode) {
  return mode === 'dark' ? field.key + '-dark' : field.key;
}

export function isAppearanceStorageKey(key) {
  return key === null || key === themeModeKey || key === themeFontKey
    || appearanceColors.some(field => key === field.key || key === field.key + '-dark');
}

export function readAppearance(mode = loadThemeMode()) {
  return {
    mode,
    font: localStorage.getItem(themeFontKey) ?? '',
    colors: Object.fromEntries(appearanceColors.map(field => [
      field.key, normalizeAccent(localStorage.getItem(appearanceColorKey(field, mode))) ?? field[mode],
    ])),
  };
}

export function applyAppearance({ mode, font, colors }) {
  const root = document.documentElement;
  root.dataset.colorScheme = mode;
  for (const field of appearanceColors) root.style.setProperty(field.property, colors[field.key]);
  root.toggleAttribute('data-custom-palette', appearanceColors.some(field => colors[field.key] !== field[mode]));
  const family = font.trim();
  if (family) root.style.setProperty('--font-family', `${CSS.escape(family)}, var(--interface-font)`);
  else root.style.removeProperty('--font-family');
}

export function normalizeAccent(color) {
  return typeof color === 'string' && /^#[0-9a-f]{6}$/i.test(color) ? color.toLowerCase() : undefined;
}

export function readCalendarPreferences() {
  try {
    const saved = JSON.parse(localStorage.getItem(calendarPreferencesKey));
    if (saved && typeof saved === 'object' && !Array.isArray(saved)) return saved;
  } catch {
    // Discard malformed preferences.
  }
  return {};
}

export function loadThemeMode() {
  const saved = localStorage.getItem(themeModeKey);
  if (saved === 'dark' || saved === 'light') return saved;

  // Keep the old Calendar dark setting if no Timeline mode has been chosen.
  const mode = readCalendarPreferences().theme === 'dark' ? 'dark' : 'light';
  localStorage.setItem(themeModeKey, mode);
  return mode;
}

export function readAccentSettings() {
  const saved = readCalendarPreferences();
  const theme = Object.hasOwn(themeDefaults, saved.theme) ? saved.theme : 'blue';
  const themeColors = {};
  for (const name of Object.keys(themeDefaults)) {
    const color = normalizeAccent(saved.themeColors?.[name]);
    if (color) themeColors[name] = color;
  }
  if (!saved.sharedAccent) {
    // Keep existing Calendar overrides, with the old Timeline accents as fallbacks.
    for (const [name, key] of [['blue', 'theme-accent'], ['dark', 'theme-accent-dark']]) {
      const color = normalizeAccent(localStorage.getItem(key));
      if (color && !themeColors[name]) themeColors[name] = color;
    }
  }
  return { theme, themeColors, sharedAccent: true };
}

export function themeAccent({ theme, themeColors }) {
  return themeColors[theme] ?? themeDefaults[theme];
}

function relativeLuminance(color) {
  const channels = [1, 3, 5].map(index => parseInt(color.slice(index, index + 2), 16) / 255);
  const linear = channels.map(value => value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4);
  return linear[0] * 0.2126 + linear[1] * 0.7152 + linear[2] * 0.0722;
}

export function colorContrast(first, second) {
  const a = relativeLuminance(first) + 0.05;
  const b = relativeLuminance(second) + 0.05;
  return Math.max(a, b) / Math.min(a, b);
}

export function accentForeground(color) {
  const luminance = relativeLuminance(color);
  return (luminance + 0.05) / 0.05 >= 1.05 / (luminance + 0.05) ? '#000000' : '#ffffff';
}

export function applyAccent(color) {
  const styles = document.documentElement.style;
  styles.setProperty('--theme-accent', color);
  styles.setProperty('--theme-on-accent', accentForeground(color));
}
