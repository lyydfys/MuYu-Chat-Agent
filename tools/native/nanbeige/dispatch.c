// Lab-only LiteRT 2.5.0 Dispatch adapter for the generic LiteRT-LM 0.21 NPU path.
// Forward all operations to the original SDK. Supply missing vendor TOML only.
#include <assert.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include "litert/vendors/c/litert_dispatch_api.h"
#include "litert/c/litert_options.h"
#include "litert/c/litert_opaque_options.h"

static LiteRtDispatchInterface_V1 adapter;
static const LiteRtDispatchInterface_V1 *vendor;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

static LiteRtStatus defaults(LiteRtOptions options) {
    LiteRtOpaqueOptions existing = NULL;
    LiteRtStatus status = LiteRtGetOpaqueOptions(options, &existing);
    if (status != kLiteRtStatusOk) return status;
    if (existing != NULL) {
        void *value = NULL;
        status = LiteRtFindOpaqueOptionsData(existing, "qualcomm", &value);
        if (status == kLiteRtStatusOk && value) return status;
        if (status != kLiteRtStatusErrorNotFound) return status;
    }
    char *text = strdup("htp_performance_mode = 2\n");
    if (!text) return kLiteRtStatusErrorRuntimeFailure;
    LiteRtOpaqueOptions local = NULL;
    status = LiteRtCreateOpaqueOptions("qualcomm", text, free, &local);
    if (status != kLiteRtStatusOk) {
        free(text);
        return status;
    }
    status = LiteRtAddOpaqueOptions(options, local);
    if (status != kLiteRtStatusOk) LiteRtDestroyOpaqueOptions(local);
    return status;
}

static LiteRtStatus configure(LiteRtDispatchInvocationContext ctx, LiteRtOptions options) {
    if (options) {
        LiteRtStatus status = defaults(options);
        if (status != kLiteRtStatusOk) return status;
    }
    return vendor->invocation_context_set_options(ctx, options);
}

static LiteRtStatus initialize(const LiteRtRuntimeContext *context, LiteRtEnvironment env,
                               LiteRtOptions options) {
    if (options) {
        LiteRtStatus status = defaults(options);
        if (status != kLiteRtStatusOk) return status;
    }
    return vendor->initialize(context, env, options);
}

LiteRtStatus LiteRtDispatchQueryInterface(LiteRtDispatchInterfaceId id,
                                          LiteRtApiVersion version, LiteRtInterface *out) {
    if (!out) return kLiteRtStatusErrorInvalidArgument;
    static LiteRtDispatchQueryInterfaceT query;
    pthread_mutex_lock(&lock);
    if (!query) {
        void *lib = dlopen("libNbQualcommBackend.so", RTLD_NOW | RTLD_LOCAL);
        if (lib) query = (LiteRtDispatchQueryInterfaceT)dlsym(lib, "LiteRtDispatchQueryInterface");
    }
    LiteRtStatus status = query ? query(id, version, out) : kLiteRtStatusErrorNotFound;
    if (status == kLiteRtStatusOk && id == kLiteRtInterfaceBasic) {
        const LiteRtDispatchInterface_V1 *basic = *out;
        if (!basic || basic->abi_header.major_version != 1 ||
            basic->abi_header.struct_size != sizeof(adapter) ||
            !basic->initialize || !basic->invocation_context_set_options) {
            status = kLiteRtStatusErrorUnsupported;
        } else if (!vendor) {
            vendor = basic;
            adapter = *basic;
            adapter.initialize = initialize;
            adapter.invocation_context_set_options = configure;
        }
        if (status == kLiteRtStatusOk) *out = &adapter;
    }
    pthread_mutex_unlock(&lock);
    return status;
}
