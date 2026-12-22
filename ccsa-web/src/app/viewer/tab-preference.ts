import type { ContentKind, TabId } from './tabs';

/** localStorage keys are this prefix plus the content kind. */
export const TAB_STORAGE_PREFIX = 'ccsa.viewer.tab.';

export function readTab(kind: ContentKind): string | null {
  try {
    return localStorage.getItem(TAB_STORAGE_PREFIX + kind);
  } catch {
    return null; // storage disabled: use the detected default
  }
}

export function storeTab(kind: ContentKind, tab: TabId): void {
  try {
    localStorage.setItem(TAB_STORAGE_PREFIX + kind, tab);
  } catch {
    // storage disabled: the choice simply is not remembered
  }
}
