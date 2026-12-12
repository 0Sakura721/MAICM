import { describe, expect, it } from 'vitest';

import { OPENMAIC_GITHUB_REPO, formatStarCount } from '@/lib/workbench/github-stars';
import { OPENMAIC_GITHUB_URL } from '@/lib/workbench/shell-links';

describe('formatStarCount', () => {
  it.each([
    [0, '0'],
    [7, '7'],
    [999, '999'],
    [1000, '1k'],
    [1234, '1.2k'],
    [12000, '12k'],
    [12400, '12.4k'],
    [123456, '123.5k'],
    [1_250_000, '1.3m'],
  ])('formats %d as %s', (stars, expected) => {
    expect(formatStarCount(stars)).toBe(expected);
  });
});

describe('OPENMAIC_GITHUB_REPO', () => {
  it('derives the owner/repo pair from the public URL', () => {
    // Derived, not pinned to a literal. The previous version asserted
    // `THU-MAIC/OpenMAIC` and went red when the link was corrected — a test that
    // restates its input catches a rename but not a mistake in the derivation,
    // and this one only exists to prove the derivation strips the URL correctly.
    const expected = new URL(OPENMAIC_GITHUB_URL).pathname.replace(/^\/|\/$/g, '');
    expect(OPENMAIC_GITHUB_REPO).toBe(expected);
    expect(OPENMAIC_GITHUB_REPO.split('/')).toHaveLength(2);
  });
});
