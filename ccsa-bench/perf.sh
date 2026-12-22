#!/usr/bin/env bash
# Builds ccsa and runs the ingest and grid benchmarks (PRD "Testing strategy", gate G3).
#
#   bash ccsa-bench/perf.sh                                  # 5 GB, 1M tool calls, with thresholds
#   bash ccsa-bench/perf.sh --size 100MB --tool-calls 20000  # quick run, limits are for full size
#
# Extra options go to ccsa.bench.perf.PerfMain. Work files (corpus, database, logs, results.json)
# go to $CCSA_PERF_WORK (default ccsa-bench/target/perf); the full run needs 35 GB or more there
# (the database is 26 GB or more before it is compacted).
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mkdir -p "${CCSA_PERF_WORK:-$root/ccsa-bench/target/perf}" \
  && cd "${CCSA_PERF_WORK:-$root/ccsa-bench/target/perf}" && pwd)"

cd "$root"
# One reactor run, so the sibling modules resolve to their fresh target/ jars.
./mvnw -B -q -pl ccsa-cli,ccsa-server,ccsa-bench -am -DskipTests -Dspotless.check.skip=true \
  package dependency:build-classpath \
  -Dmdep.outputFile=target/perf.cp -DincludeScope=runtime

jar_of() { echo "$root/$1/target/$1-0.1.0-SNAPSHOT.jar"; }

exec java -cp "$root/ccsa-bench/target/benchmarks.jar" ccsa.bench.perf.PerfMain \
  --work "$work" \
  --cli-cp "$(jar_of ccsa-cli):$root/ccsa-cli/target/perf.cp" \
  --server-cp "$root/ccsa-server/target/classes:$root/ccsa-server/target/perf.cp" \
  --thresholds "$root/ccsa-bench/perf-thresholds.json" \
  "$@"
