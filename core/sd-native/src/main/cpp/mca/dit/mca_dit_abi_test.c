/* ABI guard test for libmca_dit.so: verifies struct_size and version checks reject stale/mismatched callers. */
#include <stdio.h>
#include <string.h>
#include <stdint.h>

#include "mca_dit_api_v1.h"

static int failures = 0;

static void check(const char* name, int condition, const char* detail) {
    printf("%s: %s%s%s\n", condition ? "PASS" : "FAIL", name,
           detail != NULL && detail[0] != '\0' ? " - " : "", detail != NULL ? detail : "");
    if (!condition) ++failures;
}

int main(void) {
    mca_dit_runtime_info_v1 info;
    memset(&info, 0, sizeof(info));
    info.struct_size = (uint32_t)sizeof(info);
    info.version = MCA_DIT_ABI_VERSION;
    int rc = mca_dit_probe_runtime_v1(&info);
    check("probe runtime v1", rc == MCA_DIT_ERR_NONE, info.probe_note);

    mca_dit_request_v1 req;
    memset(&req, 0, sizeof(req));
    req.struct_size = (uint32_t)sizeof(req);
    req.version = MCA_DIT_ABI_VERSION;
    req.width = 512;
    req.height = 512;
    req.steps = 4;
    req.batch_count = 1;

    mca_dit_result_v1 res;
    memset(&res, 0, sizeof(res));
    res.struct_size = (uint32_t)(sizeof(res) - 8);
    res.version = MCA_DIT_ABI_VERSION;
    rc = mca_dit_generate_v1(&req, &res);
    check("stale result rejected", rc == MCA_DIT_ERR_ABI_MISMATCH, "expected ABI mismatch");

    memset(&res, 0, sizeof(res));
    res.struct_size = (uint32_t)sizeof(res);
    res.version = MCA_DIT_ABI_VERSION;
    req.struct_size = (uint32_t)(sizeof(req) - 8);
    rc = mca_dit_generate_v1(&req, &res);
    check("stale request rejected", rc == MCA_DIT_ERR_ABI_MISMATCH, res.error);

    req.struct_size = (uint32_t)sizeof(req);
    req.version = MCA_DIT_ABI_VERSION + 1u;
    rc = mca_dit_generate_v1(&req, &res);
    check("version mismatch rejected", rc == MCA_DIT_ERR_ABI_MISMATCH, res.error);

    return failures == 0 ? 0 : 1;
}
