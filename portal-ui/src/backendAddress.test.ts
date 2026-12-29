import { describe, expect, it } from 'vitest';

/** The page knows one relative address, so the same bundle runs in front of any architecture. */
const sources = import.meta.glob(['./**/*.{ts,tsx}', '!./**/*.test.*'], { query: '?raw', import: 'default', eager: true });

describe('the address of the backend', () => {
  it('is relative: no source names a host or a port', () => {
    expect(Object.keys(sources)).toContain('./api.ts');
    for (const [file, text] of Object.entries(sources)) {
      expect(text, file).not.toMatch(/https?:\/\/|localhost|import\.meta\.env/);
    }
  });
});
