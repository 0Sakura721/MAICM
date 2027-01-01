import { describe, expect, it } from 'vitest';
import { DEFAULT_BRAND } from '@/lib/brand/brand-config';

/**
 * This fork ships one brand, and it is COGNARA — the rename is the point of the
 * fork (see lib/brand/brand-config.ts and §5 of the handoff notes). Upstream
 * asserts its own name here; keeping that assertion would only pin the name
 * this build exists to replace, and `CI → Unit Tests (1/4)` has been red since
 * the rename for exactly that reason.
 *
 * What stays asserted is the part that is not a name: the asset paths, the
 * wordmark flag and the theme colour, because those are what a wrong brand
 * config actually breaks on screen.
 */
describe('DEFAULT_BRAND (single-brand build)', () => {
  it('uses the fork product identity for full chrome', () => {
    expect(DEFAULT_BRAND.productName).toBe('COGNARA');
    expect(DEFAULT_BRAND.shortName).toBe('COGNARA');
    // The mark file keeps its upstream name: it sits in `public/`, is linked
    // from icons and the manifest, and renaming it is a separate change with
    // its own cache-busting cost.
    expect(DEFAULT_BRAND.markSrc).toBe('/openmaic-mark.png');
    expect(DEFAULT_BRAND.themeColor).toBe('#722ed1');
  });

  it('marks its horizontal logo as already containing the wordmark', () => {
    expect(DEFAULT_BRAND.logoHasWordmark).toBe(true);
    expect(DEFAULT_BRAND.logoSrc).toBe('/logo-horizontal.png');
  });
});
