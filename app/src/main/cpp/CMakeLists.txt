# V32: DjVuLibre 3.5.30.1 (GPL v2 oder später, siehe djvulibre/COPYING) + JNI-Brücke → libdjvureader.so
# Android: über externalNativeBuild (NDK). Linux: dieselbe Bibliothek für die Robolectric-Tests (Gradle-Aufgabe hostDjvu).
cmake_minimum_required(VERSION 3.18)
project(djvureader CXX)

set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

file(GLOB DJVU_SRC ${CMAKE_CURRENT_SOURCE_DIR}/djvulibre/libdjvu/*.cpp)
add_library(djvureader SHARED bridge.cpp ${DJVU_SRC})
target_include_directories(djvureader PRIVATE cfg djvulibre/libdjvu)
target_compile_definitions(djvureader PRIVATE HAVE_CONFIG_H=1 NDEBUG=1)
target_compile_options(djvureader PRIVATE -O2 -fvisibility=hidden -fexceptions -frtti
  -Wno-deprecated-declarations -Wno-unused-parameter -Wno-unused-variable -Wno-unused-private-field
  -Wno-sign-compare -Wno-misleading-indentation -Wno-unused-but-set-variable -Wno-unknown-warning-option)
set_target_properties(djvureader PROPERTIES CXX_VISIBILITY_PRESET hidden)
# V48: keine Ordnernamen des Baurechners in der Bibliothek (Fehlermeldungen nennen die Quelldatei relativ)
target_compile_options(djvureader PRIVATE "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=.")

if(ANDROID)
  target_link_libraries(djvureader log)
  # 16-KB-Seiten (Android 15+)
  target_link_options(djvureader PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections")
else()
  find_package(JNI REQUIRED)
  target_include_directories(djvureader PRIVATE ${JNI_INCLUDE_DIRS})
  find_package(Threads REQUIRED)
  target_link_libraries(djvureader Threads::Threads)
endif()
