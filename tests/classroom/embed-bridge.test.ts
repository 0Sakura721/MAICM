// @vitest-environment jsdom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import {
  EmbedBridge,
  type EmbedCommands,
  type EmbedSceneState,
} from '@/components/classroom/embed-bridge';
import {
  EMBED_DOCUMENT_ATTRIBUTE,
  EMBED_QUERY_PARAM,
  isEmbedMode,
} from '@/lib/classroom/embed-mode';

describe('isEmbedMode', () => {
  it('accepts only embed=1', () => {
    expect(isEmbedMode('?embed=1')).toBe(true);
    expect(isEmbedMode('?scene=abc&embed=1')).toBe(true);
    expect(isEmbedMode('?embed=0')).toBe(false);
    expect(isEmbedMode('?scene=abc')).toBe(false);
    expect(isEmbedMode('')).toBe(false);
  });

  it('keeps the names the native player builds urls with', () => {
    // The Android side appends `?embed=1` and the stylesheet reads the
    // document attribute; renaming either without the other silently brings
    // back the double chrome.
    expect(EMBED_QUERY_PARAM).toBe('embed');
    expect(EMBED_DOCUMENT_ATTRIBUTE).toBe('data-embed');
  });
});

describe('EmbedBridge', () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
  });

  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    delete window.__maicm;
    delete window.__maicmNative;
  });

  it('registers the commands and reports the visible scene', () => {
    const onScene = vi.fn();
    window.__maicmNative = { onScene };
    const commands: EmbedCommands = { next: vi.fn(), prev: vi.fn(), go: vi.fn() };
    const state: EmbedSceneState = {
      index: 1,
      total: 3,
      title: '第二幕',
      canPrev: true,
      canNext: true,
    };

    act(() => {
      root.render(createElement(EmbedBridge, { state, commands }));
    });

    expect(window.__maicm?.next).toBe(commands.next);
    expect(window.__maicm?.prev).toBe(commands.prev);
    expect(window.__maicm?.go).toBe(commands.go);
    expect(onScene).toHaveBeenCalledTimes(1);
    expect(JSON.parse(onScene.mock.calls[0][0])).toEqual(state);
  });

  it('reports again when the scene changes', () => {
    const onScene = vi.fn();
    window.__maicmNative = { onScene };
    const commands: EmbedCommands = { next: vi.fn(), prev: vi.fn(), go: vi.fn() };
    const first: EmbedSceneState = {
      index: 0,
      total: 2,
      title: 'A',
      canPrev: false,
      canNext: true,
    };

    act(() => {
      root.render(createElement(EmbedBridge, { state: first, commands }));
    });
    act(() => {
      root.render(
        createElement(EmbedBridge, {
          state: { index: 1, total: 2, title: 'B', canPrev: true, canNext: false },
          commands,
        }),
      );
    });

    expect(onScene).toHaveBeenCalledTimes(2);
    expect(JSON.parse(onScene.mock.calls[1][0])).toMatchObject({ index: 1, title: 'B' });
  });

  it('writes nothing when no native host is attached', () => {
    const commands: EmbedCommands = { next: vi.fn(), prev: vi.fn(), go: vi.fn() };
    const state: EmbedSceneState = {
      index: 0,
      total: 1,
      title: 'A',
      canPrev: false,
      canNext: false,
    };

    // A browser tab opening `?embed=1` directly: the page must still render.
    expect(() =>
      act(() => {
        root.render(createElement(EmbedBridge, { state, commands }));
      }),
    ).not.toThrow();
    expect(window.__maicm?.next).toBe(commands.next);
  });

  it('removes the global on unmount', () => {
    const commands: EmbedCommands = { next: vi.fn(), prev: vi.fn(), go: vi.fn() };
    const state: EmbedSceneState = {
      index: 0,
      total: 1,
      title: 'A',
      canPrev: false,
      canNext: false,
    };

    act(() => {
      root.render(createElement(EmbedBridge, { state, commands }));
    });
    expect(window.__maicm).toBeDefined();

    act(() => root.unmount());
    expect(window.__maicm).toBeUndefined();
    // afterEach unmounts again; give it a fresh root so it does not throw.
    root = createRoot(host);
  });
});
