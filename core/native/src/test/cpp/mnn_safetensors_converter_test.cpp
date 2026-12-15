#include "mca/mnn/mnn_safetensors_converter.hpp"

#include <MNN_generated.h>
#include <flatbuffers/flatbuffers.h>
#include <nlohmann/json.hpp>

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <memory>
#include <string>
#include <vector>

namespace {

namespace fs = std::filesystem;

void write_test_safetensors(
        const fs::path& path,
        const std::string& name_a,
        const std::vector<float>& vals_a,
        const std::vector<uint64_t>& shape_a,
        const std::string& tok_name,
        const std::vector<float>& tok_vals,
        const std::vector<uint64_t>& tok_shape) {
    const uint64_t bytes_a = vals_a.size() * sizeof(float);
    const uint64_t bytes_tok = tok_vals.size() * sizeof(float);
    nlohmann::json hdr = {
        {name_a, {{"dtype", "F32"}, {"shape", shape_a}, {"data_offsets", {0, bytes_a}}}},
        {tok_name, {{"dtype", "F32"}, {"shape", tok_shape}, {"data_offsets", {bytes_a, bytes_a + bytes_tok}}}}
    };
    std::string hdr_str = hdr.dump();
    while (hdr_str.size() % 8 != 0) hdr_str.push_back(' ');
    const uint64_t hdr_len = hdr_str.size();

    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(&hdr_len), 8);
    out.write(hdr_str.data(), static_cast<std::streamsize>(hdr_str.size()));
    out.write(reinterpret_cast<const char*>(vals_a.data()), static_cast<std::streamsize>(bytes_a));
    out.write(reinterpret_cast<const char*>(tok_vals.data()), static_cast<std::streamsize>(bytes_tok));
}

void write_synthetic_unet_mnn(const fs::path& path) {
    auto net = std::make_unique<MNN::NetT>();
    auto conv_op = std::make_unique<MNN::OpT>();
    conv_op->name = "conv_in";
    conv_op->type = MNN::OpType_Convolution;
    conv_op->inputIndexes = {0};
    conv_op->outputIndexes = {1};
    conv_op->main.type = MNN::OpParameter_Convolution2D;
    auto* conv = new MNN::Convolution2DT();
    conv->common.reset(new MNN::Convolution2DCommonT);
    conv->common->inputCount = 1;
    conv->common->outputCount = 2;
    conv->common->kernelX = 1;
    conv->common->kernelY = 1;
    conv->weight = std::vector<float>(2u, 0.0f);
    conv_op->main.value = conv;
    net->oplists.push_back(std::move(conv_op));

    flatbuffers::FlatBufferBuilder fbb(1024);
    auto offset = MNN::Net::Pack(fbb, net.get());
    MNN::FinishNetBuffer(fbb, offset);
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(fbb.GetBufferPointer()), static_cast<std::streamsize>(fbb.GetSize()));
}

void write_synthetic_clip_mnn(const fs::path& path) {
    auto net = std::make_unique<MNN::NetT>();

    auto make_ln = [](const char* name, int32_t in_idx, int32_t out_idx) {
        auto op = std::make_unique<MNN::OpT>();
        op->name = name;
        op->type = MNN::OpType_LayerNorm;
        op->inputIndexes = {in_idx};
        op->outputIndexes = {out_idx};
        op->main.type = MNN::OpParameter_LayerNorm;
        auto* ln = new MNN::LayerNormT();
        ln->axis = {2};
        ln->epsilon = 1e-5f;
        op->main.value = ln;
        return op;
    };

    net->oplists.push_back(make_ln("text_model.encoder.layers.10.norm", 0, 10));
    net->oplists.push_back(make_ln("text_model.encoder.layers.11.norm", 10, 11));
    net->oplists.push_back(make_ln("text_model.final_layer_norm", 11, 12));

    flatbuffers::FlatBufferBuilder fbb(1024);
    auto offset = MNN::Net::Pack(fbb, net.get());
    MNN::FinishNetBuffer(fbb, offset);
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(fbb.GetBufferPointer()), static_cast<std::streamsize>(fbb.GetSize()));
}

}  // namespace

int main() {
    // 1. Asymmetric INT8 block quantization accuracy
    std::vector<float> weights(64);
    for (size_t i = 0; i < 64; ++i) {
        weights[i] = static_cast<float>(static_cast<int>(i) - 32) * 0.1f;
    }
    std::vector<int8_t> q;
    std::vector<float> alpha;
    mca::mnn::quantize_mnn_int8_asymmetric_blocks(weights, 2u, 32u, &q, &alpha);
    assert(q.size() == 64u);
    assert(alpha.size() == 4u);  // 2 blocks * [min, scale]
    for (size_t i = 0; i < 64u; ++i) {
        const size_t b = i / 32u;
        const float dequant = alpha[b * 2u] + static_cast<float>(static_cast<int>(q[i]) + 128) * alpha[b * 2u + 1u];
        assert(std::abs(dequant - weights[i]) < 0.03f);
    }

    // 2. Full FlatBuffer + external headerless weight stream + CLIP Skip 2 + token_emb.bin export
    const fs::path root = fs::temp_directory_path() / "mca_mnn_st_converter_test";
    fs::remove_all(root);
    const fs::path tpl = root / "template";
    const fs::path out = root / "out";
    fs::create_directories(tpl);
    fs::create_directories(out);

    const fs::path st_path = root / "fused.safetensors";
    write_test_safetensors(
        st_path,
        "model.diffusion_model.conv_in.weight", {1.5f, -0.75f}, {2u, 1u, 1u, 1u},
        "cond_stage_model.transformer.text_model.embeddings.token_embedding.weight", {0.25f, 0.5f, -0.5f, 1.0f}, {2u, 2u});
    write_synthetic_unet_mnn(tpl / "unet.mnn");
    write_synthetic_clip_mnn(tpl / "clip_v2.mnn");

    const nlohmann::json req = {
        {"fusedSafeTensorsPath", st_path.string()},
        {"templateBundleDir", tpl.string()},
        {"outputDir", out.string()},
        {"quantBits", 8},
        {"clipSkip", 2}
    };
    const nlohmann::json resp = nlohmann::json::parse(
        mca::mnn::convert_safetensors_to_mnn_bundle_json(req.dump()));
    assert(resp.value("ok", false));
    assert(resp.value("updatedOps", 0) >= 1);
    assert(fs::exists(out / "unet.mnn"));
    assert(fs::exists(out / "unet.mnn.weight"));
    assert(fs::exists(out / "token_emb.bin"));

    // Verify packed unet.mnn points external=[0, weight_bytes, alpha_bytes, bias_bytes] cleanly
    std::ifstream uin(out / "unet.mnn", std::ios::binary | std::ios::ate);
    const auto ulen = static_cast<size_t>(uin.tellg());
    uin.seekg(0, std::ios::beg);
    std::vector<uint8_t> ubytes(ulen);
    uin.read(reinterpret_cast<char*>(ubytes.data()), static_cast<std::streamsize>(ulen));
    uin.close();
    auto unet_net = MNN::UnPackNet(ubytes.data());
    assert(unet_net && unet_net->oplists.size() == 1u);
    auto* conv = unet_net->oplists[0]->main.AsConvolution2D();
    assert(conv != nullptr && conv->weight.empty() && conv->external.size() == 4u);
    assert(conv->external[0] == 0);
    assert(conv->external[1] == 2);  // 2 int8 weights
    assert(conv->quanParameter && conv->quanParameter->type == 4);

    // Verify CLIP Skip 2 pruned layers.11 and wired final_layer_norm input directly to layers.10 output (10)
    std::ifstream cin(out / "clip_v2.mnn", std::ios::binary | std::ios::ate);
    const auto clen = static_cast<size_t>(cin.tellg());
    cin.seekg(0, std::ios::beg);
    std::vector<uint8_t> cbytes(clen);
    cin.read(reinterpret_cast<char*>(cbytes.data()), static_cast<std::streamsize>(clen));
    cin.close();
    auto clip_net = MNN::UnPackNet(cbytes.data());
    assert(clip_net && clip_net->oplists.size() == 2u);
    assert(clip_net->oplists[1]->inputIndexes.size() == 1u);
    assert(clip_net->oplists[1]->inputIndexes[0] == 10);

    std::error_code ec;
    fs::remove_all(root, ec);
    return 0;
}
