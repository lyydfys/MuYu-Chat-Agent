#include "scale_bank.hpp"
extern "C" {
#include "hash/sha256/sha256.h"
}
#include <cassert>
#include <fstream>
#include <iostream>
#include <iterator>

using Bank = mcaq::ScaleBank;
static Bank::Digest digest(const uint8_t *data, size_t size) {
    Bank::Digest result{};
    sha256_hash(result.data(), data, size);
    return result;
}

int main(int argc, char **argv) {
    assert(argc == 4);
    std::ifstream in(argv[1], std::ios::binary);
    std::vector<uint8_t> payload{std::istreambuf_iterator<char>(in), {}};
    assert(payload.size() && payload.size() <= Bank::limit*Bank::record && payload.size()%Bank::record == 0);
    std::ifstream original(argv[2], std::ios::binary);
    std::ifstream corrected(argv[3], std::ios::binary);
    std::vector<uint8_t> matrix(Bank::bytes);
    auto source = [&](unsigned, unsigned, unsigned) {
        original.read(reinterpret_cast<char*>(matrix.data()), Bank::bytes);
        assert(original);
        return matrix.data();
    };
    Bank bank;
    const auto trusted = digest(payload.data(),payload.size());
    auto reject = [&](bool rehash) {
        const auto sha = rehash ? digest(payload.data(),payload.size()) : trusted;
        original.seekg(0);
        assert(!bank.init(payload.data(),payload.size(),sha,digest,source));
        assert(!bank.active() && bank.count()==0);
    };
    payload[0] ^= 1;
    reject(false);
    payload[0] ^= 1;
    payload[3] = 1;
    reject(true);
    payload[3] = 0;
    payload[4] ^= 1;
    reject(true);
    payload[4] ^= 1;
    auto saved = payload[37];
    payload[37] = 0x7c;
    reject(true);
    payload[37] = saved;
    original.seekg(0);
    assert(bank.init(payload.data(),payload.size(),trusted,digest,source));
    assert(!bank.init(payload.data(),payload.size(),trusted,digest,source));
    assert(bank.lookup(40,0,0,matrix.data()) == matrix.data());
    size_t hits = 0;
    for (unsigned i=0;i<40*256*3;++i) hits += bank.lookup(i/768,(i/3)%256,i%3,nullptr) != nullptr;
    assert(hits == bank.count() && hits==payload.size()/Bank::record);
    for (size_t i=0;i<hits;++i) {
        const auto *key=payload.data()+i*Bank::record;
        const auto *got=bank.lookup(key[0],key[1],key[2],nullptr);
        corrected.read(reinterpret_cast<char*>(matrix.data()),Bank::bytes);
        assert(corrected && got && std::memcmp(got,matrix.data(),Bank::bytes)==0);
    }
    assert(corrected.peek()==EOF && original.peek()==EOF);
    std::cout << hits << " projections verified, 4 failures rejected, fallback verified\n";
}
