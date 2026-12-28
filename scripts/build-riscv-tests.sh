#!/bin/sh
. "$(dirname "$0")/common.sh"
checkout https://github.com/riscv-software-src/riscv-tests "$RISCV_TESTS_COMMIT" riscv-tests
tests=$work/riscv-tests
out=$fixtures/riscv-tests
rm -rf "$out"
mkdir -p "$out"
options="-mabi=lp64 -static -mcmodel=medany -fvisibility=hidden -nostdlib -nostartfiles -I$tests/isa/macros/scalar"

for suite in rv64ui rv64um rv64ua rv64uc rv64mi rv64si; do
  march=rv64ima
  paging_march=rv64imaf_zicsr_zifencei
  if [ $suite = rv64uc ]; then
    march=rv64imac
    paging_march=rv64imafc_zicsr_zifencei
  fi
  names=$(printf 'include %s/isa/%s/Makefrag\nprint:\n\t@echo $(%s_sc_tests)\n' "$tests" $suite $suite | make -s -f - print)
  for name in $names; do
    source=$tests/isa/$suite/$name.S
    riscv64-unknown-elf-gcc -march=${march}_zicsr_zifencei $options -I"$tests/env/p" -T"$tests/env/p/link.ld" \
      "$source" -o "$out/$suite-p-$name"
    case $suite in rv64u*)
      # The paging environment names one F instruction, which is never executed.
      riscv64-unknown-elf-gcc -march=$paging_march $options -DENTROPY=0x1234567 -std=gnu99 -O2 -ffreestanding \
        -I"$root/scripts/guest/include" -I"$tests/env/v" -T"$tests/env/v/link.ld" -Wl,--no-warn-rwx-segments "$tests/env/v/entry.S" "$tests"/env/v/*.c \
        "$source" -o "$out/$suite-v-$name" ;;
    esac
  done
done
echo "$(ls "$out" | wc -l) test programs in $out"
