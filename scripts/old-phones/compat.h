#pragma once
#include <stdio.h>
#include <sys/types.h>
#if defined(__ANDROID__) && !defined(__LP64__) && __ANDROID_API__ < 24
#ifdef __cplusplus
extern "C++" {
#endif
static inline int fseeko(FILE* f, off_t o, int w) { return fseek(f, (long)o, w); }
static inline off_t ftello(FILE* f) { return (off_t)ftell(f); }
#ifdef __cplusplus
}
#endif
#endif
