#include "vk_loader.h"

#include <cstdio>
#include <cstring>
#include <dlfcn.h>

namespace qi21 {

#define LOAD_VK_GLOBAL(name) \
    do { \
        name = reinterpret_cast<PFN_##name>(vkGetInstanceProcAddr(VK_NULL_HANDLE, #name)); \
        if (!name) { fprintf(stderr, "[VkApi] missing global sym: %s\n", #name); return false; } \
    } while (0)

#define LOAD_VK_INST(inst, name) \
    do { \
        a.name = reinterpret_cast<PFN_##name>(a.vkGetInstanceProcAddr(inst, #name)); \
        if (!a.name) { fprintf(stderr, "[VkApi] missing inst sym: %s\n", #name); return false; } \
    } while (0)

bool VkApi::load() {
    if (lib) return true;
    const char* paths[] = {
        "libvulkan.so",
        "/system/lib64/libvulkan.so",
        "/vendor/lib64/libvulkan.so",
    };
    for (const char* p : paths) {
        lib = dlopen(p, RTLD_NOW | RTLD_LOCAL);
        if (lib) break;
    }
    if (!lib) {
        fprintf(stderr, "[VkApi] failed to dlopen libvulkan.so: %s\n", dlerror());
        return false;
    }
    vkGetInstanceProcAddr = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(lib, "vkGetInstanceProcAddr"));
    if (!vkGetInstanceProcAddr) {
        fprintf(stderr, "[VkApi] missing vkGetInstanceProcAddr\n");
        return false;
    }
    LOAD_VK_GLOBAL(vkCreateInstance);
    return true;
}

void VkApi::unload() {
    if (lib) {
        dlclose(lib);
        lib = nullptr;
    }
}

bool VkEnv::init(bool verbose) {
    if (!api.load()) return false;

    auto vkEnumInstVer = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
        api.vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
    uint32_t inst_ver = VK_API_VERSION_1_1;
    if (vkEnumInstVer) {
        uint32_t supported = 0;
        if (vkEnumInstVer(&supported) == VK_SUCCESS && supported >= VK_API_VERSION_1_3) {
            inst_ver = VK_API_VERSION_1_3;
        }
    }

    VkApplicationInfo app{};
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.pApplicationName = "libQwenImage21";
    app.applicationVersion = 1;
    app.apiVersion = inst_ver;

    VkInstanceCreateInfo ici{};
    ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ici.pApplicationInfo = &app;

    if (api.vkCreateInstance(&ici, nullptr, &instance) != VK_SUCCESS) {
        fprintf(stderr, "[VkEnv] vkCreateInstance failed\n");
        return false;
    }

    auto& a = api;
    LOAD_VK_INST(instance, vkDestroyInstance);
    LOAD_VK_INST(instance, vkEnumeratePhysicalDevices);
    LOAD_VK_INST(instance, vkGetPhysicalDeviceProperties);
    LOAD_VK_INST(instance, vkGetPhysicalDeviceMemoryProperties);
    LOAD_VK_INST(instance, vkGetPhysicalDeviceQueueFamilyProperties);
    LOAD_VK_INST(instance, vkCreateDevice);
    LOAD_VK_INST(instance, vkDestroyDevice);
    LOAD_VK_INST(instance, vkGetDeviceQueue);
    LOAD_VK_INST(instance, vkCreateBuffer);
    LOAD_VK_INST(instance, vkDestroyBuffer);
    LOAD_VK_INST(instance, vkGetBufferMemoryRequirements);
    LOAD_VK_INST(instance, vkAllocateMemory);
    LOAD_VK_INST(instance, vkFreeMemory);
    LOAD_VK_INST(instance, vkBindBufferMemory);
    LOAD_VK_INST(instance, vkMapMemory);
    LOAD_VK_INST(instance, vkUnmapMemory);
    LOAD_VK_INST(instance, vkCreateShaderModule);
    LOAD_VK_INST(instance, vkDestroyShaderModule);
    LOAD_VK_INST(instance, vkCreateDescriptorSetLayout);
    LOAD_VK_INST(instance, vkDestroyDescriptorSetLayout);
    LOAD_VK_INST(instance, vkCreatePipelineLayout);
    LOAD_VK_INST(instance, vkDestroyPipelineLayout);
    LOAD_VK_INST(instance, vkCreateComputePipelines);
    LOAD_VK_INST(instance, vkDestroyPipeline);
    LOAD_VK_INST(instance, vkCreateDescriptorPool);
    LOAD_VK_INST(instance, vkDestroyDescriptorPool);
    LOAD_VK_INST(instance, vkAllocateDescriptorSets);
    LOAD_VK_INST(instance, vkResetDescriptorPool);
    LOAD_VK_INST(instance, vkUpdateDescriptorSets);
    LOAD_VK_INST(instance, vkCreateCommandPool);
    LOAD_VK_INST(instance, vkDestroyCommandPool);
    LOAD_VK_INST(instance, vkAllocateCommandBuffers);
    LOAD_VK_INST(instance, vkFreeCommandBuffers);
    LOAD_VK_INST(instance, vkResetCommandBuffer);
    LOAD_VK_INST(instance, vkBeginCommandBuffer);
    LOAD_VK_INST(instance, vkEndCommandBuffer);
    LOAD_VK_INST(instance, vkCmdBindPipeline);
    LOAD_VK_INST(instance, vkCmdBindDescriptorSets);
    LOAD_VK_INST(instance, vkCmdPushConstants);
    LOAD_VK_INST(instance, vkCmdDispatch);
    LOAD_VK_INST(instance, vkCmdPipelineBarrier);
    LOAD_VK_INST(instance, vkCmdCopyBuffer);
    LOAD_VK_INST(instance, vkQueueSubmit);
    LOAD_VK_INST(instance, vkQueueWaitIdle);
    LOAD_VK_INST(instance, vkCreateFence);
    LOAD_VK_INST(instance, vkDestroyFence);
    LOAD_VK_INST(instance, vkWaitForFences);
    LOAD_VK_INST(instance, vkResetFences);

    uint32_t ndev = 0;
    api.vkEnumeratePhysicalDevices(instance, &ndev, nullptr);
    if (ndev == 0) {
        fprintf(stderr, "[VkEnv] no Vulkan physical devices\n");
        return false;
    }
    std::vector<VkPhysicalDevice> devs(ndev);
    api.vkEnumeratePhysicalDevices(instance, &ndev, devs.data());
    phys = devs[0];

    VkPhysicalDeviceProperties props{};
    api.vkGetPhysicalDeviceProperties(phys, &props);
    device_name = props.deviceName;
    api.vkGetPhysicalDeviceMemoryProperties(phys, &mem_props);

    uint32_t nqf = 0;
    api.vkGetPhysicalDeviceQueueFamilyProperties(phys, &nqf, nullptr);
    std::vector<VkQueueFamilyProperties> qfs(nqf);
    api.vkGetPhysicalDeviceQueueFamilyProperties(phys, &nqf, qfs.data());
    queue_family = UINT32_MAX;
    for (uint32_t i = 0; i < nqf; ++i) {
        if (qfs[i].queueFlags & VK_QUEUE_COMPUTE_BIT) {
            queue_family = i;
            break;
        }
    }
    if (queue_family == UINT32_MAX) {
        fprintf(stderr, "[VkEnv] no compute queue family\n");
        return false;
    }

    float prio = 1.0f;
    VkDeviceQueueCreateInfo qci{};
    qci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    qci.queueFamilyIndex = queue_family;
    qci.queueCount = 1;
    qci.pQueuePriorities = &prio;

    VkPhysicalDevice16BitStorageFeatures f16s{};
    f16s.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_16BIT_STORAGE_FEATURES;
    f16s.storageBuffer16BitAccess = VK_TRUE;

    VkPhysicalDeviceFloat16Int8FeaturesKHR f16a{};
    f16a.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FLOAT16_INT8_FEATURES_KHR;
    f16a.shaderFloat16 = VK_TRUE;
    f16s.pNext = &f16a;

    // Dynamically probe VK_KHR_shader_integer_dot_product (hardware DP4A OpSDot).
    // Strictly capability-driven: falls back cleanly to W4A16/FP16 when absent.
    has_idp = false;
    VkPhysicalDeviceShaderIntegerDotProductFeatures idp_feat{};
    idp_feat.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_INTEGER_DOT_PRODUCT_FEATURES;
    std::vector<const char*> dev_exts = {
        "VK_KHR_16bit_storage",
        "VK_KHR_shader_float16_int8",
    };
    if (inst_ver >= VK_API_VERSION_1_3) {
        auto vkEnumExt = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(
            api.vkGetInstanceProcAddr(instance, "vkEnumerateDeviceExtensionProperties"));
        auto vkGetProps2 = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(
            api.vkGetInstanceProcAddr(instance, "vkGetPhysicalDeviceProperties2"));
        auto vkGetFeats2 = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2>(
            api.vkGetInstanceProcAddr(instance, "vkGetPhysicalDeviceFeatures2"));
        if (vkEnumExt && vkGetProps2 && vkGetFeats2) {
            uint32_t next = 0;
            vkEnumExt(phys, nullptr, &next, nullptr);
            std::vector<VkExtensionProperties> ext_list(next);
            if (next > 0) vkEnumExt(phys, nullptr, &next, ext_list.data());
            bool ext_ok = false;
            for (const auto& e : ext_list) {
                if (strcmp(e.extensionName, "VK_KHR_shader_integer_dot_product") == 0) {
                    ext_ok = true;
                    break;
                }
            }
            if (ext_ok) {
                VkPhysicalDeviceShaderIntegerDotProductProperties idp_prop{};
                idp_prop.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_INTEGER_DOT_PRODUCT_PROPERTIES;
                VkPhysicalDeviceProperties2 p2{};
                p2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
                p2.pNext = &idp_prop;
                vkGetProps2(phys, &p2);

                VkPhysicalDeviceShaderIntegerDotProductFeatures q_idp{};
                q_idp.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_INTEGER_DOT_PRODUCT_FEATURES;
                VkPhysicalDeviceFeatures2 f2{};
                f2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
                f2.pNext = &q_idp;
                vkGetFeats2(phys, &f2);

                if (q_idp.shaderIntegerDotProduct &&
                    idp_prop.integerDotProduct4x8BitPackedSignedAccelerated &&
                    idp_prop.integerDotProductAccumulatingSaturating4x8BitPackedSignedAccelerated) {
                    has_idp = true;
                    idp_feat.shaderIntegerDotProduct = VK_TRUE;
                    f16a.pNext = &idp_feat;
                    dev_exts.push_back("VK_KHR_shader_integer_dot_product");
                }
            }
        }
    }

    has_uma_cached = hasExactMemType(
        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT |
        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
        VK_MEMORY_PROPERTY_HOST_COHERENT_BIT |
        VK_MEMORY_PROPERTY_HOST_CACHED_BIT);

    VkDeviceCreateInfo dci{};
    dci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    dci.pNext = &f16s;
    dci.queueCreateInfoCount = 1;
    dci.pQueueCreateInfos = &qci;
    dci.enabledExtensionCount = static_cast<uint32_t>(dev_exts.size());
    dci.ppEnabledExtensionNames = dev_exts.data();

    if (api.vkCreateDevice(phys, &dci, nullptr, &device) != VK_SUCCESS) {
        fprintf(stderr, "[VkEnv] vkCreateDevice (with fp16 exts) failed\n");
        return false;
    }
    api.vkGetDeviceQueue(device, queue_family, 0, &queue);

    VkCommandPoolCreateInfo cpci{};
    cpci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    cpci.queueFamilyIndex = queue_family;
    if (api.vkCreateCommandPool(device, &cpci, nullptr, &cmd_pool) != VK_SUCCESS) return false;

    VkCommandBufferAllocateInfo cbai{};
    cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbai.commandPool = cmd_pool;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    if (api.vkAllocateCommandBuffers(device, &cbai, &cmd) != VK_SUCCESS) return false;

    VkDescriptorPoolSize dps{};
    dps.type = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    dps.descriptorCount = 4096;
    VkDescriptorPoolCreateInfo dpci{};
    dpci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    dpci.maxSets = 1024;
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &dps;
    if (api.vkCreateDescriptorPool(device, &dpci, nullptr, &desc_pool) != VK_SUCCESS) return false;

    VkFenceCreateInfo fci{};
    fci.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    if (api.vkCreateFence(device, &fci, nullptr, &fence) != VK_SUCCESS) return false;

    if (verbose) {
        printf("[VkEnv] GPU: %s (Vulkan %u.%u.%u, idp=%d, uma_cached=%d)\n", device_name.c_str(),
               VK_VERSION_MAJOR(props.apiVersion), VK_VERSION_MINOR(props.apiVersion),
               VK_VERSION_PATCH(props.apiVersion), has_idp ? 1 : 0, has_uma_cached ? 1 : 0);
    }
    return true;
}

void VkEnv::destroy() {
    if (device) {
        if (fence) { api.vkDestroyFence(device, fence, nullptr); fence = VK_NULL_HANDLE; }
        if (desc_pool) { api.vkDestroyDescriptorPool(device, desc_pool, nullptr); desc_pool = VK_NULL_HANDLE; }
        if (cmd_pool) { api.vkDestroyCommandPool(device, cmd_pool, nullptr); cmd_pool = VK_NULL_HANDLE; cmd = VK_NULL_HANDLE; }
        api.vkDestroyDevice(device, nullptr);
        device = VK_NULL_HANDLE;
    }
    if (instance) {
        api.vkDestroyInstance(instance, nullptr);
        instance = VK_NULL_HANDLE;
    }
    phys = VK_NULL_HANDLE;
    queue = VK_NULL_HANDLE;
}

bool VkEnv::hasExactMemType(VkMemoryPropertyFlags req) const {
    for (uint32_t i = 0; i < mem_props.memoryTypeCount; ++i) {
        if ((mem_props.memoryTypes[i].propertyFlags & req) == req) {
            return true;
        }
    }
    return false;
}

uint32_t VkEnv::findMemType(uint32_t type_bits, VkMemoryPropertyFlags req) const {
    for (uint32_t i = 0; i < mem_props.memoryTypeCount; ++i) {
        if ((type_bits & (1u << i)) && ((mem_props.memoryTypes[i].propertyFlags & req) == req)) {
            return i;
        }
    }
    // Fallback: any matching bit
    for (uint32_t i = 0; i < mem_props.memoryTypeCount; ++i) {
        if (type_bits & (1u << i)) return i;
    }
    return UINT32_MAX;
}

bool VkEnv::createBuffer(VkDeviceSize size, VkBufferUsageFlags usage, VkMemoryPropertyFlags props, VkBufferObj& out) {
    out = {};
    VkBufferCreateInfo bci{};
    bci.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bci.size = size;
    bci.usage = usage;
    bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    if (api.vkCreateBuffer(device, &bci, nullptr, &out.buffer) != VK_SUCCESS) return false;

    VkMemoryRequirements req{};
    api.vkGetBufferMemoryRequirements(device, out.buffer, &req);
    uint32_t mt = findMemType(req.memoryTypeBits, props);
    if (mt == UINT32_MAX) {
        api.vkDestroyBuffer(device, out.buffer, nullptr);
        out.buffer = VK_NULL_HANDLE;
        return false;
    }
    VkMemoryAllocateInfo mai{};
    mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    mai.allocationSize = req.size;
    mai.memoryTypeIndex = mt;
    if (api.vkAllocateMemory(device, &mai, nullptr, &out.memory) != VK_SUCCESS) {
        api.vkDestroyBuffer(device, out.buffer, nullptr);
        out.buffer = VK_NULL_HANDLE;
        return false;
    }
    api.vkBindBufferMemory(device, out.buffer, out.memory, 0);
    out.size = size;
    if (props & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) {
        api.vkMapMemory(device, out.memory, 0, size, 0, &out.mapped);
    }
    return true;
}

void VkEnv::destroyBuffer(VkBufferObj& buf) {
    if (!device) return;
    if (buf.mapped && buf.memory) {
        api.vkUnmapMemory(device, buf.memory);
        buf.mapped = nullptr;
    }
    if (buf.buffer) { api.vkDestroyBuffer(device, buf.buffer, nullptr); buf.buffer = VK_NULL_HANDLE; }
    if (buf.memory) { api.vkFreeMemory(device, buf.memory, nullptr); buf.memory = VK_NULL_HANDLE; }
    buf.size = 0;
}

bool VkEnv::uploadBuffer(VkBufferObj& dst_device, const void* src, VkDeviceSize bytes, VkBufferObj* staging_reuse) {
    if (dst_device.mapped) {
        memcpy(dst_device.mapped, src, bytes);
        return true;
    }
    VkBufferObj tmp{};
    VkBufferObj* stg = staging_reuse;
    if (!stg || stg->size < bytes) {
        if (!createBuffer(bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                          VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, tmp)) {
            return false;
        }
        stg = &tmp;
    }
    memcpy(stg->mapped, src, bytes);
    if (!beginCmd()) { if (tmp.buffer) destroyBuffer(tmp); return false; }
    VkBufferCopy reg{0, 0, bytes};
    api.vkCmdCopyBuffer(cmd, stg->buffer, dst_device.buffer, 1, &reg);
    bool ok = submitAndWait();
    if (tmp.buffer) destroyBuffer(tmp);
    return ok;
}

bool VkEnv::downloadBuffer(const VkBufferObj& src_device, void* dst, VkDeviceSize bytes, VkBufferObj* staging_reuse) {
    if (src_device.mapped) {
        memcpy(dst, src_device.mapped, bytes);
        return true;
    }
    VkBufferObj tmp{};
    VkBufferObj* stg = staging_reuse;
    if (!stg || stg->size < bytes) {
        if (!createBuffer(bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                          VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, tmp)) {
            return false;
        }
        stg = &tmp;
    }
    if (!beginCmd()) { if (tmp.buffer) destroyBuffer(tmp); return false; }
    VkBufferCopy reg{0, 0, bytes};
    api.vkCmdCopyBuffer(cmd, src_device.buffer, stg->buffer, 1, &reg);
    bool ok = submitAndWait();
    if (ok) memcpy(dst, stg->mapped, bytes);
    if (tmp.buffer) destroyBuffer(tmp);
    return ok;
}

bool VkEnv::createPipe(const uint32_t* spv, size_t spv_bytes, uint32_t num_bindings, uint32_t push_bytes, VkPipe& out) {
    out = {};
    out.num_bindings = num_bindings;

    VkShaderModuleCreateInfo smci{};
    smci.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
    smci.codeSize = spv_bytes;
    smci.pCode = spv;
    VkShaderModule mod = VK_NULL_HANDLE;
    if (api.vkCreateShaderModule(device, &smci, nullptr, &mod) != VK_SUCCESS) return false;

    std::vector<VkDescriptorSetLayoutBinding> binds(num_bindings);
    for (uint32_t i = 0; i < num_bindings; ++i) {
        binds[i].binding = i;
        binds[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        binds[i].descriptorCount = 1;
        binds[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    }
    VkDescriptorSetLayoutCreateInfo dslci{};
    dslci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    dslci.bindingCount = num_bindings;
    dslci.pBindings = binds.data();
    if (api.vkCreateDescriptorSetLayout(device, &dslci, nullptr, &out.ds_layout) != VK_SUCCESS) {
        api.vkDestroyShaderModule(device, mod, nullptr);
        return false;
    }

    VkPushConstantRange pcr{VK_SHADER_STAGE_COMPUTE_BIT, 0, push_bytes};
    VkPipelineLayoutCreateInfo plci{};
    plci.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &out.ds_layout;
    plci.pushConstantRangeCount = push_bytes > 0 ? 1 : 0;
    plci.pPushConstantRanges = push_bytes > 0 ? &pcr : nullptr;
    if (api.vkCreatePipelineLayout(device, &plci, nullptr, &out.layout) != VK_SUCCESS) {
        api.vkDestroyShaderModule(device, mod, nullptr);
        return false;
    }

    VkComputePipelineCreateInfo cpci{};
    cpci.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
    cpci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    cpci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    cpci.stage.module = mod;
    cpci.stage.pName = "main";
    cpci.layout = out.layout;

    VkResult r = api.vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &cpci, nullptr, &out.pipeline);
    api.vkDestroyShaderModule(device, mod, nullptr);
    return r == VK_SUCCESS;
}

void VkEnv::destroyPipe(VkPipe& p) {
    if (!device) return;
    if (p.pipeline) { api.vkDestroyPipeline(device, p.pipeline, nullptr); p.pipeline = VK_NULL_HANDLE; }
    if (p.layout) { api.vkDestroyPipelineLayout(device, p.layout, nullptr); p.layout = VK_NULL_HANDLE; }
    if (p.ds_layout) { api.vkDestroyDescriptorSetLayout(device, p.ds_layout, nullptr); p.ds_layout = VK_NULL_HANDLE; }
}

bool VkEnv::beginCmd() {
    api.vkResetCommandBuffer(cmd, 0);
    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    return api.vkBeginCommandBuffer(cmd, &bi) == VK_SUCCESS;
}

bool VkEnv::submitAndWait() {
    if (api.vkEndCommandBuffer(cmd) != VK_SUCCESS) return false;
    api.vkResetFences(device, 1, &fence);
    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cmd;
    if (api.vkQueueSubmit(queue, 1, &si, fence) != VK_SUCCESS) return false;
    return api.vkWaitForFences(device, 1, &fence, VK_TRUE, UINT64_MAX) == VK_SUCCESS;
}

void VkEnv::barrierCompute() {
    VkMemoryBarrier mb{};
    mb.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
    mb.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    mb.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
    api.vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             0, 1, &mb, 0, nullptr, 0, nullptr);
}

VkDescriptorSet VkEnv::bindBuffers(const VkPipe& p, const VkBuffer* bufs, const VkDeviceSize* sizes) {
    VkDescriptorSetAllocateInfo dsai{};
    dsai.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
    dsai.descriptorPool = desc_pool;
    dsai.descriptorSetCount = 1;
    dsai.pSetLayouts = &p.ds_layout;
    VkDescriptorSet ds = VK_NULL_HANDLE;
    if (api.vkAllocateDescriptorSets(device, &dsai, &ds) != VK_SUCCESS) return VK_NULL_HANDLE;

    VkDescriptorBufferInfo dbis[8]{};
    VkWriteDescriptorSet writes[8]{};
    for (uint32_t i = 0; i < p.num_bindings; ++i) {
        dbis[i] = {bufs[i], 0, sizes[i]};
        writes[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        writes[i].dstSet = ds;
        writes[i].dstBinding = i;
        writes[i].descriptorCount = 1;
        writes[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        writes[i].pBufferInfo = &dbis[i];
    }
    api.vkUpdateDescriptorSets(device, p.num_bindings, writes, 0, nullptr);
    return ds;
}

}  // namespace qi21
