#include <arm_neon.h>
#include <jni.h>
#include <stdint.h>

// Every row comes from a committed branch. Reject overflow and NaNs before reuse.
JNIEXPORT jboolean JNICALL Java_TargetKV_pack(JNIEnv *env, jclass cls, jfloatArray input,
        jshortArray storage, jint pos, jintArray indices) {
    jint idx[8];
    int count = (*env)->GetArrayLength(env, indices);
    if (count < 1 || count > 8 || pos < 0 || pos > 128-count ||
        (*env)->GetArrayLength(env,input) != 8192 ||
        (*env)->GetArrayLength(env,storage) != 131072) return JNI_FALSE;
    (*env)->GetIntArrayRegion(env,indices,0,count,idx);
    for (int j=0;j<count;j++) if ((unsigned)idx[j]>=8) return JNI_FALSE;
    float *in=(*env)->GetPrimitiveArrayCritical(env,input,NULL);
    if (!in) return JNI_FALSE;
    uint16_t *out=(*env)->GetPrimitiveArrayCritical(env,storage,NULL);
    uint16x4_t peak=vdup_n_u16(0);
    if (out) {
        for (int h=0;h<8;h++) for (int r=0;r<count;r++) {
            const float *src=in+(h*8+idx[r])*128;
            uint16_t *dst=out+(h*128+pos+r)*128;
            for (int j=0;j<128;j+=4) {
                uint16x4_t v=vreinterpret_u16_f16(vcvt_f16_f32(vld1q_f32(src+j)));
                peak=vmax_u16(peak,vand_u16(v,vdup_n_u16(0x7fff)));
                vst1_u16(dst+j,v);
            }
        }
        (*env)->ReleasePrimitiveArrayCritical(env,storage,out,0);
    }
    (*env)->ReleasePrimitiveArrayCritical(env,input,in,JNI_ABORT);
    return out && vmaxv_u16(peak)<0x7c00;
}

JNIEXPORT void JNICALL Java_TargetKV_unpack(JNIEnv *env, jclass cls, jshortArray storage,
        jfloatArray output, jint length) {
    if (length<0 || length>128 || (*env)->GetArrayLength(env,storage)!=131072 ||
            (*env)->GetArrayLength(env,output)!=131072) {
        (*env)->ThrowNew(env,(*env)->FindClass(env,"java/lang/IllegalArgumentException"),"KV dimensions");
        return;
    }
    uint16_t *in=(*env)->GetPrimitiveArrayCritical(env,storage,NULL);
    if (!in) return;
    float *out=(*env)->GetPrimitiveArrayCritical(env,output,NULL);
    if (out) {
        for (int h=0;h<8;h++) for (int j=h*16384;j<h*16384+length*128;j+=8) {
            uint16x8_t v=vld1q_u16(in+j);
            vst1q_f32(out+j,vcvt_f32_f16(vreinterpret_f16_u16(vget_low_u16(v))));
            vst1q_f32(out+j+4,vcvt_f32_f16(vreinterpret_f16_u16(vget_high_u16(v))));
        }
        (*env)->ReleasePrimitiveArrayCritical(env,output,out,0);
    }
    (*env)->ReleasePrimitiveArrayCritical(env,storage,in,JNI_ABORT);
}
