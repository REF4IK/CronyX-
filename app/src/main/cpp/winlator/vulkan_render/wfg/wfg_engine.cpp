#include "wfg_engine.h"

#include "../VulkanRendererContext.h"
#include "vk_dispatch.h"
#include "vkr_dis.h"

#include <algorithm>
#include <chrono>
#include <cstdio>

namespace wfg {

namespace {

bool supportsFormat(const VkTable& vk, VkPhysicalDevice physicalDevice, VkFormat format,
                    VkFormatFeatureFlags required) {
    if (!vk.GetPhysicalDeviceFormatProperties || format == VK_FORMAT_UNDEFINED) return false;
    VkFormatProperties properties{};
    vk.GetPhysicalDeviceFormatProperties(physicalDevice, format, &properties);
    return (properties.optimalTilingFeatures & required) == required;
}

int64_t nowNs() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

} // namespace

Caps probeCaps(const VkTable& vk, VkPhysicalDevice physicalDevice, VkFormat frameFormat,
               bool storageExtendedFormatsEnabled, bool transferDstSupported) {
    Caps caps{};
    auto fail = [&](const char* reason) {
        std::snprintf(caps.reason, sizeof(caps.reason), "%s", reason);
        return caps;
    };
    if (physicalDevice == VK_NULL_HANDLE || frameFormat == VK_FORMAT_UNDEFINED)
        return fail("Vulkan device or frame format is not ready");
    if (!storageExtendedFormatsEnabled)
        return fail("driver lacks enabled shaderStorageImageExtendedFormats");
    if (!transferDstSupported)
        return fail("surface does not support transfer-destination swapchain images");

    const VkFormatFeatureFlags sampledStorage = VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
                                               VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
    if (!supportsFormat(vk, physicalDevice, VK_FORMAT_R32G32_SFLOAT, sampledStorage))
        return fail("driver lacks storage/sampled R32G32_SFLOAT images");
    if (!supportsFormat(vk, physicalDevice, VK_FORMAT_R32G32B32A32_SFLOAT, sampledStorage))
        return fail("driver lacks storage/sampled R32G32B32A32_SFLOAT images");
    if (!supportsFormat(vk, physicalDevice, VK_FORMAT_R16G16B16A16_SFLOAT, sampledStorage))
        return fail("driver lacks storage/sampled R16G16B16A16_SFLOAT images");
    if (!supportsFormat(vk, physicalDevice, VK_FORMAT_R32_SFLOAT, sampledStorage))
        return fail("driver lacks storage/sampled R32_SFLOAT images");
    if (!supportsFormat(vk, physicalDevice, VK_FORMAT_R16G16_SFLOAT, sampledStorage))
        return fail("driver lacks storage/sampled R16G16_SFLOAT images");
    if (!supportsFormat(vk, physicalDevice, VK_FORMAT_R32_UINT,
                        VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
                        VK_FORMAT_FEATURE_STORAGE_IMAGE_ATOMIC_BIT))
        return fail("driver lacks atomic storage R32_UINT images");
    if (!supportsFormat(vk, physicalDevice, VK_FORMAT_R8G8B8A8_UNORM,
                        VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
                        VK_FORMAT_FEATURE_BLIT_SRC_BIT))
        return fail("driver lacks storage/blit-source R8G8B8A8_UNORM images");

    const VkFormatFeatureFlags frameFeatures = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
        VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT | VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT |
        VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT;
    if (!supportsFormat(vk, physicalDevice, frameFormat, frameFeatures))
        return fail("frame format lacks sampled, linear-filter or blit support");

    const bool hasLuma =
        supportsFormat(vk, physicalDevice, VK_FORMAT_R16_SFLOAT,
                       VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
                       VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) ||
        supportsFormat(vk, physicalDevice, VK_FORMAT_R32_SFLOAT,
                       VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
                       VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT);
    if (!hasLuma) return fail("driver lacks filterable R16_SFLOAT/R32_SFLOAT luma images");

    caps.ok = true;
    std::snprintf(caps.reason, sizeof(caps.reason), "supported");
    return caps;
}

Engine::Engine() = default;

Engine::~Engine() {
    if (dis_) {
        if (vkTable_) wfg_bind_vk_table(vkTable_);
        vkr_dis_destroy(dis_);
    }
    dis_ = nullptr;
}

bool Engine::init(const VkTable& vk, VkDevice device, VkPhysicalDevice physicalDevice) {
    if (dis_) return true;
    if (device == VK_NULL_HANDLE || physicalDevice == VK_NULL_HANDLE || !wfg_bind_vk_table(&vk))
        return false;
    vkTable_ = &vk;
    device_ = device;
    physicalDevice_ = physicalDevice;
    dis_ = vkr_dis_create(device_, physicalDevice_);
    return dis_ != nullptr;
}

void Engine::configure(uint32_t flowMinSide, uint32_t targetRate, float refreshRate) {
    const uint32_t nextFlowMinSide = std::clamp(flowMinSide, 64u, 1080u);
    if (dis_ && nextFlowMinSide != flowMinSide_) {
        if (!vkTable_ || !vkTable_->DeviceWaitIdle ||
            vkTable_->DeviceWaitIdle(device_) != VK_SUCCESS) {
            unavailable_ = true;
            return;
        }
    }
    flowMinSide_ = nextFlowMinSide;
    targetRate_ = targetRate;
    refreshRate_ = refreshRate > 1.0f ? refreshRate : 0.0f;
    if (dis_) vkr_dis_configure(dis_, flowMinSide_, targetRate_, refreshRate_);
}

bool Engine::prepare(uint32_t width, uint32_t height, VkFormat format) {
    if (!dis_ || unavailable_ || !width || !height || format == VK_FORMAT_UNDEFINED) return false;
    if (!vkr_dis_needs_rebuild(dis_, width, height, format,
                               VkrDisContentRect{0, 0, width, height})) return true;
    vkr_dis_forget_targets(dis_);
    source_ = VK_NULL_HANDLE;
    planned_ = 0;
    unavailable_ = !vkr_dis_prepare(dis_, width, height, format,
                                    VkrDisContentRect{0, 0, width, height});
    return !unavailable_;
}

uint32_t Engine::plan(uint32_t capacity, uint64_t sourceFrames) {
    if (!dis_) return planned_ = 0;
    planned_ = vkr_dis_plan(dis_, std::min(capacity, 3u), sourceFrames);
    return planned_;
}

void Engine::process(VkCommandBuffer cmd, VkImage source, uint32_t width, uint32_t height,
                     uint32_t generations) {
    if (!dis_) return;
    source_ = source;
    const int64_t now = nowNs();
    if (lastSourceNs_ != 0 && now > lastSourceNs_) {
        const float rate = 1.0e9f / (float)(now - lastSourceNs_);
        sourceRate_ = sourceRate_ > 0.0f ? sourceRate_ + (rate - sourceRate_) * 0.15f : rate;
    }
    lastSourceNs_ = now;
    ++sourceSamples_;
    vkr_dis_process(dis_, cmd, source, width, height, generations);
}

void Engine::generateInto(VkCommandBuffer cmd, uint32_t generation, uint32_t targetIndex,
                          VkImage targetImage, uint32_t width, uint32_t height) {
    if (!dis_ || source_ == VK_NULL_HANDLE) return;
    vkr_dis_generate_into(dis_, cmd, generation, targetIndex, targetImage, VK_NULL_HANDLE,
                          width, height, source_);
}

void Engine::forgetTargets() {
    if (dis_) vkr_dis_forget_targets(dis_);
}

void Engine::reset() {
    if (dis_) vkr_dis_reset(dis_);
    source_ = VK_NULL_HANDLE;
    sourceRate_ = 0.0f;
    planned_ = 0;
    sourceSamples_ = 0;
    lastSourceNs_ = 0;
}

} // namespace wfg
