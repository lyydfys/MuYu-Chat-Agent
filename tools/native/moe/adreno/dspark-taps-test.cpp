// Device regression for the five strided layer writes consumed by DSpark.
// A second pass overwrites rejected rows with new data, leaving all other
// positions (including the neighbouring feature slices) byte-identical.
#include "ggml-hexagon.h"
#include "ggml-alloc.h"
#include <array>
#include <cstdio>
#include <cstdlib>
#include <vector>

static void check(bool ok, const char *what) {
    if (!ok) { std::fprintf(stderr,"FAIL %s\n",what); std::exit(1); }
}
int main() {
    constexpr int dim=2048, taps=5, rows=512;
    auto reg=ggml_backend_hexagon_reg();
    check(reg && ggml_backend_reg_dev_count(reg),"no HTP");
    auto backend=ggml_backend_dev_init(ggml_backend_reg_dev_get(reg,0),nullptr);
    check(backend && ggml_backend_is_hexagon(backend),"backend");
    auto meta=ggml_init({1<<20,nullptr,true});
    auto bank=ggml_new_tensor_2d(meta,GGML_TYPE_F32,taps*dim,rows);
    auto mem=ggml_backend_alloc_ctx_tensors(meta,backend);
    check(mem,"feature buffer");
    std::vector<float> expected(rows*taps*dim,-1.f), got(expected.size());
    ggml_backend_tensor_set(bank,expected.data(),0,ggml_nbytes(bank));
    int pass=0;
    for(int n:{32,27,8,4,2,1,7,3,5,6}) {
        auto c=ggml_init({2<<20,nullptr,true});
        auto graph=ggml_new_graph(c);
        auto ids=ggml_new_tensor_1d(c,GGML_TYPE_I64,n);
        std::array<ggml_tensor*,taps> features{};
        for(int layer=0;layer<taps;layer++) {
            features[layer]=ggml_new_tensor_2d(c,GGML_TYPE_F32,dim,n);
            auto dst=ggml_view_2d(c,bank,dim,rows,bank->nb[1],layer*dim*sizeof(float));
            auto write=ggml_set_rows(c,dst,features[layer],ids);
            check(ggml_backend_supports_op(backend,write),"strided SET_ROWS");
            ggml_build_forward_expand(graph,write);
        }
        auto buf=ggml_backend_alloc_ctx_tensors(c,backend);
        check(buf,"inputs");
        std::vector<int64_t> indices(n);
        for(int i=0;i<n;i++) indices[i]=n-1-i+(pass%2?0:3);
        ggml_backend_tensor_set(ids,indices.data(),0,ggml_nbytes(ids));
        for(int layer=0;layer<taps;layer++) {
            std::vector<float> x(n*dim);
            for(int i=0;i<n;i++) for(int j=0;j<dim;j++) {
                float value=float(((pass*taps+layer)*32+i)*dim+j);
                x[i*dim+j]=value;
                expected[(indices[i]*taps+layer)*dim+j]=value;
            }
            ggml_backend_tensor_set(features[layer],x.data(),0,ggml_nbytes(features[layer]));
        }
        check(ggml_backend_graph_compute(backend,graph)==GGML_STATUS_SUCCESS,"compute");
        ggml_backend_tensor_get(bank,got.data(),0,ggml_nbytes(bank));
        check(expected==got,"five-tap position or stride mismatch");
        std::printf("PASS HTP taps=5 rows=%d pass=%d\n",n,++pass);
        ggml_backend_buffer_free(buf);
        ggml_free(c);
    }
    ggml_backend_buffer_free(mem);
    ggml_free(meta);
    ggml_backend_free(backend);
}
