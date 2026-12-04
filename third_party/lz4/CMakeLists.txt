add_library(pebblelog_lz4 STATIC lz4.c)
target_include_directories(pebblelog_lz4 PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}")
set_target_properties(pebblelog_lz4 PROPERTIES POSITION_INDEPENDENT_CODE ON C_VISIBILITY_PRESET hidden)
