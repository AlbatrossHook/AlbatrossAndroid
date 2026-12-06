cmake_minimum_required(VERSION 3.22.1)

project("api")

add_library(api SHARED
        entry.c)

add_library(albatross_base SHARED IMPORTED)

set(JNI_LIBS_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../release/jniLibs)
set_target_properties(albatross_base PROPERTIES IMPORTED_LOCATION
        ${JNI_LIBS_DIR}/${ANDROID_ABI}/libalbatross_base.so
        )
include_directories(${JNI_LIBS_DIR}/include)

find_library(mediandk-lib mediandk)

target_link_libraries(api
        android
        albatross_base
        ${mediandk-lib}
        log)

target_link_options(api PUBLIC -Wl,-z,max-page-size=16384)

add_library(delayed SHARED delayed.c)
target_link_options(delayed PUBLIC -Wl,-z,max-page-size=16384)

add_library(delayed_replace SHARED delayed_replace.c)
target_link_options(delayed_replace PUBLIC -Wl,-z,max-page-size=16384)

add_library(delayed_offset SHARED delayed_offset.c)
target_link_options(delayed_offset PUBLIC -Wl,-z,max-page-size=16384)

add_library(trace_delayed SHARED trace_delayed.c)
target_link_options(trace_delayed PUBLIC -Wl,-z,max-page-size=16384)
