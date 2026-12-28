# Supervisor-mode payload for the firmware test: prints through SBI, then powers off.
.globl _start
_start:
    la s0, message
1:  lbu a0, 0(s0)
    beqz a0, 2f
    li a7, 0x4442434e       # Debug console extension, write byte
    li a6, 2
    ecall
    addi s0, s0, 1
    j 1b
2:  li a7, 0x53525354       # System reset extension
    li a6, 0
    li a0, 0                # shutdown
    li a1, 0
    ecall
3:  j 3b
message: .asciz "Hello from supervisor mode\n"
