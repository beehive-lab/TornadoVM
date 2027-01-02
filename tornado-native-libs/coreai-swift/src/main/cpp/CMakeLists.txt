cmake_minimum_required (VERSION 3.21)

project (TornadoCoreAI LANGUAGES NONE)

# libtornado-coreai: a C interface to Apple Core AI, whose own interface is Swift only, which
# tornado-coreai binds through java.lang.foreign.
#
# It needs an Apple silicon Mac and the macOS 27 SDK (Xcode 27 or its command line tools). Elsewhere
# the build skips this library with a warning; Core AI tasks then report themselves as unsupported.
# With TORNADO_COREAI_REQUIRED set, a skipped build fails instead.
macro(tornado_coreai_skip reason)
    if(NOT "$ENV{TORNADO_COREAI_REQUIRED}" STREQUAL "" AND NOT "$ENV{TORNADO_COREAI_REQUIRED}" STREQUAL "0")
        message(FATAL_ERROR "TornadoVM Core AI: ${reason} (TORNADO_COREAI_REQUIRED is set, so this fails the build.)")
    endif()
    message(WARNING "TornadoVM Core AI: ${reason} Skipping libtornado-coreai (Core AI library tasks will report it at runtime).")
    return()
endmacro()

if(NOT CMAKE_HOST_SYSTEM_NAME STREQUAL "Darwin" OR NOT CMAKE_HOST_SYSTEM_PROCESSOR STREQUAL "arm64")
    tornado_coreai_skip("Core AI needs an Apple silicon Mac.")
endif()

execute_process(COMMAND xcrun --sdk macosx --show-sdk-version OUTPUT_VARIABLE SDK_VERSION OUTPUT_STRIP_TRAILING_WHITESPACE ERROR_QUIET RESULT_VARIABLE SDK_RESULT)
execute_process(COMMAND xcrun --sdk macosx --show-sdk-path OUTPUT_VARIABLE SDK_PATH OUTPUT_STRIP_TRAILING_WHITESPACE ERROR_QUIET)
execute_process(COMMAND xcrun --find swiftc OUTPUT_VARIABLE SWIFTC OUTPUT_STRIP_TRAILING_WHITESPACE ERROR_QUIET)
if(NOT SDK_RESULT EQUAL 0 OR NOT SWIFTC)
    tornado_coreai_skip("no Swift compiler and macOS SDK found with xcrun.")
endif()
if(SDK_VERSION VERSION_LESS 27.0 OR NOT EXISTS "${SDK_PATH}/System/Library/Frameworks/CoreAI.framework")
    tornado_coreai_skip("Core AI needs the macOS 27 SDK, and this is ${SDK_VERSION}.")
endif()

set(LIBRARY "${CMAKE_BINARY_DIR}/libtornado-coreai.dylib")
set(SOURCE "${CMAKE_CURRENT_SOURCE_DIR}/TornadoCoreAI.swift")
add_custom_command(OUTPUT "${LIBRARY}"
    COMMAND "${SWIFTC}" -O -sdk "${SDK_PATH}" -target arm64-apple-macosx27.0 -module-name TornadoCoreAI
        -emit-library -Xlinker -install_name -Xlinker @rpath/libtornado-coreai.dylib -o "${LIBRARY}" "${SOURCE}"
    DEPENDS "${SOURCE}"
    COMMENT "Compiling libtornado-coreai"
    VERBATIM)
add_custom_target(tornado-coreai ALL DEPENDS "${LIBRARY}")
