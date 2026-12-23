#pragma once
// CPU reference for independent MCA RenewalGRU. Only bounded, fixed layout data is read.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <random>
#include <stdexcept>
#include <vector>
#if defined(__AVX2__)
#include <immintrin.h>
#endif

namespace independent {
inline void need(bool ok, const char *message) {
    if (!ok) throw std::runtime_error(message);
}

using Array = std::vector<float>;

inline float dot(const float *a, const float *b, int n) {
    float sum = 0;
    int j = 0;
#if defined(__AVX2__)
    __m256 s0 = _mm256_setzero_ps(), s1 = s0;
    for (; j + 16 <= n; j += 16) {
        s0 = _mm256_fmadd_ps(_mm256_loadu_ps(a+j), _mm256_loadu_ps(b+j), s0);
        s1 = _mm256_fmadd_ps(_mm256_loadu_ps(a+j+8), _mm256_loadu_ps(b+j+8), s1);
    }
    float tmp[8];
    _mm256_storeu_ps(tmp, _mm256_add_ps(s0,s1));
    for (auto v : tmp) sum += v;
#endif
    for (; j<n; ++j) sum += a[j]*b[j];
    return sum;
}

inline Array dense(const Array &x, const Array &matrix, const Array &bias) {
    Array y = bias;
    need(x.size()*y.size()==matrix.size(), "bad matrix dimensions");
    for (size_t i=0; i<y.size(); ++i) y[i] += dot(x.data(),matrix.data()+i*x.size(),int(x.size()));
    return y;
}

inline Array normalize(const Array &x, const Array &weight, const Array &bias) {
    need(x.size()==weight.size() && x.size()==bias.size(), "bad norm dimensions");
    double mean=0., variance=0.;
    for (float a : x) mean+=a;
    mean/=x.size();
    for (float a : x) variance+=(a-mean)*(a-mean);
    float scale = float(1.0/std::sqrt(variance/x.size()+1.e-5));
    Array result(x.size());
    for (size_t i=0; i<x.size(); ++i) result[i]=(x[i]-float(mean))*scale*weight[i]+bias[i];
    return result;
}

inline float sigmoid(float x) { return 1.0f/(1.0f+std::exp(-x)); }

inline void gru(Array &state, const Array &input, const Array &hidden) {
    const size_t d=state.size();
    need(input.size()==3*d && hidden.size()==3*d, "GRU shape");
    for (size_t j=0; j<d; ++j) {
        const float reset=sigmoid(input[j]+hidden[j]);
        const float update=sigmoid(input[d+j]+hidden[d+j]);
        const float proposal=std::tanh(input[2*d+j]+reset*hidden[2*d+j]);
        state[j]=proposal+update*(state[j]-proposal);
    }
}

class Renewal {
public:
    static constexpr int features=10240, vocab=248320;
    static constexpr int min_rows=8192, max_rows=65536, min_emb=64, max_emb=256;
    static constexpr int min_dim=128, max_dim=512;
    int dim=0, emb=0;
    explicit Renewal(const char *file) {
        std::ifstream in(file,std::ios::binary);
        char magic[8];
        int32_t shape[5];
        need(bool(in.read(magic,8)) && !std::memcmp(magic,"MCARGU01",8), "unknown weights");
        need(bool(in.read(reinterpret_cast<char *>(shape),20)) && shape[0]==features &&
             shape[1]>=min_rows && shape[1]<=max_rows && shape[2]>=min_emb &&
             shape[2]<=max_emb && shape[3]>=min_dim && shape[3]<=max_dim &&
             shape[4]==vocab,"bad weight dimensions");
        rows=shape[1];
        emb=shape[2];
        dim=shape[3];
        local.assign(vocab,-1);
        global.resize(rows);
        need(bool(in.read(reinterpret_cast<char *>(global.data()),4*rows)), "incomplete vocabulary");
        for (int i=0; i<rows; ++i) {
            int token=global[i];
            need(token>=0 && token<vocab && (i==0 || token>global[i-1]),"bad vocabulary IDs");
            local[token]=i;
        }
        auto read=[&](size_t n) {
            Array a(n);
            need(bool(in.read(reinterpret_cast<char *>(a.data()),n*4)),"truncated weights");
            for (float v : a) need(std::isfinite(v) && std::abs(v)<1.e4f,"bad float");
            return a;
        };
        embedding=read((rows+1)*emb);
        fnw=read(features);
        fnb=read(features);
        cw=read(dim*features);
        cb=read(dim);
        iw=read(3*dim*emb);
        hw=read(3*dim*dim);
        ib=read(3*dim);
        hb=read(3*dim);
        nw=read(dim);
        nb=read(dim);
        ow=read(rows*dim);
        ob=read(rows);
        need(in.peek()==EOF && !in.bad(), "weights have trailing data");
    }

    void begin(const Array &x) {
        state=dense(normalize(x,fnw,fnb),cw,cb);
        for (auto &y : state) y=std::tanh(y);
    }

    Array step(int32_t token) {
        need(token>=0 && token<vocab && state.size()==dim,"invalid GRU step");
        const int index=local[token]>=0?local[token]:rows;
        auto start=embedding.begin()+index*emb;
        Array x(start,start+emb);
        gru(state,dense(x,iw,ib),dense(state,hw,hb));
        Array y=dense(normalize(state,nw,nb),ow,ob);
        for (float v : y) need(std::isfinite(v),"non-finite prediction");
        return y;
    }
    std::vector<int32_t> global;
    int rows=0;
private:
    std::vector<int> local;
    Array state,embedding,fnw,fnb,cw,cb,iw,hw,ib,hb,nw,nb,ow,ob;
};
} // namespace independent
