// Second half of npm run readme-images: sets the window pictures on a drawn desktop.
// usage: electron scripts/readmeCompose.mjs <folder with the captures> <folder to write to>
// Runs in Electron for the reason the icon scripts do: Chromium is already here to do the drawing.
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { app, BrowserWindow } from 'electron';

const [captures, output] = process.argv.slice(2);
const page = join(dirname(fileURLToPath(import.meta.url)), 'readmeImages.html');
/** Sizes in CSS pixels. They match the figures in readmeImages.html. */
const FIGURES = [
  { name: 'hero', width: 1100, height: 640 },
  { name: 'states', width: 1100, height: 124 },
  { name: 'clean', width: 960, height: 350 },
];

async function draw(figure) {
  const window = new BrowserWindow({
    show: false,
    width: figure.width,
    height: figure.height,
    useContentSize: true,
    frame: false,
    transparent: true,
  });
  try {
    await window.loadFile(page, {
      query: {
        figure: figure.name,
        captures: pathToFileURL(captures).href,
        // The clipboard after Clean, as readmeImages.mjs read it from the app.
        pasted: readFileSync(join(captures, 'pasted.txt'), 'utf8').trim(),
      },
    });
    await window.webContents.executeJavaScript('window.drawn');
    const image = await window.webContents.capturePage();
    writeFileSync(join(output, `${figure.name}.png`), image.toPNG());
  } finally {
    window.destroy();
  }
}

app.dock?.hide();
// Each figure has its own window, and closing one must not end the run.
app.on('window-all-closed', () => {});
app
  .whenReady()
  .then(async () => {
    if (!captures || !output) {
      throw new Error('usage: electron scripts/readmeCompose.mjs <captures> <output>');
    }
    mkdirSync(output, { recursive: true });
    for (const figure of FIGURES) {
      await draw(figure);
    }
    app.quit();
  })
  .catch((error) => {
    console.error(error instanceof Error ? error.message : 'cannot draw the pictures');
    app.exit(1);
  });
