#include "renewal_reference_wide.hpp"
#include <iostream>

int main(int argc,char **argv) {
    if (argc!=4) return 2;
    using namespace independent;
    try {
        Renewal model(argv[1]);
        std::ifstream in(argv[2],std::ios::binary);
        need(!std::ifstream(argv[3],std::ios::binary),"existing output");
        std::ofstream out(argv[3],std::ios::binary);
        for (int i=0; i<4; ++i) {
            Array feat(Renewal::features);
            need(bool(in.read(reinterpret_cast<char *>(feat.data()),feat.size()*4)),"features");
            model.begin(feat);
            for (int j=0; j<5; ++j) {
                int32_t token;
                need(bool(in.read(reinterpret_cast<char *>(&token),4)),"token");
                auto y=model.step(token);
                out.write(reinterpret_cast<const char *>(y.data()),y.size()*4);
            }
        }
        out.close();
        need(out.good() && in.peek()==EOF,"roundtrip");
        return 0;
    } catch (const std::exception &err) {
        std::cerr << err.what() << '\n';
        return 1;
    }
}
