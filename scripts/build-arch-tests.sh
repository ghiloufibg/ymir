#!/bin/sh
# Builds the architecture tests for the extensions Ymir has, and records Spike's signatures as the
# reference. Needs build-spike.sh to have run.
. "$(dirname "$0")/common.sh"
checkout https://github.com/riscv-non-isa/riscv-arch-test "$ARCH_TEST_TAG" arch-test
suite=$work/arch-test/riscv-test-suite
out=$fixtures/arch-tests
rm -rf "$out"
mkdir -p "$out"

build() { # extension source march
  name=$1-$(basename "$2" .S)
  defines=$(grep -oE 'def [A-Za-z_0-9]+=True' "$2" | sort -u | sed 's/def /-D/')
  riscv64-unknown-elf-gcc -march=$3_zicsr_zifencei -mabi=lp64 -static -mcmodel=medany -fvisibility=hidden \
    -nostdlib -nostartfiles -DXLEN=64 -DFLEN=64 $defines -I"$root/scripts/guest/arch-test" -I"$suite/env" \
    -T"$root/scripts/guest/arch-test/link.ld" -Wl,--no-warn-rwx-segments "$2" -o "$out/$name.elf"
  timeout 60 "$fixtures/spike/bin/spike" --isa=rv64imafdc_zicntr_zicclsm --triggers=0 -m16 \
    +signature="$out/$name.signature" +signature-granularity=8 "$out/$name.elf"
}

for extension in I M A C Zifencei; do
  march=rv64ima
  [ $extension = C ] && march=rv64imac
  for source in "$suite"/rv64i_m/$extension/src/*.S; do
    # The C directory also holds tests of the newer Zcb extension.
    if grep -q 'check ISA.*Zcb' "$source"; then continue; fi
    build $extension "$source" $march
  done
done

# The floating-point tests for both widths are in the 32-bit directory. A few of them are dozens of
# megabytes of source that repeat the smaller ones with other operands.
for extension in F D; do
  for source in "$suite"/rv32i_m/$extension/src/*.S "$suite"/rv64i_m/$extension/src/*.S; do
    if grep -q 'RVTEST_ISA.*RV64' "$source" && [ "$(wc -c < "$source")" -lt 1500000 ]; then
      build $extension "$source" rv64imafd
    fi
  done
done
echo "$(ls "$out"/*.elf | wc -l) architecture tests in $out"
