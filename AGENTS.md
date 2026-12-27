# AGENTS.md

Instructions for any AI coding agent working in this repository.

To install the product for a user rather than change it, follow [INSTALL.md](INSTALL.md).

Read [CONTRIBUTING.md](CONTRIBUTING.md) before you change anything. Its rules, commands, and citation conventions bind every change, by a person or an agent. This file adds only how an agent works with the person it's working for.

## How to Communicate

- **Reporting:** Say what you changed, what you checked, and what you didn't check.
- **Failures:** If something failed, show the error. Don't guess or round up.
- **Unclear Requests:** If a request is unclear, ask one clear question instead of guessing.
- **Exact Facts:** Keep every fact, number, ID, and qualifier exact. Don't drop a "may" or a "must".

## Git: Always Ask First

- **Approval:** Never stage (`git add`), commit, create or switch branches, or push without approval in the current request.
- **Scope of Approval:** Approval covers only the action approved. Ask again next time.
- **Changed Files:** Leave changes in the working tree and list the files you touched.
- **Destructive Commands:** Never discard or rewrite work (`reset --hard`, `checkout -- .`, `rebase`, `push --force`, `stash drop`) without approval.

## Ask Before Building

- **Proposals:** Propose the approach first for new requirements, architecture or data-model changes, new dependencies (a library, an action, or a service), and new derived data. Wait for a yes.
- **Scope:** Stay in scope. Mention other problems you find, and don't fix them unasked.

## Where to Look

| Topic | File |
|---|---|
| Rules, commands, tests, code conventions, compatibility, and citations | `CONTRIBUTING.md` |
| Getting started: installing, the tools, environments, and resolvers | `docs/getting-started.md` |
| A feature: what it does, its components, and how to build and test it | `<feature>/README.md`, then `<feature>/docs/` |
| The architecture: what each feature owns, how a calculation flows, where state lives, identity and trust, dependency rules, and customer contracts | `docs/architecture.md` |
| The compiler's conformance gates, and how to run them | `compiler/docs/conformance.md` |
| Requirements that span features, and where each registry is | `docs/requirements.md` |
| A feature's requirements | `<feature>/docs/requirements.md` |
| Decision records | `docs/decisions/` |
| Deploying | `docs/deploy.md` |
| Anything people open in a browser: the Explorer's modules, its App, and adding a visualization as a new module | `explorer/README.md` (Add a Module) |
| Writing a measure's narrative tags | `agent/skills/clinical-explain/SKILL.md` |
