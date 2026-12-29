---
name: tornadovm-new-flag
description: Mandatory procedure whenever TornadoVM code gains, renames, removes or re-defaults a configuration knob - a -Dtornado.* flag, a per-task key (s0.t0.*), a system property, an environment variable, a tunable constant someone may want to override, or any edit to the options catalog (uk.ac.manchester.tornado.api.options, RemovedFlags, OptionDefaultsTest). Also use when reviewing a TornadoVM diff or PR that reads System.getProperty, Boolean.getBoolean, Integer.getInteger, Long.getLong or System.getenv, or adds an Option/TaskOption. Ends with a check script that must pass.
---

# Adding or changing a TornadoVM flag

TornadoVM has one typed options API. Every flag is a constant in a catalog class; nothing else reads configuration.
Follow every rule below. The work is not done until `scripts/check-flags.sh` and the tornado-api tests pass.

## 0. Does it need a flag?

- A value one program needs is a parameter of the API (`TornadoExecutionPlan.with...`, `GridScheduler`), not a flag.
- A flag that nobody would set outside a debugging session is `.internal()`.
- Never add a flag "for later". A flag that nothing reads gets removed.

## 1. Declare it in the catalog

Pick the class of its area in `tornado-api/src/main/java/uk/ac/manchester/tornado/api/options/`:

| Class | Area |
|---|---|
| `RuntimeFlags` | runtime, device selection, memory |
| `DebugFlags` | debugging, logging, printing |
| `ProfilerFlags` | profiler |
| `TaskFlags` | per-task keys (`TaskOption`) |
| `OpenCLFlags`, `CudaFlags`, `HipFlags`, `MetalFlags` | one backend |
| `TcFlags` | TornadoVM compiler (TC); the `tc-*` modules never read flags, the driver passes them via `TcOptions` |
| `BabylonFlags` | the `tornado-babylon` module (code models, HAT) |
| `LibraryFlags` | native libraries |

Template:

```java
public static final Option<Integer> BATCH_SIZE = Option.integer("tornado.example.batch.size") //
        .defaultValue(256) //
        .description("Tasks the runtime submits in one batch.") //
        .category(CATEGORY).build();
```

Rules:

- **Key:** `tornado.` then lower-case words split by dots: `tornado(\.[a-z0-9]+)+`. No camelCase, no dashes, no underscores. Backend flags start with the backend: `tornado.cuda.…`, `tornado.metal.…`.
- **Constant name:** `UPPER_SNAKE` of the key without `tornado.<area>.`.
- **Type:** pick the narrowest builder:
  - `Option.bool`: on/off. Never a string `"true"`.
  - `Option.integer`, `Option.longValue`: numbers.
  - `Option.size`: byte sizes (`4GB`), never a long of bytes.
  - `Option.choice(key, "a", "b")`, `Option.choiceList(...)`: a fixed set of words. **Never `Option.string` for a closed set**, so a typo fails.
  - `Option.enumOf(key, Type.class)`: when a Java enum already exists.
  - `Option.nameList`: comma-separated names.
  - `Option.string`: paths, compiler flags, free text only.
- **Default:** `.defaultValue(v)`. A default computed from other flags is `.defaultValue(() -> …, "shown as")`, never a static initialiser that reads another flag. No default: `.noDefault("shown as")`, read with `find()`.
- **Description:** one or more sentences ending with `.`; code in single backquotes; say what it changes, not how it is coded.
- **Category:** the class's `CATEGORY`, one of `OptionCategory`.
- **`.internal()`:** developer-only, experimental or tuning flags. Hidden from `flags.rst`, shown by `tornado --list-flags --all`.
- **`.dynamic()`:** only when the value must change while the program runs (re-read on every `get()`). Default is read once and memoised.
- **Per-task key:** `TaskOption.integer/string/of(suffix, parser)` in `TaskFlags`; suffix is lower-case dotted words; `.withGlobalFallback()` if `tornado.<suffix>` is the fallback.

## 2. Read it

```java
int size = RuntimeFlags.BATCH_SIZE.get();               // has a default
Optional<String> dir = DebugFlags.PRINT_KERNEL_DIR.find(); // no default
String device = TaskFlags.DEVICE.forTask(taskId);       // per task; lookup(id) for Optional
```

Forbidden outside `api/options` and `api/internal/options`:
`System.getProperty`, `System.getProperties()`, `Boolean.getBoolean`, `Integer.getInteger`, `Long.getLong`,
`Tornado.getProperty`, or parsing the value yourself. This holds even when the key is a constant, not a literal
(`NoRawOptionReadsTest` only sees literals; the check script sees both). Options plumbing that must stay raw ends
the line with `// check-flags: allow <reason>`.
`System.getenv` is not a flag: add one, with the env var as the documented way to set it in the launcher, if needed.

Set from Java with `TornadoRuntimeProvider.setProperty(Flags.NAME, value)`, never `System.setProperty("tornado.…")`.

## 3. Rename, remove, change a default

- **Rename:** change the key; add `.deprecatedKey("old.key", NEXT_RELEASE)` (`TaskOption`: `.deprecatedSuffix`). Never a string literal release.
- **Remove:** delete the constant and its reads; add `new RemovedOption("tornado.key", "reason, and what to use instead.")` to `RemovedFlags` in `api/internal/options`.
- **New default:** change it in the catalog and in `OptionDefaultsTest` in the same commit, and say so in the PR description.
- `DeprecationDeadlineTest` fails when the release in `Deadlines` is reached: then delete the old key or the `RemovedOption`.

## 4. Update everything that names it

1. `OptionDefaultsTest`: `DEFAULTS.put("tornado.key", "default")` (`TASK_DEFAULTS` for per-task suffixes). Booleans are `"TRUE"`/`"FALSE"`; no default is `null`.
2. `make flags-doc`: regenerates the tables in `docs/source/flags.rst`. Never edit those tables by hand.
3. Launchers (`tornado-assembly/src/bin/tornado.py`, `tornado-test`), READMEs, `docs/`, `.claude/skills/`: use the new key. A shortcut option in the launcher maps to the catalog key.
4. `flags.rst` "Adding a Flag" and the `tornadovm-flags` skill: update them if a rule here changed.

## 5. Verify (required)

Run from the repository root:

```bash
bash .claude/skills/tornadovm-new-flag/scripts/check-flags.sh origin/develop
./mvnw -q -pl tornado-api test
```

`check-flags.sh` checks the branch diff plus uncommitted changes against the base: raw reads and
`System.setProperty("tornado.…")` (even through a constant), key and suffix format, description and category,
`OptionDefaultsTest` entries, regenerated docs, removed or renamed keys without a `RemovedOption` or
`deprecatedKey`, `Option.string` for a listed set of values, literal deadlines and `.dynamic()`. Errors exit 1; warnings need a reason in
the PR description. The tornado-api tests (`EveryOptionTest`, `OptionDefaultsTest`, `NoRawOptionReadsTest`,
`OptionsDocToolTest`, `FlagMentionsTest`, `DeprecationDeadlineTest`) check the whole catalog.

When reviewing someone else's diff, run the same two commands and report each error as a finding.
