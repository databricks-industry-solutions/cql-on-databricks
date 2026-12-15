// APP-ANALYTICS-NAV — in the Analytics view the left pane is the Analytics sections, a tree whose roots are the
// sections and whose rows are each section's cards. Pressing a root opens the section; pressing a row opens it
// and scrolls to the card. The section is in the URL (`?section=`, `APP-URL-ROUTING`). The pane keeps its size
// control and its collapsed rail (`APP-PANE-STATE`).

import { ArrowLeftRight, CalendarRange, ChartColumn, Hash, ShieldCheck, TableProperties, Users }
  from "@cql-databricks/ui-kit/icons.tsx";
import { PaneControls, PaneRail } from "./NavPane.tsx";
import type { PaneSize } from "./model.ts";

export type AnalyticsSection = "overview" | "trends" | "breakdowns" | "compare" | "journey" | "terminology" | "fitness";

export interface AnalyticsSectionDef {
  id: AnalyticsSection;
  label: string;
  icon: typeof ChartColumn;
  /** The section's cards, by their anchor and title. */
  cards: { id: string; label: string }[];
}

export const ANALYTICS_SECTIONS: AnalyticsSectionDef[] = [
  { id: "overview", label: "Overview", icon: ChartColumn, cards: [
    { id: "headline", label: "Headline" }, { id: "risk", label: "Rate at risk" },
    { id: "cascade", label: "Where patients stop" }] },
  { id: "trends", label: "Trends", icon: CalendarRange, cards: [
    { id: "windows", label: "Rolling windows" }, { id: "moved", label: "Why the rate moved" },
    { id: "transitions", label: "Who moved" }] },
  { id: "breakdowns", label: "Breakdowns", icon: TableProperties, cards: [
    { id: "strata", label: "Rate by stratum" }, { id: "combinations", label: "Which criteria fail together" },
    { id: "by-group", label: "Failure sets by group" }] },
  { id: "compare", label: "Compare", icon: ArrowLeftRight, cards: [] },
  { id: "journey", label: "Patient Journey", icon: Users, cards: [
    { id: "list", label: "Patients" }, { id: "windows", label: "Across windows" }, { id: "timeline", label: "Timeline" },
    { id: "standing", label: "Where they sit" },
    { id: "results", label: "Result at each define" }] },
  { id: "terminology", label: "Terminology", icon: Hash, cards: [
    { id: "mix", label: "Code system mix" }, { id: "codes", label: "Hits by code" }] },
  { id: "fitness", label: "Data Fitness", icon: ShieldCheck, cards: [
    { id: "months", label: "Records by month" }, { id: "fill", label: "How full each element is" },
    { id: "history", label: "History the logic needs" }] },
];

export function analyticsSection(token: string | null): AnalyticsSection {
  return ANALYTICS_SECTIONS.some((s) => s.id === token) ? token as AnalyticsSection : "overview";
}

/** The DOM id of one card, so the nav can scroll to it. */
export const cardAnchor = (section: AnalyticsSection, card: string) => `mw-an-${section}-${card}`;

export function AnalyticsNav({ section, onSection, size, onSize }: {
  section: AnalyticsSection;
  onSection: (s: AnalyticsSection) => void;
  size: PaneSize;
  onSize: (s: PaneSize) => void;
}) {
  if (size === "collapsed") {
    return (
      <nav className="mw-outline" aria-label="Analytics sections">
        <PaneRail side="nav" tabs={ANALYTICS_SECTIONS} active={section}
          onPick={(id) => { onSection(id as AnalyticsSection); onSize("normal"); }} onExpand={() => onSize("normal")} />
      </nav>
    );
  }
  const go = (s: AnalyticsSection, card?: string) => {
    onSection(s);
    if (!card) return;
    // The section renders on the next commit, so the card is looked up a frame later.
    requestAnimationFrame(() => document.getElementById(cardAnchor(s, card))
      ?.scrollIntoView?.({ behavior: "smooth", block: "start" }));
  };
  return (
    <nav className="mw-outline" aria-label="Analytics sections">
      <div className="mw-dnav">
        <div className="mw-an-navhead">
          <span className="t">Analytics</span>
          <PaneControls side="nav" size={size} onSize={onSize} />
        </div>
        <ul className="mw-nav-sections mw-an-nav" role="tree">
          {ANALYTICS_SECTIONS.map((s) => (
            <li key={s.id} role="treeitem" aria-expanded={s.cards.length ? true : undefined}
              aria-selected={section === s.id}>
              <button className={"root" + (section === s.id ? " on" : "")} onClick={() => go(s.id)}
                aria-current={section === s.id ? "page" : undefined}>
                <s.icon size={14} aria-hidden="true" />{s.label}
              </button>
              {s.cards.length > 0 && (
                <ul role="group">
                  {s.cards.map((c) => (
                    <li key={c.id} role="treeitem" aria-selected={false}>
                      <button className="leaf" onClick={() => go(s.id, c.id)}>{c.label}</button>
                    </li>
                  ))}
                </ul>
              )}
            </li>
          ))}
        </ul>
      </div>
    </nav>
  );
}
