#include "mcaq_reader.hpp"
#include <iostream>
#include <iomanip>
#include <string>

int main(int argc, char **argv) try {
    mcaq::check(argc == 3, "expected overlay and base+teacher hex");
    mcaq::check(std::signbit(mcaq::scale(0x8000)) && mcaq::scale(1) == std::ldexp(1.f, -24)
                && mcaq::scale(0x7bff) == 65504.f, "invalid FP16 conversion");
    mcaq::Binding binding{};
    const std::string hex(argv[2]);
    mcaq::check(hex.size() == 2*binding.size() &&
                hex.find_first_not_of("0123456789abcdef") == std::string::npos, "invalid binding");
    for (size_t i = 0; i < binding.size(); ++i)
        binding[i] = uint8_t(std::stoul(hex.substr(i*2, 2), nullptr, 16));
    mcaq::Reader reader(argv[1], binding);
    mcaq::Expert packed;
    for (const auto &[key, entry] : reader.entries()) {
        mcaq::check(reader.load(key.first, key.second, packed), "missing expert");
        for (unsigned part = 0; part < 3; ++part) {
            const auto w = packed.decode(part);
            const auto digest = mcaq::hash(reinterpret_cast<const uint8_t *>(w.data()), w.size()*4);
            const size_t width = part == 2 ? 512 : 2048;
            std::vector<float> x(width);
            for (size_t i = 0; i < width; ++i) x[i] = (int(i % 29) - 14) / 16.0f;
            auto y = packed.project(part, x);
            for (size_t j = 0; j < y.size(); ++j) {
                float expected = 0;
                for (size_t i = 0; i < width; ++i) expected += x[i] * w[j*width+i];
                mcaq::check(std::isfinite(y[j]) && y[j] == expected, "projection mismatch");
            }
            std::cout << std::dec << key.first << ' ' << key.second << ' ' << part << ' ';
            for (auto b : digest) std::cout << std::hex << std::setw(2) << std::setfill('0') << unsigned(b);
            std::cout << '\n';
        }
    }
    return 0;
} catch (const std::exception &e) {
    std::cerr << e.what() << '\n';
    return 1;
}
