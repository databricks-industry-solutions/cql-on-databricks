// APP-EXPLORER-HOST — the Explorer's modules, in the order a path that names none lists them, and the two the shell opens
// on its own: `home`, where `/` goes once the reader has seen the intro, and `intro`, which `/` opens on first run. A
// module with routes is also listed on the server (`cql_databricks_explorer.app.MODULES`).
import type { Module } from "../kit/contract.ts";
import { MODULE as SPECIFICATION } from "../specification/index.tsx";
import { MODULE as WELCOME } from "../welcome/index.tsx";

export const modules: Module[] = [WELCOME, SPECIFICATION];
export const home: string = SPECIFICATION.id;
export const intro: string | null = WELCOME.id;
