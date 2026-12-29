# 引擎小测试：在普通 Linux 上编译安卓用的 librime（子模块 + patches/cyime-librime.patch）和 librime_jni 的几层，直接跑。
# 不需要 NDK、手机和词库。用法见同目录 run.sh。依赖用系统的开发包（Ubuntu 名字写在 run.sh 里）。
cmake_minimum_required(VERSION 3.20)
project(cyime_rime_jni_tests CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(JNI "${CMAKE_CURRENT_SOURCE_DIR}/../..")
set(CYIME_LIBRIME "" CACHE PATH "打过 cyime-librime.patch 的 librime 源码")
if(NOT EXISTS "${CYIME_LIBRIME}/src/rime_api.cc")
  message(FATAL_ERROR "没有 librime 源码：用 run.sh，或者设 -DCYIME_LIBRIME")
endif()
set(CYIME_OCTAGRAM "" CACHE PATH "打过 OctagramT9.patch 的 librime-octagram")
if(NOT EXISTS "${CYIME_OCTAGRAM}/src/octagram.cc")
  message(FATAL_ERROR "没有 librime-octagram 源码：用 run.sh，或者设 -DCYIME_OCTAGRAM")
endif()
find_package(PkgConfig REQUIRED)
pkg_check_modules(YAMLCPP REQUIRED IMPORTED_TARGET yaml-cpp)
pkg_check_modules(OPENCC REQUIRED IMPORTED_TARGET opencc)
find_package(Threads REQUIRED)
file(GLOB_RECURSE RIME_SOURCES "${CYIME_LIBRIME}/src/*.cc")
set(RIME_DATA_DIR rime-data)
configure_file("${CYIME_LIBRIME}/src/rime/build_config.h.in" generated/rime/build_config.h)
# 全拼、九键的翻译器一建就要用整句那一层（cyime_rime），没有模型时只读设置、不打分。
file(GLOB SENTENCE_SOURCES "${JNI}/cyime_rime/*.cc")
add_library(rime STATIC ${RIME_SOURCES} ${SENTENCE_SOURCES} "${JNI}/librime_jni/candidate_pins.cc"
  "${JNI}/librime-t9/src/t9_ngram_model.cc")
target_include_directories(rime PUBLIC "${CYIME_LIBRIME}/src" "${CYIME_LIBRIME}/include"
  "${CMAKE_CURRENT_BINARY_DIR}/generated" "${JNI}/cyime_rime" "${JNI}/cylm" "${JNI}/librime-t9/src" "${CYIME_OCTAGRAM}/src")
target_compile_options(rime PUBLIC -w)
target_compile_definitions(rime PUBLIC RIME_ENABLE_THREADING BOOST_DLL_USE_STD_FS RIME_VERSION="test" RIME_EXTRA_MODULES=)
# 九键（librime-t9）、CyLM 和 onnx 打分这里用不到，不编，链接时留空；真调到会立刻崩，不会假装通过。
target_link_libraries(rime PUBLIC PkgConfig::YAMLCPP PkgConfig::OPENCC boost_regex leveldb marisa Threads::Threads
  ${CMAKE_DL_LIBS} -Wl,--unresolved-symbols=ignore-all)
enable_testing()
foreach(name convert_bad_bytes_test emoji_limit_test fuzzy_rank_test mixed_word_rank_test number_before_test rest_of_keys_test sentence_block_test sentence_context_test shared_config_test text_before_test uniquifier_pins_test)
  add_executable(${name} ${name}.cc)
  target_link_libraries(${name} PRIVATE rime)
  add_test(NAME ${name} COMMAND ${name})
endforeach()
# 这几个自己建目录放用户词库，目录必须还不存在。
foreach(name candidate_learning_test given_name_test incognito_phrase_test learning_symmetry_test long_phrase_table_test portable_user_db_test
    repeated_letter_test touch_point_test words_in_a_row_test)
  add_executable(${name} ${name}.cc)
  target_link_libraries(${name} PRIVATE rime)
  add_test(NAME ${name} COMMAND sh -c "rm -rf work-${name} && ./${name} work-${name}")
endforeach()
# 语法模型导入、换掉、删掉、没下完：编打过 OctagramT9.patch 的那份。
add_executable(grammar_model_test grammar_model_test.cc "${CYIME_OCTAGRAM}/src/gram_db.cc"
  "${CYIME_OCTAGRAM}/src/gram_encoding.cc" "${CYIME_OCTAGRAM}/src/octagram.cc")
target_link_libraries(grammar_model_test PRIVATE rime)
add_test(NAME grammar_model_test COMMAND sh -c "rm -rf work-grammar && ./grammar_model_test work-grammar")
# 走法对照：以前会卡死，所以限时。
add_executable(spelling_path_test spelling_path_test.cc)
target_link_libraries(spelling_path_test PRIVATE rime)
add_test(NAME spelling_path_test COMMAND spelling_path_test)
set_tests_properties(spelling_path_test PROPERTIES TIMEOUT 30)

add_executable(initials_graph_test initials_graph_test.cc)
target_link_libraries(initials_graph_test PRIVATE rime)
add_test(NAME initials_graph_test COMMAND initials_graph_test)
