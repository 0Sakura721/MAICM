/**
 * Links into the docs site (packages/docs), which is mounted under `/docs` and
 * serves English without a prefix and every other language under its own one.
 *
 * **Nothing calls this at the moment, on purpose.** The account menu used to
 * offer a 文档 entry built from it, and the mobile payload excludes
 * `packages/docs` — the docs site is a separate Next app, and shipping it would
 * add tens of megabytes to a build that already carries a Node runtime. Inside
 * the phone every click answered 404 on a blank page, so the entry was removed
 * rather than repointed (the menu already has a GitHub link).
 *
 * Kept rather than deleted, unlike the other dead code in this repository: it is
 * a pure function with its own tests, it cannot mislead anyone the way an
 * unreachable screen can, and a deployment that mounts the docs later — a
 * desktop build, or a phone build that decides the size is worth it — needs
 * exactly this mapping back. Deleting it would lose the locale table.
 */

const DEFAULT_DOCS_BASE = '/docs';

/** App locale → docs path prefix. A locale the docs do not cover falls back to English. */
const DOCS_LOCALE_PREFIX: Readonly<Record<string, string>> = {
  'en-US': '',
  'zh-CN': '/zh-cn',
  'zh-TW': '/zh-tw',
  'ja-JP': '/ja',
  'ru-RU': '/ru',
  'ar-SA': '/ar',
};

/** Where the docs live: `NEXT_PUBLIC_DOCS_URL` when set, else `/docs` on this origin. */
function docsBase(): string {
  const configured = process.env.NEXT_PUBLIC_DOCS_URL?.trim().replace(/\/+$/, '');
  return configured || DEFAULT_DOCS_BASE;
}

/** The docs' getting-started page in the language closest to `locale`. */
export function docsHref(locale: string): string {
  return `${docsBase()}${DOCS_LOCALE_PREFIX[locale] ?? ''}/getting-started`;
}
