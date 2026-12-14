// APP-DESIGN-SYSTEM — icons come from lucide-react (the standard React icon set): crisp SVGs with a
// consistent stroke and a single `size` prop. Never Unicode glyphs, never inline ad-hoc SVG.
// Re-exported here under semantic names so call sites are stable and the icon choice lives in one place.
// The one exception is `Genie`, below: a product's own mark, which lucide does not have.
import type { SVGProps } from "react";


export {
  Play,
  Copy,
  Maximize2 as Focus,
  Trash2 as Trash,
  // APP-LOGIC-VIEW — the CQL view's toggle.
  CodeXml as ShowCql,
  FolderOpen,
  // APP-OPEN-PALETTE — a workspace folder in the Open palette.
  Folder,
  // APP-HOME — the Open button and the Open page.
  LayoutGrid,
  // SPEC-CQL-FOLD-ALL — expand and collapse every CQL block.
  ChevronsUpDown,
  ChevronsDownUp,
  // SPEC-EXPORT-PDF — the Specification as a PDF.
  FileDown as ExportPdf,
  X,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  ChevronUp,
  Plus,
  // APP-VALUE-READABLE — `Plus`'s other half, for a row that expands in place. The pair is the
  // expand/collapse idiom a table row uses; a chevron would be the tree idiom, and these rows are not a
  // tree. Never an × — that means dismiss, and collapsing a value does not discard it.
  Minus,
  Search,
  Filter,
  Check,
  ArrowRight,
  ArrowUp,
  ArrowDown,
  // SPEC-REF-LENS — the reference lens's two verbs. `ArrowUpRight` is the standard "go there" glyph, so
  // Open reads as leaving; `Pin` is literal — the lens's subject is pinned to the inspector pane.
  ArrowUpRight as OpenRef,
  Pin,
  AlertTriangle,
  List,
  Users,
  FileText,
  Database,
  Contrast,
  Braces,
  Wrench,
  // ── chrome, menus, module glyphs ──
  Share2,
  ArrowLeftRight,
  Clock,
  ShieldCheck,
  Download,
  Upload,
  Globe,
  Library,
  Zap,
  // ── APP-WORKBENCH — the right pane's tab glyphs + the artifact/pin mark ──
  GitBranch,
  Package,
  // `Command` and `CornerDownLeft` are not imported: nothing here draws them.
  // ── SPEC-NAV-COMPOSITION — the nav's tabs, and its "expanded above" reference mark. `Waypoints` is
  // the Composition tab's glyph: a spine with branches off it, which is the shape the tree draws.
  Compass,
  CornerUpLeft,
  ListTree,
  Waypoints,
  // ── APP-INSPECTOR — the right pane's data views. Each names WHAT IT SHOWS rather than an idea
  // about it: rows of returned values, a demographic cut, a code table, a spread over time.
  TableProperties,
  ChartColumn,
  Hash,
  CalendarRange,
  // ── APP-PANE-STATE — the side panes' size control. ONE glyph for all three states, rotated by
  // CSS: two icons that both mean "resize this pane" make a reader work out which is which every time.
  PanelLeft as PanelWidth,
} from "lucide-react";

// ── module icon map (replaces Unicode glyphs in the module switcher + placeholders) ──

import {
  CircleHelp,
  // EXPLORER-TOP-BAR — the appearance button's three faces. Each names the STATE it is in, not the one a
  // press would move to: a sun is light, a moon is dark, and SYSTEM IS `SunMoon` — the two of them in one
  // mark, which is exactly what "follow the OS" means here: whichever of the other two faces this machine
  // is on. Building the third glyph out of the other two is what makes the cycle legible as a cycle.
  // NOT `Monitor`: on a control whose faces are pictures of LIGHT LEVELS, a monitor changes subject
  // by being a picture of a DEVICE, and it reads "display" before "appearance".
  Sun, Moon, SunMoon,
} from "lucide-react";

export { CircleHelp, Sun, Moon, SunMoon };

// APP-GENIE-PANEL — Genie's own mark, for everything that opens or asks Genie One. Genie is a Databricks product with
// its own icon, so it takes that icon rather than a generic AI sparkle: the reader already knows it from the workspace.
// The one icon here that is not lucide's: lucide has no Genie. The path is `GenieOneIcon` from the Databricks design
// system (`@databricks/design-system` 2.0.19, `dist/assets/icons-refresh/GenieOneIcon.svg`, ISC license), drawn as
// that file draws it, on a 16px grid, with one change: its stroke is 4/3 rather than 1, the weight lucide's 2-on-24 has
// at this size, so it does not read lighter than the icons beside it. It takes lucide's `size` and passes every other
// SVG prop through, so a call site treats it like any other icon here.

export function Genie({ size = 16, ...rest }: SVGProps<SVGSVGElement> & { size?: number | string }) {
  return (
    <svg xmlns="http://www.w3.org/2000/svg" width={size} height={size} viewBox="0 0 16 16" fill="none"
      stroke="currentColor" strokeWidth={4 / 3} strokeLinecap="round" strokeLinejoin="round" {...rest}>
      <path d="M5.64 13.515H9.36M14.475 7.47H12.91C12.468 7.47 12.096 7.786 11.935 8.198C11.25 9.948 9.484 11.19 7.5 11.19C5.516 11.19 3.75 9.948 3.065 8.198C2.904 7.786 2.532 7.47 2.09 7.47H1.455C0.942 7.47 0.525 7.887 0.525 8.4V9.33C0.525 9.843 0.942 10.26 1.455 10.26M7.5 3.285C7.5 4.826 6.251 6.075 4.71 6.075C6.251 6.075 7.5 7.324 7.5 8.865C7.5 7.324 8.749 6.075 10.29 6.075C8.749 6.075 7.5 4.826 7.5 3.285Z" />
    </svg>
  );
}

