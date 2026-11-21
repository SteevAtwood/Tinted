// Draws the app icon, docs/DESIGN.md §12: a blue glass shield on a dark rounded square, 1024 px.
// electron-builder turns assets/icon.png into the .icns at package time.
//
//   electron scripts/generateAppIcon.mjs
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { app, BrowserWindow } from 'electron';

const assets = join(dirname(fileURLToPath(import.meta.url)), '..', 'assets');
const shield = readFileSync(join(assets, 'icons', 'shield.svg'), 'utf8').replaceAll(
  'currentColor',
  '#60A5FA',
);

// macOS icons leave a margin around the shape: the square takes about 80% of the canvas.
const DRAW = `new Promise((resolve, reject) => {
  const size = 1024;
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = size;
  const ctx = canvas.getContext('2d');
  const inset = size * 0.1;
  const side = size - inset * 2;
  const radius = side * 0.22;
  ctx.beginPath();
  ctx.roundRect(inset, inset, side, side, radius);
  const bg = ctx.createLinearGradient(0, inset, 0, inset + side);
  bg.addColorStop(0, '#1f2430');
  bg.addColorStop(1, '#0f1218');
  ctx.fillStyle = bg;
  ctx.fill();
  // The glass edge: a faint highlight along the top, a ring in the protected blue.
  ctx.lineWidth = size * 0.012;
  ctx.strokeStyle = 'rgba(59, 130, 246, 0.55)';
  ctx.stroke();
  const glow = ctx.createRadialGradient(size / 2, size * 0.42, 0, size / 2, size * 0.42, side * 0.5);
  glow.addColorStop(0, 'rgba(59, 130, 246, 0.35)');
  glow.addColorStop(1, 'rgba(59, 130, 246, 0)');
  ctx.fillStyle = glow;
  ctx.fill();
  const image = new Image();
  image.onload = () => {
    const w = side * 0.56;
    ctx.shadowColor = 'rgba(96, 165, 250, 0.6)';
    ctx.shadowBlur = size * 0.05;
    ctx.drawImage(image, (size - w) / 2, (size - w) / 2, w, w);
    resolve(canvas.toDataURL('image/png'));
  };
  image.onerror = () => reject(new Error('cannot draw the shield'));
  image.src = 'data:image/svg+xml,' + encodeURIComponent(${JSON.stringify(shield)});
})`;

setTimeout(() => {
  console.error('timed out');
  app.exit(1);
}, 20_000);

app
  .whenReady()
  .then(async () => {
    const window = new BrowserWindow({
      show: false,
      webPreferences: { backgroundThrottling: false },
    });
    await window.loadURL('data:text/html,<!doctype html><title>icon</title>');
    const url = await window.webContents.executeJavaScript(DRAW);
    writeFileSync(join(assets, 'icon.png'), Buffer.from(url.split(',')[1], 'base64'));
    app.exit(0);
  })
  .catch((error) => {
    console.error(error.name);
    app.exit(1);
  });
