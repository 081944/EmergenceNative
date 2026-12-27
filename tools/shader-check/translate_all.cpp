// Translates a title's stored shaders the way a device with given features would, without a GPU.
// Run by tools/shader_check.py. Usage: translate_all <title>.xsh <title>.fbo.vk.xpso <out dir> <keep 1 in n> [<title>.early.list]
// Features are those of the first Mali test device (Mali-G720, r44p1): no memory writes in the
// vertex stage, no clip or cull distances. Every vertex shader that exports is translated in its
// plain and its compute form, and every stored variant as stored. Modules are written to <out dir>
// for spirv-val: all forms of exporting shaders and one in n of the rest.
// The last line of current.txt names the shader being translated, for a crash.
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <map>
#include <memory>
#include <set>
#include <string>
#include <utility>
#include <vector>

#include <xxhash.h>

#include "gpu/xenos/pipeline/shader/spirv.h"
#include "gpu/xenos/pipeline/shader/spirv_translator.h"

using namespace rex;
using namespace rex::gpu;

int main(int argc, char** argv) {
  if (argc < 5) {
    return 2;
  }
  const std::filesystem::path out = argv[3];
  const int keep = std::atoi(argv[4]);
  SPIRVShaderTranslator::Features features(true);
  features.max_storage_buffer_range = 1u << 31;
  features.vertex_pipeline_stores_and_atomics = false;
  features.clip_distance = false;
  features.cull_distance = false;
  features.fragment_shader_sample_interlock = false;
  SPIRVShaderTranslator translator(features, true, true, false);

  std::map<u64, std::unique_ptr<SPIRVShader>> shaders;
  string::StringBuffer disassembly;
  std::ifstream xsh(argv[1], std::ios::binary);
  xsh.seekg(8);
  struct {
    u64 hash;
    u32 count_type;
  } __attribute__((packed)) header;
  std::vector<u32> dwords;
  while (xsh.read(reinterpret_cast<char*>(&header), sizeof(header))) {
    const u32 count = header.count_type & 0x7FFFFFFF;
    dwords.resize(count);
    if (!xsh.read(reinterpret_cast<char*>(dwords.data()), std::streamsize(count) * 4) ||
        XXH3_64bits(dwords.data(), size_t(count) * 4) != header.hash) {
      std::printf("stored shader file: bad entry after %zu shaders, the rest is left out\n",
                  shaders.size());
      break;
    }
    auto shader = std::make_unique<SPIRVShader>(
        header.count_type >> 31 ? xenos::ShaderType::kPixel : xenos::ShaderType::kVertex,
        header.hash, dwords.data(), dwords.size());
    shader->AnalyzeUcode(disassembly, {});
    shaders.emplace(header.hash, std::move(shader));
  }

  // The whole-game list of handed-over shaders, if there is one: only its exporting vertex
  // shaders are of interest here. Entries: kind 1 or 2 with (type, dword count) and the code,
  // kind 3 with two hashes.
  size_t listed = 0;
  if (argc > 5) {
    std::ifstream list(argv[5], std::ios::binary);
    u32 kind;
    while (list.read(reinterpret_cast<char*>(&kind), sizeof(kind))) {
      if (kind == 3) {
        list.seekg(16, std::ios::cur);
        continue;
      }
      u32 head[2];
      if ((kind != 1 && kind != 2) || !list.read(reinterpret_cast<char*>(head), sizeof(head)) ||
          !head[1] || head[1] > (1u << 20)) {
        std::printf("shader list: bad entry after %zu\n", listed);
        return 3;
      }
      dwords.resize(head[1]);
      list.read(reinterpret_cast<char*>(dwords.data()), std::streamsize(head[1]) * 4);
      ++listed;
      const u64 hash = XXH3_64bits(dwords.data(), dwords.size() * 4);
      if (kind == 2 || shaders.contains(hash)) {
        continue;
      }
      auto shader = std::make_unique<SPIRVShader>(xenos::ShaderType::kVertex, hash, dwords.data(),
                                                  dwords.size());
      shader->AnalyzeUcode(disassembly, {});
      if (shader->GetMemExportEMWritten()) {
        shaders.emplace(hash, std::move(shader));
      }
    }
    std::printf("%zu shaders in the whole-game list\n", listed);
  }
  std::set<std::pair<u64, u64>> wanted;
  size_t exporting = 0;
  std::set<std::pair<u64, u64>> export_forms;
  std::ifstream xpso(argv[2], std::ios::binary);
  xpso.seekg(12);
  constexpr size_t kStoredSize = 68;
  u64 stored[(kStoredSize + 7) / 8];
  size_t pipelines = 0;
  while (xpso.read(reinterpret_cast<char*>(stored), kStoredSize)) {
    if (XXH3_64bits(&stored[1], kStoredSize - 8) != stored[0]) {
      std::printf("stored pipeline file: bad entry after %zu\n", pipelines);
      return 3;
    }
    ++pipelines;
    wanted.emplace(stored[1], stored[2]);
    if (stored[3]) {
      wanted.emplace(stored[3], stored[4]);
    }
  }
  for (auto& [hash, shader] : shaders) {
    if (shader->GetType() != xenos::ShaderType::kVertex || !shader->GetMemExportEMWritten()) {
      continue;
    }
    ++exporting;
    for (Shader::HostVertexShaderType type : {Shader::HostVertexShaderType::kVertex,
                                              Shader::HostVertexShaderType::kMemExportCompute}) {
      const std::pair<u64, u64> form(
          hash, translator.GetDefaultVertexShaderModification(
                    shader->GetDynamicAddressableRegisterCount(64), type));
      wanted.insert(form);
      export_forms.insert(form);
    }
  }

  std::printf("%zu shaders (%zu vertex shaders export), %zu pipelines, %zu variants\n",
              shaders.size(), exporting, pipelines, wanted.size());
  std::fflush(stdout);
  std::FILE* current = std::fopen((out / "current.txt").string().c_str(), "wb");
  size_t done = 0, failed = 0, missing = 0, written = 0;
  for (const auto& [hash, modification] : wanted) {
    auto it = shaders.find(hash);
    if (it == shaders.end()) {
      ++missing;
      continue;
    }
    char name[64];
    std::snprintf(name, sizeof(name), "%016llX_%016llX", static_cast<unsigned long long>(hash),
                  static_cast<unsigned long long>(modification));
    std::rewind(current);
    std::fwrite(name, 1, std::strlen(name), current);
    std::fflush(current);
    SPIRVShader& shader = *it->second;
    Shader::Translation& translation = *shader.GetOrCreateTranslation(modification);
    if (!translator.TranslateAnalyzedShader(translation) || !translation.IsValid()) {
      std::printf("failed %s\n", name);
      ++failed;
      continue;
    }
    ++done;
    const bool exports = shader.GetMemExportEMWritten() != 0;
    if (exports || (keep && done % size_t(keep) == 0)) {
      const auto& code = translation.GetTranslatedBinary();
      const bool compute = export_forms.contains({hash, modification}) &&
                           SPIRVShaderTranslator::Modification(modification)
                                   .vertex.host_vertex_shader_type ==
                               Shader::HostVertexShaderType::kMemExportCompute;
      std::ofstream file(out / (std::string(compute ? "cs_" : exports ? "ex_" : "sh_") + name +
                                ".spv"),
                         std::ios::binary);
      file.write(reinterpret_cast<const char*>(code.data()), std::streamsize(code.size()));
      ++written;
    }
    shader.DestroyTranslation(modification);
  }
  std::fclose(current);
  std::printf("translated %zu, failed %zu, shader not stored %zu, written %zu\n", done, failed,
              missing, written);
  return failed ? 1 : 0;
}
