// Checks that keep the page honest. Every number the page marks with `data-fact` is compared with
// its source in this repository, and where the wording carries the meaning the words around the
// number are read too. The labels of its drawings are compared with the app's own strings. The
// markup is held to a small closed set of elements and attributes, so that everything the page
// loads or links to is something these checks read.
//
// Two numbers have no source a test can read. The count of tests is compared with the README's
// sentence, since nothing here can count tests without running them. The size of the dmg is only
// checked for its form: the release checklist has a step for it.
//
// Run: node --test site/site.test.mjs
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const root = resolve(here, '..');
const publicDir = join(here, 'public');
const REPO = 'https://github.com/SteevAtwood/Tinted';
const CSP =
  "default-src 'none'; style-src 'self'; font-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'";

/**
 * The page is written with these elements and attributes only, spelled as here, plus `data-` and
 * `aria-` attributes. None of the elements loads or runs anything by itself, and the one attribute
 * that names a file or an address is `href`, on `link` and on `a`. Add to the lists on purpose,
 * after a look at what the new name can load.
 */
const ELEMENTS = new Set(
  (
    'html head meta title link body header nav main section article footer div p span h1 h2 h3 ' +
    'ul ol li dl dt dd figure figcaption a b i u br code kbd svg path rect'
  ).split(' '),
);
const ATTRIBUTES = new Set(
  (
    'lang charset name content http-equiv property rel href type sizes as crossorigin class id ' +
    'role tabindex width height viewBox fill fill-opacity stroke stroke-width stroke-linecap ' +
    'stroke-linejoin x y rx d'
  ).split(' '),
);
/** A start tag whose attributes are bare or written name="value". */
const START_TAG =
  /<([A-Za-z][A-Za-z0-9]*)((?:\s+[A-Za-z_:][A-Za-z0-9_:.-]*(?:="[^"]*")?)*)\s*\/?>/g;

/** Every file of the repository these checks depend on. The workflow has to watch each of them. */
const watched = new Set();
const watch = (path) => {
  watched.add(path);
  return join(root, path);
};
const read = (path) => readFileSync(watch(path), 'utf8');
const json = (path) => JSON.parse(read(path));

const html = read('site/public/index.html');
const css = read('site/public/styles.css');
const readme = read('README.md');
const benchmarks = read('docs/benchmarks.md');
const install = read('docs/install.md');
const notices = read('THIRD_PARTY_NOTICES.md');
const workflow = read('.github/workflows/site.yml');
const sensor = read('app/src/main/clipboardSensor.ts');
const settings = read('app/src/main/settings.ts');
const view = read('app/src/renderer/view.ts');
const buildJre = read('app/scripts/buildJre.sh');
const pom = read('core/pom.xml');
const rules = json('rules/tinted-rules.json').rules;
const policy = json('policies/default.json');
const manifest = json('fixtures/manifest.json');
const ui = json('app/src/renderer/i18n/en.json');
const { version } = json('app/package.json');

const ruleById = new Map(rules.map((rule) => [rule.id, rule]));
const collapse = (string) => string.replace(/\s+/g, ' ').trim();

/** Every start tag of the page: its name, its attributes, and the text up to the next tag. */
const tags = [...html.matchAll(START_TAG)].map((m) => ({
  name: m[1],
  attrs: Object.fromEntries(
    [...m[2].matchAll(/([A-Za-z_:][A-Za-z0-9_:.-]*)(?:="([^"]*)")?/g)].map((a) => [
      a[1],
      a[2] ?? '',
    ]),
  ),
  text: collapse(html.slice(m.index + m[0].length).match(/^[^<]*/)[0]),
}));
const withAttribute = (attribute) => tags.filter((tag) => attribute in tag.attrs);
const withClass = (name) =>
  tags.filter((tag) => (tag.attrs.class ?? '').split(/\s+/).includes(name));

/**
 * The page as a reader meets it: tags dropped, each marked number kept as ⟦fact:value⟧, so a check
 * can look at the words around a number and not only at the number.
 */
const text = html
  .replace(/<span data-fact="([^"]+)">([^<]*)<\/span>/g, '⟦$1:$2⟧')
  .replace(/<[a-z0-9]+\b[^>]*\bdata-fact="([^"]+)"[^>]*>([^<]*)</g, ' ⟦$1:$2⟧ <')
  .replace(/<[^>]+>/g, ' ')
  .replaceAll('&lt;', '<')
  .replaceAll('&amp;', '&')
  .replace(/\s+/g, ' ');

/** The facts some check has read. The last test holds this against the facts the page marks. */
const checked = new Set();

/** Every value the page shows for one fact; a fact may appear in more than one place. */
function shown(fact) {
  const values = [...text.matchAll(new RegExp(`⟦${fact}:([^⟧]*)⟧`, 'g'))].map((m) => m[1].trim());
  assert.ok(values.length > 0, `the page shows no "${fact}"`);
  checked.add(fact);
  return values;
}

function assertShown(fact, expected) {
  for (const value of shown(fact)) {
    assert.equal(value, String(expected), `"${fact}" on the page`);
  }
}

/** Every place a fact is shown sits inside the words given: its unit, and what it is a number of. */
function assertWorded(fact, pattern) {
  const worded = [...text.matchAll(pattern)].length;
  assert.equal(worded, shown(fact).length, `"${fact}" is shown without the words ${pattern}`);
}

/** The action the default policy gives a rule: the allowlist first, then the first matching rule. */
function actionFor(rule) {
  if (policy.allowlist?.ruleIds?.includes(rule.id)) {
    return 'ALLOW';
  }
  const field = { severity: rule.severity, category: rule.category, ruleId: rule.id };
  for (const { match, action } of policy.rules) {
    if (Object.entries(match).every(([key, allowed]) => allowed.includes(field[key]))) {
      return action;
    }
  }
  return policy.defaultAction;
}

function listItems(marker) {
  const list = html.match(new RegExp(`<ul class="tags" role="list" ${marker}>([\\s\\S]*?)</ul>`));
  assert.ok(list, `no tag list marked ${marker}`);
  const items = [...list[1].matchAll(/<li(?: class="([^"]*)")?>([^<]+)<\/li>/g)].map((m) => ({
    kind: m[1] ?? '',
    text: collapse(m[2]),
  }));
  assert.ok(items.length > 0, `the tag list marked ${marker} is empty`);
  assert.equal(
    items.length,
    list[1].split('<li').length - 1,
    `an item of the list marked ${marker} is written in a form these checks do not read`,
  );
  return items;
}

/** One of the app's strings with its values filled in, as the app's own `t()` does. */
function uiString(key, values = {}) {
  assert.ok(key in ui, `the app has no string "${key}"`);
  return ui[key].replace(/\{(\w+)\}/g, (_, name) => {
    assert.ok(values[name] !== undefined, `"${key}" needs a value for {${name}}`);
    return String(values[name]);
  });
}

function ruleName(id) {
  assert.ok(ruleById.has(id), `no rule "${id}"`);
  return ruleById.get(id).name;
}

/** A p95 from the loopback table of docs/benchmarks.md, in milliseconds. */
function loopbackP95(payload, secrets) {
  const section = benchmarks
    .split(/^## /m)
    .find((part) => part.startsWith('`/v1/check` over loopback'));
  assert.ok(section, 'docs/benchmarks.md has no section on /v1/check over loopback');
  const rows = section
    .split('\n')
    .filter((line) => line.startsWith('|'))
    .map((line) =>
      line
        .split('|')
        .slice(1, -1)
        .map((cell) => cell.trim()),
    );
  const column = rows[0].indexOf('p95 ms');
  assert.ok(column > 0, 'the loopback table has no "p95 ms" column');
  const row = rows.find((cells) => cells[0] === payload && cells[1] === secrets);
  assert.ok(row, `the loopback table has no row for ${payload}, ${secrets}`);
  const value = Number(row[column]);
  assert.ok(value > 0, `the p95 for ${payload}, ${secrets} is not a number`);
  return value;
}

test('the page is written with the elements and attributes these checks read', () => {
  // A comment fails here too: the checks read the markup as text and would take what a comment
  // holds for part of the page.
  const unread = html
    .replace(/^<!doctype html>/i, '')
    .replace(START_TAG, '')
    .replace(/<\/[A-Za-z][A-Za-z0-9]*\s*>/g, '');
  const at = unread.indexOf('<');
  assert.ok(at < 0, `a tag these checks cannot read: ${unread.slice(at, at + 60)}`);

  for (const { name, attrs } of tags) {
    assert.ok(ELEMENTS.has(name), `<${name}> is not an element these checks know`);
    for (const attribute of Object.keys(attrs)) {
      assert.ok(
        ATTRIBUTES.has(attribute) || /^(?:data|aria)-[a-z-]+$/.test(attribute),
        `"${attribute}" on <${name}> is not an attribute these checks know`,
      );
    }
    assert.ok(!('href' in attrs) || name === 'a' || name === 'link', `an href on <${name}>`);
  }

  const marks = [...text.matchAll(/⟦/g)].length;
  assert.equal(marks, withAttribute('data-fact').length, 'a marked number holds more than text');
});

test('rule counts match the rule file', () => {
  assertShown('rules-total', rules.length);
  assertShown('rules-gitleaks', rules.filter((r) => r.source === 'gitleaks').length);
  assertShown('rules-tinted', rules.filter((r) => r.source === 'tinted').length);
  assertWorded('rules-total', /⟦rules-total:\d+⟧ rules\b/g);
  assertWorded('rules-gitleaks', /⟦rules-gitleaks:\d+⟧ of the rules come from gitleaks\b/g);
  assertWorded('rules-tinted', /⟦rules-tinted:\d+⟧ were written for Tinted\b/g);
});

test('the replaced and flagged split matches the default policy', () => {
  const actions = rules.map(actionFor);
  assert.deepEqual(
    [...new Set(actions)].sort(),
    ['REDACT', 'WARN'],
    'the page explains two outcomes only',
  );
  assertShown('rules-replace', actions.filter((a) => a === 'REDACT').length);
  assertShown('rules-warn', actions.filter((a) => a === 'WARN').length);
  assertWorded('rules-replace', /⟦rules-replace:\d+⟧ Replaced with a placeholder\b/g);
  assertWorded('rules-warn', /⟦rules-warn:\d+⟧ Flagged, replaced only when you ask\b/g);
});

test('every named service and kind has a rule with the outcome the page gives it', () => {
  const ids = {
    'hugging face': 'huggingface',
    'private keys': 'private-key',
    'json web tokens': 'jwt',
    'passwords in connection strings': 'connection-string-password',
    'authorization headers': 'authorization-header',
  };
  const replaced = listItems('data-services').filter((item) => item.kind !== 'tags__more');
  assert.ok(replaced.length >= 20);
  for (const { text: tag } of replaced) {
    const prefix = ids[tag.toLowerCase()] ?? tag.toLowerCase().replace(/[^a-z0-9]/g, '');
    const matching = rules.filter((r) => r.id === prefix || r.id.startsWith(`${prefix}-`));
    assert.ok(matching.length > 0, `no rule for "${tag}"`);
    assert.ok(
      matching.some((r) => actionFor(r) === 'REDACT'),
      `"${tag}" is listed as replaced, but no rule of it is`,
    );
  }

  const flagged = rules.filter((r) => actionFor(r) === 'WARN');
  for (const { text: tag } of listItems('data-flagged')) {
    const found =
      tag === 'client and access IDs'
        ? ['-client-id', '-access-id'].every((end) => flagged.some((r) => r.id.endsWith(end)))
        : flagged.some((r) => r.name === tag);
    assert.ok(found, `"${tag}" is listed as flagged, but no flagged rule carries it`);
  }
});

test('the version, the file name and the Macs it is for match the app and the install guide', () => {
  assertShown('version', version);
  assertShown('dmg', `Tinted-${version}-arm64.dmg`);
  // The page says twice which Macs the release is for. The install guide is where that is kept.
  assert.match(
    install,
    /\|\s*Apple silicon \(M1 and later\)\s*\|\s*`Tinted-<version>-arm64\.dmg`\s*\|/,
    'docs/install.md no longer gives the arm64 file to Apple silicon, M1 and later',
  );
  assert.ok(
    install.includes(`Release ${version} has the Apple silicon file only.`),
    'docs/install.md no longer says that this release has the Apple silicon file only',
  );
  assertWorded('dmg', /⟦dmg:[^⟧]+⟧ · for Apple silicon Macs, M1 and later\b/g);
  assert.match(text, /Release ⟦version:[^⟧]+⟧ is for Apple silicon\./);
  for (const size of shown('dmg-size')) {
    assert.match(size, /^\d+ MB$/, 'the size of the dmg');
  }
});

test('the numbers about disguised secrets match the fixture manifest', () => {
  const adversarial = manifest.cases.filter((c) => c.label === 'ADV');
  assertShown('adversarial-total', adversarial.length);
  assertShown('adversarial-caught', adversarial.filter((c) => c.status === 'caught').length);
  assertWorded(
    'adversarial-total',
    /of the ⟦adversarial-total:\d+⟧ such shapes in the test set, Tinted catches ⟦adversarial-caught:\d+⟧\./g,
  );
  assertWorded('adversarial-caught', /Tinted catches ⟦adversarial-caught:\d+⟧\./g);
});

test('the timings and the size limit match the source', () => {
  const pollMs = Number(sensor.match(/const POLL_MS = ([\d_]+);/)[1].replaceAll('_', ''));
  const undoMs = Number(sensor.match(/const UNDO_WINDOW_MS = ([\d_]+);/)[1].replaceAll('_', ''));
  assertShown('poll-ms', pollMs);
  assertWorded('poll-ms', /⟦poll-ms:\d+⟧ ms\b/g);
  assert.equal(pollMs, 500, 'the page also says "twice a second"');
  assert.ok(text.includes('twice a second'));
  assertShown('undo-seconds', undoMs / 1000);
  assertWorded('undo-seconds', /⟦undo-seconds:\d+⟧ seconds\b/g);
  // The limit is 1 MiB. The page gives it in the megabytes a Mac shows, rounded down, so that it
  // never promises a check that does not happen.
  const megabytes = Math.floor(policy.maxInputBytes / 1_000_000);
  assert.ok(
    policy.maxInputBytes / 1_000_000 - megabytes < 0.1,
    'the size limit is no longer close to a whole number of megabytes: word it again',
  );
  assertShown('max-mb', megabytes);
  assertWorded('max-mb', /⟦max-mb:\d+⟧ MB\b/g);
});

test('the speed it claims is the one docs/benchmarks.md measured', () => {
  const [payload] = shown('speed-size');
  assertShown('speed-size', payload);
  // Each number is an upper bound: the next whole millisecond above the measured p95.
  assertShown('speed-floor', Math.floor(loopbackP95(payload, 'none')) + 1);
  assertShown('speed-ceiling', Math.floor(loopbackP95(payload, 'dense')) + 1);
  // So each has to read as a bound, in milliseconds, and name the text it was measured on, in the
  // words the document uses for its two texts.
  assert.ok(
    collapse(benchmarks).includes(
      '`none` holds no secret, `sparse` one fake AWS key in the middle, `dense` one on every tenth line.',
    ),
    'docs/benchmarks.md describes its texts in other words now: look at the page again',
  );
  assertWorded(
    'speed-size',
    /(?:Measured over loopback on|ms to check) ⟦speed-size:[^⟧]+⟧ of code\b/g,
  );
  assertWorded('speed-floor', /under ⟦speed-floor:\d+⟧ ms with no secret in the text\b/g);
  assertWorded(
    'speed-ceiling',
    /(?:under ⟦speed-ceiling:\d+⟧ ms with an AWS key on every tenth line \(p95\)|<⟦speed-ceiling:\d+⟧ ms to check ⟦speed-size:[^⟧]+⟧ of code with a key on every tenth line \(p95\))/g,
  );
});

test('the count of tests is the one the README states', () => {
  const stated = readme.match(/About (\d+) automated tests/);
  assert.ok(stated, 'the README no longer says how many tests there are');
  assertShown('tests-about', stated[1]);
  assertWorded('tests-about', /(?:≈ ?|About )⟦tests-about:\d+⟧ automated tests/g);
});

test('the runtime has as many modules as the build script lists', () => {
  const words = ['zero', 'one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine'];
  const modules = buildJre.match(/^MODULES="([^"]+)"/m);
  assert.ok(modules, 'app/scripts/buildJre.sh no longer lists its modules in MODULES');
  assertShown('jre-modules', words[modules[1].split(',').length]);
  assertWorded('jre-modules', /⟦jre-modules:\w+⟧ modules\b/g);
});

test('the Java it names is the one the core is built for', () => {
  const release = pom.match(/<maven\.compiler\.release>(\d+)<\/maven\.compiler\.release>/);
  assert.ok(release, 'core/pom.xml no longer sets maven.compiler.release');
  assertShown('java-version', release[1]);
  assertWorded('java-version', /\bJava ⟦java-version:\d+⟧/g);
});

test('the drawings use the wording of the app', () => {
  const labels = withAttribute('data-ui');
  // Exact on purpose: a label that loses its mark is no longer compared with anything.
  assert.equal(labels.length, 21, 'the labels of the drawings that carry data-ui');
  for (const { attrs, text: label } of labels) {
    const key = attrs['data-ui'];
    let expected;
    if (key === 'footer.today') {
      const warnings = Number(attrs['data-warnings']);
      expected = uiString(key, {
        hidden: attrs['data-hidden'],
        warnings: uiString(warnings === 1 ? 'footer.warning' : 'footer.warnings', { n: warnings }),
      });
    } else {
      expected = uiString(key, {
        n: attrs['data-n'],
        ruleName: attrs['data-rule'] && ruleName(attrs['data-rule']),
      });
    }
    if (/Many$/.test(key)) {
      assert.ok(Number(attrs['data-n']) > 1, `"${key}" is the app's wording for more than one`);
    }
    // The app follows "Cleaned" with the placeholder. The drawing shows the word alone.
    assert.equal(label, expected.replace(/\s*·\s*$/, ''), `"${key}" in a drawing`);
  }
  const named = withAttribute('data-rule-name');
  assert.equal(named.length, 3, 'the rule names in the drawings that carry data-rule-name');
  for (const { attrs, text: label } of named) {
    assert.equal(label, ruleName(attrs['data-rule-name']), 'a rule named in a drawing');
  }
});

test('the toast in the drawing has one action, as in the app', () => {
  assert.ok(
    view.includes("action: found ? 'clean' : 'undo'"),
    'the toast of the app no longer has exactly one action: look at the drawing of step 2 again',
  );
  const buttons = tags.filter((tag) => /(?:^|\s)ask__btn/.test(tag.attrs.class ?? ''));
  assert.deepEqual(
    buttons.map((tag) => tag.attrs['data-ui']),
    ['action.cleanShort'],
  );
});

test('the shortcuts are the defaults of the app', () => {
  const glyphs = { CommandOrControl: '⌘', Shift: '⇧' };
  const keysOf = (setting) => {
    const value = settings.match(new RegExp(`^  ${setting}: '([^']+)',$`, 'm'));
    assert.ok(value, `no default for ${setting} in app/src/main/settings.ts`);
    return value[1]
      .replaceAll('\\\\', '\\')
      .split('+')
      .map((key) => glyphs[key] ?? key);
  };
  const hints = withClass('pill__key').map((tag) => tag.text);
  assert.ok(hints.length > 0);
  for (const hint of hints) {
    assert.equal(hint, keysOf('hotkey').join(''), 'the shortcut on a pill');
  }
  const rows = [
    ...html.matchAll(
      /<span class="keys keys--glass">((?:<kbd>[^<]*<\/kbd>)+)<\/span\s*><span>([^<]+)<\/span>/g,
    ),
  ].map((m) => ({ keys: [...m[1].matchAll(/<kbd>([^<]*)<\/kbd>/g)].map((k) => k[1]), does: m[2] }));
  assert.deepEqual(rows, [
    { keys: keysOf('hotkey'), does: 'pause and resume' },
    { keys: keysOf('pillHotkey'), does: 'hide and show the pill' },
  ]);
});

test('every placeholder in the drawings is one the engine could write', () => {
  const placeholders = [...html.matchAll(/\[\[TINT:([^\]]*)\]\]/g)].map((m) => m[1]);
  assert.ok(placeholders.length >= 3);
  for (const body of placeholders) {
    const parts = body.match(/^([A-Z0-9_]+):[0-9a-f]{6}$/);
    assert.ok(parts, `[[TINT:${body}]] is not in the form the engine writes`);
    const id = parts[1].toLowerCase().replaceAll('_', '-');
    assert.ok(ruleById.has(id), `no rule "${id}" behind [[TINT:${body}]]`);
  }
});

test('the page runs no script and carries no inline style', () => {
  // The lists of elements and attributes keep these out already. They are named here once more,
  // so that a careless addition to the lists fails too.
  for (const name of ['script', 'style', 'iframe', 'object', 'embed', 'base', 'form']) {
    assert.ok(!ELEMENTS.has(name), `<${name}> is among the elements the page may use`);
  }
  for (const attribute of ATTRIBUTES) {
    assert.ok(
      !/^(?:style|srcset|ping|on.*)$/.test(attribute),
      `"${attribute}" is among the attributes the page may use`,
    );
  }
  const equivalents = withAttribute('http-equiv');
  assert.equal(equivalents.length, 1, 'one http-equiv and no more: the content security policy');
  assert.equal(equivalents[0].attrs['http-equiv'], 'Content-Security-Policy');
  assert.equal(
    equivalents[0].attrs.content,
    CSP,
    'the content security policy changed: change it here on purpose too',
  );
});

test('everything the page loads is a file beside it, and nothing else is published', () => {
  const links = tags.filter((tag) => tag.name === 'link');
  assert.ok(
    links.every((tag) => tag.attrs.href),
    'a link element without an href',
  );
  const loaded = [
    ...links.map((tag) => tag.attrs.href),
    ...[...css.matchAll(/url\(\s*["']?([^"')]+)["']?\s*\)/gi)].map((m) => m[1]),
  ];
  assert.ok(loaded.length >= 6, 'the stylesheet, three icons and two fonts');
  assert.ok(!/@import|image-set\(/i.test(css), 'the stylesheet loads something outside url()');
  for (const target of loaded) {
    // The site is served from /Tinted/, so a path from the root of the host would miss it.
    assert.ok(
      !/^(?:[a-z][a-z0-9+.-]*:|\/)/i.test(target) && !target.split('/').includes('..'),
      `"${target}" is not a path inside site/public`,
    );
    assert.ok(existsSync(join(publicDir, target)), `"${target}" is missing from site/public`);
  }

  const published = readdirSync(publicDir, { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile())
    .map((entry) => relative(publicDir, join(entry.parentPath, entry.name)));
  for (const file of published) {
    const known =
      file === 'index.html' || loaded.includes(file) || /^fonts\/OFL-.+\.txt$/.test(file);
    assert.ok(known, `${file} is in site/public, but the page does not use it`);
  }
});

test('links lead to sections of the page or to files of this repository', () => {
  const headingAnchor = (heading) =>
    heading
      .toLowerCase()
      .replace(/[^a-z0-9 -]/g, '')
      .trim()
      .replaceAll(' ', '-');
  const readmeAnchors = new Set(
    [...readme.matchAll(/^#{1,6} (.+)$/gm)].map((m) => headingAnchor(m[1])),
  );
  const ids = new Set(withAttribute('id').map((tag) => tag.attrs.id));
  const anchors = tags.filter((tag) => tag.name === 'a');
  assert.ok(anchors.length > 10);
  for (const { attrs } of anchors) {
    const href = attrs.href;
    assert.ok(href, 'a link without an href');
    if (href.startsWith('#')) {
      assert.ok(ids.has(href.slice(1)), `no section for ${href}`);
      continue;
    }
    assert.ok(
      href === REPO || href.startsWith(`${REPO}/`) || href.startsWith(`${REPO}#`),
      `${href} leaves the project`,
    );
    if (href.startsWith(`${REPO}#`)) {
      const anchor = href.slice(REPO.length + 1);
      assert.ok(readmeAnchors.has(anchor), `the README has no heading for #${anchor}`);
    }
    const file = href.match(/\/blob\/main\/(.+)$/);
    if (file) {
      assert.ok(existsSync(watch(file[1])), `${file[1]} is not in the repository`);
    }
  }
});

test('the fonts come with their licenses', () => {
  const fontsDir = join(publicDir, 'fonts');
  const fonts = readdirSync(fontsDir).filter((file) => file.endsWith('.woff2'));
  assert.ok(fonts.length > 0, 'no fonts in site/public/fonts');
  for (const font of fonts) {
    assert.ok(css.includes(`fonts/${font}`), `${font} is published but not used`);
    const license = `OFL-${font.replace(/-latin\.woff2$/, '')}.txt`;
    const licenseText = existsSync(join(fontsDir, license))
      ? readFileSync(join(fontsDir, license), 'utf8')
      : '';
    assert.match(
      licenseText,
      /SIL OPEN FONT LICENSE Version 1\.1/,
      `${license} is missing, or is not the license`,
    );
    assert.ok(notices.includes(font), `${font} is not in THIRD_PARTY_NOTICES.md`);
  }
});

// The two tests below come last, after every check above has read what it reads.
test('every number the page marks is read by a check', () => {
  for (const { attrs } of withAttribute('data-fact')) {
    const fact = attrs['data-fact'];
    // A check that failed above may have stopped before it read this one: fix that check first.
    assert.ok(checked.has(fact), `"${fact}" is marked on the page, but no check has read it`);
  }
});

test('the workflow runs these checks whenever a file they read changes', () => {
  const lists = [...workflow.matchAll(/^ {4}paths:\n((?: {6}- .+\n)+)/gm)].map((m) =>
    [...m[1].matchAll(/- "([^"]+)"/g)].map((path) => path[1]),
  );
  assert.equal(lists.length, 2, 'one list of paths for pushes and one for pull requests');
  assert.deepEqual(lists[0], lists[1], 'the two lists of paths differ');
  const covered = (file) =>
    lists[0].some(
      (path) => path === file || (path.endsWith('/**') && file.startsWith(path.slice(0, -2))),
    );
  assert.ok(watched.size >= 15);
  for (const file of watched) {
    assert.ok(covered(file), `${file} is read by these checks, but the workflow does not watch it`);
  }
});
