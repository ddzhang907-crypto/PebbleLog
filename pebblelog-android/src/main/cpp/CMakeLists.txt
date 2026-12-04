cmake_minimum_required(VERSION 3.22.1)
project(pebblelog LANGUAGES CXX)

add_library(pebblelog SHARED native_smoke.cpp)
set_target_properties(pebblelog PROPERTIES
    CXX_STANDARD 17
    CXX_STANDARD_REQUIRED YES
    CXX_EXTENSIONS NO
    CXX_VISIBILITY_PRESET hidden
)
target_compile_definitions(pebblelog PRIVATE PEBBLELOG_ABI="${CMAKE_ANDROID_ARCH_ABI}")
target_compile_options(pebblelog PRIVATE -fno-exceptions -fno-rtti)
# Apply the project LOAD alignment to the 32-bit target too.
target_link_options(pebblelog PRIVATE "-Wl,-z,max-page-size=16384")
