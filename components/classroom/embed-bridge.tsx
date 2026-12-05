'use client';

/**
 * The bridge between the web classroom and a native host that draws its own
 * chrome (`?embed=1`).
 *
 * Two directions, both narrow:
 *
 * - **Up**: whenever the visible scene changes, the page reports
 *   `{ index, total, title, canPrev, canNext }` to `window.__maicmNative.onScene`.
 *   The host renders its top bar's counter and its bottom bar's title from
 *   that, so the native chrome never has to parse the course document.
 * - **Down**: the page registers `window.__maicm` with `next` / `prev` / `go`.
 *   The host's buttons call those, which run the *same* `gatedSceneSwitch` the
 *   page's own controls use — a scene switch that skips an unsaved edit or a
 *   pending generation would be a second, divergent navigation path.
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
}

export interface EmbedCommands {
  next: () => void;
  prev: () => void;
  go: (index: number) => void;
}

interface EmbedNativeHost {
  onScene?: (stateJson: string) => void;
}

declare global {
  interface Window {
    __maicm?: EmbedCommands;
    __maicmNative?: EmbedNativeHost;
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
    () => ({ next: commands.next, prev: commands.prev, go: commands.go }),
    [commands.next, commands.prev, commands.go],
  );

  useEffect(() => {
    window.__maicm = stable;
    return () => {
      if (window.__maicm === stable) delete window.__maicm;
    };
  }, [stable]);

  useEffect(() => {
    const host = window.__maicmNative;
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
