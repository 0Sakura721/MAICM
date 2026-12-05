/**
 * Cross-check the native quiz grading rule against the web one.
 *
 * The Android side (`mobile/android/.../QuizModel.kt`) re-implements
 * `gradeChoiceQuestions` in Kotlin, and the port cannot be compiled here — the
 * NDK libnode and the 160 MB payload only exist on CI. What *can* be checked
 * locally is the rule itself: this file restates the Kotlin implementation
 * line for line in TypeScript, runs it against the real web implementation on
 * the same inputs, and fails if the two disagree.
 *
 * It is not a substitute for compiling. It is the part of the port that a
 * compiler would not have caught anyway: a rule that compiles, ships, and
 * marks an answer differently from the web app.
 */
import { describe, expect, it } from 'vitest';

import { gradeChoiceQuestions } from '@/lib/quiz/grading';
import type { QuizQuestion } from '@/lib/types/stage';

/**
 * The Kotlin `QuizQuestion.resolveKey`, transcribed.
 *
 * Exact and unique alignment only: an entry that equals exactly one option's
 * `value` wins, else one that equals exactly one option's `label`, else the
 * entry is returned unchanged.
 */
function kotlinResolveKey(question: Pick<QuizQuestion, 'options'>, entry: string): string {
  const options = question.options ?? [];
  if (options.length === 0) return entry;
  const byValue = options.filter((o) => o.value === entry);
  if (byValue.length === 1) return byValue[0].value;
  const byLabel = options.filter((o) => o.label === entry);
  if (byLabel.length === 1) return byLabel[0].value;
  return entry;
}

/** The Kotlin `gradeChoiceQuestion`, transcribed. */
function kotlinGradeChoice(
  question: QuizQuestion,
  picked: readonly string[],
): { correct: boolean; earned: number } {
  const key = (question.answer ?? []).map((entry) => kotlinResolveKey(question, entry));
  const correct =
    key.length > 0 &&
    picked.length === key.length &&
    new Set(picked).size === new Set(key).size &&
    [...new Set(picked)].every((value) => key.includes(value));
  return { correct, earned: correct ? (question.points ?? 1) : 0 };
}

function question(overrides: Partial<QuizQuestion>): QuizQuestion {
  return {
    id: 'q1',
    type: 'single',
    question: 'Pick one',
    options: [
      { label: 'Alpha', value: 'A' },
      { label: 'Beta', value: 'B' },
      { label: 'Gamma', value: 'C' },
    ],
    answer: ['A'],
    points: 1,
    ...overrides,
  } as QuizQuestion;
}

/** Compare the two implementations on one question and one set of picks. */
function expectAgreement(q: QuizQuestion, picked: string[]): void {
  const web = gradeChoiceQuestions([q], { [q.id]: picked })[0];
  const native = kotlinGradeChoice(q, picked);
  expect({
    correct: native.correct,
    earned: native.earned,
  }).toEqual({ correct: web.correct, earned: web.earned });
}

describe('native quiz grading matches the web rule', () => {
  it('agrees on right and wrong single-choice answers', () => {
    const q = question({ type: 'single' });
    expectAgreement(q, ['A']);
    expectAgreement(q, ['B']);
  });

  it('agrees on multi-choice sets regardless of pick order', () => {
    const q = question({ type: 'multiple', answer: ['A', 'C'] });
    expectAgreement(q, ['A', 'C']);
    expectAgreement(q, ['C', 'A']);
    // One extra pick is wrong, not "contains the answer".
    expectAgreement(q, ['A', 'B', 'C']);
    expectAgreement(q, ['A']);
  });

  it('agrees when the key is stored as an option label rather than a value', () => {
    // Documents and imports carry both spellings; the web resolver accepts a
    // unique label match, so the native one has to as well.
    const q = question({ type: 'single', answer: ['Alpha'] });
    expectAgreement(q, ['A']);
    expectAgreement(q, ['B']);
  });

  it('agrees when the key is stored as a bare letter with no options', () => {
    const q = question({ type: 'single', options: [], answer: ['A'] });
    expectAgreement(q, ['A']);
    expectAgreement(q, ['B']);
  });

  it('agrees on an unanswered choice question', () => {
    // An empty key is not "everyone is right": both sides must score it wrong.
    const q = question({ type: 'single', answer: [] });
    expectAgreement(q, ['A']);
    expectAgreement(q, []);
  });

  it('agrees on a duplicate pick', () => {
    // A client that submits the same option twice must not turn a single-answer
    // question into a length mismatch that reads as "wrong" on one side only.
    const q = question({ type: 'multiple', answer: ['A'] });
    expectAgreement(q, ['A', 'A']);
  });

  it('agrees on a points override', () => {
    const q = question({ type: 'single', points: 3 });
    expectAgreement(q, ['A']);
    expectAgreement(q, ['B']);
  });

  it('agrees when two options share a label', () => {
    // The web resolver only accepts a *unique* label match; an ambiguous label
    // must fall through rather than pick the first.
    const q = question({
      type: 'single',
      options: [
        { label: 'Same', value: 'A' },
        { label: 'Same', value: 'B' },
      ],
      answer: ['Same'],
    });
    expectAgreement(q, ['A']);
    expectAgreement(q, ['B']);
  });
});
