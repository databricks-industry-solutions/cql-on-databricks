"""BIND-VIEWDEF-SUBSET: the part of FHIRPath that SQL on FHIR v2 ViewDefinitions use and the reader accepts.

The grammar is a small subset of FHIRPath (http://hl7.org/fhirpath/N1):

    expr       := and ('or' and)*
    and        := comparison ('and' comparison)*
    comparison := term (('=' | '!=') term)?
    term       := literal | '%' name | '(' expr ')' | invocation ('.' invocation | '[' integer ']')*
    invocation := name | name '(' (expr (',' expr)*)? ')'

A name may be quoted with backticks. Anything else (other operators, `$this`, a literal followed by a path) raises
:class:`FhirPathUnsupported`. The reader decides what that means for the place the path stands: an opaque column, or a
refused ViewDefinition. Parsing never evaluates.
"""
from __future__ import annotations

import re
from dataclasses import dataclass


class FhirPathUnsupported(ValueError):
    """A FHIRPath expression outside the subset the reader accepts, naming the construct."""


@dataclass(frozen=True)
class Literal:
    """A string, integer, decimal or boolean literal."""
    value: str | int | float | bool


@dataclass(frozen=True)
class Variable:
    """``%name``: ``%rowIndex``, or a ViewDefinition constant before substitution."""
    name: str


@dataclass(frozen=True)
class Member:
    """Navigation to the element ``name``."""
    name: str


@dataclass(frozen=True)
class Index:
    """The indexer ``[n]``."""
    n: int


@dataclass(frozen=True)
class Call:
    """A function call, ``name(args)``."""
    name: str
    args: tuple["Expr", ...] = ()


@dataclass(frozen=True)
class Path:
    """Steps from the current context, in order. An empty path is the context itself."""
    steps: tuple[Member | Index | Call, ...]


@dataclass(frozen=True)
class Binary:
    """``=``, ``!=``, ``and`` or ``or``."""
    op: str
    left: "Expr"
    right: "Expr"


Expr = Literal | Variable | Path | Binary

_TOKEN = re.compile(r"""
    (?P<ws>\s+)
  | (?P<string>'(?:[^'\\]|\\.)*')
  | (?P<number>\d+(?:\.\d+)?)
  | (?P<quoted>`[^`]+`)
  | (?P<name>[A-Za-z_][A-Za-z0-9_]*)
  | (?P<op>!=|=|\(|\)|\.|,|\[|\]|%)
  | (?P<other>.)
""", re.VERBOSE)

_ESCAPES = {"'": "'", '"': '"', "`": "`", "\\": "\\", "/": "/", "f": "\f", "n": "\n", "r": "\r", "t": "\t"}


def _unescape(body: str) -> str:
    out, i = [], 0
    while i < len(body):
        c = body[i]
        if c == "\\" and i + 1 < len(body):
            nxt = body[i + 1]
            if nxt == "u" and i + 5 < len(body):
                out.append(chr(int(body[i + 2:i + 6], 16)))
                i += 6
                continue
            if nxt not in _ESCAPES:
                raise FhirPathUnsupported(f"the string escape \\{nxt}")
            out.append(_ESCAPES[nxt])
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def _tokens(text: str) -> list[tuple[str, str]]:
    out = []
    for m in _TOKEN.finditer(text):
        kind = m.lastgroup
        value = m.group()
        if kind == "ws":
            continue
        if kind == "other":
            raise FhirPathUnsupported(f"the operator or character {value!r}")
        out.append((kind, value))
    return out


class _Parser:
    def __init__(self, text: str) -> None:
        self.text = text
        self.toks = _tokens(text)
        self.i = 0

    def peek(self) -> tuple[str, str] | None:
        return self.toks[self.i] if self.i < len(self.toks) else None

    def take(self) -> tuple[str, str]:
        tok = self.peek()
        if tok is None:
            raise FhirPathUnsupported(f"an incomplete expression: {self.text!r}")
        self.i += 1
        return tok

    def expect(self, value: str) -> None:
        kind, got = self.take()
        if got != value:
            raise FhirPathUnsupported(f"{got!r} where {value!r} was expected in {self.text!r}")

    def at(self, value: str) -> bool:
        tok = self.peek()
        return tok is not None and tok[1] == value and tok[0] in ("op", "name")

    def parse(self) -> Expr:
        expr = self.or_expr()
        if self.peek() is not None:
            raise FhirPathUnsupported(f"{self.peek()[1]!r} after a complete expression in {self.text!r}")
        return expr

    def or_expr(self) -> Expr:
        left = self.and_expr()
        while self.at("or"):
            self.take()
            left = Binary("or", left, self.and_expr())
        return left

    def and_expr(self) -> Expr:
        left = self.comparison()
        while self.at("and"):
            self.take()
            left = Binary("and", left, self.comparison())
        return left

    def comparison(self) -> Expr:
        left = self.term()
        if self.at("=") or self.at("!="):
            op = self.take()[1]
            return Binary(op, left, self.term())
        tok = self.peek()
        if tok is not None and tok[0] == "name" and tok[1] not in ("and", "or"):
            raise FhirPathUnsupported(f"the operator {tok[1]!r}")
        return left

    def term(self) -> Expr:
        kind, value = self.take()
        if kind == "string":
            return self.no_chain(Literal(_unescape(value[1:-1])))
        if kind == "number":
            return self.no_chain(Literal(float(value) if "." in value else int(value)))
        if kind == "name" and value in ("true", "false"):
            return self.no_chain(Literal(value == "true"))
        if value == "%":
            k, name = self.take()
            if k not in ("name", "quoted"):
                raise FhirPathUnsupported(f"%{name}")
            var = Variable(name.strip("`"))
            if self.at(".") or self.at("["):
                raise FhirPathUnsupported(f"a path after the variable %{var.name}")
            return var
        if value == "(":
            inner = self.or_expr()
            self.expect(")")
            return self.no_chain(inner)
        if kind in ("name", "quoted"):
            self.i -= 1
            return Path(tuple(self.chain()))
        raise FhirPathUnsupported(f"{value!r} at the start of a term in {self.text!r}")

    def no_chain(self, expr: Expr) -> Expr:
        if self.at(".") or self.at("["):
            raise FhirPathUnsupported(f"a path after a literal or a parenthesis in {self.text!r}")
        return expr

    def chain(self) -> list[Member | Index | Call]:
        steps = [self.invocation()]
        while True:
            if self.at("."):
                self.take()
                steps.append(self.invocation())
            elif self.at("["):
                self.take()
                kind, value = self.take()
                if kind != "number" or "." in value:
                    raise FhirPathUnsupported(f"the indexer [{value}]")
                self.expect("]")
                steps.append(Index(int(value)))
            else:
                return steps

    def invocation(self) -> Member | Call:
        kind, value = self.take()
        if kind not in ("name", "quoted"):
            raise FhirPathUnsupported(f"{value!r} where a name was expected in {self.text!r}")
        name = value.strip("`")
        if kind == "name" and self.at("("):
            self.take()
            args: list[Expr] = []
            if not self.at(")"):
                args.append(self.or_expr())
                while self.at(","):
                    self.take()
                    args.append(self.or_expr())
            self.expect(")")
            return Call(name, tuple(args))
        return Member(name)


def parse(text: str) -> Expr:
    """BIND-VIEWDEF-SUBSET: the expression ``text`` as a tree, or :class:`FhirPathUnsupported` naming what is outside
    the subset."""
    if not isinstance(text, str) or not text.strip():
        raise FhirPathUnsupported("an empty path")
    return _Parser(text).parse()


def substitute(expr: Expr, constants: dict[str, Literal]) -> Expr:
    """``expr`` with every ``%name`` that names a constant replaced by its literal. ``%rowIndex`` stays."""
    if isinstance(expr, Variable):
        return constants.get(expr.name, expr)
    if isinstance(expr, Binary):
        return Binary(expr.op, substitute(expr.left, constants), substitute(expr.right, constants))
    if isinstance(expr, Path):
        return Path(tuple(Call(s.name, tuple(substitute(a, constants) for a in s.args)) if isinstance(s, Call) else s
                          for s in expr.steps))
    return expr


def variables(expr: Expr) -> set[str]:
    """Every ``%name`` in ``expr``."""
    if isinstance(expr, Variable):
        return {expr.name}
    if isinstance(expr, Binary):
        return variables(expr.left) | variables(expr.right)
    if isinstance(expr, Path):
        return {v for s in expr.steps if isinstance(s, Call) for a in s.args for v in variables(a)}
    return set()


def functions(expr: Expr) -> set[str]:
    """Every function name called in ``expr``."""
    if isinstance(expr, Binary):
        return functions(expr.left) | functions(expr.right)
    if isinstance(expr, Path):
        out = set()
        for s in expr.steps:
            if isinstance(s, Call):
                out.add(s.name)
                for a in s.args:
                    out |= functions(a)
        return out
    return set()


def render(expr: Expr) -> str:
    """``expr`` as FHIRPath text, for messages and labels."""
    if isinstance(expr, Literal):
        if isinstance(expr.value, bool):
            return "true" if expr.value else "false"
        if isinstance(expr.value, str):
            return "'" + expr.value.replace("\\", "\\\\").replace("'", "\\'") + "'"
        return str(expr.value)
    if isinstance(expr, Variable):
        return "%" + expr.name
    if isinstance(expr, Binary):
        return f"{render(expr.left)} {expr.op} {render(expr.right)}"
    parts = []
    for s in expr.steps:
        if isinstance(s, Member):
            parts.append(("." if parts else "") + s.name)
        elif isinstance(s, Index):
            parts.append(f"[{s.n}]")
        else:
            parts.append(("." if parts else "") + f"{s.name}({', '.join(render(a) for a in s.args)})")
    return "".join(parts)
