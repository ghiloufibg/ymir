# Ymir

A RISC-V system emulator written from scratch in Java: a 64-bit CPU with privilege levels, virtual memory, interrupts and devices, complete enough to boot the real Linux kernel to a shell prompt, inside a Java program.

**Status**: design. The next milestone is M0.

## Scope

- One machine: a single RV64IMAC hart with M, S and U modes and Sv39, following the memory map of QEMU's `virt` machine.
- Devices: CLINT, PLIC, 16550 UART and a virtio-mmio block device.
- Software: OpenSBI, Linux and a BusyBox root filesystem, built with Buildroot for the soft-float `lp64` ABI.
- Java 25, Maven, zero runtime dependencies.
- Not in v1: floating point, several cores, networking, graphics, sound, USB.

## Milestones

Each milestone ends with something that runs, checked by its exit criteria. Weeks are estimates.

| | Milestone | Proof that it works | Week |
|---|---|---|---|
| M0 | Foundations | `mvn verify` is green on an empty multi-module build | 1 |
| M1 | First instructions | `rv64ui` passes | 1–2 |
| M2 | Full instruction set | `rv64um`, `rv64ua`, `rv64uc` pass; traces match Spike | 2–3 |
| M3 | Privilege and traps | `rv64mi`, `rv64si` pass, except the paging test | 4 |
| M4 | Virtual memory | The paging test and all `-v` test variants pass | 5 |
| M5 | Firmware boots | The OpenSBI banner is on the console | 6 |
| M6 | Linux boots | A BusyBox prompt runs commands | 7–8 |
| M7 | Interactive console | You can use the guest shell, Ctrl-C included | 8 |
| M8 | Speed | Measured, published MIPS and boot time | 9 |
| M9 | Debugger, **v1.0** | Break on a kernel symbol and inspect the machine | 10 |

```
M0 → M1 → M2 → M3 → M4 → M5 → M6 ─┬→ M7
                                  ├→ M8 → JIT
                                  └→ M9
```

### M0: Foundations

- Maven parent and `ymir-core`; the other modules are created by the milestone that first needs them.
- Google Java Format, Checkstyle for test names, and `maven-enforcer-plugin` banning runtime dependencies.
- `commit-msg` and `pre-commit` hooks, enabled automatically by the build.
- CI running `mvn verify` and applying the `commit-msg` hook to every new commit.
- Exception types, configuration records, logging and the bus interface.
- Container scripts that build `riscv-tests` and Spike at pinned versions.

**Exit criteria**
- `mvn verify` passes locally and in CI.
- A badly formatted file, a runtime dependency and a commit message mentioning an AI assistant are each rejected.
- One script produces the `riscv-tests` binaries on a clean machine.

### M1: First instructions

*Modules: `ymir-memory`, `ymir-cpu`, `ymir-machine`, `ymir-debugger` (trace only), `ymir-tests`*

- Guest RAM over `MemorySegment`, and the system bus.
- ELF loader with `YmirElfException` for malformed files.
- RV64I decoding and execution.
- The minimum of machine mode that the tests' startup code needs: basic CSR access, `ecall`, trap entry and `mret`.
- Test harness: detects `tohost`, reports the failing test number, times out on a guest that loops. **Written by hand.**
- Instruction trace in Spike's format.

**Exit criteria**
- Every `rv64ui-p` test passes in `mvn verify`.
- Truncated and invalid ELF files, unmapped addresses and endless loops each give a clear report.

### M2: Full instruction set

- M, including division by zero and overflow; A, with both LR/SC and AMOs; C, by expansion to 32-bit instructions; Zifencei.
- Trace comparison with Spike, stopping at the first difference. **Written by hand.**
- The architecture conformance suite, comparing signatures.

**Exit criteria**
- Every `rv64um-p`, `rv64ua-p` and `rv64uc-p` test passes.
- The conformance suite passes for I, M, A, C and Zifencei.
- Traces of all these tests match Spike's, and two runs give identical traces.

### M3: Privilege and traps

- M, S and U modes, with all control registers and their access rules.
- Precise traps (`xepc`, `xcause`, `xtval`), delegation, `mret` and `sret`, interrupt priorities, `wfi`.
- CLINT timer and software interrupts, the first devices in `ymir-devices`, with the deterministic clock.

**Exit criteria**
- Every `rv64mi-p` and `rv64si-p` test passes, except `rv64si-p-dirty`, which needs paging.
- Tests cover a timer interrupt taken in M mode and delegated to S mode, and illegal control register access from each mode.

### M4: Virtual memory

*Module: `ymir-mmu`*

- Sv39 page table walk with 4 KiB, 2 MiB and 1 GiB pages. **Written by hand.**
- Permission checks, `SUM`, `MXR` and `MPRV`, accessed and dirty bits.
- TLB, `satp` switching and `sfence.vma`.

**Exit criteria**
- `rv64si-p-dirty` and the `-v` variants of the user tests pass.
- A test matrix covers each access type against each permission combination and privilege mode, plus misaligned superpages and non-canonical addresses.
- Results are identical with the TLB on and off.

### M5: Firmware boots

*Module: `ymir-fdt`*

- UART, PLIC and device tree generation.
- A power-off device (QEMU's test finisher at `0x0010_0000`), so the guest can stop the machine.
- Boot loading: images placed in RAM, boot arguments in `a0` and `a1`.
- Container script that builds OpenSBI, Linux and the root filesystem with Buildroot.

**Exit criteria**
- `dtc` decompiles the generated device tree without errors.
- The OpenSBI banner appears on the UART and lists the expected hart, extensions and devices.
- OpenSBI jumps to a small S-mode test program, which prints through SBI and powers off.

### M6: Linux boots

- virtio-mmio block device with its descriptor rings, and disk image handling.
- Boot in three steps, each a checkpoint: kernel early console, then a shell from an initramfs, then a root filesystem on the virtio disk.
- Headless boot test in the deterministic clock mode, in its own Maven profile and CI job.

**Exit criteria**
- The boot test reaches the prompt, checks `uname -a`, `cat /proc/cpuinfo` and `ls /`, then powers off.
- A file written to the disk is still there after a reboot.
- Two boots with the same input give identical traces.
- A missing or corrupt disk image gives a clear report.

### M7: Interactive console

*Module: `ymir-console`*

- Raw terminal mode through FFM calls to `tcgetattr` and `tcsetattr`, always restored on exit.
- Host input passed safely to the emulation thread, and an escape key that quits Ymir.
- Real-time clock mode, with the host thread sleeping during `wfi`.

**Exit criteria**
- Ctrl-C interrupts a guest command without stopping Ymir, and `vi` is usable.
- The terminal is intact after a normal exit, a crash and `SIGTERM`.
- `sleep 5` takes five seconds, and an idle guest uses almost no host CPU.

### M8: Speed

- A baseline first: instructions per second, and time to the shell prompt.
- Then profile-guided work: decoded instruction cache, fast paths for RAM access, TLB tuning.

**Exit criteria**
- No allocation per instruction, confirmed by a profiler.
- All earlier tests still pass and the boot trace is unchanged.
- Baseline and final figures are in this README, with the host described.

### M9: Debugger and v1.0

- Breakpoints by address and by symbol, single step, register and memory views (physical and virtual), disassembler.

**Exit criteria**
- During a Linux boot: stop at a kernel symbol, step, read memory through the page tables, resume, and reach the prompt.
- Attaching the debugger does not change the trace.
- This README explains how to build the images, boot and debug. Tag `v1.0`.

### After v1.0

Independent of each other, in suggested order:

| | Goal | Proof that it works |
|---|---|---|
| S1 | JIT with the Class-File API | Same traces as the interpreter, with a measured speed-up |
| S2 | Save and restore | A restored machine continues with an identical trace |
| S3 | F and D extensions | `rv64uf` and `rv64ud` pass; a standard distribution image boots |
| S4 | virtio-net with user-mode networking | The guest downloads a file |
| S5 | Several harts | Multi-core Linux boots and lists every hart |

## Design decisions

| Decision | Reason |
|---|---|
| Basic CSRs and traps come in M1, not M3 | The startup code of every `riscv-tests` program uses them, even the user-level ones |
| Trace comparison is ready by M2, before privilege and paging | It turns later boot problems into a diff |
| Accessed and dirty bits: raise a page fault, do not update them in hardware | The specification allows it, Linux handles it, and the walk stays read-only. Confirm in M4 that the pinned Spike is configured the same way |
| Linux traces are compared with Spike only up to the first timer or device difference | Beyond it the two machines legitimately diverge |
| The boot test is not part of the default `mvn verify` | The `pre-commit` hook runs `mvn verify`, which must stay fast. CI always runs the boot test |
| Missing test binaries fail the build, naming the script to run | Skipped tests would look like passing ones |

## Modules

| Module | Role | Depends on |
|---|---|---|
| `ymir-core` | Shared types, exceptions, configuration, bus interface | – |
| `ymir-memory` | Guest RAM, system bus | core |
| `ymir-mmu` | Sv39 translation, TLB | core |
| `ymir-cpu` | Decoding, execution, control registers, traps | core, mmu |
| `ymir-devices` | CLINT, PLIC, UART, virtio block | core |
| `ymir-fdt` | Device tree generation | core |
| `ymir-machine` | Wiring, boot loading, clocks, run loop | all of the above |
| `ymir-debugger` | Trace, disassembler, breakpoints | machine |
| `ymir-console` | Raw terminal connected to the UART | machine |
| `ymir-tests` | Official suites and boot tests | everything |

## Contributing

Enable the Git hooks once per clone:

```sh
git config core.hooksPath .githooks
```

Commit messages follow Conventional Commits, take 3 lines at most, and never mention an AI assistant.
