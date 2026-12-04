/* Byboby-lab - the single translation unit that compiles miniaudio and stb_vorbis.
 * Feature selection macros (MA_NO_*, MA_ENABLE_*) are set globally in CMakeLists.txt so that
 * every file including miniaudio.h sees identical structure layouts. */
#define STB_VORBIS_HEADER_ONLY
#include "stb_vorbis.c"

#define MINIAUDIO_IMPLEMENTATION
#include "miniaudio.h"

#undef STB_VORBIS_HEADER_ONLY
#include "stb_vorbis.c"
