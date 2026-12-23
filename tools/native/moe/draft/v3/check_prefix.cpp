// Verify all probability mass, including copied IDs outside the learned vocabulary.
#include "prefix_reference.hpp"
#include <iostream>

namespace {
using namespace independent;

void run(char **argv) {
    Prefix model(argv[1]);
    std::ifstream input(argv[2], std::ios::binary);
    need(bool(input) && !std::ifstream(argv[3]).good(), "checker fixture or result");
    std::ofstream result(argv[3], std::ios::binary);
    int32_t rows;
    need(bool(input.read(reinterpret_cast<char *>(&rows), 4)) && rows > 0 && rows <= 512,
         "bad checker row count");
    for (int i = 0; i < rows; ++i) {
        Array feature(Prefix::features);
        int32_t tokens[5], reset;
        need(bool(input.read(reinterpret_cast<char *>(&reset), 4)) &&
             bool(input.read(reinterpret_cast<char *>(feature.data()), 4 * feature.size())) &&
             bool(input.read(reinterpret_cast<char *>(tokens), sizeof(tokens))), "bad fixture row");
        if (reset) model.reset();
        model.append(feature, tokens[0]);
        for (int token : tokens) {
            const auto row = model.step(token, 0.6f);
            int32_t length = int32_t(row.size());
            result.write(reinterpret_cast<const char *>(&length), 4);
            for (auto &item : row) {
                result.write(reinterpret_cast<const char *>(&item.first), 4);
                result.write(reinterpret_cast<const char *>(&item.second), 4);
            }
        }
        need(bool(result), "bad checker result");
    }
    need(input.peek() == EOF, "trailing fixture");
    result.close();
    need(bool(result), "bad checker close");
}
} // namespace

int main(int argc, char **argv) {
    if (argc != 4) return 2;
    try {
        run(argv);
        return 0;
    } catch (const std::exception &error) {
        std::cerr << error.what() << std::endl;
        return 1;
    }
}
