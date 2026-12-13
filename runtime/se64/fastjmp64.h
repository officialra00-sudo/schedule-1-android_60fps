/* setjmp/longjmp without the signal mask.
 *
 * The exception boundaries are entered on every engine -> game call (thousands of times per
 * frame). Bionic's setjmp() saves the signal mask (one rt_sigprocmask system call each time) and
 * switches off the SME ZA state. Neither is needed here: nothing in this runtime changes the
 * signal mask or uses SME, and no signal handler jumps through these buffers.
 *
 * Saved: every AAPCS64 callee-saved register (x19-x30, sp, d8-d15) and x18, which Android reserves
 * for the shadow call stack and bionic restores as well. Other targets use _setjmp/_longjmp. */
#ifndef SE64_FASTJMP64_H
#define SE64_FASTJMP64_H
#if defined(__clang__) && defined(__aarch64__)
#include <stdint.h>
typedef struct { uint64_t reg[22]; } se_jmp_buf64[1];

__attribute__((weak,visibility("hidden"),naked,noinline,returns_twice))
int se_setjmp64(se_jmp_buf64 b __attribute__((unused))) {
    __asm__(
        "stp x19, x20, [x0, #0]\n"
        "stp x21, x22, [x0, #16]\n"
        "stp x23, x24, [x0, #32]\n"
        "stp x25, x26, [x0, #48]\n"
        "stp x27, x28, [x0, #64]\n"
        "stp x29, x30, [x0, #80]\n"
        "mov x9, sp\n"
        "stp x9,  x18, [x0, #96]\n"
        "stp d8,  d9,  [x0, #112]\n"
        "stp d10, d11, [x0, #128]\n"
        "stp d12, d13, [x0, #144]\n"
        "stp d14, d15, [x0, #160]\n"
        "mov w0, #0\n"
        "ret\n");
}

__attribute__((weak,visibility("hidden"),naked,noinline,noreturn))
void se_longjmp64(se_jmp_buf64 b __attribute__((unused)),int value __attribute__((unused))) {
    __asm__(
        "ldp x19, x20, [x0, #0]\n"
        "ldp x21, x22, [x0, #16]\n"
        "ldp x23, x24, [x0, #32]\n"
        "ldp x25, x26, [x0, #48]\n"
        "ldp x27, x28, [x0, #64]\n"
        "ldp x29, x30, [x0, #80]\n"
        "ldp x9,  x18, [x0, #96]\n"
        "ldp d8,  d9,  [x0, #112]\n"
        "ldp d10, d11, [x0, #128]\n"
        "ldp d12, d13, [x0, #144]\n"
        "ldp d14, d15, [x0, #160]\n"
        "mov sp, x9\n"
        "cmp w1, #0\n"
        "csinc w0, w1, wzr, ne\n" /* longjmp(b, 0) returns 1 */
        "ret\n");
}
#else
#include <setjmp.h>
typedef jmp_buf se_jmp_buf64;
#define se_setjmp64(b) _setjmp(b)
#define se_longjmp64(b,v) _longjmp((b),(v))
#endif
#endif
