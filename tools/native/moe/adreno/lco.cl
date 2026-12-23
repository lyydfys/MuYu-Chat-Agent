// MiniCPM5 LES1 routed FFN. Dimension 1 selects the token. Original GGUF block_q3_K is
// hmask[32], qs[64], scales[12], d[2]. One subgroup owns an output row.
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#pragma OPENCL EXTENSION cl_khr_subgroups : enable

#pragma OPENCL EXTENSION cl_khr_subgroup_shuffle : enable
#define PLANE 450560u
#define STRIDE (3u*PLANE)
#define LANES 64
#define ROW __attribute__((reqd_work_group_size(LANES,1,1)))

// Only kernel commands are portable in a QCOM recording. Preserve byte
// offsets of the scheduler views, including nonzero offset tensors.
ROW kernel void transfer_row(global const uchar *src, ulong from,
                             global uchar *dst, ulong to) {
    size_t i=get_global_id(0);
    vstore4(vload4(i,(global const uint *)(src+from)),i,(global uint *)(dst+to));
}

ROW kernel void probe_width(global uint *width) {
    if (get_local_id(0)==0) *width=get_sub_group_size();
}

ROW kernel void router(global const float *x, global const float *w,
                       global float *prob) {
    uint row=get_group_id(1);
    x+=row*2048;
    prob+=row*160;
    uint lane=get_local_id(0), e=get_group_id(0);
    float4 acc=0;
    for(uint j=lane;j<512;j+=LANES)
        acc=fma(vload4(j,x),vload4(j,w+2048*e),acc);
    float z=sub_group_reduce_add(dot(acc,(float4)(1)));
    if(!lane) prob[e]=1.f/(1.f+exp(-z));
}

// Rank by biased score. The mixture uses unbiased probabilities, normalized
// before the expert scale. Resolve ties in ascending expert order.
__attribute__((reqd_work_group_size(160,1,1)))
kernel void select16(global const float *prob, global const float *bias,
                     global int *ids, global float *mix, float scale) {
    uint row=get_group_id(1);
    prob+=row*160;
    ids+=row*16;
    mix+=row*16;
    local float scores[160];
    local int winners[16];
    uint i=get_local_id(0);
    float v=prob[i]+bias[i];
    if (isnan(v)) v=-INFINITY;
    scores[i]=v;
    barrier(CLK_LOCAL_MEM_FENCE);
    uint rank=0;
    for(uint j=0;j<160;j++) rank+=(scores[j]>v || (scores[j]==v && j<i));
    if(rank<16) winners[rank]=i;
    barrier(CLK_LOCAL_MEM_FENCE);
    if(i<16) {
        float sum=0;
        for(int j=0;j<16;j++) sum+=prob[winners[j]];
        ids[i]=winners[i];
        mix[i]=scale*prob[winners[i]]/fmax(sum,6.103515625e-5f);
    }
}

inline float contribution(global const uchar *b, global const float *x,
                          uint col, uint start, uint groups) {
    const uchar4 mask=vload4(0,b+col);
    const float d=vload_half(0,(global const half *)(b+108));
    float sum=0;
    #pragma unroll
    for(uint k=start;k<start+groups;k++) {
        uint si=k*2+(col>>4);
        int sc=((b[96+(si&7)]>>((si>>3)*4))&15) |
               (((b[104+(si&3)]>>((si>>2)*2))&3)<<4);
        uchar4 q=vload4(0,b+32+col+32*(k>>2));
        uchar4 q3=((q>>(uchar)(2*(k&3))) & (uchar)3) | (((mask>>(uchar)k)&(uchar)1)<<(uchar)2);
        float4 vals=convert_float4(as_char4(q3-(uchar)4));
        sum+=(float)(sc-32)*dot(vals,vload4(0,x+32*k+col));
    }
    return sum*d;
}

#ifdef LCO_PAIR
// Each lane holds one four-value stripe. Shift packed bytes in parallel,
// then share the activation load between the two projections.
inline uint2 stripe_scales(global const uchar *b,uint side) {
    // Four packed bytes for each half. Bits 4..5 come from the last
    // four scale bytes. Each lane uses either the even or the odd scales.
    uint low=b[96+side] | ((uint)b[98+side]<<8) |
             ((uint)b[100+side]<<16) | ((uint)b[102+side]<<24);
    uint h=b[104+side], z=b[106+side];
    uint hi=(h | (z<<8) | (h<<14) | (z<<22));
    return (uint2)((low&0x0f0f0f0fu)|((hi&0x03030303u)<<4),
                   ((low>>4)&0x0f0f0f0fu)|((hi&0x30303030u)));
}
inline float4 unpack_stripe(uint low, uint high, uint k) {
    uint bits=(low>>(2*(k&3))) & 0x03030303u;
    uint sign=((~high>>k)&0x01010101u)*252u;
    return convert_float4(as_char4(bits|sign));
}
inline float packed_dot(global const uchar *p,global const float *x,uint col) {
    uint mask=as_uint(vload4(0,p+col));
    uint2 scales=stripe_scales(p,col>>4);
    float sum=0;
    #pragma unroll
    for(uint part=0;part<2;part++) {
        uint bits=as_uint(vload4(0,p+32+part*32+col));
        uint sc=part ? scales.y : scales.x;
        #pragma unroll
        for(uint j=0;j<4;j++) {
            uint k=4*part+j;
            float s=(float)((int)((sc>>(8*j))&63)-32);
            sum+=s*dot(unpack_stripe(bits,mask,k),vload4(0,x+32*k+col));
        }
    }
    return sum*vload_half(0,(global const half *)(p+108));
}
inline float2 dual_q3(global const uchar *g,global const float *x,uint col) {
    global const uchar *u=g+PLANE;
    uint gm=as_uint(vload4(0,g+col)), um=as_uint(vload4(0,u+col));
    uint2 gs=stripe_scales(g,col>>4), us=stripe_scales(u,col>>4);
    float2 sum=0;
    #pragma unroll
    for(uint part=0;part<2;part++) {
        uint offset=32+part*32+col;
        uint gl=as_uint(vload4(0,g+offset)), ul=as_uint(vload4(0,u+offset));
        #pragma unroll
        for(uint j=0;j<4;j++) {
            uint k=4*part+j;
            float4 v=vload4(0,x+32*k+col);
            sum.x+=(float)((int)(((part ? gs.y : gs.x)>>(8*j))&63)-32)*dot(unpack_stripe(gl,gm,k),v);
            sum.y+=(float)((int)(((part ? us.y : us.x)>>(8*j))&63)-32)*dot(unpack_stripe(ul,um,k),v);
        }
    }
    return sum*(float2)(vload_half(0,(global const half *)(g+108)),
                         vload_half(0,(global const half *)(u+108)));
}
#endif

ROW kernel void gate_up(global const uchar *w, global const float *x,
                        global const int *ids, global float *mid) {
    uint row=get_group_id(1);
    x+=row*2048;
    ids+=row*16;
    mid+=row*8192;
    uint i=get_group_id(0), lane=get_local_id(0);
    uint block=lane>>3, col=(lane&7)*4;
    global const uchar *p=w+ids[i/512]*STRIDE+((i%512)*8+block)*110;
#ifdef LCO_PAIR
    float2 pair=dual_q3(p,x+256*block,col);
    float a=sub_group_reduce_add(pair.x);
    float b=sub_group_reduce_add(pair.y);
#else
    float a=sub_group_reduce_add(contribution(p,x+256*block,col,0,8));
    float b=sub_group_reduce_add(contribution(p+PLANE,x+256*block,col,0,8));
#endif
    if(!lane) mid[i]=a*b/(1.f+exp(-a));
}

ROW kernel void down(global const uchar *w, global const float *mid,
                     global const int *ids, global const float *mix, global float *out) {
    uint row=get_group_id(1);
    mid+=row*8192;
    ids+=row*16;
    mix+=row*16;
    out+=row*32768;
    uint lane=get_local_id(0);
    uint i=get_group_id(0)*4+(lane>>4), j=i/2048;
    uint block=(lane>>3)&1, col=(lane&7)*4;
    global const uchar *p=w+ids[j]*STRIDE+2*PLANE+((i%2048)*2+block)*110;
#ifdef LCO_PAIR
    float v=packed_dot(p,mid+512*j+256*block,col);
#else
    float v=contribution(p,mid+512*j+256*block,col,0,8);
#endif
    v+=sub_group_shuffle_xor(v,8);
    v+=sub_group_shuffle_xor(v,4);
    v+=sub_group_shuffle_xor(v,2);
    v+=sub_group_shuffle_xor(v,1);
    if(!(lane&15)) out[i]=v*mix[j];
}

kernel void merge16(global const float *out, global float *result) {
    uint row=get_group_id(1);
    out+=row*32768;
    result+=row*2048;
    uint i=get_global_id(0);
    float sum=0;
    for(int j=0;j<16;j++) sum+=out[2048*j+i];
    result[i]=sum;
}

#ifdef LCO_MERGE
// One workgroup owns one output component across all 16 experts.
// Keep the original shuffle tree and the rank-ordered FP32 sum.
__attribute__((reqd_work_group_size(256,1,1)))
kernel void down_merge(global const uchar *w, global const float *mid,
                       global const int *ids, global const float *mix, global float *result) {
    local float partial[16];
    uint row=get_group_id(1), i=get_group_id(0), lane=get_local_id(0);
    uint j=lane>>4, block=(lane>>3)&1, col=(lane&7)*4;
    global const uchar *p=w+ids[row*16+j]*STRIDE+2*PLANE+(i*2+block)*110;
#ifdef LCO_PAIR
    float v=packed_dot(p,mid+row*8192+512*j+256*block,col);
#else
    float v=contribution(p,mid+row*8192+512*j+256*block,col,0,8);
#endif
    v+=sub_group_shuffle_xor(v,8);
    v+=sub_group_shuffle_xor(v,4);
    v+=sub_group_shuffle_xor(v,2);
    v+=sub_group_shuffle_xor(v,1);
    if(!(lane&15)) partial[j]=v*mix[row*16+j];
    barrier(CLK_LOCAL_MEM_FENCE);
    if(!lane) {
        float sum=0;
        for(uint k=0;k<16;k++) sum+=partial[k];
        result[row*2048+i]=sum;
    }
}
#endif

// Q6_K vocabulary projection. A row is eight original 210-byte blocks.
// Each group of eight lanes visits a block, four elements per lane and stripe.
ROW kernel void vocab_q6(global const uchar *weights, global const float *x,
                         global float *logits) {
    uint lane=get_local_id(0), row=get_group_id(0);
    uint block=lane>>3, col=(lane&7)*4;
    global const uchar *b=weights+(row*8+block)*210;
    float acc=0.f;
    #pragma unroll
    for(uint i=0;i<2;i++) {
        uchar4 hi=vload4(0,b+128+i*32+col);
        uchar4 a=vload4(0,b+i*64+col);
        uchar4 c=vload4(0,b+i*64+32+col);
        #pragma unroll
        for(uint j=0;j<4;j++) {
            uchar4 low=((j&1)?c:a)>>(uchar)((j>>1)*4);
            uchar4 q=(low&(uchar)15) | (((hi>>(uchar)(j*2))&(uchar)3)<<(uchar)4);
            float4 vals=convert_float4(as_char4(q-(uchar)32));
            char scale=as_char(b[192+i*8+j*2+(col>>4)]);
            acc+=(float)scale*dot(vals,vload4(0,x+block*256+i*128+j*32+col));
        }
    }
    float d=vload_half(0,(global const half *)(b+208));
    float logit=sub_group_reduce_add(d*acc);
    if(!lane) logits[row]=logit;
}

// Gather a token directly from a compact Q4_K row. Both offsets are in
// bytes and include the ggml tensor view offset within the parent buffer.
kernel void token_q4(global const uchar *weights, global const int *ids, ulong from,
                     global float *result, ulong to) {
    uint index=get_global_id(0), col=index%2048;
    uint token=ids[from/4+index/2048];
    if(token>=130560) { result[to/4+index]=0.f; return; }
    global const uchar *b=weights+(token*8+col/256)*144;
    uint j=(col/32)%8;
    global const uchar *s=b+4;
    uint sc=j<4 ? s[j]&63 : (s[j+4]&15)|((s[j-4]>>6)<<4);
    uint m=j<4 ? s[j+4]&63 : (s[j+4]>>4)|((s[j]>>6)<<4);
    uint quant=(b[16+(j/2)*32+(col%32)]>>((j%2)*4))&15;
    float d=vload_half(0,(global const half *)b);
    float dm=vload_half(1,(global const half *)b);
    result[to/4+index]=d*sc*quant-dm*m;
}
