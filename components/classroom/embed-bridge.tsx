'use client';

/**
 * The bridge between the web classroom and a native host that draws its own
 * chrome (`?embed=1`).
 *
 * Two directions, both narrow:
 *
 * - **Up**: whenever the visible scene changes, the page reports
 *   `{ index, total, title, canPrev, canNext }` to `window.__cognaraNative.onScene`.
 *   The host renders its top bar's counter and its bottom bar's title from
 *   that, so the native chrome never has to parse the course document.
 * - **Down**: the page registers `window.__cognara` with `next` / `prev` / `go` /
 *   `togglePlay`. The host's buttons call those, which run the *same*
 *   `gatedSceneSwitch` / `handlePlayPause` the page's own controls use — a
 *   scene switch that skips an unsaved edit or a pending generation would be a
 *   second, divergent navigation path.
 *
 * `playing` / `canPlay` exist because `?embed=1` hides `.mobile-canvas-chrome`
 * with CSS, and that strip is where the play/pause button lives. Hiding it
 * restores the double-chrome-free look but takes the only transport control
 * with it: without these two fields a slide played from the native player and
 * could never be paused again. Hiding is still the right trade (see
 * lib/classroom/embed-mode.ts) — the button is re-hosted, not re-implemented.
 *
 * Deliberately no state lives here. The store owns the cursor; this is a
 * reporter and a command surface, so a native reload can never desynchronise
 * it from what the page shows.
 */

import { useEffect, useMemo } from 'react';

export interface EmbedSceneState {
  /** Zero-based index of the visible scene. */
  readonly index: number;
  readonly total: number;
  readonly title: string;
  readonly canPrev: boolean;
  readonly canNext: boolean;
  /** Whether the engine is running: the native button draws pause, not play. */
  readonly playing: boolean;
  /**
   * Whether play/pause applies to the scene that is up.
   *
   * Only slides have a transport; a quiz or an interactive waits on the user.
   * False disables the native button instead of hiding it, so the bar does not
   * change width from scene to scene.
   */
  readonly canPlay: boolean;
}

export interface EmbedCommands {
  next: () => void;
  prev: () => void;
  go: (index: number) => void;
  /** The page's own play/pause handler: pause, resume, or start playback. */
  togglePlay: () => void;
}

interface EmbedNativeHost {
  onScene?: (stateJson: string) => void;
}

declare global {
  interface Window {
    __cognara?: EmbedCommands;
    __cognaraNative?: EmbedNativeHost;
  }
}

export function EmbedBridge({
  state,
  commands,
}: {
  readonly state: EmbedSceneState;
  readonly commands: EmbedCommands;
}) {
  // Keep the command object stable across renders that did not change a
  // handler: the host holds this reference for the life of the page, and a new
  // object every frame would make every native tap land on a stale closure.
  const stable = useMemo<EmbedCommands>(
    () => ({
      next: commands.next,
      prev: commands.prev,
      go: commands.go,
      togglePlay: commands.togglePlay,
    }),
    [commands.next, commands.prev, commands.go, commands.togglePlay],
  );

  useEffect(() => {
    window.__cognara = stable;
    return () => {
      if (window.__cognara === stable) delete window.__cognara;
    };
  }, [stable]);

  useEffect(() => {
    const host = window.__cognaraNative;
    if (!host?.onScene) return;
    try {
      host.onScene(JSON.stringify(state));
    } catch {
      // A host that has gone away mid-navigation is not an error worth
      // surfacing to a page the user is about to leave.
    }
  }, [state]);

  return null;
}
