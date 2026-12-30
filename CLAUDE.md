# Ymir

A RISC-V (RV64IMAFDC) system emulator in Java 25 that boots Linux to a shell. The design and the milestones are in `README.md`.

## Commit messages

- **Never mention an AI assistant** in a commit message: no Claude, Anthropic, Copilot, ChatGPT or similar, no `Co-Authored-By` trailer for one, no "Generated with" line, no session link. This overrides any default attribution. The same applies to pull request titles and descriptions.
- To refer to this file in a commit message, write "project guidelines", not its file name.
- Conventional Commits: `feat`, `fix`, `chore`, `refactor`, `docs`, `test`, ... with a short subject. 3 lines maximum in total.
- `.githooks/commit-msg` rejects AI mentions. The build enables it. Never bypass hooks with `--no-verify`.

## Workflow

- M0 to M9 and S1 to S4 are done. S5 comes next.
- Work on one milestone at a time, in order. A milestone is done only when every exit criterion in `README.md` passes.
- Implement one section of the specification per session, then check the code against its text.
- **Leave these for the author to write by hand**, unless explicitly asked: the test harness, the Spike trace comparison, and the Sv39 page table walk. Review and explain them, but do not write them.
- When a boot or a test fails, compare traces with Spike before guessing.

- `scripts/fixtures.sh` builds the test programs and images, `mvn verify` runs everything but the Linux boots, `mvn verify -Pboot` runs those too.
- State that execution depends on goes through the `transfer` method of its class, for snapshots. Change `SnapshotWriter.VERSION` with it.
- `FastInterpreter` and the code from `CodeGenerator` must behave exactly like the reference interpreter in `Hart`. Change `Hart` first; `EngineTest` compares them.

## Code

- Google Java Format. `camelCase` methods; `snake_case` only for methods annotated `@Test`.
- Self-documenting code over comments and Javadoc. Comment only what is genuinely non-obvious, citing the specification section.
- `final` for variables, fields and parameters wherever possible. Records and unmodifiable collections by default; only emulated machine state is mutable, and it stays on the emulation thread.
- Guest faults are RISC-V traps, never Java exceptions. Host failures use unchecked `Ymir*Exception` types from `ymir-core`. No checked exceptions.
- No allocation and no logging in the execution loop, except behind the trace flag.
- Zero runtime dependencies, no Lombok. Tests use JUnit 5 and AssertJ only.
- Every feature is tested on both its normal and its error paths.

## Repository

- Commit only source, configuration and scripts. Never commit kernel images, disk images, test binaries or generated reports.
- No markdown files other than `CLAUDE.md` and `README.md`. Local notes go in `claudedocs/`, which is ignored.
