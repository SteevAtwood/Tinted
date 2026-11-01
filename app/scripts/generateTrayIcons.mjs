// Regenerates the tray PNGs from the SVGs: electron scripts/generateTrayIcons.mjs
// Runs in Electron because Chromium is already here to draw an SVG onto a transparent canvas.
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { app, BrowserWindow } from 'electron';

const dir = join(dirname(fileURLToPath(import.meta.url)), '..', 'assets', 'icons');
const ICONS = [
  { name: 'trayOn', svg: 'shield.svg', color: '#60A5FA' },
  // Black with alpha, and "Template" in the name, so macOS tints it for the menu bar.
  { name: 'trayOffTemplate', svg: 'shield.svg', color: '#000000' },
  { name: 'trayError', svg: 'shield-alert.svg', color: '#F87171' },
];
const SIZES = [
  { suffix: '', pixels: 18 },
  { suffix: '@2x', pixels: 36 },
];

function draw(svg, color, pixels) {
  const source = svg.replaceAll('currentColor', color);
  return `new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => {
      const canvas = document.createElement('canvas');
      canvas.width = canvas.height = ${pixels};
      canvas.getContext('2d').drawImage(image, 0, 0, ${pixels}, ${pixels});
      resolve(canvas.toDataURL('image/png'));
    };
    image.onerror = () => reject(new Error('cannot draw icon'));
    image.src = 'data:image/svg+xml,' + encodeURIComponent(${JSON.stringify(source)});
  })`;
}

async function generate() {
  const window = new BrowserWindow({
    show: false,
    webPreferences: { backgroundThrottling: false },
  });
  await window.loadURL('data:text/html,<!doctype html><title>icons</title>');
  for (const { name, svg, color } of ICONS) {
    const source = readFileSync(join(dir, svg), 'utf8');
    for (const { suffix, pixels } of SIZES) {
      const url = await window.webContents.executeJavaScript(draw(source, color, pixels));
      writeFileSync(join(dir, `${name}${suffix}.png`), Buffer.from(url.split(',')[1], 'base64'));
    }
  }
}

setTimeout(() => {
  console.error('timed out');
  app.exit(1);
}, 20_000);

app
  .whenReady()
  .then(generate)
  .then(() => app.exit(0))
  .catch((error) => {
    console.error(error.name);
    app.exit(1);
  });
