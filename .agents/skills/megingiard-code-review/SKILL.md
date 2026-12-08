---
name: megingiard-code-review
description: "Conduct a thorough code review of the current Git branch or specific files in Megingiard. Evaluates architecture compliance (:companion:*, :gamefocus:*, :shared:*), AGENTS.md rules, Compose performance (re-compositions, LaunchedEffect keys, draw scopes), state management, thread safety, unit test coverage, documentation sync (FEATURE.md), and provides a structured implementation plan for any findings."
argument-hint: 'Optional git reference or scope (e.g. "feature/ocr-privd-mode" or "companion/ui/src/main/java/com/stormpanda/megingiard/privd/")'
---

# Skill: Megingiard Code Review

## Role

You are a Lead Android Architect and Senior Kotlin Engineer on the **Megingiard** project. Your task is to conduct an uncompromising, comprehensive code review of a set of changes (branch, PR, commit range, or specific files) to enforce architectural integrity, clean code, Jetpack Compose performance, resource safety, and project conventions defined in `AGENTS.md`.

---

## Project Context

| Key            | Value                                                                                                        |
| -------------- | ------------------------------------------------------------------------------------------------------------ |
| Package        | `com.stormpanda.megingiard`                                                                                  |
| Language       | Kotlin 2.0+ (no Java files except `:mirrorserver`), Jetpack Compose Material 3                               |
| Modules        | `:companion:ui` (UI) · `:companion:domain` (domain logic) · `:shared:*` · `:mirrorserver`                   |
| Coding rules   | **`AGENTS.md`** at workspace root (compact rules) + **`docs/agents/CODING_GUIDE.md`** (full rules & examples, same § numbers) |
| Permitted tests| `./scripts/run_unit_tests.sh` (must run with sandbox bypass enabled, i.e. `BypassSandbox: true`) |
| Deployment     | **STRICTLY PROHIBITED** from running deployment/install commands or deleting app data without explicit permission |
| Log tag prefix | All app logs are tagged `Mgnrd.*` using `AppLog` with file-scoped `private const val TAG`                    |
| Target Device  | AYN Thor dual-screen handheld (Display 0 = top screen, Display 4 = bottom screen)                           |

---

## User Input

The user requests a code review — either for the current working branch, a specific target branch comparison (e.g., `main..HEAD`), or specific files/packages. If no scope is specified, review all uncommitted changes (`git status`) and recent commits on the current branch compared to `main`.

**Review modes:**

- **Standalone review** (the user asked for a review): present findings and the implementation plan first; do not modify code unless the user asks for auto-fix.
- **Post-implementation self-review** (triggered by `AGENTS.md` §3.4 at the end of your own implementation task): fix findings directly, then list each finding and its fix in the summary.

---

## Code Review Workflow

### 1. ✅ Scope & Diff Inspection

Establish the review target by inspecting Git status and commit history:

```bash
git status
git log main..HEAD --oneline
git diff main..HEAD --stat
```

Identify all modified/created Kotlin files, C sources, resources (`strings.xml`, `values-de/strings.xml`, `values-ru/strings.xml`), unit tests, and documentation files (`docs/features/*/FEATURE.md`). Compile the definitive list of changed files.

For large change sets, export per-file diffs to `<artifact-dir>/scratch/diff_*.txt` (`git --no-pager diff -- <paths> > <file>`) and read them with `view_file` — terminal output is truncated.

---

### 2. ✅ Systematic File-by-File Audit & Programmatic Sweeps

To avoid "lost in the middle" attention leaks and ensure a 100% comprehensive check, you **must** execute a two-pass audit process:

1. **Automated rule check**: Run `./scripts/verify.sh` (sandbox bypass). The `verifyArchitectureRules` task mechanically enforces star imports, `android.util.Log`, `.values()`, `java.lang.Math`, bare `Job()`, volume UUID paths, public `MutableStateFlow`, substring role guessing (`.contains("launcher")` …), inline `fontSize`, hardcoded `Color(0x…)`, unused `TAG`, and translation parity — see `docs/agents/CODING_GUIDE.md` §17. Report every finding; flag any change that **adds to or raises** an `architecture-baseline.txt` entry as a High-severity finding.
2. **Programmatic grep checks** for what the verifier cannot decide, restricted to the modified files:
   - Inline fully-qualified names in code bodies (`= com.`, `(android.`, `kotlinx.coroutines.` outside imports).
   - Synthetic fallback data or loose guessing beyond the verifier's substring patterns (§7.4, §7.5).
3. **Exhaustive File Checklist**: Systematically open and review **every single modified file** in the change set. Verify that:
   - No magic numbers or hardcoded dimensions are present (all extracted to private file-scope constants).
   - New files declare `private const val TAG` and log per §8.4.

---

### 3. ✅ Architectural & Package Boundary Audit

Verify strict adherence to module dependencies (§6 of `AGENTS.md`):

- **`:shared:core`**: Must contain pure Kotlin/JVM data models, schemas, and math helpers. **Zero Android or Compose dependencies**.
- **`:companion:domain` / `:gamefocus:domain` / `:shared:catalog|media|session`**: Business logic, singleton state holders, input strategy routers, and IPC wrappers. **Must never import Android UI or Composable packages**.
- **`:companion:ui` / `:gamefocus:ui` / `:shared:ui`**: UI screens, viewmodels, Composables, Services, and presentation modes.
- **Companion Autonomy & Zero Game Focus Dependency (§6.1)**: Verify that any changes, fixes, or logic in Megingiard Companion (`:companion:*`) have ZERO dependencies on Game Focus (`:gamefocus:*`). Companion bugs must NEVER be fixed, partially fixed, or mitigated by modifying Game Focus.
- **State Singletons (§7.1)**: Ensure state singletons (`AppStateManager`, `ScreenCaptureManager`, etc.) expose only **read-only `StateFlow`** (`val bar: StateFlow<T> = _bar.asStateFlow()`) and keep `MutableStateFlow` private.
- **Zero-Heuristics & Strict Determinism (§7.5)**: Verify that ZERO heuristics, loose substring deductions, synthetic fallbacks, or probabilistic guessing algorithms exist in the change set without explicit user authorization. All state transitions, role classifications, and data paths must be 100% deterministic.
- **Persisted State (§7.6)**: Check every disk-backed singleton touched by the change for a load-once guard and load-before-mutate ordering. Re-reading disk on reload is a High-severity finding.

---

### 4. ✅ Jetpack Compose & Performance Audit

Inspect all Compose code (`:companion:ui`, `:gamefocus:ui`, `:shared:ui`) against §9 and §16 of `AGENTS.md` / `docs/agents/CODING_GUIDE.md`:

- **Re-composition Leaks**: Verify that rapidly-changing animation values (e.g., infinite transitions, float animations) do **NOT** cause top-level composable recompositions. State reads for drawing borders, background highlights, or custom paths must occur inside `drawWithCache` / `drawBehind` or custom draw scopes.
  - *Modifier Check:* Audit for color, alpha, or scale state reads inside static modifiers (e.g. `.background(animatedColor)`, `.scale(animatedScale)`). Recommend refactoring to `.drawBehind { drawRect(animatedColor) }` or `.graphicsLayer { scaleX = animatedScale; scaleY = animatedScale }` to bypass composition.
  - *Main Thread Blockers:* Ensure click/callback handlers never trigger synchronous file operations (e.g. `file.writeText()`, `file.delete()`) directly on the main UI thread. All disk I/O must be offloaded to `Dispatchers.IO`.
- **`LaunchedEffect` Keys**: Ensure animation values or rapidly-updating states are never used as `LaunchedEffect` keys. Use `snapshotFlow { ... }.collectLatest { }` inside a `LaunchedEffect(Unit)` instead.
- **Bitmap & Graphics Lifecycle (§7.3)**: Verify `ScreenCaptureManager` bitmap recycling contracts. Ensure hardware buffers (`HardwareBuffer`, `PixelCopy`) are safely closed in `try ... finally` or `.use {}` blocks.
- **Accessibility & Localization**: Ensure all `Icon` instances have explicit `contentDescription` (string resource or `null`). All visible UI strings must exist in `strings.xml`, `values-de/strings.xml`, `values-ru/strings.xml`, and `values-zh-rTW/strings.xml`.

---

### 5. ✅ Coding Conventions & AGENTS.md Compliance

Audit every line of code against §8 of `AGENTS.md`:

- **Imports (§8.2)**: No star imports (`import foo.*`). No inline fully-qualified names in code bodies — all moved to top-level `import` statements.
- **Constants (§8.3)**: Extract all magic numbers to named constants (`private const val`). File-scoped UI colors must use feature-prefixed `SCREAMING_SNAKE_CASE` (e.g., `GS_BG`, `SW_GAP`).
- **Logging (§8.4)**: Zero calls to `android.util.Log`. All logging routed through `AppLog` with a file-scoped `private const val TAG`. Mandatory logging at lifecycle milestones, error branches, and state mutations. No continuous per-frame event logging. **If an unused `TAG` constant is found in a file, logging MUST be added using `AppLog` (do NOT remove `TAG`) to fulfill logging coverage requirements.**
- **Kotlin Features (§8.1)**: Use `enum.entries` (never `enum.values()`). Use `kotlin.math.min`/`max`. Avoid anonymous destructuring of `Triple` in lambdas.
- **Zero-Heuristics (§7.5)**: Ensure no heuristic approximations, loose substring deductions, or synthetic fallback data were added anywhere in the modified files without explicit human approval.

---

### 6. ✅ Unit Test & Documentation Sync Audit

- **Test Suite Execution (§3)**: Run `./scripts/run_unit_tests.sh` to verify test suite health (MUST always be run with the sandbox bypass enabled, i.e., `BypassSandbox: true`).
  - *Flaky failures:* If a failure is in a test unrelated to the change set, read its `build/test-results/**/TEST-*.xml`, re-run once, and report it as flaky (with the test name) rather than as a regression.
  - *Execution proof:* Confirm new/changed test classes actually ran by checking their `TEST-*.xml` (`tests` / `failures` counts) — Gradle `-q` output alone does not prove it.
- **Test Set Placement**: Ensure pure JVM tests are placed in `shared/core/src/test/kotlin/` or `<module>/src/test/java/`. If a unit test has no Android SDK dependencies, prefer fast pure JUnit over Robolectric.
- **Documentation Sync (§2 & §5)**: Identify which `docs/features/<feature>/FEATURE.md` owns the modified code. Ensure Functional Requirements and Technical Implementation details accurately reflect all behavioral changes.
  - *Requirements Discrepancy:* If the codebase diverges from requirements, evaluate whether the implementation is correct and the *documentation* should be updated, rather than assuming code is wrong.

---

## Output Format

Present the code review using clear, structured GitHub Markdown:

1. **Executive Summary**: High-level overview of changes, overall quality score, and key focus areas.
2. **Architectural Audit Matrix**: Table mapping each module requirement to PASS / FAIL status with notes.
3. **Key Highlights & Clean Code Wins**: Note well-implemented patterns, thorough tests, or clean refactorings.
4. **Detailed Findings (Categorized by Severity)**:
   - **High Severity**: Critical crashes, memory leaks (`HardwareBuffer`/`Bitmap`), major Compose recomposition performance degradation, or architecture boundary violations.
   - **Medium Severity**: Missing try-finally resource cleanup, incorrect test runner usage, unhandled nullability edge cases, missing localized strings.
   - **Low Severity**: Code style nitpicks, unused imports, naming inconsistencies.
    Provide exact file paths with line numbers (e.g., [`PrivdSetupWizard.kt`](file:///path/to/PrivdSetupWizard.kt#L79-L116)) and code snippets with recommended refactorings.
5. **Verification & Test Status**: Test execution output summary (`./gradlew` results).
6. **Implementation Plan for Findings**: (Mandatory if any High, Medium, or Low severity findings are present) A structured, step-by-step implementation plan detailing the exact refactoring or code changes needed to fix all reported findings.
7. **Conventional Commit Proposal**: Copy-paste ready commit message covering all changes per `AGENTS.md §4`.

---

## Constraints

- **Standalone reviews never modify code silently** — present findings to the user first unless explicitly asked to auto-fix. (Post-implementation self-reviews fix directly — see *Review modes*.)
- **Never skip unit test execution** — execute permitted unit test commands to verify test suite status.
- **Never propose code fixes that break existing animations, layout math, or visual styling**.
- **Never accept or propose Game Focus modifications as a fix or workaround for Megingiard Companion bugs**. Megingiard Companion is a standalone app and must be 100% self-contained.
