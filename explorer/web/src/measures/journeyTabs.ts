// APP-PATIENT-TABS — the patients open in Patient Journey, each a tab, and the one shown.

export interface JourneyTabs { open: string[]; active: string | null; }

/** At most this many patients are open at once. */
export const MAX_TABS = 8;

/** Open `id`, or show it when it is open. At the limit the oldest tab that is not shown makes room. */
export function openTab(tabs: JourneyTabs, id: string): JourneyTabs {
  if (tabs.open.includes(id)) return { ...tabs, active: id };
  const open = tabs.open.length < MAX_TABS ? tabs.open : tabs.open.filter((t) => t !== tabs.active).slice(1)
    .concat(tabs.active ? [tabs.active] : []);
  return { open: [...open, id], active: id };
}

/** Close `id`. Closing the shown tab shows its neighbour. */
export function closeTab(tabs: JourneyTabs, id: string): JourneyTabs {
  const at = tabs.open.indexOf(id);
  const open = tabs.open.filter((t) => t !== id);
  const active = tabs.active !== id ? tabs.active : open[Math.min(at, open.length - 1)] ?? null;
  return { open, active };
}
