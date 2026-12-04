/* WFG adapter for the Wayland compositor's Vulkan device. */
#include "framegen_engine.h"
#include "framegen_bridge.h"

#include "vk_dispatch.h"
#include "vkr_dis.h"

#include <string.h>

#define WFG_DEFAULT_FLOW_MIN_SIDE 180u

static VkPhysicalDevice g_pd;
static VkDevice g_dev;
static VkrDis *g_dis;
static int g_probe_ok;
static int g_caps_ok;
static int g_chain_ok;
static int g_chain_failed;
static const char *g_reason = "WFG has not been probed";

static VkPhysicalDeviceFeatures2 g_enable_features;
static uint32_t g_flow_min_side = WFG_DEFAULT_FLOW_MIN_SIDE;
static uint32_t g_target_fps;
static float g_refresh_hz;
static VkImage g_source;

static PFN_vkGetPhysicalDeviceFeatures2 get_features2(PFN_vkGetInstanceProcAddr gipa,
                                                        VkInstance inst) {
    PFN_vkVoidFunction proc = gipa(inst, "vkGetPhysicalDeviceFeatures2");
    if (!proc) proc = gipa(inst, "vkGetPhysicalDeviceFeatures2KHR");
    return (PFN_vkGetPhysicalDeviceFeatures2)proc;
}

static int supports_format(PFN_vkGetPhysicalDeviceFormatProperties get_format_properties,
                           VkPhysicalDevice pd, VkFormat format, VkFormatFeatureFlags required) {
    VkFormatProperties props;
    memset(&props, 0, sizeof(props));
    get_format_properties(pd, format, &props);
    return (props.optimalTilingFeatures & required) == required;
}

static int probe_storage_formats(PFN_vkGetPhysicalDeviceFormatProperties get_format_properties,
                                 VkPhysicalDevice pd, VkFormat ring_fmt) {
    const VkFormatFeatureFlags storage = VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT;
    const VkFormatFeatureFlags ring_required = storage | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
                                                VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT |
                                                VK_FORMAT_FEATURE_TRANSFER_SRC_BIT |
                                                VK_FORMAT_FEATURE_TRANSFER_DST_BIT |
                                                VK_FORMAT_FEATURE_BLIT_SRC_BIT |
                                                VK_FORMAT_FEATURE_BLIT_DST_BIT;
    if (!supports_format(get_format_properties, pd, ring_fmt, ring_required)) {
        g_reason = "the device cannot use the WFG generation-ring format";
        return 0;
    }

    /* These are the storage-image formats used by WFG's flow and interpolation passes. */
    const VkFormatFeatureFlags storage_sampled = storage | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
    const VkFormat required_sampled[] = {
        VK_FORMAT_R16G16B16A16_SFLOAT,
        VK_FORMAT_R16G16_SFLOAT,
        VK_FORMAT_R32G32_SFLOAT,
        VK_FORMAT_R32G32B32A32_SFLOAT,
        VK_FORMAT_R32_SFLOAT,
    };
    for (uint32_t i = 0; i < sizeof(required_sampled) / sizeof(required_sampled[0]); i++) {
        if (!supports_format(get_format_properties, pd, required_sampled[i], storage_sampled)) {
            g_reason = "the device lacks storage or sampled-image support for a WFG working format";
            return 0;
        }
    }
    if (!supports_format(get_format_properties, pd, VK_FORMAT_R32_UINT, storage)) {
        g_reason = "the device lacks storage-image support for the WFG splat-key format";
        return 0;
    }

    /* R16F is preferred for luma; the engine also supports R32F as a fallback. */
    const VkFormatFeatureFlags luma_required = storage | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
                                               VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
    if (!supports_format(get_format_properties, pd, VK_FORMAT_R16_SFLOAT, luma_required) &&
        !supports_format(get_format_properties, pd, VK_FORMAT_R32_SFLOAT, luma_required)) {
        g_reason = "the device has no filterable storage format for the WFG luminance plane";
        return 0;
    }
    return 1;
}

const void *fge_probe(PFN_vkGetInstanceProcAddr gipa, VkInstance inst, VkPhysicalDevice pd,
                      VkFormat ring_fmt) {
    g_pd = pd;
    g_probe_ok = 0;
    g_caps_ok = 0;
    g_enable_features = (VkPhysicalDeviceFeatures2){
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,
        .features = {.shaderStorageImageExtendedFormats = VK_TRUE},
    };

    if (!gipa || inst == VK_NULL_HANDLE || pd == VK_NULL_HANDLE) {
        g_reason = "WFG could not query the compositor's Vulkan device";
        return NULL;
    }

    PFN_vkGetPhysicalDeviceFeatures2 query_features = get_features2(gipa, inst);
    PFN_vkGetPhysicalDeviceFormatProperties get_format_properties =
            (PFN_vkGetPhysicalDeviceFormatProperties)gipa(inst, "vkGetPhysicalDeviceFormatProperties");
    if (!query_features || !get_format_properties) {
        g_reason = "the Vulkan loader cannot query the WFG device features and formats";
        return NULL;
    }

    VkPhysicalDeviceFeatures2 supported = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,
    };
    query_features(pd, &supported);
    if (!supported.features.shaderStorageImageExtendedFormats) {
        g_reason = "the device does not support shaderStorageImageExtendedFormats required by WFG";
        return NULL;
    }
    if (!probe_storage_formats(get_format_properties, pd, ring_fmt)) return NULL;

    g_probe_ok = 1;
    g_reason = "WFG device features available";
    return &g_enable_features;
}

void fge_device_ready(PFN_vkGetInstanceProcAddr gipa, VkInstance inst, VkPhysicalDevice pd,
                      VkDevice dev, VkQueue queue, uint32_t qfam, int features_enabled) {
    (void)queue;
    (void)qfam;
    g_pd = pd;
    g_dev = dev;
    g_caps_ok = 0;

    if (!g_probe_ok) return;
    if (!features_enabled) {
        g_reason = "vkCreateDevice omitted shaderStorageImageExtendedFormats; WFG is unavailable";
        return;
    }
    if (!wfg_bind_proc(gipa, inst, dev)) {
        g_reason = "WFG could not bind Vulkan entry points for the compositor device";
        return;
    }
    if (!vkd.DeviceWaitIdle) {
        g_reason = "WFG cannot synchronize the compositor device for resource rebuilds";
        return;
    }

    g_caps_ok = 1;
    g_reason = "supported";
}

int fge_caps_ok(int kind) {
    return kind == VKP_FG_ENGINE_DIS && g_dev != VK_NULL_HANDLE && g_caps_ok;
}

const char *fge_caps_reason(void) { return g_reason; }

int fge_format_ok(VkFormat fmt) {
    if (!g_caps_ok || !vkd.GetPhysicalDeviceFormatProperties) return 0;
    const VkFormatFeatureFlags required = VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
                                          VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
                                          VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT |
                                          VK_FORMAT_FEATURE_TRANSFER_SRC_BIT |
                                          VK_FORMAT_FEATURE_TRANSFER_DST_BIT |
                                          VK_FORMAT_FEATURE_BLIT_SRC_BIT |
                                          VK_FORMAT_FEATURE_BLIT_DST_BIT;
    return supports_format(vkd.GetPhysicalDeviceFormatProperties, g_pd, fmt, required);
}

static void apply_config(void) {
    if (g_dis)
        vkr_dis_configure(g_dis, g_flow_min_side, g_target_fps, g_refresh_hz);
}

int fge_start(int kind) {
    fge_stop();
    if (kind != VKP_FG_ENGINE_DIS || !fge_caps_ok(kind)) return -1;

    g_dis = vkr_dis_create(g_dev, g_pd);
    if (!g_dis) {
        g_reason = "WFG could not initialize its Vulkan resources";
        return -1;
    }

    g_chain_ok = 0;
    g_chain_failed = 0;
    g_source = VK_NULL_HANDLE;
    apply_config();
    g_reason = "supported";
    return 0;
}

void fge_stop(void) {
    if (g_dis) {
        vkr_dis_destroy(g_dis);
        g_dis = NULL;
    }
    g_chain_ok = 0;
    g_chain_failed = 0;
    g_source = VK_NULL_HANDLE;
}

int fge_unavailable(void) { return !g_dis || g_chain_failed; }

void fge_configure(uint32_t multiplier, float flow_scale, float refresh_hz, int flow_min_side,
                   int target_fps) {
    (void)multiplier;
    (void)flow_scale;
    if (flow_min_side > 0) g_flow_min_side = (uint32_t)flow_min_side;
    g_target_fps = target_fps > 0 ? (uint32_t)target_fps : 0u;
    g_refresh_hz = refresh_hz > 1.0f ? refresh_hz : 0.0f;
    apply_config();
}

int fge_prepare(uint32_t w, uint32_t h, VkFormat fmt) {
    if (!g_dis || !w || !h || g_chain_failed) return 0;
    const VkrDisContentRect content = {0, 0, w, h};
    if (g_chain_ok && !vkr_dis_needs_rebuild(g_dis, w, h, fmt, content)) return 1;

    /* The previous frame may still be using WFG resources. Idle only when their extent,
     * format, or flow resolution actually requires rebuilding them. */
    if (vkd.DeviceWaitIdle(g_dev) != VK_SUCCESS) {
        g_chain_failed = 1;
        g_reason = "the compositor device could not idle for a WFG resource rebuild";
        return 0;
    }

    vkr_dis_forget_targets(g_dis);
    g_chain_ok = vkr_dis_prepare(g_dis, w, h, fmt, content) ? 1 : 0;
    g_chain_failed = !g_chain_ok;
    g_reason = g_chain_failed ? "WFG could not build its frame-generation chain" : "supported";
    return g_chain_ok;
}

uint32_t fge_plan(uint32_t capacity, uint64_t source_frames, float presented_rate) {
    (void)presented_rate;
    if (!g_chain_ok || !g_dis) return 0;
    return vkr_dis_plan(g_dis, capacity, source_frames);
}

void fge_process(VkCommandBuffer cmd, VkImage source, uint32_t w, uint32_t h, uint32_t gens) {
    if (!g_chain_ok || !g_dis) return;
    g_source = source;
    vkr_dis_process(g_dis, cmd, source, w, h, gens);
}

void fge_generate(VkCommandBuffer cmd, uint32_t g, uint32_t count, VkImage img, VkImageView view,
                  uint32_t w, uint32_t h) {
    (void)count;
    if (!g_chain_ok || !g_dis) return;
    vkr_dis_generate_into(g_dis, cmd, g, g, img, view, w, h, g_source);
}

void fge_forget_targets(void) {
    if (g_dis) vkr_dis_forget_targets(g_dis);
}

void fge_telemetry(float *accepted, float *source_rate, float *thermal) {
    if (accepted) *accepted = 0.0f;
    if (source_rate) *source_rate = 0.0f;
    if (thermal) *thermal = -1.0f;
}

const char *fge_engine_name(int kind) {
    return kind == VKP_FG_ENGINE_DIS ? "WFG Native" : "Unavailable";
}
const char *fge_build_info(void) { return "wfg-native"; }
