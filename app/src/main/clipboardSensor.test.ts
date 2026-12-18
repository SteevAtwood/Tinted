import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ClipboardSensor, type ClipboardPort, type SensorEvents } from './clipboardSensor';
import type { CheckResult } from './coreClient';
import { CoreRequestError } from './coreClient';

vi.mock('./log', () => ({ logEvent: vi.fn(), errorName: () => 'Error' }));

const SECRET = 'AKIATINTEDFAKE234567';
const TEXT = `key=${SECRET}`;
const CLEANED = 'key=[[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]';
const FINDING = { ruleId: 'aws-access-key-id', fingerprint: 'fp' };
const NEW_FINDING = { ...FINDING, action: 'REDACT' } as const;
const REDACT: CheckResult = {
  action: 'REDACT',
  findings: [NEW_FINDING],
  redactedText: CLEANED,
  skipped: false,
};
const CLEAN: CheckResult = { action: 'ALLOW', findings: [], redactedText: null, skipped: false };

class FakeClipboard implements ClipboardPort {
  text = '';
  html: string | null = null;
  reads = 0;
  writes: string[] = [];

  readText = () => {
    this.reads += 1;
    return Promise.resolve(this.text);
  };

  writeText = (text: string) => {
    this.text = text;
    this.writes.push(text);
    return Promise.resolve();
  };

  clear = () => {
    this.text = '';
    this.html = null;
  };
}

function setup(options: { active?: boolean; autoClean?: boolean; up?: boolean } = {}) {
  const clipboard = new FakeClipboard();
  const check = vi.fn<(text: string) => Promise<CheckResult>>(() => Promise.resolve(CLEAN));
  const redact = vi.fn<(text: string) => Promise<CheckResult>>(() => Promise.resolve(REDACT));
  const allow = vi.fn<(fingerprint: string) => Promise<boolean>>(() => Promise.resolve(true));
  const events = {
    onFindings: vi.fn(),
    onSettled: vi.fn(),
    onCleaned: vi.fn(),
    onUndone: vi.fn(),
    onUndoExpired: vi.fn(),
    onAllowed: vi.fn(),
    onCheckFailed: vi.fn(),
    onReadFailing: vi.fn(),
  } satisfies SensorEvents;
  const state = {
    active: options.active ?? true,
    autoClean: options.autoClean ?? false,
    up: options.up ?? true,
    limit: 1024 as number | null,
  };
  const sensor = new ClipboardSensor({
    clipboard,
    client: () => (state.up ? { check, redact, allow } : null),
    isActive: () => state.active,
    maxInputBytes: () => state.limit,
    autoClean: () => state.autoClean,
    events,
  });
  sensor.start();
  return { sensor, clipboard, check, redact, allow, events, state };
}

const tick = (ms = 500) => vi.advanceTimersByTimeAsync(ms);

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
});

describe('watching', () => {
  it('checks a new text once and reports its secrets without writing anything', async () => {
    const t = setup();
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;

    await tick();
    await tick(2000);

    expect(t.check).toHaveBeenCalledTimes(1);
    expect(t.check).toHaveBeenCalledWith(TEXT);
    expect(t.events.onFindings).toHaveBeenCalledWith([NEW_FINDING]);
    expect(t.clipboard.text).toBe(TEXT);
    expect(t.clipboard.writes).toEqual([]);
    t.sensor.stop();
  });

  it('reports nothing for clean text', async () => {
    const t = setup();
    t.clipboard.text = 'const answer = 42;';

    await tick();

    expect(t.check).toHaveBeenCalledTimes(1);
    expect(t.events.onFindings).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('reads nothing and sends nothing while paused', async () => {
    const t = setup({ active: false });
    t.clipboard.text = TEXT;

    await tick(5000);

    expect(t.clipboard.reads).toBe(0);
    expect(t.check).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('checks what was copied during the pause once it resumes', async () => {
    const t = setup({ active: false });
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;
    await tick(2000);

    t.state.active = true;
    await tick();

    expect(t.events.onFindings).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('reads nothing while the core is down, then catches up', async () => {
    const t = setup({ up: false });
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;
    await tick(2000);
    expect(t.clipboard.reads).toBe(0);

    t.state.up = true;
    await tick();

    expect(t.check).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('skips empty text and text over the limit', async () => {
    const t = setup();
    await tick();
    t.clipboard.text = 'x'.repeat(1025);
    await tick();

    expect(t.check).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('counts the limit in UTF-8 bytes, not characters', async () => {
    const t = setup();
    t.clipboard.text = 'я'.repeat(600);

    await tick();

    expect(t.check).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('never overlaps checks, however slow one is', async () => {
    const t = setup();
    let finish: (result: CheckResult) => void = () => undefined;
    t.check.mockImplementationOnce(() => new Promise<CheckResult>((resolve) => (finish = resolve)));
    t.clipboard.text = TEXT;
    await tick();
    t.clipboard.text = 'something else';

    await tick(5000);
    expect(t.check).toHaveBeenCalledTimes(1);

    finish(CLEAN);
    await tick();
    expect(t.check).toHaveBeenCalledTimes(2);
    t.sensor.stop();
  });

  it('settles when the secret is replaced by something harmless', async () => {
    const t = setup();
    t.check.mockResolvedValueOnce(REDACT);
    t.clipboard.text = TEXT;
    await tick();

    t.clipboard.text = 'harmless';
    await tick();

    expect(t.events.onSettled).toHaveBeenCalled();
    t.sensor.stop();
  });
});

describe('failures', () => {
  it('retries a failed check, tells the state, and gives up after three tries', async () => {
    const t = setup();
    t.check.mockRejectedValue(new CoreRequestError('/v1/check', 'timeout', 'timed out', 503));
    t.clipboard.text = TEXT;

    await tick(5000);

    expect(t.check).toHaveBeenCalledTimes(3);
    expect(t.events.onCheckFailed).toHaveBeenCalledWith('timeout');
    t.sensor.stop();
  });

  it('checks a text that failed once again when the core is back', async () => {
    const t = setup();
    t.check.mockRejectedValueOnce(new CoreRequestError('/v1/check', 'offline', 'failed'));
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;

    await tick(1000);

    expect(t.events.onFindings).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('does not treat a too-large answer as the core failing', async () => {
    const t = setup();
    t.check.mockRejectedValue(new CoreRequestError('/v1/check', 'offline', 'status 413', 413));
    t.clipboard.text = TEXT;

    await tick(3000);

    expect(t.check).toHaveBeenCalledTimes(1);
    expect(t.events.onCheckFailed).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('keeps watching after a clipboard read fails once, without alarming anyone', async () => {
    const t = setup();
    t.clipboard.readText = vi
      .fn()
      .mockRejectedValueOnce(new Error('denied'))
      .mockResolvedValue(TEXT);
    t.check.mockResolvedValue(REDACT);

    await tick(1000);

    expect(t.events.onFindings).toHaveBeenCalledTimes(1);
    expect(t.events.onReadFailing).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('reports a clipboard it cannot read, and when it can again', async () => {
    const t = setup();
    t.clipboard.readText = vi.fn().mockRejectedValue(new Error('denied'));

    await tick(1500);
    expect(t.events.onReadFailing).toHaveBeenCalledTimes(1);
    expect(t.events.onReadFailing).toHaveBeenCalledWith(true);

    t.clipboard.readText = vi.fn().mockResolvedValue('text');
    await tick();
    expect(t.events.onReadFailing).toHaveBeenLastCalledWith(false);
    t.sensor.stop();
  });

  it('survives a clipboard read that never answers', async () => {
    const t = setup();
    t.clipboard.readText = vi.fn(() => new Promise<string>(() => undefined));

    await tick(10_000);

    expect(t.events.onReadFailing).toHaveBeenCalledWith(true);
    t.clipboard.readText = vi.fn().mockResolvedValue(TEXT);
    t.check.mockResolvedValue(REDACT);
    await tick(3000);
    expect(t.events.onFindings).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('does not take a paused core saying nothing for a clean result', async () => {
    const t = setup();
    t.check.mockResolvedValueOnce({ ...CLEAN, skipped: true });
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;

    await tick();
    expect(t.events.onFindings).not.toHaveBeenCalled();

    await tick();
    expect(t.events.onFindings).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });
});

describe('clean', () => {
  async function found() {
    const t = setup();
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;
    await tick();
    return t;
  }

  it('replaces the text and does not check its own write', async () => {
    const t = await found();

    await t.sensor.clean();
    await tick(2000);

    expect(t.redact).toHaveBeenCalledWith(TEXT);
    expect(t.clipboard.text).toBe(CLEANED);
    expect(t.events.onCleaned).toHaveBeenCalledWith([FINDING], false, []);
    expect(t.check).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('drops the rich copy, so a paste into a rich field holds no secret', async () => {
    const t = await found();
    t.clipboard.html = `<b>${SECRET}</b>`;

    await t.sensor.clean();

    expect(t.clipboard.html).toBeNull();
    t.sensor.stop();
  });

  it('does not overwrite something newer, and checks that instead', async () => {
    const t = await found();
    t.clipboard.text = 'copied later';

    await t.sensor.clean();
    await tick();

    expect(t.clipboard.text).toBe('copied later');
    expect(t.redact).not.toHaveBeenCalled();
    expect(t.events.onCleaned).not.toHaveBeenCalled();
    expect(t.check).toHaveBeenCalledWith('copied later');
    t.sensor.stop();
  });

  it('does not overwrite text copied while the core was redacting', async () => {
    const t = await found();
    t.redact.mockImplementation(() => {
      t.clipboard.text = 'copied during the request';
      return Promise.resolve(REDACT);
    });

    await t.sensor.clean();

    expect(t.clipboard.text).toBe('copied during the request');
    expect(t.events.onCleaned).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('does nothing when there is nothing to clean', async () => {
    const t = setup();

    await t.sensor.clean();

    expect(t.redact).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('runs one clean at a time', async () => {
    const t = await found();

    await Promise.all([t.sensor.clean(), t.sensor.clean()]);

    expect(t.redact).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('leaves the text alone and tells the state when the core fails', async () => {
    const t = await found();
    t.redact.mockRejectedValue(new CoreRequestError('/v1/redact', 'timeout', 'timed out', 503));

    await t.sensor.clean();

    expect(t.clipboard.text).toBe(TEXT);
    expect(t.events.onCheckFailed).toHaveBeenCalledWith('timeout');
    t.sensor.stop();
  });

  it('does not blame the core when the clipboard refuses the write, and looks again', async () => {
    const t = await found();
    t.clipboard.writeText = vi.fn(() => Promise.reject(new Error('denied')));

    await t.sensor.clean();

    expect(t.events.onCheckFailed).not.toHaveBeenCalled();
    expect(t.events.onCleaned).not.toHaveBeenCalled();
    expect(t.events.onSettled).toHaveBeenCalled();
    // The secret is gone with the cleared clipboard, and a new copy of it is checked again.
    expect(t.clipboard.text).toBe('');
    t.clipboard.text = TEXT;
    await tick();
    expect(t.check).toHaveBeenCalledTimes(2);
    t.sensor.stop();
  });

  it('survives a clipboard write that never answers', async () => {
    const t = await found();
    const realWrite = t.clipboard.writeText;
    t.clipboard.writeText = vi.fn(() => new Promise<void>(() => undefined));

    const cleaning = t.sensor.clean();
    await tick(2500);
    await cleaning;

    expect(t.events.onCheckFailed).not.toHaveBeenCalled();
    t.clipboard.writeText = realWrite;
    t.clipboard.text = TEXT;
    await tick();
    expect(t.events.onFindings).toHaveBeenCalledTimes(2);
    await t.sensor.clean();
    expect(t.clipboard.text).toBe(CLEANED);
    t.sensor.stop();
  });

  it('keep leaves the text and stops offering to clean it', async () => {
    const t = await found();

    t.sensor.keep();
    await t.sensor.clean();
    await tick(2000);

    expect(t.clipboard.text).toBe(TEXT);
    expect(t.redact).not.toHaveBeenCalled();
    expect(t.check).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('checks a kept secret again when it is copied again later', async () => {
    const t = await found();
    t.sensor.keep();
    t.clipboard.text = 'other';
    t.check.mockResolvedValueOnce(CLEAN);
    await tick();

    t.clipboard.text = TEXT;
    await tick();

    expect(t.events.onFindings).toHaveBeenCalledTimes(2);
    t.sensor.stop();
  });
});

describe('allow', () => {
  async function found() {
    const t = setup();
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;
    await tick();
    return t;
  }

  it('tells the core, leaves the clipboard, and stops offering to clean that secret', async () => {
    const t = await found();

    await t.sensor.allow(FINDING.fingerprint);
    await t.sensor.clean();

    expect(t.allow).toHaveBeenCalledWith(FINDING.fingerprint);
    expect(t.clipboard.text).toBe(TEXT);
    expect(t.redact).not.toHaveBeenCalled();
    expect(t.events.onAllowed).toHaveBeenCalledWith(FINDING.fingerprint, []);
    t.sensor.stop();
  });

  it('keeps the other secrets of the same text waiting', async () => {
    const t = setup();
    const other = { ruleId: 'github-pat', fingerprint: 'other' };
    t.check.mockResolvedValue({
      ...REDACT,
      findings: [NEW_FINDING, { ...other, action: 'REDACT' }],
    });
    t.clipboard.text = TEXT;
    await tick();

    await t.sensor.allow(FINDING.fingerprint);

    expect(t.events.onAllowed).toHaveBeenCalledWith(FINDING.fingerprint, [other]);
    await t.sensor.clean();
    expect(t.redact).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('does not forget the secret when the core refuses, and shows the error', async () => {
    const t = await found();
    t.allow.mockRejectedValue(new CoreRequestError('/v1/allowlist', 'timeout', 'timed out', 503));

    await t.sensor.allow(FINDING.fingerprint);

    expect(t.events.onAllowed).not.toHaveBeenCalled();
    expect(t.events.onCheckFailed).toHaveBeenCalledWith('timeout');
    await t.sensor.clean();
    expect(t.redact).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('never sends the secret itself, only its fingerprint', async () => {
    const t = await found();

    await t.sensor.allow(FINDING.fingerprint);

    const sent = JSON.stringify(t.allow.mock.calls);
    expect(sent.includes(SECRET)).toBe(false);
    t.sensor.stop();
  });
});

describe('auto clean', () => {
  it('replaces at once what the policy redacts', async () => {
    const t = setup({ autoClean: true });
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;

    await tick();

    expect(t.clipboard.text).toBe(CLEANED);
    expect(t.events.onCleaned).toHaveBeenCalledWith([FINDING], true, []);
    expect(t.redact).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('leaves a warning for the user to decide', async () => {
    const t = setup({ autoClean: true });
    t.check.mockResolvedValue({
      action: 'WARN',
      findings: [{ ...FINDING, action: 'WARN' }],
      redactedText: null,
      skipped: false,
    });
    t.clipboard.text = TEXT;

    await tick();

    expect(t.clipboard.text).toBe(TEXT);
    expect(t.events.onFindings).toHaveBeenCalled();
    expect(t.events.onCleaned).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('replaces only what the policy redacts, and leaves a warning for the user', async () => {
    const t = setup({ autoClean: true });
    const warned = { ruleId: 'generic-api-key', fingerprint: 'w' };
    t.check.mockResolvedValue({
      action: 'REDACT',
      findings: [NEW_FINDING, { ...warned, action: 'WARN' }],
      redactedText: `${CLEANED} password`,
      skipped: false,
    });
    t.clipboard.text = `${TEXT} password`;

    await tick();
    expect(t.events.onCleaned).toHaveBeenCalledWith([FINDING], true, [warned]);

    // The warning is still in the clipboard, so Clean still works on it.
    t.redact.mockResolvedValue({ ...REDACT, redactedText: `${CLEANED} [[TINT:X:w]]` });
    await t.sensor.clean();

    expect(t.redact).toHaveBeenCalledWith(`${CLEANED} password`);
    expect(t.clipboard.text).toBe(`${CLEANED} [[TINT:X:w]]`);
    expect(t.events.onCleaned).toHaveBeenLastCalledWith([warned], false, []);
    t.sensor.stop();
  });

  it('checks a secret copied again right after the clean, before any tick', async () => {
    const t = setup({ autoClean: true });
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;
    await tick();
    expect(t.clipboard.text).toBe(CLEANED);

    t.clipboard.text = TEXT;
    await tick();

    expect(t.check).toHaveBeenCalledTimes(2);
    expect(t.clipboard.text).toBe(CLEANED);
    t.sensor.stop();
  });

  it('does not clean after the user paused while the check was out', async () => {
    const t = setup({ autoClean: true });
    t.check.mockImplementation(() => {
      t.state.active = false;
      return Promise.resolve(REDACT);
    });
    t.clipboard.text = TEXT;

    await tick();

    expect(t.clipboard.text).toBe(TEXT);
    t.sensor.stop();
  });

  it('does not overwrite text copied while the check was out', async () => {
    const t = setup({ autoClean: true });
    t.check.mockImplementation(() => {
      t.clipboard.text = 'copied during the check';
      return Promise.resolve(REDACT);
    });
    t.clipboard.text = TEXT;

    await tick();

    expect(t.clipboard.text).toBe('copied during the check');
    t.sensor.stop();
  });
});

describe('undo', () => {
  async function cleaned() {
    const t = setup();
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;
    await tick();
    await t.sensor.clean();
    return t;
  }

  it('brings the original back, does not flag it again, and it can be cleaned again', async () => {
    const t = await cleaned();

    await t.sensor.restore();
    await tick(2000);

    expect(t.clipboard.text).toBe(TEXT);
    expect(t.events.onUndone).toHaveBeenCalledWith([FINDING]);
    expect(t.check).toHaveBeenCalledTimes(1);

    await t.sensor.clean();
    expect(t.clipboard.text).toBe(CLEANED);
    t.sensor.stop();
  });

  it('forgets the original after 30 s', async () => {
    const t = await cleaned();

    await tick(30_000);
    await t.sensor.restore();

    expect(t.events.onUndoExpired).toHaveBeenCalled();
    expect(t.clipboard.text).toBe(CLEANED);
    t.sensor.stop();
  });

  it('does not bring the original back when the window closes during the read', async () => {
    const t = await cleaned();
    await tick(29_900);
    const instant = t.clipboard.readText;
    t.clipboard.readText = () =>
      new Promise<string>((resolve) => setTimeout(() => resolve(t.clipboard.text), 400));

    const restoring = t.sensor.restore();
    await tick(600);
    await restoring;
    t.clipboard.readText = instant;

    expect(t.clipboard.text).toBe(CLEANED);
    expect(t.events.onUndone).not.toHaveBeenCalled();
    expect(t.events.onUndoExpired).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('does not overwrite something newer', async () => {
    const t = await cleaned();
    t.clipboard.text = 'copied later';

    await t.sensor.restore();

    expect(t.clipboard.text).toBe('copied later');
    expect(t.events.onUndone).not.toHaveBeenCalled();
    t.sensor.stop();
  });

  it('forgets the original as soon as something else is copied', async () => {
    const t = await cleaned();
    t.clipboard.text = 'copied later';

    await tick();

    expect(t.events.onUndoExpired).toHaveBeenCalled();
    await t.sensor.restore();
    expect(t.clipboard.text).toBe('copied later');
    t.sensor.stop();
  });

  it('does not flag the restored text when a read was already on its way', async () => {
    const t = await cleaned();
    let answer: (text: string) => void = () => undefined;
    t.clipboard.readText = vi
      .fn()
      .mockImplementationOnce(() => new Promise<string>((resolve) => (answer = resolve)))
      .mockImplementation(() => Promise.resolve(t.clipboard.text));
    await tick();

    const stale = t.clipboard.text;
    await t.sensor.restore();
    answer(stale);
    await tick(2000);

    expect(t.check).toHaveBeenCalledTimes(1);
    t.sensor.stop();
  });

  it('checks the secret when copied back during a pause after a clean', async () => {
    const t = await cleaned();
    t.state.active = false;
    t.clipboard.text = TEXT;
    await tick();

    t.state.active = true;
    await tick();

    expect(t.check).toHaveBeenCalledTimes(2);
    t.sensor.stop();
  });

  it('holds nothing after stopping', async () => {
    const t = await cleaned();

    t.sensor.stop();
    await t.sensor.restore();

    expect(t.clipboard.text).toBe(CLEANED);
    expect(t.events.onUndone).not.toHaveBeenCalled();
  });
});

describe('leaks', () => {
  it('sends only metadata to the state, on every event', async () => {
    const t = setup({ autoClean: true });
    t.check.mockResolvedValue(REDACT);
    t.clipboard.text = TEXT;
    await tick();
    await t.sensor.restore();
    await tick(31_000);

    const payloads = JSON.stringify(
      Object.values(t.events).flatMap((event) => event.mock.calls as unknown[]),
    );
    expect(payloads.includes(SECRET)).toBe(false);
    expect(payloads.includes('[[TINT')).toBe(false);
    t.sensor.stop();
  });
});
