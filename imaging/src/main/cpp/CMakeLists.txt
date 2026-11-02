cmake_minimum_required(VERSION 3.22.1)
project(waraqa_imaging CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(waraqa_imaging SHARED
    jni_bridge.cpp
    parallel.cpp
    warp.cpp
    illumination.cpp
    filters.cpp
    binarize.cpp
    auto_filter.cpp
    quad_fit.cpp
    quad_mask.cpp
    quad_classic.cpp
)

# Options sit on the target so they also win over AGP's Debug flags: connected tests measure the
# real optimised code, not an -O0 build.
target_compile_options(waraqa_imaging PRIVATE
    -O3 -DNDEBUG
    -fvisibility=hidden -fvisibility-inlines-hidden
    -ffunction-sections -fdata-sections
    -fno-exceptions -fno-rtti
    -fno-math-errno -fno-trapping-math
    -fomit-frame-pointer
    -Wall -Wextra
)

target_link_options(waraqa_imaging PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
    -Wl,--gc-sections
    -Wl,--exclude-libs,ALL
    -Wl,--icf=safe
    -Wl,-s
)

target_link_libraries(waraqa_imaging PRIVATE jnigraphics)
