// APP-EXEC-PARAMS / PIPE-MEASUREMENT-PERIOD / VISUALIZER-TOP-BAR — the execution PARAMETERS, dialled in
// the toolbar: one dropdown per parameter, beside the compute pill. Each shows its current value and lists
// the options the parameter offers.
//
// Parameters are values you dial while reading — unlike Data Source and the Live switch, which are
// STATES you set once and leave. Every count, rate and funnel on the page is scoped to a parameter,
// so it must be readable and reachable without a click. The pill reports only what it knows:
// whether compute is engaged.
//
// The bar is written against the LIST, not against the measurement period — nothing here knows what a
// measurement period is. Today the list holds one; a measure package that declares more gets more
// dropdowns, at no change to this file.

import { PillMenu } from "./PillMenu.tsx";
import { type ExecParam, paramValueLabel } from "./model.ts";

export function ExecParamBar({ params }: { params: ExecParam[] }) {
  return <>{params.map((p) => <ParamDropdown key={p.id} p={p} />)}</>;
}

/** One parameter: a dropdown whose trigger shows the current value and whose popover lists the options.
 *
 *  The options are the parameter's own domain, and the dropdown offers nothing else. A value the data does
 *  not cover is never listed, so a reader cannot dial the measure to a period with no data (the list is
 *  built by `periodParam`, which keeps the rule the stepper it replaces had).
 *
 *  The NAME is in the trigger's accessible name and tooltip, and the trigger's text is the value. Naming it
 *  beside the value on the control would make the bar grow by a word per parameter. */
function ParamDropdown({ p }: { p: ExecParam }) {
  const value = paramValueLabel(p);
  return (
    <div className="mw-param-dd" role="group" aria-label={p.label}>
      <PillMenu label={value} ariaLabel={`${p.label}: ${value}`} title={`${p.label}: ${value}`}
        sections={[{
          kind: "list", label: p.label, value: p.value, options: p.options, onChange: p.onChange,
        }]} />
    </div>
  );
}
