# Ymir

A RISC-V system emulator written from scratch in Java: a 64-bit CPU with privilege levels, virtual memory, interrupts and devices, complete enough to boot the real Linux kernel to a shell prompt, inside a Java program.

**Status**: milestones M0 to M9, the JIT compiler (S1), snapshots (S2), floating point (S3), networking (S4) and several harts (S5) are implemented, and Ubuntu boots.

## Contents

- **Use it**: [Quick start](#quick-start) · [Ubuntu](#ubuntu) · [Network](#network) · [Several harts](#several-harts) · [Saving and restoring](#saving-and-restoring) · [Debugging the guest](#debugging-the-guest)
- **Understand it**: [RISC-V in brief](#risc-v-in-brief) · [How Ymir runs a guest](#how-ymir-runs-a-guest) · [Modules](#modules) · [Speed](#speed) · [Design decisions](#design-decisions)
- **Change it**: [Working on the code](#working-on-the-code) · [Contributing](#contributing)
- **History**: [Scope](#scope) · [Milestones](#milestones)

New here? Boot it with the quick start, then read *RISC-V in brief* and *How Ymir runs a guest*.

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
| Harts take turns on one thread instead of running in parallel | Runs stay repeatable, so traces, the debugger and snapshots work as with one hart, and the machine's state needs no locks |
| Who runs next is part of the machine's state, counted in instructions | The turns are the same with every engine, step by step, and after restoring a snapshot |
| A hart that loses its turn also loses its `lr` reservation | Another hart may write to the address meanwhile. The specification lets `sc` fail without a reason, and a turn is much longer than such a loop |

## RISC-V in brief

What you need to know about RISC-V to read the code, and where the code deals with it. The full text is in the [RISC-V specifications](https://github.com/riscv/riscv-isa-manual): volume I describes the instructions, volume II the privileged part.

### Registers and instructions

A hart has 32 integer registers of 64 bits, `x0` to `x31`, 32 floating-point registers, and a program counter, `pc`. `x0` always reads as zero. The others have names that say what software uses them for:

| Registers | Names | Use |
|---|---|---|
| `x1`, `x2` | `ra`, `sp` | Return address, stack pointer |
| `x10` to `x17` | `a0` to `a7` | Arguments and results of functions. `a7` selects the function in a system call |
| `x5` to `x7`, `x28` to `x31` | `t0` to `t6` | Temporary values, which a called function may overwrite |
| `x8`, `x9`, `x18` to `x27` | `s0` to `s11` | Values that a called function must preserve |

RISC-V is a *load/store* architecture: only loads and stores access memory, everything else works on registers. Instructions are 32 bits long, and their fields are always in the same place. `addi a0, a0, 1` is `0x00150513`:

```
31          20 19   15 14  12 11    7 6      0
000000000001   01010   000    01010   0010011
immediate = 1  rs1=a0  addi   rd=a0   integer operation with an immediate
```

RV64IMAFDC names the base and its extensions:

| Letter | Adds | In the code |
|---|---|---|
| RV64I | 64-bit integers, loads, stores, branches | `Hart.execute` |
| M | Multiplication and division | `Arithmetic` |
| A | Atomic operations, for locks | `Hart.atomic` |
| F, D | Floating point with 32 and 64 bits | `FloatingPointUnit`, `SoftFloat` |
| C | 16-bit forms of common instructions | `CompressedExpander` turns each into its 32-bit form |

### Privilege levels

| Level | Who runs there | Ends up here by |
|---|---|---|
| M, machine | Firmware (OpenSBI) | Reset, and traps that are not delegated |
| S, supervisor | The kernel (Linux) | Traps that M delegates |
| U, user | Programs | The kernel returning with `sret` |

Each level asks the one above for services with `ecall`. A program calls the kernel that way, and the kernel calls the firmware. The latter interface is called SBI. The kernel uses it to start the other harts, for example.

**Control and status registers** (CSRs) hold the state of the privileged part, such as `mstatus`, `satp` or `mepc`. The prefix says which level a register belongs to. `ControlRegisters` implements them all, including which fields can be written.

### Traps

A *trap* interrupts the program and continues in the kernel or firmware. There are two kinds:

- **Exceptions** come from the instruction itself: an illegal instruction, a page fault, an `ecall`.
- **Interrupts** come from outside: the timer, another hart, a device.

Taking a trap means saving where the program was and why it stopped, raising the privilege level and jumping to the handler. This is the part of `ControlRegisters.enterTrap` for traps to S mode:

```java
      sepc = pc;
      scause = causeValue;
      stval = value;
      final long previousEnable = (mstatus & SIE_BIT) << 4;
      final long previousPrivilege = privilege == Privilege.SUPERVISOR ? SPP : 0;
      mstatus = mstatus & ~(SPP | SPIE | SIE_BIT) | previousPrivilege | previousEnable;
      privilege = Privilege.SUPERVISOR;
      vector = stvec;
```

`sret` undoes it. Traps are normal: Linux takes one for every system call, and when a program touches a page for the first time. So a guest fault is never a Java exception in Ymir.

### Virtual memory

With paging on, every address in S and U mode is virtual. Sv39, the scheme Ymir implements, translates 39-bit addresses with a tree of tables of three levels. `satp` points to the root. Each table has 512 entries of 8 bytes, and each level uses 9 bits of the address as the index. This is `start_kernel` at `0xffffffff80316e24`:

```
38    30 29    21 20    12 11         0
   510       1       278      0xe24
 level 2  level 1  level 0  offset in the page
```

An entry either points to the next table, or ends the search with a physical page and its permissions: read, write, execute, user. An entry that ends the search early maps a bigger page, of 2 MiB or 1 GiB. If there is no valid entry, or it does not permit the access, the result is a page fault.

Three reads of memory for each access would be slow, so processors remember recent translations in a **TLB**, and so does Ymir. The guest must execute `sfence.vma` after changing its tables.

### Devices and interrupts

Devices have no special instructions. Their registers have physical addresses, and loads and stores reach them like memory:

| Address | Device | Purpose |
|---|---|---|
| `0x0010_0000` | Finisher | Powers the machine off or resets it |
| `0x0200_0000` | CLINT | Clock, and per hart a timer and an interrupt that other harts can trigger |
| `0x0C00_0000` | PLIC | Collects the interrupts of the devices, and passes them to the harts by priority |
| `0x1000_0000` | UART | Serial port: the console |
| `0x1000_1000` | virtio block | Disk |
| `0x1000_2000` | virtio network | Network card |
| `0x8000_0000` | RAM | |

The kernel does not guess these addresses. It reads them from the **device tree**, a description of the machine that the emulator puts into RAM.

## How Ymir runs a guest

### From start to shell

1. `Main` in `ymir-console` reads the options and creates a `Machine`, which connects RAM, devices and harts.
2. `BootLoader` copies the firmware to `0x8000_0000`, the kernel 2 MiB behind it, and the device tree near the end of RAM. It puts the number of the hart into `a0`, and the address of the device tree into `a1`.
3. The harts start in M mode at `0x8000_0000`, in OpenSBI. It sets up delegation, and jumps to the kernel in S mode.
4. Linux reads the device tree, turns on paging, finds its disk and starts `/init` in U mode, which starts the shell.

`./ymir --trace FILE` writes what happens, one line per instruction. The first one, `add s0, a0, zero`, copies the number of the hart into `s0`:

```
core   0: 3 0x0000000080000000 (0x00050433) x8  0x0000000000000000
hart      │ pc                  instruction register and new value
          └ privilege level: 3 is M, 1 is S, 0 is U
```

### The main loop

`Machine.run` alternates between the devices and the harts. Shortened:

```java
      final long ticksUntilTimer = prepare();
      final Hart hart = hart();
      if (!hart.isWaiting()) {
        final long slice =
            Math.min(
                Math.min(SLICE_CYCLES, limit - cycles()),
                Math.min(clock.cyclesFor(ticksUntilTimer), turns.remaining()));
        hart.run(hart.control().cycles() + slice);
        // ...
      } else if (!idle(ticksUntilTimer)) {
        return StopReason.IDLE;
      }
```

`prepare` lets the devices act, wakes sleeping harts and chooses whose turn it is. The hart then runs undisturbed for a *slice*, which ends in time for the next timer interrupt. If all harts sleep, the host thread sleeps too, or the deterministic clock jumps ahead.

### One instruction

`Hart.step` is the reference for what an instruction does. Everything else must behave the same:

```java
  public void step() {
    if (takeInterrupt()) {
      return;
    }
    final int privilege = control.privilege();
    final long address = pc;
    final long instruction = fetch();
    access.clear();
    if (trapCause == Trap.NONE) {
      nextPc = address + Instruction.length(instruction);
      execute(instruction);
    }
    if (trapCause != Trap.NONE) {
      enterException(address);
      control.setCounters(control.cycles() + 1, control.retired());
      return;
    }
    pc = nextPc;
    control.setCounters(control.cycles() + 1, control.retired() + 1);
```

A fault anywhere below, such as in a load, calls `raise`, which only sets `trapCause`. The registers stay unchanged, and `step` takes the trap at the end.

Following `ld a0, 8(sp)` through the modules:

| Step | Class | Module |
|---|---|---|
| Fetch 32 bits at `pc`, through the page tables | `AddressTranslator` | `ymir-mmu` |
| Turn the bits into operation, registers and immediate | `Decoder` | `ymir-cpu` |
| Calculate the address `sp + 8` | `Hart.execute` | `ymir-cpu` |
| Translate it, or raise a page fault | `AddressTranslator` | `ymir-mmu` |
| Read RAM, or a device | `SystemBus` | `ymir-memory` |
| Write `a0`, and advance `pc` | `Hart` | `ymir-cpu` |

### Three engines

| Engine | Class | Used for |
|---|---|---|
| Reference interpreter | `Hart` | Traces, tests, and everything the others do not handle |
| Fast interpreter | `FastInterpreter` | Common instructions, on pages that are in the TLB |
| JIT compiler | `Compiler`, `CodeGenerator` | Code that runs often |

The faster ones never deal with a difficult case. They stop in front of the instruction and leave it to `Hart.step`. That keeps them small, and there is only one place that knows about traps.

### Threads

The machine lives on one thread, the *emulation thread*, so its state needs no locks. Other threads only talk to it through queues and flags: the keyboard thread through `Machine.type`, the network thread through two queues of frames, and the compiler thread through a queue of finished code.

## Modules

| Module | Role | Depends on |
|---|---|---|
| [`ymir-core`](#ymir-core) | Shared types, exceptions, bus and device interfaces | – |
| [`ymir-memory`](#ymir-memory) | Guest RAM, system bus | core |
| [`ymir-mmu`](#ymir-mmu) | Sv39 translation, TLB, memory protection | core, memory |
| [`ymir-cpu`](#ymir-cpu) | Decoding, execution, control registers, traps | core, memory, mmu |
| [`ymir-devices`](#ymir-devices) | CLINT, PLIC, UART, virtio block and network | core |
| [`ymir-network`](#ymir-network) | User-mode network: DHCP, DNS, UDP and TCP | core, devices |
| [`ymir-fdt`](#ymir-fdt) | Device tree format | core |
| [`ymir-machine`](#ymir-machine) | Wiring, boot loading, clocks, run loop, snapshots | core, memory, mmu, cpu, devices, fdt |
| [`ymir-debugger`](#ymir-debugger) | Trace, disassembler, breakpoints | machine and what it uses |
| [`ymir-console`](#ymir-console) | Command line, raw terminal connected to the UART | machine, debugger, network |
| [`ymir-tests`](#ymir-tests) | Official suites and boot tests | everything |

Unit tests are in the module they test. The snippets below are from the code, and `// ...` marks what is left out.

### ymir-core

The vocabulary of the other modules. It has no logic of its own. The most important types are small interfaces, which keep the modules apart: `ymir-devices` does not know the CPU, only that it can pull an `InterruptLine`.

```java
/** A memory-mapped device. Offsets are relative to the start of its region. */
public interface Device {
  long read(long offset, int size);

  void write(long offset, int size, long value);
}
```

- `Bus` and `PhysicalMemory`: the physical address space, and RAM as devices see it.
- `MemoryMap`: the addresses and interrupt numbers of all devices.
- `StateTransfer`: saves and restores state for snapshots, see [below](#adding-state).
- `Ymir*Exception`: failures of the host, such as a missing file. All are unchecked.

### ymir-memory

`Ram` is a `MemorySegment` outside the Java heap, so it can be larger than an array. `SystemBus` sends each access to RAM or to the device at the address:

```java
  public long read(final long address, final int size) {
    if (ram.contains(address, size)) {
      return ram.read(address, size);
    }
    final Mapping mapping = find(address, size);
    return mapping.device.read(address - mapping.base, size);
  }
```

`DecodedPages` keeps the decoded instructions of each page of RAM. Every write to a page drops them:

```java
  public void write(final long address, final int size, final long value) {
    final long offset = address - base;
    decodedPages.written(offset, size);
```

**Watch out**: whoever writes through `Ram.segment()` directly must call `written` too, or the guest executes old code.

### ymir-mmu

`AddressTranslator.translate` turns a virtual address into a physical one, or into `PAGE_FAULT` or `ACCESS_FAULT`. It asks the TLB first. After a miss, `PageTableWalker` walks the tables. This is the heart of the loop, without its checks:

```java
    long table = rootPage << 12;
    for (int level = LEVELS - 1; level >= 0; level--) {
      final long index = (address >>> (12 + 9 * level)) & 0x1FF;
      final long entryAddress = table + index * 8;
      // ...
      final long entry = ram.read(entryAddress, 8);
      // ...
      final long physicalPage = (entry >>> 10) & PHYSICAL_PAGE_MASK;
      if ((entry & (READ | WRITE | EXECUTE)) != 0) {
        leafLevel = level;
        return leaf(entry, physicalPage, level, address, access, context, executableReadable);
      }
      // ...
      table = physicalPage << 12;
    }
```

- `Tlb` has separate slots for each kind of access and each `Context`, which is the privilege of the access. An entry in the TLB therefore already means "permitted", and a lookup is one comparison.
- The TLB only holds pages in RAM. Accesses to devices always take the slow path.
- `PhysicalMemoryProtection` (PMP) lets the firmware protect its own memory from the kernel.

### ymir-cpu

The largest module. Start with `Hart`, then `Instruction`, `Decoder` and `ControlRegisters`. Leave the compiler for last.

**Decoding.** `Decoder` turns the bits into one `long`, so that nothing is allocated:

```
63      32 31  25 24         23  19 18  14 13   8 7    0
immediate  0      compressed rs2    rs1    rd     op
```

`op` is one of the numbers in `Op`. A write to `x0` must have no effect. Instead of testing for that every time, the decoder replaces the target by a 33rd register that nobody reads:

```java
  static long pack(final int op, final int rd, final int rs1, final int rs2, final int immediate) {
    final int target = rd == 0 ? DISCARD : rd;
    return ((long) immediate << 32) | (rs2 << 19) | (rs1 << 14) | (target << 8) | op;
  }
```

**Execution.** `Hart.execute` is a switch over `op`. `a` and `b` are the operands:

```java
      case Op.JAL -> {
        x[rd] = nextPc;
        nextPc = pc + immediate;
      }
      // ...
      case Op.BEQ -> branch(a == b, immediate);
      // ...
      case Op.LW -> load(rd, a + immediate, 4, 32);
      // ...
      case Op.ADDI -> x[rd] = a + immediate;
```

**Traps.** Memory accesses show how faults work. A failed translation becomes a trap cause, and the caller stops:

```java
    final long physical = translator.translate(kind, control.dataContext(), address, size);
    final boolean isStore = kind == Access.WRITE;
    if (physical == AddressTranslator.PAGE_FAULT) {
      raise(isStore ? Trap.STORE_PAGE_FAULT : Trap.LOAD_PAGE_FAULT, faultAddress);
    } else if (physical < 0 || !bus.isAccessible(physical, size)) {
      raise(isStore ? Trap.STORE_ACCESS_FAULT : Trap.LOAD_ACCESS_FAULT, faultAddress);
    }
```

**The fast interpreter** has the same switch in one method, `runCommon`. It handles a load only if the TLB knows the page. `break nextPage` leaves the loop, so that `Hart.step` executes the instruction instead:

```java
          case Op.LD -> {
            final long offset = tlb.lookup(Access.READ, dataContext, x[rs1(d)] + immediate(d), 8);
            if (offset == Tlb.MISS) {
              break nextPage;
            }
            x[target(d)] = ram.get(Ram.LONG, offset);
          }
```

**The compiler** works in three steps: `CodeRegion` finds the instructions reachable within a page, `CodeGenerator` writes a class with one method for them, and `Compiler` loads it and keeps it for the page. [Speed](#how-the-compiler-works) has more.

**Floating point.** `SoftFloat` calculates with integers, because Java offers neither all rounding modes nor the exception flags. `FloatingPointUnit` has the registers.

**Watch out**: `runCommon` must stay below 8000 bytes of bytecode, or HotSpot never compiles it and Ymir becomes much slower.

### ymir-devices

Each device is a class that implements `Device` and gets its interrupt line and memory in the constructor. `Finisher` is the smallest one, and a good first read. This is all it does with a write:

```java
    final int code = (int) (value >>> 16) & 0xFFFF;
    switch ((int) value & 0xFFFF) {
      case PASS -> request = new Request(Kind.POWER_OFF, 0);
      case RESET -> request = new Request(Kind.RESET, 0);
      case FAIL -> request = new Request(Kind.FAILURE, code);
```

- `Clint`: compares the time with each hart's timer, and sets the lines.
- `Plic`: a driver *claims* an interrupt by reading a register, and *completes* it by writing to it. In between, that source stays silent.
- `Uart`: a 16550 serial port, whose output goes to the console.
- `VirtioBlock`, `VirtioNetwork`: virtio is the standard for devices that exist only in software. The driver puts requests into a ring in RAM, a *virtqueue*, and notifies the device. `VirtioDevice` and `VirtQueue` have the common parts.

The guest controls every address in a virtqueue, so `VirtQueue` checks each one before use:

```java
      if ((flags & FLAG_INDIRECT) != 0 || !memory.contains(address, length)) {
        return null;
      }
```

### ymir-network

What is at the other end of the guest's network cable. The guest sends Ethernet frames. `Gateway` takes them apart and passes the content on: to `DhcpServer`, `NameServer`, `UdpRelay` or `TcpRelay`. For each connection of the guest, `TcpConnection` speaks TCP with the guest, and has an ordinary socket on the other side.

All of this runs on a thread of its own, in `UserNetwork`:

```java
      while (!closed) {
        select();
        for (byte[] frame = fromGuest.poll(); frame != null; frame = fromGuest.poll()) {
          gateway.receive(frame);
        }
        for (Runnable task = tasks.poll(); task != null; task = tasks.poll()) {
          task.run();
        }
        gateway.settle();
      }
```

It implements `NetworkLink` from `ymir-devices`, so `VirtioNetwork` does not know what is behind the cable. Tests use another implementation that loses frames.

### ymir-fdt

Writes the binary format of device trees ("flattened device tree"). `Node` and `Property` describe a tree, and `DeviceTreeWriter.write` turns it into bytes. The content of Ymir's tree is not here but in `MachineTree` in `ymir-machine`, which looks like this:

```java
                    "serial@10000000",
                    text("compatible", "ns16550a"),
                    longs("reg", MemoryMap.UART_BASE, MemoryMap.UART_SIZE),
                    cells("clock-frequency", UART_CLOCK),
                    cells("interrupt-parent", PLIC),
                    cells("interrupts", MemoryMap.UART_IRQ)
```

Linux finds its driver by the text in `compatible`.

### ymir-machine

Puts everything together. `Machine` creates the parts and connects them. An interrupt line is a lambda that sets a bit in the hart's control registers:

```java
  private InterruptLine line(final int id, final int interrupt) {
    return asserted -> {
      harts().get(id).control().setWired(interrupt, asserted);
      hart().requestAttention();
```

- `MachineConfiguration`: RAM size, number of harts, clock mode, engine.
- `Turns`: decides which hart runs, see [Several harts](#several-harts).
- `Clock`: real time, or time that follows the executed instructions.
- `BootLoader`, `MachineTree`, `ElfFile`: put the software and its description into RAM.
- `SnapshotWriter`, `SnapshotReader`: the snapshot file.

The deterministic clock is what makes runs repeatable. Its time depends on nothing but the guest:

```java
    public long time() {
      return (cycles.getAsLong() + skippedCycles) / CYCLES_PER_TICK;
    }
```

### ymir-debugger

`Debugger` has the breakpoints, and `DebuggerShell` the commands. `SpikeTrace` writes the trace, and `TraceComparison` finds the first difference between two. They need nothing special from the CPU: a debugger only calls `Machine.step`, and a trace implements this interface:

```java
public interface ExecutionListener {
  // ...
  void retired(int privilege, long pc, int raw, long instruction, MemoryAccess access);
```

A hart with a listener uses the reference interpreter, since only that one reports every instruction.

### ymir-console

The program that you start. `Options` parses the command line, and `Main` runs the machine and handles its end. `HostTerminal` switches the terminal to *raw mode*, so that every key, Ctrl-C included, goes to the guest. It has one implementation for the C library of Linux and macOS and one for the Windows console, both calling the system directly with Java's foreign function API:

```java
  private final Mode mode =
      System.getProperty("os.name").startsWith("Windows") ? new WindowsConsole() : new Posix();
```

`Keyboard` forwards the keys, and `EscapeFilter` finds Ctrl-A x and Ctrl-A s among them.

### ymir-tests

Everything that needs a complete machine:

| Test | What it proves |
|---|---|
| `RiscvTestsTest`, `ArchitectureTest` | The official suites pass |
| `SpikeComparisonTest` | Traces match Spike, the reference simulator |
| `EngineTest` | The fast engines behave like the reference interpreter |
| `HartsTest` | Several harts work together |
| `SnapshotTest`, `SnapshotBootTest` | Nothing is forgotten in a snapshot |
| `BootTest`, `NetworkBootTest`, `DebuggerBootTest`, `UbuntuTest` | Real systems boot and work |

An official test is a small RISC-V program. It reports its result by writing to the address of the symbol `tohost`: 1 for success, otherwise the number of the check that failed. `GuestSession` types commands into a booted Linux and reads the answers:

```java
      assertThat(guest.command("uname -a")).contains("Linux ymir 6.12.0").contains("riscv64");
```

## Working on the code

### First steps

1. Build and boot, see [Quick start](#quick-start).
2. Read `Hart.step` and `Hart.execute`, then `Machine.run`.
3. Stop at `start_kernel` in the debugger, and look at registers and memory, see [Debugging the guest](#debugging-the-guest).
4. Break something: change `a + immediate` in the `ADDI` case, and see which tests fail.

This runs a single test class. The test programs must have been built:

```sh
mvn -q verify -pl ymir-tests -am -Dtest=HartsTest -Dsurefire.failIfNoSpecifiedTests=false
```

Add `-Pboot` for the tests that boot Linux.

### Adding an instruction

`PAUSE` is a small example to search for.

1. `Op`: a number and its mnemonic. Numbers must stay without gaps, and in the order of the names. Some methods, such as `isFloatingPoint`, rely on the order.
2. `Decoder`: the bits that select it.
3. `Hart`: what it does. It then works in all engines, because the fast ones leave unknown instructions to `Hart`.
4. `Disassembler` and `SpikeTrace`, if its operands are unusual.
5. Only if it runs often: `FastInterpreter` and `CodeGenerator`.

### Adding a control register

Add its number to `Csr`, then handle it in `exists`, `read` and `write` of `ControlRegisters`. `isAccessible` needs no change: the number itself says who may access a register, and whether it can be written. The debugger's names are in `ControlRegisterNames`.

### Adding a device

1. Implement `Device` in `ymir-devices`. Test it alone, with a lambda as its interrupt line, as `ClintTest` does.
2. Reserve its addresses, and an interrupt number, in `MemoryMap`.
3. Create it in `Machine`, and add a `Mapping`.
4. Describe it in `MachineTree`, or Linux will not look for it.
5. If it has state, handle that in snapshots, as follows.

### Adding state

State that execution depends on belongs in the `transfer` method of its class. The same line saves and restores it:

```java
  void transfer(final StateTransfer state) {
    current = state.value(current);
    end = state.value(end);
  }
```

Increase `SnapshotWriter.VERSION` as well. If you forget the field, `SnapshotTest` fails and names it.

### When something goes wrong

| Symptom | Where to look |
|---|---|
| An official test fails | The message has the number of the check. Search for it in the source of the test, then compare the trace with Spike |
| `EngineTest` fails, but the official tests pass with the reference interpreter | `FastInterpreter` or `CodeGenerator` differs from `Hart` |
| Linux prints nothing | Start with `./ymir --append "console=ttyS0 earlycon=sbi root=/dev/vda rw init=/init"`, and use the debugger to see where it is |
| It fails only sometimes | `--deterministic` makes every run the same |
| The guest reports an illegal instruction or a page fault | Often normal. In the debugger, `control scause`, `control sepc` and `control stval` say what happened |

### Glossary

| Term | Meaning |
|---|---|
| Hart | Hardware thread, what others call a core |
| CSR | Control and status register |
| SBI | Supervisor binary interface, what the kernel asks the firmware for |
| Spike | The reference simulator of RISC-V International |
| TLB | Translation lookaside buffer, the cache of address translations |
| ASID | Address space number in the TLB. Ymir has none, so changing `satp` empties the TLB |
| AMO, LR/SC | Atomic memory operations, and the pair *load reserved* and *store conditional* |
| IPI | Interrupt from one hart to another |
| MMIO | Memory-mapped input and output, access to devices with loads and stores |
| JIT | Compiling code while it runs |
| Precise trap | A trap that leaves everything as it was before the instruction |

## Contributing

The build enables the Git hooks: `commit-msg` checks the message and `pre-commit` runs `mvn verify`.

Commit messages follow Conventional Commits, take 3 lines at most, and never mention an AI assistant.
