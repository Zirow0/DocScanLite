cmake_minimum_required(VERSION 3.16)
project(docscan_core LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(DOCSCAN_SOURCES docscan_grabcut.cpp)

if (ANDROID)
    list(APPEND DOCSCAN_SOURCES docscan_jni.cpp)
else()
    find_package(JNI)
    if (JNI_FOUND)
        list(APPEND DOCSCAN_SOURCES docscan_jni.cpp)
        message(STATUS "JNI found: building docscan_core with JVM JNI bridge")
    endif()
endif()

add_library(docscan_core SHARED ${DOCSCAN_SOURCES})
target_include_directories(docscan_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
if (NOT ANDROID AND JNI_FOUND)
    target_include_directories(docscan_core PRIVATE ${JNI_INCLUDE_DIRS})
endif()

target_compile_options(docscan_core PRIVATE -O3 -Wall -Wextra)
if (NOT ANDROID AND CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
    target_compile_options(docscan_core PRIVATE -march=native)
endif()
