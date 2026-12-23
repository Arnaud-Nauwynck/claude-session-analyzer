import { HttpErrorResponse } from '@angular/common/http';
import type { Job } from '../../api/model/job';
import type { Pattern } from '../../api/model/pattern';
import type { PatternInput } from '../../api/model/pattern-input';
import type { Row } from '../../grid/grid-model';

export type Syntax = PatternInput.SyntaxEnum;
export type ResultFilter = PatternInput.ResultFilterEnum;

export const SYNTAXES: readonly { value: Syntax; label: string; example: string }[] = [
  { value: 'RULE', label: 'rule', example: 'Bash(mvn*test*)' },
  { value: 'GLOB', label: 'glob', example: 'mvn*test*' },
  { value: 'REGEX', label: 'regex', example: '\\bmvnw?\\b.*\\btest\\b' },
  { value: 'JSONPATH', label: 'jsonpath', example: "$.input.command =~ '^git '" },
];

/** The editable fields of a pattern. */
export interface Draft {
  /** null for a pattern not yet saved. */
  readonly id: number | null;
  readonly name: string;
  readonly group: string;
  readonly tool: string;
  readonly syntax: Syntax;
  readonly expression: string;
  /** '' means the default field of the tool. */
  readonly field: string;
  readonly resultFilter: ResultFilter;
  readonly priority: number;
  readonly enabled: boolean;
}

export const NEW_DRAFT: Draft = {
  id: null,
  name: '',
  group: '',
  tool: '',
  syntax: 'RULE',
  expression: '',
  field: '',
  resultFilter: 'ANY',
  priority: 0,
  enabled: true,
};

export function draftOf(p: Pattern): Draft {
  return {
    id: p.id ?? null,
    name: p.name ?? '',
    group: p.group ?? '',
    tool: p.tool ?? '',
    syntax: (p.syntax as Syntax) ?? 'RULE',
    expression: p.expression ?? '',
    field: p.field ?? '',
    resultFilter: (p.resultFilter as ResultFilter) ?? 'ANY',
    priority: p.priority ?? 0,
    enabled: p.enabled ?? true,
  };
}

/** A new pattern for an unclassified shell command: the command followed by anything. */
export function draftForCommand(tool: string, command: string): Draft {
  return { ...NEW_DRAFT, name: command, tool, expression: `${tool}(${command}:*)` };
}

const RULE_HEAD = /^\s*([^()\s]+)\(/;

/** The tool of a `Tool(specifier)` rule, or null when the text does not start like one. */
export const ruleTool = (expression: string): string | null =>
  RULE_HEAD.exec(expression)?.[1] ?? null;

/**
 * The draft with another tool. A rule names its tool in the expression, which therefore changes
 * along.
 */
export function withTool(draft: Draft, tool: string): Draft {
  if (draft.syntax !== 'RULE' || !tool) {
    return { ...draft, tool };
  }
  const expression = RULE_HEAD.test(draft.expression)
    ? draft.expression.replace(RULE_HEAD, () => `${tool}(`)
    : `${tool}(${draft.expression || '*'})`;
  return { ...draft, tool, expression };
}

export function inputOf(d: Draft): PatternInput {
  const tool = (d.syntax === 'RULE' && ruleTool(d.expression)) || d.tool.trim();
  return {
    name: d.name.trim() || undefined,
    group: d.group.trim() || undefined,
    tool: tool || undefined,
    syntax: d.syntax,
    expression: d.expression,
    field: d.syntax === 'JSONPATH' ? undefined : d.field.trim() || undefined,
    resultFilter: d.resultFilter,
    priority: d.priority,
    enabled: d.enabled,
  };
}

const DEFAULT_FIELDS: Record<string, string> = {
  Bash: 'command',
  Edit: 'file_path',
  MultiEdit: 'file_path',
  Write: 'file_path',
  Read: 'file_path',
  NotebookEdit: 'notebook_path',
  NotebookRead: 'notebook_path',
  Grep: 'pattern',
  Glob: 'pattern',
  WebFetch: 'url',
  Agent: 'subagent_type',
  Task: 'subagent_type',
};

/** The input field matched when a pattern names none (as `PatternCompiler` does). */
export const defaultField = (tool: string): string | null => DEFAULT_FIELDS[tool] ?? null;

/** The message of a failed request: the pattern errors of a Problem Detail, or its detail. */
export function errorMessages(error: unknown): string[] {
  const body = error instanceof HttpErrorResponse ? error.error : null;
  const errors: unknown = body?.errors;
  if (Array.isArray(errors) && errors.length) {
    return errors.map((e) => {
      if (typeof e === 'string') {
        return e;
      }
      const at = e.position >= 0 ? ` (at position ${e.position})` : '';
      return `${e.message}${at}`;
    });
  }
  return [body?.detail ?? 'The request failed.'];
}

/** A re-match job as the page follows it. */
export interface TrackedJob {
  readonly id: number;
  readonly label: string;
  /** The pattern it re-matches; null when it concerns several. */
  readonly patternId: number | null;
  readonly job: Job;
  /** The progress stream broke. */
  readonly lost?: boolean;
}

export function percent(job: Job): number {
  if (job.state === 'SUCCEEDED') {
    return 100;
  }
  const total = job.total ?? 0;
  return total > 0 ? Math.min(100, Math.floor(((job.progress ?? 0) * 100) / total)) : 0;
}

/**
 * The rows of the pattern tree, in tree order: ungrouped patterns, then each group (`a/b` is b
 * inside a) with its patterns and subgroups.
 */
export function patternRows(
  patterns: readonly Pattern[],
  jobs: readonly TrackedJob[],
): Row[] {
  interface Group {
    patterns: Pattern[];
    groups: Map<string, Group>;
  }
  const group = (): Group => ({ patterns: [], groups: new Map() });
  const root = group();
  for (const p of patterns) {
    let at = root;
    for (const part of (p.group ?? '').split('/').filter(Boolean)) {
      let next = at.groups.get(part);
      if (!next) {
        at.groups.set(part, (next = group()));
      }
      at = next;
    }
    at.patterns.push(p);
  }

  const byName = (a: string, b: string): number => (a < b ? -1 : a > b ? 1 : 0);
  const rows: Row[] = [];
  const visit = (at: Group, prefix: string, depth: number): void => {
    for (const p of [...at.patterns].sort((a, b) => byName(a.name ?? '', b.name ?? ''))) {
      rows.push({
        ...p,
        rowId: `p${p.id}`,
        path: `${prefix}p${p.id}`,
        depth,
        isDir: false,
        // The newest job of this pattern.
        job: [...jobs].reverse().find((j) => j.patternId === p.id),
        pattern: p,
      });
    }
    for (const [name, child] of [...at.groups].sort((a, b) => byName(a[0], b[0]))) {
      const path = `${prefix}g:${name}`;
      rows.push({ rowId: path, path, depth, isDir: true, name });
      visit(child, `${path}/`, depth + 1);
    }
  };
  visit(root, '', 1);
  return rows;
}
