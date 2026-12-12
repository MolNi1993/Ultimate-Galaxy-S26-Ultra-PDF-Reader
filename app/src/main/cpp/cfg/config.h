/*
 * V32: Konfiguration von DjVuLibre 3.5.30.1 für Android (Bionic) und Linux (Testbibliothek).
 * Von Hand geschrieben statt „configure“; entspricht dem, was configure auf Linux ermittelt,
 * ohne JPEG-, TIFF- und iconv-Unterstützung.
 */
#ifndef DJVUREADER_CONFIG_H
#define DJVUREADER_CONFIG_H

#define AUTOCONF 1
#define UNIX 1
#define DIR_DATADIR "/nonexistent"
#define DJVULIBRE_VERSION "3.5.30.1"

#define HAVE_NAMESPACES 1
#define HAVE_STDINCLUDES 1
#define HAVE_EXCEPTIONS 1
#define HAVE_BOOL 1
#define HAVE_TYPENAME 1
#define HAVE_MEMBER_TEMPLATES 1

#define HAVE_PTHREAD 1
#define HAVE_INTEL_ATOMIC_BUILTINS 1

#define HAS_WCHAR 1
#define HAS_WCTYPE 1
#define HAS_MBSTATE 1
#define HAS_MEMMAP 1
#define HAVE_WCHAR_H 1
#define HAVE_WCTYPE_H 1
#define HAVE_MBSTATE_T 1

#define HAVE_STDINT_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STDDEF_H 1
#define HAVE_STRING_H 1
#define HAVE_UNISTD_H 1
#define HAVE_DIRENT_H 1
#define HAVE_SYS_TIME_H 1
#define HAVE_SYS_MMAN_H 1
#define HAVE_SNPRINTF 1
#define HAVE_VSNPRINTF 1
#define HAVE_STRERROR 1
#define HAVE_LONG_LONG_INT 1
#define HAVE_GETPWUID 1

#endif
