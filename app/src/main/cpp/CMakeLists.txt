cmake_minimum_required(VERSION 3.22)
project(asterioncwd C)

# The pinned Android NDK predates 16 KiB ELF alignment by default. Apply it
# to every APK-owned JNI library, including the optional native tokenizer.
function(nexus_align_load_segments target)
  target_link_options(${target} PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384")
endfunction()

add_library(asterioncwd SHARED asterion_cwd.c)
nexus_align_load_segments(asterioncwd)

# Host-only adapter to the admitted same-APK Files ABI, not an AAR replacement.
add_library(nexus_first_files SHARED nexus_first_files.c)
target_include_directories(nexus_first_files PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../vendor/asterion-format/native/include")
target_link_libraries(nexus_first_files PRIVATE dl)
nexus_align_load_segments(nexus_first_files)

# Prepared from an exact upstream revision by scripts/prepare_nexus_translation.py.
# Normal source-only debug builds remain possible; translation reports engine unavailable.
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/sentencepiece/CMakeLists.txt")
  enable_language(CXX)
  set(CMAKE_POSITION_INDEPENDENT_CODE ON)
  set(SPM_ENABLE_SHARED OFF CACHE BOOL "" FORCE)
  set(SPM_BUILD_TEST OFF CACHE BOOL "" FORCE)
  set(SPM_ENABLE_TCMALLOC OFF CACHE BOOL "" FORCE)
  set(SPM_USE_BUILTIN_PROTOBUF ON CACHE BOOL "" FORCE)
  add_subdirectory(third_party/sentencepiece sentencepiece-build EXCLUDE_FROM_ALL)
  if(ANDROID)
    find_library(NEXUS_ANDROID_LOG log REQUIRED)
    # Upstream Android CLI targets also link this static library.
    target_link_libraries(sentencepiece-static PUBLIC ${NEXUS_ANDROID_LOG})
  endif()
  add_library(nexus_sentencepiece SHARED nexus_sentencepiece.cpp)
  target_include_directories(nexus_sentencepiece PRIVATE third_party/sentencepiece/src)
  target_link_libraries(nexus_sentencepiece PRIVATE sentencepiece-static)
  nexus_align_load_segments(nexus_sentencepiece)
endif()
