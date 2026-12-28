#!/bin/sh
# Builds the architecture tests for the extensions Ymir has, and records Spike's signatures as the
# reference. Needs build-spike.sh to have run.
. "$(dirname "$0")/common.sh"
checkout https://github.com/riscv-non-isa/riscv-arch-test "$ARCH_TEST_TAG" arch-test
suite=$work/arch-test/riscv-test-suite
out=$fixtures/arch-tests
rm -rf "$out"
mkdir -p "$out"

for extension in I M A C Zifencei; do
  for source in "$suite"/rv64i_m/$extension/src/*.S; do
    # The C directory also holds tests of the newer Zcb extension.
    if grep -q 'check ISA.*Zcb' "$source"; then continue; fi
    name=$extension-$(basename "$source" .S)
    defines=$(grep -oE 'def [A-Za-z_0-9]+=True' "$source" | sort -u | sed 's/def /-D/')
    march=rv64ima_zicsr_zifencei
    [ $extension = C ] && march=rv64imac_zicsr_zifencei
    riscv64-unknown-elf-gcc -march=$march -mabi=lp64 -static -mcmodel=medany -fvisibility=hidden \
      -nostdlib -nostartfiles -DXLEN=64 $defines -I"$root/scripts/guest/arch-test" -I"$suite/env" \
      -T"$root/scripts/guest/arch-test/link.ld" -Wl,--no-warn-rwx-segments "$source" \
      -o "$out/$name.elf"
    timeout 60 "$fixtures/spike/bin/spike" --isa=rv64imac_zicntr_zicclsm --triggers=0 -m16 \
      +signature="$out/$name.signature" +signature-granularity=8 "$out/$name.elf"
  done
done
echo "$(ls "$out"/*.elf | wc -l) architecture tests in $out"
