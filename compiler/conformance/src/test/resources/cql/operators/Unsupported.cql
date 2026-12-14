library Unsupported version '1.0.0'

// A fixture that DELIBERATELY uses an operator the IR does not model, to keep the loud-failure path honest
// (CORE-NO-SILENT-MISLOWER): the unmodeled node must become an `UnknownExpr` at Load and trip the OnlyKernelNodes
// check right after Load, never be silently lowered to a plausible-but-wrong plan. `ReplaceMatches` is not modeled. If
// it ever is, replace it with another unmodeled operator.

define "Replaced": ReplaceMatches('collapse', 'l+', 'L')
