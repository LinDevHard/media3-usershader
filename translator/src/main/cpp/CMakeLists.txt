cmake_minimum_required(VERSION 3.22)
project(usershader_translator CXX)

# glslang 11.11 comes with the NDK, so the NDK version in build.gradle.kts also pins it.
set(GLSLANG "${ANDROID_NDK}/sources/third_party/shaderc/third_party/glslang")
if(NOT EXISTS "${GLSLANG}/glslang/Public/ShaderLang.h")
  message(FATAL_ERROR "NDK ${ANDROID_NDK_REVISION} does not contain the glslang sources")
endif()
file(GLOB_RECURSE GLSLANG_FRONT_END
  "${GLSLANG}/glslang/MachineIndependent/*.cpp" "${GLSLANG}/glslang/GenericCodeGen/*.cpp")

add_library(usershader_translator SHARED
  translator.cpp
  ${GLSLANG_FRONT_END}
  "${GLSLANG}/glslang/OSDependent/Unix/ossource.cpp"
  "${GLSLANG}/OGLCompilersDLL/InitializeDll.cpp"
  "${GLSLANG}/SPIRV/GlslangToSpv.cpp"
  "${GLSLANG}/SPIRV/InReadableOrder.cpp"
  "${GLSLANG}/SPIRV/Logger.cpp"
  "${GLSLANG}/SPIRV/SpvBuilder.cpp"
  "${GLSLANG}/SPIRV/SpvPostProcess.cpp"
  "${GLSLANG}/SPIRV/SpvTools.cpp"
  "${GLSLANG}/SPIRV/disassemble.cpp"
  "${GLSLANG}/SPIRV/doc.cpp"
  third_party/spirv-cross/spirv_cfg.cpp
  third_party/spirv-cross/spirv_cross.cpp
  third_party/spirv-cross/spirv_cross_parsed_ir.cpp
  third_party/spirv-cross/spirv_glsl.cpp
  third_party/spirv-cross/spirv_parser.cpp)

target_include_directories(usershader_translator SYSTEM PRIVATE
  "${GLSLANG}" "${GLSLANG}/glslang/OSDependent/Unix" glslang-build-info third_party/spirv-cross)
target_compile_features(usershader_translator PRIVATE cxx_std_17)
# Size matters more than speed here. Asserts would end the app on a shader glslang dislikes.
target_compile_options(usershader_translator PRIVATE
  -Oz -flto -fvisibility=hidden -ffunction-sections -fdata-sections -w)
target_compile_definitions(usershader_translator PRIVATE GLSLANG_OSINCLUDE_UNIX NDEBUG)
target_link_options(usershader_translator PRIVATE
  -Oz -flto -Wl,--gc-sections -Wl,--icf=safe -Wl,--exclude-libs,ALL)
