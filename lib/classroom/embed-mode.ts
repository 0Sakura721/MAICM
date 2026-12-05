/**
 * `?embed=1` — the classroom rendered for a host that draws its own chrome.
 *
 * The Android player has a native top bar (back, course name, 3 / 12) and a
 * native bottom bar (prev, scene title, next). If the page also rendered its
 * own mobile header and control strip, the screen would show two of
 * everything — the "it is still a web page" look this parameter exists to end.
 *
 * Embed mode therefore keeps exactly one thing: the canvas. The chrome is
 * hidden with CSS on the document element rather than by branching in the
 * components, because every one of those bars also drives behaviour that must
 * stay mounted (the play toggle, the caption switch, the whiteboard layer).
 * Removing them from the tree would remove the behaviour; hiding them does
 * not. The native bar talks to the same handlers through {@link EmbedBridge}.
 */

export const EMBED_QUERY_PARAM = 'embed';

/** Attribute set on `<html>` while the classroom is embedded. */
export const EMBED_DOCUMENT_ATTRIBUTE = 'data-embed';

/** Whether `search` (a `location.search` string) asks for the bare canvas. */
export function isEmbedMode(search?: string): boolean {
  const value = search ?? (typeof window === 'undefined' ? '' : window.location.search);
  return new URLSearchParams(value).get(EMBED_QUERY_PARAM) === '1';
}
