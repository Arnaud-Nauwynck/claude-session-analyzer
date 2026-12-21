# Plan: update `_user/pipeline-parallelism/TODO-split-tir-transfer.md` after checking it against the code

## Context
The TODO was written "as of the current `main`". The branch `stablehlo-prototype` (5 commits past main, plus uncommitted work) adds `jota-stablehlo`, `jota-backend-isolated`, `jota-backend-xla` and `jota-backend-iree`.
Some §0 facts are now incomplete, and several TODO items either already exist on this branch or depend on it.
I checked every §0 fact and every planned touch point against the code (read-only).
The only file to edit is `TODO-split-tir-transfer.md`. No code changes, and the other docs stay as they are.

## Check results (to be written into the TODO)

### Facts confirmed
- `TIRNode` permits the same 13 records, and no node has a placement (`TIRNode.java`).
- `IRTensorOps.to` (l.401) and `AbstractTensorImpl.to` (l.383–389) still throw inside tracing.
- `TIRSchedulePass.run` still uses `graph.outputs().getFirst()` (l.39, l.81).
- `IRComputation.execute` still takes its device from `inputTensors.get(0)` (l.36–39).
- `ScheduledExecutor.ensureDeviceView` still does only a local copy (l.131).
- jinfer poms still depend only on `jota-core` and `jota-memory`.
- `TypeRules.isQuantized` only covers Q8_0/Q4_0, and no TIR op handles the block types.
- Reusable classes are present: `KernelProgramHasher`, `KernelCacheKey`, `CLikeKernelSignatureSupport`.

### Corrections and precisions
1. **Exhaustive switches.** The compiler catches only `TIRNode.accept`, `TIRVisitor`, `TIRRewriter`, `TIREvalVisitor`, `TIRTextRenderer`, `TIRToLIRLowerer`, plus a new one, `jota-stablehlo/.../tir/TirToStableHlo`.
   - The following use a `default` branch, so a new node fails silently there:
     - `TIRNodeUtils.inputsOf` returns `List.of()`, so the scheduler's topo walk would drop the `Transfer` input.
     - `TIRNodeUtils.isComputeNode` returns false.
     - `TIRCSEPass.collectExpressions` does not recurse, so nothing under a `Transfer` gets CSE'd. It already misses `GatherOp` today, a pre-existing gap.
     - `TIRCSEPass.createKey` returns null, meaning the node is never merged. That is already safe for `Transfer`, so a key that includes `target` is optional.
     - `TIRConstantFoldingPass` uses `instanceof` chains.
   - The TODO must list these sites explicitly and add a test for each one.
2. **`LoweringSupportChecker`** has no node logic: it only calls `TIRToLIRLowerer.lower`. The "reject Transfer" item belongs in `TIRToLIRLowerer`. The checker turns that error into an `UnsupportedOperationException`, which the scheduler treats as "cannot fuse". So the lowerer's rejection must not be swallowed by `tryBuildSupportedStep`: assert that `Transfer` is gone before scheduling.
3. **`RandomUniformOp`** counts as a compute node (`isComputeNode` returns true). The rule that makes it "FLOATING" must clone it per stage with the same key/seed, or reproducibility breaks.
4. **`ComputeEngine.execute(TIRGraph, List<Tensor>)` returns one `MemoryView`.** Multi-output stays at the schedule level only.
   - `IreeComputeEngine` rejects graphs with more than one output (l.54).
   - `XlaComputeEngine` uses `outputs().getFirst()` (l.106).
   - Engines with `graph.compilation` (xla, iree) therefore cannot run a multi-output stage graph as a whole.
5. **`ScheduledProgram` users** now include `isolated/device/DeviceService` (its own `runSteps` copy of the executor) and `TirToStableHlo.export(ScheduledProgram, TIRGraph)`, in addition to `IRComputation`, `ScheduledExecutor`, two testkit tests and one CUDA test. Item 1.4 must update all of them.
6. **Outside tracing, `to(Device)` already works for lazy tensors**: `TensorSupport.transferToDevice` materializes the tensor. `examples/.../mnist/MnistMlp` is lazy and **not traced**: a 2-device split with `.to()` between layers already runs today. That gives a baseline, but the M1 acceptance must trace the model with `Tracer.traceFunction` to exercise `Transfer`.
7. **`dynamic_update_slice`** is already converted to pure TIR by `StableHloToTirConverter.visitDynamicUpdateSlice` (l.775), using an iota mask with `where` and `gather`. That makes it functional but O(capacity) per token. It gives an interim KV-append path for M2 before `SliceUpdate`. Also link `SliceUpdate` to the `ScatterOp` proposal in `jota/DRAFT-issue-tir-additions-for-stablehlo.md`, so both are designed together (`REPLACE` combiner).
8. **The isolated backend already covers part of M1.6 and M3.3** (`jota-backend-isolated`):
   - a supervised child JVM;
   - framed wire over a Unix socket (`wire/Frame`, `FrameIO`, `Wire`);
   - bulk data through `SharedMemoryFile`;
   - graphs shipped as a portable StableHLO artifact, sent once and then referred to by SHA-256;
   - crash/timeout/heartbeat handling (`IsolatedSupervisor`).

   An `isolated` device is effectively a "remote stage in another process". The TODO should reuse it (wire, shm, program-by-hash, failure handling) instead of re-designing those parts, and add an intermediate step "2 stages = 2 isolated children" before TCP.
9. **Hashing (Step F).** `jota-stablehlo/.../tir/TirGraphKey` (uncommitted) is an exact, linear-time structural key, but it is identity-numbered in memory and not a cross-JVM hash. For the cross-node program hash, follow the isolated path (portable StableHLO artifact → SHA-256), or render with `TirGraphKey`-style post-order numbering. Add a task to confirm that the export bytes are deterministic across JVMs.
10. **§6 "Optional StableHLO export of stage graphs"** is already largely possible: `TirToStableHlo`, portable artifacts (VHLO) and a round-trip test (`TirExportTest`) exist. It only works once `Transfer` has been partitioned away. Decide how `Transfer` should export: reject it, or emit a `custom_call`/Shardy-like `mpmd.transfer` marker.
11. **Minor drift.**
    - The ESTIMATE file header calls its companion `TODO-split.md`. Mention this in the TODO only; ESTIMATE is not edited.
    - File sizes have changed slightly (`Tensor` 1259 lines, `AbstractTensorImpl` 894). The uncommitted changes on this branch (NaN-correct `lessThanOrEqual`, folded logical ops) do not affect PP.

## Edits to `TODO-split-tir-transfer.md`
- **§0:** rename it to "as of branch `stablehlo-prototype` (be0fe05ca + working tree), checked 2026-11-30".
  - Split it into "Confirmed", "Corrected/precised" (points 1–7, 11) and "New on this branch" (`jota-stablehlo`, isolated, xla/iree; points 8–10), citing `file:line`.
- **§1.2:**
  - Add `TirToStableHlo` to the visitor list.
  - Add an explicit sub-list of the `default`-branch sites, each with a regression test.
  - Move "reject" from `LoweringSupportChecker` to `TIRToLIRLowerer`, and add the assertion that no `Transfer` is left before scheduling.
  - Make the CSE key-with-`target` item optional, and add a `collectExpressions` case.
- **§1.4:** also update `DeviceService.runSteps` and `TirToStableHlo.export` (multi-result `@main`). Keep `ComputeEngine` single-output. Add a guard/fallback so xla/iree run multi-output stage graphs through the schedule.
- **§1.5 Step A/B:** note that `RandomUniformOp` is a compute node and is cloned with its key.
- **§1.5 Step F:** add the hashing choice and the cross-JVM determinism test (point 9).
- **§1.6:** add "reuse `jota-backend-isolated` wire/shm/supervisor". Add an `IsolatedTransport` variant (multi-process on one host) between the in-process and TCP transports.
- **§1.7:** acceptance uses a **traced** `MnistMlp` (`Tracer.traceFunction`), and the eager `.to()` split serves as the reference baseline.
- **§2.1:** add the interim functional DUS (where/gather, as in the converter) and the link to the `ScatterOp` draft.
- **§3.3/3.4:** "M3.0: 2 stages as 2 isolated children (`-Pisolated`)" before TCP, with handshake by program SHA-256 as isolated does today.
- **§6:** move StableHLO export to "available; decide how `Transfer` exports". Add "stages on whole-graph compilers (xla/iree) need single-output or packed outputs".
- **§7:** add `-Pisolated` to the DoD test profiles.
- Keep one sentence per line (repo convention) and the existing checkbox style. Mark items already satisfied by the branch as `[~]`, with a short note.

## Verification
- Re-read the updated file and check that each cited `file:line` exists: `grep -n` on the cited symbols (`TIRNodeUtils.inputsOf`, `IreeComputeEngine` l.54, `XlaComputeEngine` l.106, `visitDynamicUpdateSlice`, `DeviceService.runSteps`, `TirToStableHlo.export`).
- `git diff --stat` shows only `_user/pipeline-parallelism/TODO-split-tir-transfer.md` changed.
