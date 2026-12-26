// Desktop GLSL -> SPIR-V (glslang) -> GLSL ES (SPIRV-Cross). GlslTranslator.kt prepares the source.
#include <jni.h>

#include <cstddef>
#include <cstring>
#include <exception>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

#include <SPIRV/GlslangToSpv.h>
#include <glslang/Public/ShaderLang.h>

#include "spirv_glsl.hpp"

namespace {

// The driver checks its own limits later, so these only have to be large enough.
TBuiltInResource generousLimits() {
    TBuiltInResource limits{};
    int values[offsetof(TBuiltInResource, limits) / sizeof(int)];
    for (int& value : values) value = 65536;
    std::memcpy(&limits, values, sizeof values);
    limits.maxDrawBuffers = 8;
    limits.minProgramTexelOffset = -8;
    limits.maxProgramTexelOffset = 7;
    std::memset(&limits.limits, 1, sizeof limits.limits);
    return limits;
}

std::vector<unsigned> toSpirv(const std::string& source, EShLanguage stage) {
    static const bool initialized = glslang::InitializeProcess();
    static const TBuiltInResource limits = generousLimits();
    if (!initialized) throw std::runtime_error("glslang did not start");
    const char* text = source.c_str();
    const auto messages = static_cast<EShMessages>(EShMsgSpvRules);
    glslang::TShader shader(stage);
    shader.setStrings(&text, 1);
    shader.setEnvInput(glslang::EShSourceGlsl, stage, glslang::EShClientOpenGL, 100);
    shader.setEnvClient(glslang::EShClientOpenGL, glslang::EShTargetOpenGL_450);
    shader.setEnvTarget(glslang::EShTargetSpv, glslang::EShTargetSpv_1_0);
    shader.setAutoMapLocations(true);
    shader.setAutoMapBindings(true);
    if (!shader.parse(&limits, 450, false, messages)) throw std::runtime_error(shader.getInfoLog());
    glslang::TProgram program;
    program.addShader(&shader);
    if (!program.link(messages) || !program.mapIO()) throw std::runtime_error(program.getInfoLog());
    std::vector<unsigned> spirv;
    glslang::GlslangToSpv(*program.getIntermediate(stage), spirv);
    return spirv;
}

std::string toEssl(std::vector<unsigned> spirv, int version, bool gatherOffsets) {
    using spirv_cross::CompilerGLSL;
    CompilerGLSL compiler(std::move(spirv));
    auto options = compiler.get_common_options();
    options.version = static_cast<uint32_t>(version);
    options.es = true;
    options.vulkan_semantics = false;
    options.fragment.default_float_precision = CompilerGLSL::Options::Highp;
    options.fragment.default_int_precision = CompilerGLSL::Options::Highp;
    compiler.set_common_options(options);
    if (gatherOffsets) compiler.require_extension("GL_EXT_gpu_shader5");

    // The runtime finds uniforms and samplers by name, and its vertex shader has no locations.
    // Images and blocks keep the bindings from the source.
    const auto resources = compiler.get_shader_resources();
    std::vector<std::pair<spirv_cross::ID, std::string>> names;
    const auto byName = [&](const spirv_cross::Resource& resource, bool dropBinding) {
        compiler.unset_decoration(resource.id, spv::DecorationLocation);
        if (dropBinding) compiler.unset_decoration(resource.id, spv::DecorationBinding);
        names.emplace_back(resource.id, resource.name);
    };
    for (const auto& resource : resources.gl_plain_uniforms) byName(resource, true);
    for (const auto& resource : resources.sampled_images) byName(resource, true);
    for (const auto& resource : resources.storage_images) byName(resource, false);
    for (const auto& resource : resources.stage_inputs) byName(resource, false);

    std::string result = compiler.compile();
    for (const auto& [id, name] : names) {
        if (compiler.get_name(id) != name) throw std::runtime_error("the name '" + name + "' cannot be kept");
    }
    return result;
}

}  // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_rinwave_media3_usershader_translator_NativeTranslator_translate(
    JNIEnv* env, jobject, jbyteArray source, jboolean compute, jint version) {
    std::string error;
    try {
        std::string text(static_cast<size_t>(env->GetArrayLength(source)), '\0');
        env->GetByteArrayRegion(source, 0, static_cast<jsize>(text.size()), reinterpret_cast<jbyte*>(text.data()));
        const bool gatherOffsets = text.find("textureGatherOffset") != std::string::npos;
        const std::string result =
            toEssl(toSpirv(text, compute ? EShLangCompute : EShLangFragment), version, gatherOffsets);
        jbyteArray bytes = env->NewByteArray(static_cast<jsize>(result.size()));
        if (bytes != nullptr) {
            env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(result.size()),
                                    reinterpret_cast<const jbyte*>(result.data()));
        }
        return bytes;
    } catch (const std::exception& failure) {
        error = failure.what();
    }
    // Logs quote the shader. NewStringUTF needs plain ASCII to be safe with any text.
    for (char& c : error) {
        if (static_cast<unsigned char>(c) >= 0x80) c = '?';
    }
    env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), error.c_str());
    return nullptr;
}
