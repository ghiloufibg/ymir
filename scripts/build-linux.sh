#!/bin/sh
# OpenSBI, Linux and a BusyBox userland on musl, all built for rv64imac with the soft-float lp64 ABI.
# The kernel still saves the floating-point registers of programs that use them.
. "$(dirname "$0")/common.sh"
checkout https://github.com/riscv-software-src/opensbi "$OPENSBI_TAG" opensbi
unpack "https://codeload.github.com/torvalds/linux/tar.gz/refs/tags/$LINUX_TAG" "$LINUX_SHA256" linux
unpack "$UBUNTU_POOL/universe/m/musl/musl_$MUSL_VERSION.orig.tar.gz" "$MUSL_SHA256" musl
unpack "$UBUNTU_POOL/main/b/busybox/busybox_$BUSYBOX_VERSION.orig.tar.bz2" "$BUSYBOX_SHA256" busybox
out=$fixtures/linux
mkdir -p "$out"
guest=$root/scripts/guest
cross=riscv64-linux-gnu-
march=rv64imac_zicsr_zifencei

make -C "$work/opensbi" -j"$jobs" CROSS_COMPILE=$cross PLATFORM=generic PLATFORM_RISCV_XLEN=64 \
  PLATFORM_RISCV_ISA=$march PLATFORM_RISCV_ABI=lp64 FW_PIC=y > "$work/opensbi.log" 2>&1 \
  || { tail -20 "$work/opensbi.log"; exit 1; }
cp "$work/opensbi/build/platform/generic/firmware/fw_dynamic.bin" "$out/"

cp "$guest/linux.config" "$work/linux/arch/riscv/configs/ymir_defconfig"
make -C "$work/linux" ARCH=riscv CROSS_COMPILE=$cross KCONFIG_ALLCONFIG="$guest/linux.config" \
  allnoconfig > "$work/linux.log" 2>&1
make -C "$work/linux" -j"$jobs" ARCH=riscv CROSS_COMPILE=$cross KBUILD_BUILD_TIMESTAMP=2024-11-17 \
  Image vmlinux >> "$work/linux.log" 2>&1 || { grep -iE 'error' "$work/linux.log" | head; exit 1; }
cp "$work/linux/arch/riscv/boot/Image" "$work/linux/System.map" "$out/"

# The bare-metal compiler is the one that ships a soft-float libgcc.
sysroot=$work/sysroot
libgcc=$(riscv64-unknown-elf-gcc -march=rv64imac -mabi=lp64 -print-libgcc-file-name)
if [ ! -f "$sysroot/.complete" ]; then
  (cd "$work/musl" && CC="${cross}gcc -march=$march -mabi=lp64" LIBCC="$libgcc" \
    ./configure --target=riscv64 --prefix="$sysroot" --disable-shared CROSS_COMPILE=$cross \
    && make -j"$jobs" install) > "$work/musl.log" 2>&1 || { tail -20 "$work/musl.log"; exit 1; }
  make -C "$work/linux" ARCH=riscv CROSS_COMPILE=$cross INSTALL_HDR_PATH="$sysroot" headers_install \
    >> "$work/linux.log" 2>&1 || { tail -5 "$work/linux.log"; exit 1; }
  touch "$sysroot/.complete"
fi
cat > "$work/guest-gcc" <<EOF
#!/bin/sh
# Links against musl and the soft-float libgcc instead of the host toolchain's glibc.
compile="${cross}gcc -march=$march -mabi=lp64 -nostdinc -isystem $sysroot/include \
  -isystem $(${cross}gcc -print-file-name=include) -fno-stack-protector -U_FORTIFY_SOURCE -fno-pie"
for argument; do
  case \$argument in -c|-E|-S|-r) exec \$compile "\$@" ;; esac
done
exec \$compile -static -no-pie -nostdlib $sysroot/lib/crt1.o $sysroot/lib/crti.o "\$@" \
  -L$sysroot/lib -Wl,--start-group -lc $libgcc -Wl,--end-group $sysroot/lib/crtn.o
EOF
chmod +x "$work/guest-gcc"

make -C "$work/busybox" defconfig > "$work/busybox.log" 2>&1
sed -i -e 's/^# CONFIG_STATIC is not set/CONFIG_STATIC=y/' \
  -e 's/^CONFIG_TC=y/# CONFIG_TC is not set/' "$work/busybox/.config"
make -C "$work/busybox" -j"$jobs" ARCH=riscv CROSS_COMPILE=$cross CC="$work/guest-gcc" \
  CONFIG_PREFIX="$work/rootfs" install >> "$work/busybox.log" 2>&1 \
  || { tail -30 "$work/busybox.log"; exit 1; }

rootfs=$work/rootfs
mkdir -p "$rootfs/dev" "$rootfs/proc" "$rootfs/sys" "$rootfs/tmp" "$rootfs/root" "$rootfs/etc"
cp "$guest/init" "$rootfs/init"
mkdir -p "$rootfs/usr/share/udhcpc"
cp "$guest/udhcpc.script" "$rootfs/usr/share/udhcpc/default.script"
chmod +x "$rootfs/init" "$rootfs/usr/share/udhcpc/default.script"
echo 'root:x:0:0:root:/root:/bin/sh' > "$rootfs/etc/passwd"
(cd "$rootfs" && find . | sort | cpio -o -H newc -R 0:0 --quiet) > "$out/initramfs.cpio"
rm -f "$out/rootfs.ext4"
mke2fs -q -t ext4 -E root_owner=0:0 -d "$rootfs" "$out/rootfs.ext4" 32M

riscv64-unknown-elf-gcc -march=$march -mabi=lp64 -mcmodel=medany -nostdlib -static \
  -Wl,-Ttext=0x80200000 "$guest/sbi-hello.S" -o "$work/sbi-hello.elf"
riscv64-unknown-elf-objcopy -O binary "$work/sbi-hello.elf" "$out/sbi-hello.bin"
echo "Boot images in $out"
