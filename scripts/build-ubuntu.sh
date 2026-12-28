#!/bin/sh
# Downloads Ubuntu Server for RISC-V, exactly as published: disk image, kernel and initial RAM disk.
. "$(dirname "$0")/common.sh"
out=$fixtures/ubuntu
mkdir -p "$out"

download() { # name-on-server sha256 name
  [ -f "$work/$3" ] && return
  curl -fsSL --retry 6 --retry-max-time 600 "$UBUNTU_IMAGES/$1" -o "$work/$3.part"
  echo "$2  $work/$3.part" | sha256sum -c --quiet
  mv "$work/$3.part" "$work/$3"
}

prefix=ubuntu-24.04-server-cloudimg-riscv64
download "$prefix.tar.gz" "$UBUNTU_DISK_SHA256" ubuntu.tar.gz
download "unpacked/$prefix-vmlinuz-generic" "$UBUNTU_KERNEL_SHA256" ubuntu-kernel
download "unpacked/$prefix-initrd-generic" "$UBUNTU_INITRD_SHA256" ubuntu-initrd
cp "$work/ubuntu-kernel" "$out/Image"
cp "$work/ubuntu-initrd" "$out/initrd"
tar xzf "$work/ubuntu.tar.gz" -O --wildcards '*.img' | dd of="$out/root.img" bs=1M iflag=fullblock conv=sparse status=none
echo "Ubuntu in $out"
