# Ymir

A RISC-V system emulator written from scratch in Java: a 64-bit CPU with privilege levels, virtual memory, interrupts and devices, complete enough to boot the real Linux kernel to a shell prompt, inside a Java program.

**Status**: milestones M0 to M9, the JIT compiler (S1), snapshots (S2), floating point (S3), networking (S4) and several harts (S5) are implemented, and Ubuntu boots.

## Quick start

You need JDK 25, Maven, Docker and about 20 GB of free disk space. The first command builds the test programs, Spike and the Linux image, and downloads Ubuntu, which takes a while.

```sh
scripts/fixtures.sh
mvn verify -Pboot
./ymir
```

`./ymir` boots Linux to a root shell. Ctrl-A x quits, and so does `exit` in the guest, which powers it off. The disk is `fixtures/linux/disk.ext4`; delete it to start again from a clean one. `./ymir --help` lists the options, such as `--network`, `--harts`, `--memory`, `--append` and `--trace`.

`mvn verify` runs the official test suites and compares with Spike. The `boot` profile adds the tests that boot Linux. It needs `dtc` on the host, from the package `device-tree-compiler`. `scripts/check-console.py` checks the interactive console through a real terminal, and `scripts/benchmark.sh` measures the speed.

## Ubuntu

```sh
./ubuntu
```

This boots Ubuntu Server 24.04 for RISC-V with the kernel, initial RAM disk and disk image that Canonical publishes, unmodified. Log in as `ubuntu` with the password `ymir`. The prompt takes four to five minutes to appear, and logging in another one. Leave with `sudo poweroff`, so that the file systems are unmounted. The guest works on a copy, `fixtures/ubuntu/disk.img`; delete it to start again. It has a network, see below, so `apt` works. The first `sudo apt-get update` took 15 minutes on a slow computer, mostly for unpacking and indexing.

`UbuntuTest` boots the same image to a root shell without the slower services, compares a floating-point calculation in Python with the same one in Java, and powers off.

## Network

```sh
./ymir --network
~ # wget http://example.com/
```

`--network` attaches a virtio network card. Behind it, Ymir plays the router: it gives the guest an address by DHCP, answers its DNS queries with what the host finds, and carries TCP and UDP over ordinary sockets. That needs no privileges and no setup on the host. The addresses are those of QEMU:

| Address | Meaning |
|---|---|
| 10.0.2.15 | The guest |
| 10.0.2.2 | The gateway, and also the host itself: a server on the host's `localhost` is reachable here |
| 10.0.2.3 | The name server |

The guest can reach everything that the host can, local services and the local network included (but not link-local addresses, where clouds hand out credentials), so only run guests you trust with it. Nothing can connect to the guest from outside. `ping` reaches only the gateway, and IPv6 and fragmented packets are not supported. The network needs the real-time clock, so it cannot be combined with `--deterministic`.

`NetworkBootTest` lets Linux download and upload files, also over a cable that loses 2 percent of the frames, and `TcpTest` checks the TCP implementation segment by segment.

## Several harts

```sh
./ymir --harts 4
~ # cat /proc/cpuinfo
```

A hart is what RISC-V calls a core. Linux starts all of them, up to 8, and spreads its work over them. They take turns on a single thread of the host, 10,000 instructions at a time, so the guest **does not get faster**: several harts are for running and debugging multi-core software. In return, runs stay repeatable: with `--deterministic`, two boots with four harts execute the same instructions in the same order.

A turn ends early when the hart goes to sleep, executes `pause` as spinlocks do, or interrupts another hart. The debugger's `hart` command lists the harts and chooses the one to look at. `step` executes one instruction of the hart whose turn it is. Traces name the hart in every line.

`HartsTest` checks the turns, the interrupts between harts and that atomic operations stay atomic, and compares the engines with random programs that disturb each other. `BootTest` boots Linux with 2, 4 and 8 harts, finds each one in `/proc/cpuinfo` and checks that all of them take part in the work.

## Saving and restoring

Ctrl-A s saves the whole machine to `ymir.snapshot`, or to the file given with `--snapshot`, and the guest goes on. The debugger's `save FILE` does the same.

```sh
./ymir --restore ymir.snapshot --disk restored.ext4
```

The restored guest continues with the next instruction. The snapshot includes the disk: `--disk` names a file to create from it, or an image that has not changed since. Ymir refuses an image that has changed, since a running guest with another disk than it remembers would destroy its file system. Memory size, number of harts, clock mode and whether there is a network come from the snapshot, but any engine can continue it. With `--debug`, the debugger starts at the saved moment.

A snapshot holds everything in the guest's memory, passwords included, so Ymir makes the file readable only by its owner. Other versions of Ymir may refuse it.

`SnapshotTest` finds every mutable field of the machine by reflection and checks that it is restored, so a new field cannot be forgotten. `SnapshotBootTest` saves Linux at four points between the firmware and the shell, and compares the trace, output, memory and disk of the restored machine with the original.

## Debugging the guest

```
$ ./ymir --debug --deterministic
(ymir) break start_kernel
(ymir) continue
0xffffffff801e4370 <start_kernel>: 711d      addi       sp, sp, -96
(ymir) step 2
(ymir) memory linux_banner 32
(ymir) control satp
(ymir) delete start_kernel
(ymir) type uname -a
(ymir) continue 100000000
```

Addresses are numbers or kernel symbols. `memory` reads through the current page tables and `physical` does not. `floating` shows the floating-point registers. `help` lists all commands. The guest's keyboard is the `type` command, since the terminal belongs to the debugger. `continue` without a number runs until a breakpoint or until the guest stops the machine.

With `--deterministic`, time follows executed instructions, so every run is identical and stopping at a breakpoint does not make the guest's timers expire.

## Speed

| | Reference interpreter | Fast interpreter | JIT compiler |
|---|---|---|---|
| Instructions per second | 40 million | 104 million | 229 million |
| Time to the shell prompt | 0.89 s | 0.37 s | 0.37 s |

These are medians of three runs of `scripts/benchmark.sh`: a mix of `dd`, `md5sum`, shell loops and directory listings, after a boot from the virtio disk in the deterministic clock mode. In a new JVM the first boot takes about 1.2 s, most of it for compiling Ymir itself. Runs differ by about 10 percent. The compiler gains little in a short boot, and most in long loops: a loop of plain arithmetic reaches several billion instructions per second, and one that mostly calls functions or accesses memory about 500 million.

Host: a cloud virtual machine with an Intel Xeon at 2.30 GHz, Linux, and OpenJDK 25.0.1.

Executing instructions allocates no memory. `EngineTest` checks it with the JVM's allocation counter. In a profile of the benchmark without the JIT compiler, Java Flight Recorder saw 38 MB allocated over about 2.5 billion instructions, for the start of the JVM, loading images, decoding pages and disk transfers.

### How the compiler works

Once execution has jumped to an instruction 10,000 times, a background thread compiles the code reachable from there within its page, up to 60 instructions, into one Java method with the Class-File API. Guest registers become local variables, and HotSpot turns the method into machine code. `--interpret` turns the compiler off.

The guest cannot tell the difference. Compiled code counts instructions exactly and stops at the same instruction as the interpreter would, so interrupts arrive at the same moment. Anything uncommon, such as a TLB miss, a device or a system instruction, goes back to the interpreter. `EngineTest` compares the complete state with the reference interpreter at short intervals: for the official tests, for random programs, and for a Linux boot in which all code is compiled on its first use.

## Scope

- One machine: 1 to 8 RV64IMAFDC (RV64GC) harts with M, S and U modes and Sv39, following the memory map of QEMU's `virt` machine.
- Devices: CLINT, PLIC, 16550 UART, and virtio-mmio block and network devices.
- Software: OpenSBI, Linux and a BusyBox root filesystem, built from pinned sources for the soft-float `lp64` ABI. Also Ubuntu Server 24.04, which uses floating point everywhere.
- Java 25, Maven, zero runtime dependencies.
- Not included: harts running in parallel on several host cores, graphics, sound, USB.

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
- Test harness: detects `tohost`, reports the failing test number, times out on a guest that loops.
- Instruction trace in Spike's format.

**Exit criteria**
- Every `rv64ui-p` test passes in `mvn verify`.
- Truncated and invalid ELF files, unmapped addresses and endless loops each give a clear report.

### M2: Full instruction set

- M, including division by zero and overflow; A, with both LR/SC and AMOs; C, by expansion to 32-bit instructions; Zifencei.
- Trace comparison with Spike, stopping at the first difference.
- The architecture conformance suite, comparing signatures.

**Exit criteria**
- Every `rv64um-p`, `rv64ua-p` and `rv64uc-p` test passes.
- The conformance suite passes for I, M, A, C and Zifencei.
- Traces of these tests match Spike's, except for three programs listed with their reasons in `SpikeComparisonTest`. Two runs give identical traces.

### M3: Privilege and traps

- M, S and U modes, with all control registers and their access rules.
- Precise traps (`xepc`, `xcause`, `xtval`), delegation, `mret` and `sret`, interrupt priorities, `wfi`.
- CLINT timer and software interrupts, the first devices in `ymir-devices`, with the deterministic clock.

**Exit criteria**
- Every `rv64mi-p` and `rv64si-p` test passes, except `rv64si-p-dirty` and `rv64si-p-icache-alias`, which need paging.
- Tests cover a timer interrupt taken in M mode and delegated to S mode, and illegal control register access from each mode.

### M4: Virtual memory

*Module: `ymir-mmu`*

- Sv39 page table walk with 4 KiB, 2 MiB and 1 GiB pages.
- Permission checks, `SUM`, `MXR` and `MPRV`, accessed and dirty bits.
- TLB, `satp` switching and `sfence.vma`.

**Exit criteria**
- `rv64si-p-dirty`, `rv64si-p-icache-alias` and the `-v` variants of the user tests pass.
- A test matrix covers each access type against each permission combination and privilege mode, plus misaligned superpages and non-canonical addresses.
- Results are identical with the TLB on and off.

### M5: Firmware boots

*Module: `ymir-fdt`*

- UART, PLIC and device tree generation.
- A power-off device (QEMU's test finisher at `0x0010_0000`), so the guest can stop the machine.
- Boot loading: images placed in RAM, boot arguments in `a0` and `a1`.
- Container script that builds OpenSBI, Linux and the root filesystem.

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
| S1 | JIT with the Class-File API (**done**) | Same traces as the interpreter, with a measured speed-up |
| S2 | Save and restore (**done**) | A restored machine continues with an identical trace |
| S3 | F and D extensions (**done**) | `rv64uf` and `rv64ud` pass; a standard distribution image boots |
| S4 | virtio-net with user-mode networking (**done**) | The guest downloads a file |
| S5 | Several harts (**done**) | Multi-core Linux boots and lists every hart |

## Design decisions

| Decision | Reason |
|---|---|
| Basic CSRs and traps come in M1, not M3 | The startup code of every `riscv-tests` program uses them, even the user-level ones |
| Trace comparison is ready by M2, before privilege and paging | It turns later boot problems into a diff |
| Accessed and dirty bits: raise a page fault, do not update them in hardware | The specification allows it, Linux handles it, and the walk stays read-only. The pinned Spike does the same |
| Small scripts build the images instead of Buildroot | Everything comes from GitHub and the Ubuntu archive at pinned versions, and the root filesystem is only BusyBox on musl |
| Floating point is calculated with integers | Java only rounds to nearest and does not report the exception flags. The host's own arithmetic is used only when neither can make a difference |
| Ubuntu is downloaded, not built | The goal is to run what a distribution publishes. Release and checksums are pinned |
| The TLB index mixes in higher address bits | Otherwise two busy pages 1 MiB apart replace each other all the time, and the speed depends on where the kernel's data happens to be |
| Two interpreters: a plain reference one and a fast one | The fast one handles only common instructions and hands the rest over. Tests compare the state of both, during a whole Linux boot too. Tracing uses the reference one |
| Compiled code calls a method for every memory access instead of inlining it | Inlined memory segment accesses make loops faster, but take HotSpot so long to compile that Linux ran slower overall |
| Any write to a page of RAM drops its decoded instructions | Cached instructions can never be stale, so `fence.i` has nothing to do |
| Saving and restoring are the same code (`StateTransfer`) | The two cannot disagree about the order or the set of fields |
| The network ends the guest's connections and opens its own | Passing on packets would need privileges on the host. QEMU does the same by default |
| The network runs on its own thread, and shares only two queues of frames with the machine | Waiting for sockets never slows the guest down, and TCP state needs no locks |
| TCP without congestion control, window scaling or selective acknowledgments | The path to the guest is a queue in memory. Lost frames are still sent again |
| Restored machines find their connections reset | The other side did not travel back in time |
| Snapshots include the TLB | A guest that forgets an `sfence.vma` can see stale entries, so dropping them could change the trace |
| Linux boots are compared between two runs of Ymir, not with Spike | The two machines have different devices and timers, so their traces legitimately diverge |
| The boot test is not part of the default `mvn verify` | The `pre-commit` hook runs `mvn verify`, which must stay fast. CI always runs the boot test |
| Missing test binaries fail the build, naming the script to run | Skipped tests would look like passing ones |

## Modules

| Module | Role | Depends on |
|---|---|---|
| `ymir-core` | Shared types, exceptions, configuration, bus interface | – |
| `ymir-memory` | Guest RAM, system bus | core |
| `ymir-mmu` | Sv39 translation, TLB | core, memory |
| `ymir-cpu` | Decoding, execution, control registers, traps | core, memory, mmu |
| `ymir-devices` | CLINT, PLIC, UART, virtio block and network | core |
| `ymir-network` | User-mode network: DHCP, DNS, UDP and TCP | core, devices |
| `ymir-fdt` | Device tree generation | core |
| `ymir-machine` | Wiring, boot loading, clocks, run loop | all of the above |
| `ymir-debugger` | Trace, disassembler, breakpoints | machine |
| `ymir-console` | Command line, raw terminal connected to the UART | machine, debugger, network |
| `ymir-tests` | Official suites and boot tests | everything |

## Contributing

The build enables the Git hooks: `commit-msg` checks the message and `pre-commit` runs `mvn verify`.

Commit messages follow Conventional Commits, take 3 lines at most, and never mention an AI assistant.
| Harts take turns on one thread instead of running in parallel | Runs stay repeatable, so traces, the debugger and snapshots work as with one hart, and the machine's state needs no locks |
| Who runs next is part of the machine's state, counted in instructions | The turns are the same with every engine, step by step, and after restoring a snapshot |
| A hart that loses its turn also loses its `lr` reservation | Another hart may write to the address meanwhile. The specification lets `sc` fail without a reason, and a turn is much longer than such a loop |
