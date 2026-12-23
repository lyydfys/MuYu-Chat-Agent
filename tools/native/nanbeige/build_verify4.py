"""Generate isolated HTP sources for a four-row Q4_K verification experiment."""
import shutil
import sys
from pathlib import Path

kernel = """
// Decode each weight tile once across four verification positions.
static void verify4(uint32_t n, uint8_t *dst, const void *weight,
                    const uint8_t *act, size_t stride, uint32_t rows,
                    const void *scale, hvx_tiled_store_row_fn_t store) {
    static int reported;
    if (!__atomic_load_n(&reported, __ATOMIC_RELAXED) &&
        !__atomic_exchange_n(&reported, 1, __ATOMIC_RELAXED))
        FARF(ERROR, "NB_VERIFY4_HVX active k=%u", n);
    HVX_Vector total[4];
    const HVX_Vector mask = Q6_Vb_vsplat_R(15);
    #pragma unroll
    for (int j=0; j<4; j++) total[j]=Q6_V_vzero();
    for (uint32_t t=0; t<n/32; t++) {
        const HVX_Vector *w=(const HVX_Vector *)weight + 5*t;
        HVX_Vector dot[4];
        #pragma unroll
        for (int j=0; j<4; j++) dot[j]=Q6_V_vzero();
        #pragma unroll
        for (int i=0; i<4; i++) {
            HVX_Vector lo=Q6_V_vand_VV(w[i],mask);
            HVX_Vector hi=Q6_Vub_vlsr_VubR(w[i],4);
            #pragma unroll
            for (int j=0; j<4; j++) {
                const HVX_Vector *a=(const HVX_Vector *)(act+j*stride)+10*t;
                dot[j]=Q6_Vw_vrmpyacc_VwVbVb(dot[j],lo,a[2*i]);
                dot[j]=Q6_Vw_vrmpyacc_VwVbVb(dot[j],hi,a[2*i+1]);
            }
        }
        HVX_VectorPair so=Q6_W_vdeal_VVR(w[4],w[4],-2);
        #pragma unroll
        for (int j=0; j<4; j++) {
            const HVX_Vector *a=(const HVX_Vector *)(act+j*stride)+10*t;
            HVX_Vector m=hvx_vec_mul_f16_f16_to_f32_lower32(Q6_V_lo_W(so),a[8]);
            HVX_Vector b=hvx_vec_mul_f16_f16_to_f32_lower32(Q6_V_hi_W(so),a[9]);
            HVX_Vector v=hvx_vec_mul_f32_f32(Q6_Vsf_equals_Vw(dot[j]),m);
            total[j]=hvx_vec_add_f32_f32(total[j],hvx_vec_add_f32_f32(v,b));
        }
    }
    for (int j=0; j<4; j++) store(dst+128*j,rows,total[j],scale);
}
"""

def generate(root):
    root.mkdir(parents=True, exist_ok=False)
    src = Path("third_party/llama.cpp/ggml")
    dst = root/"third_party/llama.cpp/ggml"
    shutil.copytree(src, dst, ignore=shutil.ignore_patterns("build", ".git"))
    script = Path("tools/native/moe/build-htp.sh")
    (root/script.parent).mkdir(parents=True)
    shutil.copyfile(script, root/script)
    file = dst/"src/ggml-hexagon/htp/matmul-hvx.c"
    code = file.read_text()
    anchor = "struct htp_mm_context {"
    assert code.count(anchor) == 1
    code = code.replace(anchor, kernel + "\n" + anchor)
    for off, store in [("", "store_row"), ("chunk_m_offset + ", "mmctx->store_row")]:
        anchor = ("                for (; r + 1 < m_cnt; r += 2) {\n"
                  "                    const uint8_t * restrict act_col0 = (const uint8_t *) (act_data + ("
                  + off + "m0 + r + 0) * act_stride);")
        if code.count(anchor) != 1:
            # Source formatting differs between the two tiled paths.
            lines = anchor.splitlines()
            compact = lines[0].strip() + "\n" + lines[1].strip()
            matches = [code.find(compact)]
            if matches[0] < 0:
                raise RuntimeError(f"fusion anchor missing {off!r}")
            start = code.rfind("\n", 0, matches[0]) + 1
            end = code.find("\n", matches[0] + len(compact))
            anchor = code[start:end]
        code = code.replace(anchor, f"""                    if (m_cnt >= 4 && m_cnt <= 8 &&
                        mmctx->vec_dot_32x2 == tiled_vec_dot_q4_1_32x2) {{
                        for (; r + 3 < m_cnt; r += 4)
                            verify4(ne10, (uint8_t *)vtcm_dst_ptr + r*128, w_tile,
                                    (const uint8_t *)(act_data + ({off}m0+r)*act_stride),
                                    act_stride, valid_rows, w_scale_ptr, {store});
                    }}
""" + anchor)
    file.write_text(code, newline="\n")

if __name__ == "__main__":
    generate(Path(sys.argv[1]))
