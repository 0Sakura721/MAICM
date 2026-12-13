import { describe, expect, it } from 'vitest';

import { COURSE_AUDIENCES, courseAudienceOf, withAudience } from '@/lib/workbench/course-audience';

/**
 * The audience clause, which is the whole of this feature on the web side.
 *
 * The switch is two buttons with no logic; what changes a generated course is
 * the string that reaches the generator. Three properties decide whether it is
 * right, and none of them are visible by clicking around.
 */
const DIRECTIVES = { personal: '', classroom: 'For a whole class' } as const;

describe('withAudience', () => {
  it('adds nothing for the default mode', () => {
    // Personal is the default. A clause here would appear in front of every
    // course title a user creates without having chosen anything — noise in the
    // rail for a decision nobody made.
    expect(withAudience('photosynthesis', 'personal', DIRECTIVES)).toBe('photosynthesis');
  });

  it('names the audience and keeps the topic last', () => {
    expect(withAudience('photosynthesis', 'classroom', DIRECTIVES)).toBe(
      'For a whole class: photosynthesis',
    );
  });

  it('leaves a blank topic alone in either mode', () => {
    // Submit is disabled on an empty field, but the helper is called on whatever
    // the composer holds: a whitespace-only draft must not become a course named
    // after the clause alone.
    expect(withAudience('', 'classroom', DIRECTIVES)).toBe('');
    expect(withAudience('   ', 'classroom', DIRECTIVES).trim()).toBe('');
  });

  it('keeps a topic that contains its own colon intact', () => {
    const topic = 'Pythagoras: use the classroom as the example';
    const built = withAudience(topic, 'classroom', DIRECTIVES);
    expect(built.endsWith(topic)).toBe(true);
    expect(built).toBe(`For a whole class: ${topic}`);
  });

  it('falls back to the plain topic when a directive is whitespace', () => {
    // A locale that supplies an empty or padded direction must not leave a
    // dangling separator in the message.
    expect(withAudience('topic', 'classroom', { personal: '', classroom: '   ' })).toBe('topic');
    expect(withAudience('topic', 'classroom', { personal: '', classroom: ' Class ' })).toBe(
      'Class: topic',
    );
  });

  it('adds nothing for the default mode even when its directive is not empty', () => {
    // The mode means "no clause", not "a clause that happens to be empty". The
    // catalogue could keep returning the key for that entry — a test double, a
    // backend that treats "" as missing, a locale that fell back — and the
    // default course title must not grow a prefix because of it.
    expect(
      withAudience('photosynthesis', 'personal', {
        personal: 'workspace.composer.audiencePersonalDirection',
        classroom: 'For a whole class',
      }),
    ).toBe('photosynthesis');
  });
});

describe('courseAudienceOf', () => {
  it('reads a stored value back, defaulting to personal', () => {
    // Anything unrecognised falls back to personal, not classroom: a renamed or
    // removed mode must not silently generate class courses for someone who never
    // chose one.
    expect(courseAudienceOf('classroom')).toBe('classroom');
    expect(courseAudienceOf('personal')).toBe('personal');
    expect(courseAudienceOf('Classroom')).toBe('personal');
    expect(courseAudienceOf(null)).toBe('personal');
    expect(courseAudienceOf(undefined)).toBe('personal');
    expect(courseAudienceOf(1)).toBe('personal');
  });
});

describe('COURSE_AUDIENCES', () => {
  it('lists both modes, personal first', () => {
    // Order is the switch's display order: the default sits on the left where a
    // reader looks first.
    expect([...COURSE_AUDIENCES]).toEqual(['personal', 'classroom']);
  });
});
