cmake_minimum_required(VERSION 3.20)
project(bybobylab_audio VERSION 1.0.0 LANGUAGES C CXX)

# Byboby-lab native audio engine.
#   bybobylab_core   static library: DSP, file I/O, device backends, engine
#   bybobylab_audio  JNI shared library loaded by the Java application (bybobylab_audio.dll)
#   bybobylab_tests  self-contained native test runner (no audio hardware required)

if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
endif()
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_C_STANDARD 99)

if(NOT WIN32)
    message(FATAL_ERROR "The Byboby-lab audio engine targets Windows (WASAPI / DirectSound / ASIO).")
endif()

# ---- JNI headers --------------------------------------------------------------------------
set(BYBOBYLAB_JAVA_HOME "$ENV{JAVA_HOME}" CACHE PATH "JDK used for the JNI headers")
if(NOT EXISTS "${BYBOBYLAB_JAVA_HOME}/include/jni.h")
    message(FATAL_ERROR "JAVA_HOME does not point to a JDK (jni.h not found). Run scripts/bootstrap.ps1 or set JAVA_HOME.")
endif()

# ---- optional ASIO backend ------------------------------------------------------------------
set(BYBOBYLAB_ASIO_SDK "$ENV{BYBOBYLAB_ASIO_SDK}" CACHE PATH "Steinberg ASIO SDK root (contains common/iasiodrv.h)")
if(NOT BYBOBYLAB_ASIO_SDK AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/../.tools/asiosdk/common/iasiodrv.h")
    set(BYBOBYLAB_ASIO_SDK "${CMAKE_CURRENT_SOURCE_DIR}/../.tools/asiosdk")
endif()
if(BYBOBYLAB_ASIO_SDK AND EXISTS "${BYBOBYLAB_ASIO_SDK}/common/iasiodrv.h")
    set(BYBOBYLAB_HAVE_ASIO ON)
    message(STATUS "ASIO backend: enabled (SDK at ${BYBOBYLAB_ASIO_SDK})")
else()
    set(BYBOBYLAB_HAVE_ASIO OFF)
    message(STATUS "ASIO backend: disabled (ASIO SDK not found) - WASAPI and DirectSound only")
endif()

# ---- core library ---------------------------------------------------------------------------
file(GLOB_RECURSE BYBOBYLAB_CORE_SOURCES CONFIGURE_DEPENDS
    "${CMAKE_CURRENT_SOURCE_DIR}/src/core/*.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/dsp/*.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/io/*.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/io/*.c"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/engine/*.cpp")

add_library(bybobylab_core STATIC ${BYBOBYLAB_CORE_SOURCES})
target_include_directories(bybobylab_core PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/src"
    "${CMAKE_CURRENT_SOURCE_DIR}/third_party")
# miniaudio feature selection must be identical in every translation unit that includes miniaudio.h
target_compile_definitions(bybobylab_core PUBLIC
    MA_NO_ENCODING MA_NO_GENERATION MA_NO_ENGINE MA_NO_NODE_GRAPH MA_NO_RESOURCE_MANAGER
    MA_ENABLE_ONLY_SPECIFIC_BACKENDS MA_ENABLE_WASAPI MA_ENABLE_DSOUND MA_ENABLE_NULL
    WIN32_LEAN_AND_MEAN NOMINMAX UNICODE _UNICODE)
if(BYBOBYLAB_HAVE_ASIO)
    target_compile_definitions(bybobylab_core PUBLIC BYBOBYLAB_ENABLE_ASIO=1)
    target_include_directories(bybobylab_core PRIVATE "${BYBOBYLAB_ASIO_SDK}/common")
endif()

if(MSVC)
    target_compile_options(bybobylab_core PRIVATE /O2 /fp:fast /W3)
else()
    # No -ffast-math: the engine relies on std::isfinite to contain NaNs.
    target_compile_options(bybobylab_core PRIVATE -O2 -march=x86-64-v2 -fno-math-errno -fno-trapping-math
        -Wall -Wextra -Wno-unused-parameter -Wno-unused-function -Wno-missing-field-initializers)
    set_source_files_properties("${CMAKE_CURRENT_SOURCE_DIR}/src/io/MiniaudioImpl.c" PROPERTIES COMPILE_FLAGS "-w")
endif()
target_link_libraries(bybobylab_core PUBLIC ole32 oleaut32 uuid mfplat mfreadwrite mfuuid winmm avrt advapi32 user32)

# ---- JNI shared library ---------------------------------------------------------------------
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/src/jni/bybobylab_jni.cpp")
    add_library(bybobylab_audio SHARED "${CMAKE_CURRENT_SOURCE_DIR}/src/jni/bybobylab_jni.cpp")
    target_include_directories(bybobylab_audio PRIVATE "${BYBOBYLAB_JAVA_HOME}/include" "${BYBOBYLAB_JAVA_HOME}/include/win32")
    target_link_libraries(bybobylab_audio PRIVATE bybobylab_core)
    set_target_properties(bybobylab_audio PROPERTIES PREFIX "" OUTPUT_NAME "bybobylab_audio")
    if(NOT MSVC)
        # self-contained DLL: no dependency on the compiler's runtime DLLs
        target_link_options(bybobylab_audio PRIVATE -static)
    endif()
endif()

# ---- tests ----------------------------------------------------------------------------------
file(GLOB BYBOBYLAB_TEST_SOURCES CONFIGURE_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/tests/*.cpp")
add_executable(bybobylab_tests ${BYBOBYLAB_TEST_SOURCES})
target_link_libraries(bybobylab_tests PRIVATE bybobylab_core)
if(NOT MSVC)
    target_link_options(bybobylab_tests PRIVATE -static)
endif()
enable_testing()
add_test(NAME bybobylab_native_tests COMMAND bybobylab_tests)
