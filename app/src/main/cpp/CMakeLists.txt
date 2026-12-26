cmake_minimum_required(VERSION 3.22.1)
project("reyzopatch" LANGUAGES C CXX)

add_library(
    reyzopatch
    SHARED
    reyzo_bspatch.cpp
    bzip2/blocksort.c
    bzip2/bzlib.c
    bzip2/compress.c
    bzip2/crctable.c
    bzip2/decompress.c
    bzip2/huffman.c
    bzip2/randtable.c
)

target_include_directories(reyzopatch PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/bzip2)
target_compile_definitions(reyzopatch PRIVATE _FILE_OFFSET_BITS=64 BZ_NO_STDIO=0)
target_compile_options(reyzopatch PRIVATE -O2)

find_library(log-lib log)
target_link_libraries(reyzopatch ${log-lib})
