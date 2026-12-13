// APP-HOME, APP-OPEN-PALETTE — the Definitions catalog shape.
//
// UC-backed (KNOWLEDGE-LAKE-DIRECT): the SPA fetches definitions from /api/visualizer/libraries/discover (which
// queries UC Knowledge Source tables directly) and maps them to this shape.

/** A library's kind, which the Open palette groups and filters by (APP-OPEN-PALETTE). */
export type Category = "measure" | "lib";
/** Publication state of a definition. */
export type Status = "pub" | "draft" | "lic";

export interface Definition {
  id: string;
  name: string;
  /** The library version, as its CQL header declares it. */
  version: string;
  /** RUN-ADDRESS-LOCATION — where this copy is read: `store:<catalog>.<schema>` or `folder:<path>`. */
  location: string;
  /** Human-readable title (e.g. "Example Measure"); absent for shared libraries. */
  title?: string;
  /** Source line, e.g. "Measure · v1.0.0 · QI-Core" or "Shared library · v4.0.1". */
  src: string;
  /** The data model the library reads, e.g. "QI-Core", when its record names one (APP-HOME). */
  model?: string;
  cat: Category;
  status: Status;
  /** Headline stat shown on the card / detail (a rate, "Ready to run", "14 measures"). */
  stat: string;
  /** Unit/label for a numeric stat; empty when the stat is not a rate. */
  statk: string;
  /** True when this belongs to the signed-in user's workspace (the "Mine" filter). */
  mine: boolean;
  meta: string;
  desc: string;
  /** The CQL source, when the definition is registry-backed (REG-*). */
  source?: string;
  /** BIND-DISCOVER-MEASURE-FACTS — what a measure's FHIR Measure declares and the size of its CQL. Absent for a library. */
  facts?: MeasureFacts;
}

/** BIND-DISCOVER-MEASURE-FACTS — a measure's card facts. A field the Measure does not declare is null, never a guess. */
export interface MeasureFacts {
  scoring: "proportion" | "ratio" | "continuous-variable" | "cohort" | null;
  improvement: "increase" | "decrease" | null;
  /** The resource type the measure is about. FHIR assumes "Patient" when the Measure names none. */
  subject: string | null;
  /** "boolean" (one result per subject) or the resource type each result is about, e.g. "Encounter". */
  basis: string | null;
  strata: number;
  /** The measure's own library plus every library it includes. */
  libraries: number;
  /** The define statements in the measure's own library. */
  definitions: number;
}

/** The label shown for a publication status. */
export const STATUS_LABEL: Record<Status, string> = { pub: "Published", draft: "Draft", lic: "Licensed" };

/** True for definitions whose headline stat is qualitative (draft/licensed/library), not a rate. */
export function isQualitativeStat(d: Definition): boolean {
  return d.status === "draft" || d.status === "lic" || d.cat === "lib";
}

/** Community feedback shown on a measure's operational detail (APP-COMMUNITY). */
export interface Comment {
  who: string;
  text: string;
  up: number;
  down: number;
  when: string;
}
export interface Community {
  rating: number;
  ratings: number;
  comments: Comment[];
  installs: number;
}
export const COMMUNITY: Community = {
  rating: 4.6,
  ratings: 28,
  installs: 41,
  comments: [
    { who: "Dr. A. Nkemelu · Quality Lead", text: "Works out of the box against our FHIR mapping. Watch the HPV value set — we had to map ours.", up: 9, down: 0, when: "2 weeks ago" },
    { who: "M. Petrov · Informaticist", text: "Denominator exclusions matched our chart review exactly.", up: 5, down: 1, when: "1 month ago" },
  ],
};
