/**
 * Who a generated course is for.
 *
 * The two modes differ in what the generator is asked to build, not in what the
 * app does afterwards: a personal course is paced for one person reading alone,
 * a classroom course is paced for a teacher running it in front of a room (more
 * whole-class moments, checkpoints a teacher can stop at, activities that assume
 * several people in the same place).
 *
 * `personal` is the default because most sessions are one person typing one
 * topic. A default that picked the rarer case would be wrong every time nobody
 * touches the switch.
 */
export type CourseAudience = 'personal' | 'classroom';

/** The switch's segments, in display order. */
export const COURSE_AUDIENCES: readonly CourseAudience[] = ['personal', 'classroom'];

/**
 * The clause prepended to the topic, per mode.
 *
 * Supplied by the caller rather than held here: this module lives under
 * `lib/workbench`, which a test sweeps for hardcoded CJK copy, and the clause is
 * copy — it is read by the generator and, being part of the message, it ends up
 * in the course title. Holding it in the catalogue also means an English
 * interface sends an English direction.
 *
 * `personal` is never read: the mode itself means "no clause" (see
 * {@link withAudience}). A default that wrote itself in would put a clause in
 * front of every course title a user ever creates — noise in the rail for a
 * choice nobody made. The catalogue still carries the key, empty, so the two
 * modes stay symmetric for translators.
 */
export type AudienceDirectives = Readonly<Record<CourseAudience, string>>;

/**
 * Prefix the topic with the audience direction, when there is one to add.
 *
 * The topic goes last: a model that shortens the sentence, and a rail that
 * truncates the title, must not lose what the user typed.
 */
export function withAudience(
  topic: string,
  audience: CourseAudience,
  directives: AudienceDirectives,
): string {
  const trimmed = topic.trim();
  if (!trimmed) return topic;
  // The personal branch never reads its directive. It used to, and relied on the
  // catalogue supplying "" for it — which put the *key* in front of the topic the
  // moment anything returned the key for a missing or empty entry (a translation
  // backend that treats "" as absent, a test double, a locale that fell back).
  // "Personal adds nothing" is a property of the mode, not of a string, so it is
  // stated here rather than delegated to copy.
  if (audience === 'personal') return topic;
  const directive = directives[audience].trim();
  // ASCII colon, not the full-width one: this module sits under `lib/workbench`,
  // which a test sweeps for hardcoded CJK copy, and `：` is a CJK character. The
  // joiner belongs to the message rather than to this module, and a half-width
  // colon reads correctly in every language's direction clause.
  return directive ? `${directive}: ${trimmed}` : topic;
}

/**
 * A stored or externally supplied value, read back as a mode.
 *
 * Anything unrecognised falls back to `personal`, not to `classroom`: a renamed
 * or removed mode must not silently generate class courses for someone who
 * never chose one.
 */
export function courseAudienceOf(value: unknown): CourseAudience {
  return value === 'classroom' ? 'classroom' : 'personal';
}
