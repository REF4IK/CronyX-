#pragma once

#include <cstdint>
#include <memory>
#include <vulkan/vulkan.h>

struct VkTable;
struct VkrDis;

namespace wfg {

struct Caps {
    bool ok = false;
    char reason[192] = "not probed";
};

class Engine {
public:
    Engine();
    ~Engine();

    Engine(const Engine&) = delete;
    Engine& operator=(const Engine&) = delete;

    bool init(const VkTable& vk, VkDevice device, VkPhysicalDevice physicalDevice);
    bool valid() const { return dis_ != nullptr && !unavailable_; }
    void configure(uint32_t flowMinSide, uint32_t targetRate, float refreshRate);
    bool prepare(uint32_t width, uint32_t height, VkFormat format);
    uint32_t plan(uint32_t capacity, uint64_t sourceFrames);
    void process(VkCommandBuffer cmd, VkImage source, uint32_t width, uint32_t height,
                 uint32_t generations);
    void generateInto(VkCommandBuffer cmd, uint32_t generation, uint32_t targetIndex,
                      VkImage targetImage, uint32_t width, uint32_t height);
    void forgetTargets();
    void reset();

    float sourceRate() const { return sourceRate_; }
    uint32_t plannedGenerations() const { return planned_; }

private:
    VkrDis* dis_ = nullptr;
    const VkTable* vkTable_ = nullptr;
    VkDevice device_ = VK_NULL_HANDLE;
    VkPhysicalDevice physicalDevice_ = VK_NULL_HANDLE;
    VkImage source_ = VK_NULL_HANDLE;
    uint32_t flowMinSide_ = 180;
    uint32_t targetRate_ = 0;
    float refreshRate_ = 0.0f;
    float sourceRate_ = 0.0f;
    uint32_t planned_ = 0;
    uint64_t sourceSamples_ = 0;
    int64_t lastSourceNs_ = 0;
    bool unavailable_ = false;
};

Caps probeCaps(const VkTable& vk, VkPhysicalDevice physicalDevice, VkFormat frameFormat,
              bool storageExtendedFormatsEnabled, bool transferDstSupported);

} // namespace wfg
