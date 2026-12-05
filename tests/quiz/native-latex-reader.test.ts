/**
 * Cross-check the native LaTeX reader against what it claims to do.
 *
 * `latexToReadable` is a Kotlin function in `SlideView.kt` that turns a formula's
 * source into something a reader can follow on a phone with no TeX engine. The
 * Kotlin cannot be compiled here, so this restates it line for line in
 * TypeScript and pins the behaviour it promises — the place a hand-written
 * converter is most likely to be quietly wrong is the regex order, and a
 * compiler would not notice.
 */
import { describe, expect, it } from 'vitest';

/** The Kotlin `latexToReadable`, transcribed. */
function latexToReadable(source: string): string {
  if (source.length === 0) return source;
  const symbols: Record<string, string> = {
    '\\times': '×',
    '\\div': '÷',
    '\\pm': '±',
    '\\cdot': '·',
    '\\leq': '≤',
    '\\geq': '≥',
    '\\neq': '≠',
    '\\approx': '≈',
    '\\infty': '∞',
    '\\pi': 'π',
    '\\alpha': 'α',
    '\\beta': 'β',
    '\\gamma': 'γ',
    '\\theta': 'θ',
    '\\lambda': 'λ',
    '\\mu': 'μ',
    '\\sigma': 'σ',
    '\\omega': 'ω',
    '\\Delta': 'Δ',
    '\\sum': '∑',
    '\\int': '∫',
    '\\partial': '∂',
    '\\rightarrow': '→',
    '\\leftarrow': '←',
    '\\Rightarrow': '⇒',
  };
  let text = source;
  for (const [macro, glyph] of Object.entries(symbols)) text = text.split(macro).join(glyph);

  const superscript = (raw: string): string => {
    const map: Record<string, string> = {
      '0': '⁰',
      '1': '¹',
      '2': '²',
      '3': '³',
      '4': '⁴',
      '5': '⁵',
      '6': '⁶',
      '7': '⁷',
      '8': '⁸',
      '9': '⁹',
      '+': '⁺',
      '-': '⁻',
      '=': '⁼',
      '(': '⁽',
      ')': '⁾',
      n: 'ⁿ',
      i: 'ⁱ',
    };
    return [...raw].map((c) => map[c] ?? c).join('');
  };
  const subscript = (raw: string): string => {
    const map: Record<string, string> = {
      '0': '₀',
      '1': '₁',
      '2': '₂',
      '3': '₃',
      '4': '₄',
      '5': '₅',
      '6': '₆',
      '7': '₇',
      '8': '₈',
      '9': '₉',
      '+': '₊',
      '-': '₋',
      '=': '₌',
      '(': '₍',
      ')': '₎',
    };
    return [...raw].map((c) => map[c] ?? c).join('');
  };

  text = text.replace(/\^\{([^}]*)\}/g, (_, g) => superscript(g));
  text = text.replace(/\^([A-Za-z0-9+-])/g, (_, g) => superscript(g));
  text = text.replace(/_\{([^}]*)\}/g, (_, g) => subscript(g));
  text = text.replace(/_([A-Za-z0-9+-])/g, (_, g) => subscript(g));

  text = text
    .replace(/\\frac\{([^{}]*)\}\{([^{}]*)\}/g, (_, a, b) => `(${a})/(${b})`)
    .replace(/\\sqrt\{([^{}]*)\}/g, (_, a) => `√(${a})`);

  text = text
    .split('\\left')
    .join('')
    .split('\\right')
    .join('')
    .split('\\,')
    .join(' ')
    .split('\\;')
    .join(' ')
    .split('\\!')
    .join('')
    .split('$$')
    .join('')
    .split('$')
    .join('')
    .split('{')
    .join('')
    .split('}')
    .join('');
  return text.trim();
}

describe('latexToReadable', () => {
  it('turns a braced superscript into a real one', () => {
    expect(latexToReadable('E = mc^{2}')).toBe('E = mc²');
  });

  it('handles a bare superscript', () => {
    expect(latexToReadable('x^2 + y^2')).toBe('x² + y²');
  });

  it('turns a subscript into a real one', () => {
    expect(latexToReadable('a_{1} + a_{2}')).toBe('a₁ + a₂');
  });

  it('substitutes the symbols a generated slide actually uses', () => {
    expect(latexToReadable('2 \\times 3')).toBe('2 × 3');
    expect(latexToReadable('a \\leq b')).toBe('a ≤ b');
    expect(latexToReadable('\\pi r^{2}')).toBe('π r²');
  });

  it('strips grouping and spacing commands', () => {
    expect(latexToReadable('\\left( x \\right)')).toBe('( x )');
    expect(latexToReadable('$$a\\,b$$')).toBe('a b');
  });

  it('expands the constructs a phone cannot typeset instead of gluing them', () => {
    // The bug this pins: stripping braces without expanding first would emit
    // `\fracab`, a macro fused to its arguments — worse than the source it
    // replaced. A readable fraction beats both.
    expect(latexToReadable('\\frac{a}{b}')).toBe('(a)/(b)');
    expect(latexToReadable('\\sqrt{x}')).toBe('√(x)');
    expect(latexToReadable('\\frac{1}{2} + \\frac{3}{4}')).toBe('(1)/(2) + (3)/(4)');
  });

  it('does not touch ordinary text', () => {
    expect(latexToReadable('速度 = 距离 ÷ 时间')).toBe('速度 = 距离 ÷ 时间');
  });

  it('returns an empty string unchanged', () => {
    expect(latexToReadable('')).toBe('');
  });
});
