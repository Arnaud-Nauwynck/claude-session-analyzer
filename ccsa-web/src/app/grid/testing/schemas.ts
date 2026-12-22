/**
 * The E01 and E03 schemas as `/extracts/{id}/schema` serves them, written from the row records
 * (`SessionSummaryRow`, `ToolCallRow`) with the defaults of `RowSchema`. Used by tests only.
 */
import type { ColumnDef } from '../grid-model';

type Kind = NonNullable<ColumnDef['kind']>;

const FILTERS: Record<Kind, NonNullable<ColumnDef['filterType']>> = {
  STRING: 'TEXT',
  TEXT: 'TEXT',
  INT: 'NUMBER',
  LONG: 'NUMBER',
  DOUBLE: 'NUMBER',
  DURATION: 'NUMBER',
  INSTANT: 'DATE',
  ENUM: 'MULTI',
  BOOL: 'MULTI',
  JSON: 'NONE',
  STRING_ARRAY: 'NONE',
};

function columns(spec: string): ColumnDef[] {
  return spec
    .trim()
    .split(/\s+/)
    .map((entry) => {
      const [name, kind] = entry.split(':') as [string, Kind];
      return {
        name,
        kind,
        filterType: FILTERS[kind],
        sortable: kind !== 'JSON' && kind !== 'STRING_ARRAY',
        hidden: false,
        description: '',
        aggregations: [],
      };
    });
}

export const E01_SCHEMA = columns(`
  sessionId:STRING project:STRING cwd:STRING repoRoot:STRING gitBranch:STRING
  gitBranches:STRING_ARRAY start:INSTANT end:INSTANT durationMs:LONG models:STRING_ARRAY
  turns:INT userPrompts:INT toolCalls:INT title:STRING ccVersion:STRING ccVersions:STRING_ARRAY
  isResumed:BOOL parentSessionId:STRING subagentCount:INT entryUuid:STRING inputTokens:LONG
  outputTokens:LONG cacheReadTokens:LONG cacheCreationTokens:LONG
`);

export const E03_SCHEMA = columns(`
  toolUseId:STRING sessionId:STRING agentId:STRING entryUuid:STRING promptUuid:STRING
  assistantMessageId:STRING tool:STRING inputDigest:STRING input:JSON status:ENUM isError:BOOL
  resultBytes:LONG errorHead:STRING latencyMs:LONG ts:INSTANT contentFormat:STRING
  resultTruncated:BOOL resultFile:STRING resultByteOffset:LONG resultByteLength:INT
  filePath:STRING repoRelativePath:STRING
`);
