export const aspects = ['Native', '3:2', '4:3', '16:9', '1:1', '4:5', '9:16'];
export const defaultGuides = { aspect: 'Native', grid: 'None', portrait: false, safe: 0, opacity: 35 };

export function cropBox(width, height, aspect) {
  const [a, b] = aspect.split(':').map(Number);
  const ratio = a / b;
  if (!Number.isFinite(ratio)) return { x: 0, y: 0, width, height };
  const w = Math.min(width, height * ratio);
  const h = Math.min(height, width / ratio);
  return { x: (width - w) / 2, y: (height - h) / 2, width: w, height: h };
}

export function fitFrame(spaceWidth, spaceHeight, width, height) {
  if (!width || !height) return { width: 0, height: 0 };
  const scale = Math.min(spaceWidth / width, spaceHeight / height);
  return { width: width * scale, height: height * scale };
}

export function deliveredRate(times, now) {
  if (!times.length) return null;
  if (now - times.at(-1) >= 2000) return 0;
  const recent = times.filter(t => now - t <= 3000);
  return recent.length < 2 ? null : (recent.length - 1) * 1000 / (recent.at(-1) - recent[0]);
}

export function obsCameras(search) {
  const ids = [...new Set(new URLSearchParams(search).getAll('camera'))];
  if (ids.length > 4 || ids.some(id => !id.trim() || id.length > 255 || /[/\\?#]/.test(id) || id === '.' || id === '..')) return [];
  return ids;
}

export function readPresets(id) {
  try {
    const list = JSON.parse(localStorage.getItem('camera-guides:' + id) || '[]');
    return list.filter(p => typeof p?.name === 'string' && p.name.length <= 60 &&
      aspects.includes(p.aspect) && ['None', 'Thirds', 'Center'].includes(p.grid) &&
      typeof p.portrait === 'boolean' && [0,5,10].includes(p.safe) &&
      Number.isFinite(p.opacity) && p.opacity >= 0 && p.opacity <= 100).slice(0,20);
  } catch { return []; }
}
