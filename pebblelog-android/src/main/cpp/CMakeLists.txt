cmake_minimum_required(VERSION 3.22.1)
project(pebblelog LANGUAGES C CXX)
add_subdirectory("${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/lz4" lz4)

add_library(pebblelog SHARED native_bridge.cpp crypto_jni.cpp native_smoke.cpp utf8.cpp writer_queue.cpp format.cpp
    segment_store.cpp recovery.cpp retention.cpp storage_budget.cpp engine.cpp segment_reader_jni.cpp policy.cpp policy_jni.cpp public_log.cpp liblog_hook.cpp)
target_include_directories(pebblelog PUBLIC include)
target_link_options(pebblelog PRIVATE "-Wl,--exclude-libs,ALL")
target_link_libraries(pebblelog PRIVATE dl log pebblelog_lz4)
option(PEBBLELOG_CONTRACT_TEST "Build the instrumentation capture queue" OFF)
if(PEBBLELOG_CONTRACT_TEST)
    target_sources(pebblelog PRIVATE ../../contract/cpp/contract_receiver.cpp)
    target_include_directories(pebblelog PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}")
    target_compile_definitions(pebblelog PRIVATE PEBBLELOG_CONTRACT_TEST)
endif()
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

if(PEBBLELOG_SYMBOL_DIR)
    get_filename_component(repo_root "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
    target_compile_options(pebblelog PRIVATE "-fdebug-prefix-map=${repo_root}=.")
    set(symbol_dir "${PEBBLELOG_SYMBOL_DIR}/${ANDROID_ABI}")
    add_custom_command(TARGET pebblelog POST_BUILD
        COMMAND "${CMAKE_COMMAND}" -E make_directory "${symbol_dir}"
        COMMAND "${CMAKE_COMMAND}" -E copy "$<TARGET_FILE:pebblelog>" "${symbol_dir}/libpebblelog.so"
        COMMAND "${CMAKE_STRIP}" --strip-unneeded "$<TARGET_FILE:pebblelog>"
        BYPRODUCTS "${symbol_dir}/libpebblelog.so"
        VERBATIM)
endif()
