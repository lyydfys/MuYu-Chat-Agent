#include <jni.h>
#include <android/log.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <thread>
#include <vector>

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace {

struct MappedAtxw {
  int fd = -1;
  void* mapped = MAP_FAILED;
  size_t size = 0;
};

inline float half_bits_to_float(uint16_t bits) noexcept {
#if defined(__aarch64__) || defined(__FLT16_MANT_DIG__)
  __fp16 h;
  std::memcpy(&h, &bits, sizeof(bits));
  return static_cast<float>(h);
#else
  const uint32_t sign = static_cast<uint32_t>(bits & 0x8000u) << 16;
  const uint32_t exp = (bits >> 10) & 0x1fu;
  const uint32_t mant = bits & 0x03ffu;
  uint32_t out_bits;
  if (exp == 0) {
    if (mant == 0) {
      out_bits = sign;
    } else {
      uint32_t m = mant;
      uint32_t e = 127 - 14;
      while ((m & 0x0400u) == 0) {
        m <<= 1;
        e -= 1;
      }
      out_bits = sign | (e << 23) | ((m & 0x03ffu) << 13);
    }
  } else if (exp == 31) {
    out_bits = sign | (0xffu << 23) | (mant << 13);
  } else {
    out_bits = sign | ((exp + 112u) << 23) | (mant << 13);
  }
  float result;
  std::memcpy(&result, &out_bits, sizeof(result));
  return result;
#endif
}

inline float dot_f16_f32(const uint16_t* row_ptr, const float* x_ptr, int cols) noexcept {
  int c = 0;
#if defined(__aarch64__)
  float32x4_t acc0 = vdupq_n_f32(0.0f);
  float32x4_t acc1 = vdupq_n_f32(0.0f);
  for (; c + 8 <= cols; c += 8) {
    const uint16x8_t h_u16 = vld1q_u16(row_ptr + c);
    const float16x8_t h = vreinterpretq_f16_u16(h_u16);
    const float32x4_t w0 = vcvt_f32_f16(vget_low_f16(h));
    const float32x4_t w1 = vcvt_f32_f16(vget_high_f16(h));
    const float32x4_t x0 = vld1q_f32(x_ptr + c);
    const float32x4_t x1 = vld1q_f32(x_ptr + c + 4);
    acc0 = vfmaq_f32(acc0, w0, x0);
    acc1 = vfmaq_f32(acc1, w1, x1);
  }
  float32x4_t acc = vaddq_f32(acc0, acc1);
  float sum = vaddvq_f32(acc);
#else
  float sum = 0.0f;
#endif
  for (; c < cols; ++c) {
    sum += half_bits_to_float(row_ptr[c]) * x_ptr[c];
  }
  return sum;
}

void compute_rows(
    const uint16_t* weights,
    const float* x,
    const float* bias,
    float* out,
    int cols,
    int row_start,
    int row_end) noexcept {
  for (int row = row_start; row < row_end; ++row) {
    const uint16_t* row_ptr = weights + static_cast<size_t>(row) * static_cast<size_t>(cols);
    const float init = bias != nullptr ? bias[row] : 0.0f;
    out[row] = init + dot_f16_f32(row_ptr, x, cols);
  }
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_muyuchat_core_mediatek_MediaTekNeuronJniBridge_nativeTextOpen(
    JNIEnv* env, jobject, jstring path_arg, jlong expected_size) {
  if (path_arg == nullptr || expected_size <= 0) return 0L;
  const char* chars = env->GetStringUTFChars(path_arg, nullptr);
  if (chars == nullptr) return 0L;
  const int fd = open(chars, O_RDONLY | O_CLOEXEC);
  env->ReleaseStringUTFChars(path_arg, chars);
  if (fd < 0) return 0L;

  struct stat st {};
  if (fstat(fd, &st) != 0 || st.st_size <= 0 || static_cast<jlong>(st.st_size) != expected_size) {
    close(fd);
    return 0L;
  }
  const size_t size = static_cast<size_t>(st.st_size);
  void* mapped = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
  if (mapped == MAP_FAILED) {
    close(fd);
    return 0L;
  }
  auto* ctx = new MappedAtxw{fd, mapped, size};
  return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_muyuchat_core_mediatek_MediaTekNeuronJniBridge_nativeTextClose(
    JNIEnv*, jobject, jlong handle) {
  if (handle == 0L) return;
  auto* ctx = reinterpret_cast<MappedAtxw*>(handle);
  if (ctx->mapped != MAP_FAILED) {
    munmap(ctx->mapped, ctx->size);
  }
  if (ctx->fd >= 0) {
    close(ctx->fd);
  }
  delete ctx;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_muyuchat_core_mediatek_MediaTekNeuronJniBridge_nativeTextLinear(
    JNIEnv* env,
    jobject,
    jlong handle,
    jlong byte_offset,
    jint rows,
    jint cols,
    jfloatArray x_array,
    jfloatArray bias_array,
    jfloatArray out_array) {
  if (handle == 0L || rows <= 0 || cols <= 0 || byte_offset < 0 ||
      x_array == nullptr || out_array == nullptr) {
    return JNI_FALSE;
  }
  auto* ctx = reinterpret_cast<MappedAtxw*>(handle);
  const uint64_t bytes_needed =
      static_cast<uint64_t>(rows) * static_cast<uint64_t>(cols) * sizeof(uint16_t);
  if (static_cast<uint64_t>(byte_offset) + bytes_needed > ctx->size) {
    return JNI_FALSE;
  }
  const jsize x_len = env->GetArrayLength(x_array);
  const jsize out_len = env->GetArrayLength(out_array);
  if (x_len != cols || out_len != rows) {
    return JNI_FALSE;
  }
  if (bias_array != nullptr && env->GetArrayLength(bias_array) != rows) {
    return JNI_FALSE;
  }

  std::vector<float> x_local(static_cast<size_t>(cols));
  env->GetFloatArrayRegion(x_array, 0, cols, x_local.data());
  std::vector<float> bias_local;
  const float* bias_ptr = nullptr;
  if (bias_array != nullptr) {
    bias_local.resize(static_cast<size_t>(rows));
    env->GetFloatArrayRegion(bias_array, 0, rows, bias_local.data());
    bias_ptr = bias_local.data();
  }
  std::vector<float> out_local(static_cast<size_t>(rows));

  const auto* weights = reinterpret_cast<const uint16_t*>(
      static_cast<const uint8_t*>(ctx->mapped) + static_cast<size_t>(byte_offset));

  const uint64_t work = static_cast<uint64_t>(rows) * static_cast<uint64_t>(cols);
  const unsigned hw = std::thread::hardware_concurrency();
  const int threads = (work >= 262144ULL && rows >= 64)
      ? static_cast<int>(std::min<unsigned>(6U, std::max<unsigned>(2U, hw == 0 ? 4U : hw)))
      : 1;

  if (threads <= 1) {
    compute_rows(weights, x_local.data(), bias_ptr, out_local.data(), cols, 0, rows);
  } else {
    std::vector<std::thread> workers;
    workers.reserve(static_cast<size_t>(threads - 1));
    const int chunk = (rows + threads - 1) / threads;
    for (int t = 1; t < threads; ++t) {
      const int start = t * chunk;
      if (start >= rows) break;
      const int end = std::min(rows, start + chunk);
      workers.emplace_back(
          compute_rows, weights, x_local.data(), bias_ptr, out_local.data(), cols, start, end);
    }
    compute_rows(weights, x_local.data(), bias_ptr, out_local.data(), cols, 0, std::min(rows, chunk));
    for (auto& w : workers) w.join();
  }

  env->SetFloatArrayRegion(out_array, 0, rows, out_local.data());
  return JNI_TRUE;
}
