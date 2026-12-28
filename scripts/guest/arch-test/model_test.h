// What the RISC-V architecture tests need to know about the machine: how to stop, and where the
// signature is. The same program runs on Spike and on Ymir.
#ifndef MODEL_TEST_H
#define MODEL_TEST_H

#define RVMODEL_BOOT
#define RVMODEL_HALT \
  li x1, 1;          \
1:                   \
  sd x1, tohost, t5; \
  j 1b;

#define RVMODEL_DATA_BEGIN                 \
  .pushsection .tohost,"aw",@progbits;     \
  .align 6; .global tohost; tohost: .dword 0;     \
  .align 6; .global fromhost; fromhost: .dword 0; \
  .popsection;                             \
  .align 4; .global begin_signature; begin_signature:
#define RVMODEL_DATA_END .align 4; .global end_signature; end_signature:

#define RVMODEL_IO_INIT
#define RVMODEL_IO_WRITE_STR(register, text)
#define RVMODEL_IO_CHECK()
#define RVMODEL_IO_ASSERT_GPR_EQ(scratch, register, value)

#endif
