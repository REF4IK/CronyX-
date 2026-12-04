#include "include/vk_dispatch.h"

#include "../VulkanRendererContext.h"

#include <string.h>

extern "C" {
thread_local VkDispatch vkd = {};
}

namespace {

bool required_wfg_entries_resolved(const VkDispatch& d) {
    return d.GetDeviceProcAddr &&
           d.GetPhysicalDeviceProperties &&
           d.GetPhysicalDeviceMemoryProperties &&
           d.GetPhysicalDeviceFormatProperties &&
           d.CreateImage && d.DestroyImage && d.GetImageMemoryRequirements &&
           d.AllocateMemory && d.FreeMemory && d.BindImageMemory &&
           d.CreateImageView && d.DestroyImageView &&
           d.CreateShaderModule && d.DestroyShaderModule &&
           d.CreateComputePipelines && d.DestroyPipeline &&
           d.CreateDescriptorSetLayout && d.DestroyDescriptorSetLayout &&
           d.CreateDescriptorPool && d.DestroyDescriptorPool &&
           d.AllocateDescriptorSets && d.UpdateDescriptorSets &&
           d.CreatePipelineLayout && d.DestroyPipelineLayout &&
           d.CreateSampler && d.DestroySampler &&
           d.CmdPipelineBarrier && d.CmdBlitImage &&
           d.CmdBindPipeline && d.CmdBindDescriptorSets && d.CmdPushConstants &&
           d.CmdDispatch;
}

void clear_dispatch() {
    memset(&vkd, 0, sizeof(vkd));
}

} // namespace

extern "C" bool wfg_bind_vk_table(const VkTable* table) {
    clear_dispatch();
    if (!table) return false;

#define COPY_ENTRY(name) vkd.name = table->name
    COPY_ENTRY(CreateInstance);
    COPY_ENTRY(DestroyInstance);
    COPY_ENTRY(EnumeratePhysicalDevices);
    COPY_ENTRY(GetPhysicalDeviceProperties);
    COPY_ENTRY(GetPhysicalDeviceMemoryProperties);
    COPY_ENTRY(GetPhysicalDeviceSurfaceCapabilitiesKHR);
    COPY_ENTRY(GetPhysicalDeviceSurfaceFormatsKHR);
    COPY_ENTRY(GetPhysicalDeviceSurfacePresentModesKHR);
    COPY_ENTRY(GetPhysicalDeviceQueueFamilyProperties);
    COPY_ENTRY(GetPhysicalDeviceSurfaceSupportKHR);
    COPY_ENTRY(GetPhysicalDeviceFormatProperties);
    COPY_ENTRY(GetPhysicalDeviceFeatures2);
    COPY_ENTRY(CreateDevice);
    COPY_ENTRY(DestroySurfaceKHR);
    COPY_ENTRY(CreateAndroidSurfaceKHR);
    COPY_ENTRY(GetDeviceProcAddr);
    COPY_ENTRY(DestroyDevice);
    COPY_ENTRY(GetDeviceQueue);
    COPY_ENTRY(DeviceWaitIdle);
    COPY_ENTRY(QueueWaitIdle);
    COPY_ENTRY(CreateSwapchainKHR);
    COPY_ENTRY(DestroySwapchainKHR);
    COPY_ENTRY(GetSwapchainImagesKHR);
    COPY_ENTRY(AcquireNextImageKHR);
    COPY_ENTRY(QueuePresentKHR);
    COPY_ENTRY(QueueSubmit);
    COPY_ENTRY(CreateQueryPool);
    COPY_ENTRY(DestroyQueryPool);
    COPY_ENTRY(CmdResetQueryPool);
    COPY_ENTRY(CmdWriteTimestamp);
    COPY_ENTRY(GetQueryPoolResults);
    COPY_ENTRY(CreateRenderPass);
    COPY_ENTRY(DestroyRenderPass);
    COPY_ENTRY(CreateFramebuffer);
    COPY_ENTRY(DestroyFramebuffer);
    COPY_ENTRY(CreateImageView);
    COPY_ENTRY(DestroyImageView);
    COPY_ENTRY(CreateImage);
    COPY_ENTRY(DestroyImage);
    COPY_ENTRY(CreateBuffer);
    COPY_ENTRY(DestroyBuffer);
    COPY_ENTRY(AllocateMemory);
    COPY_ENTRY(FreeMemory);
    COPY_ENTRY(MapMemory);
    COPY_ENTRY(FlushMappedMemoryRanges);
    COPY_ENTRY(BindBufferMemory);
    COPY_ENTRY(BindImageMemory);
    COPY_ENTRY(GetBufferMemoryRequirements);
    COPY_ENTRY(GetImageMemoryRequirements);
    COPY_ENTRY(CreateDescriptorSetLayout);
    COPY_ENTRY(DestroyDescriptorSetLayout);
    COPY_ENTRY(CreateDescriptorPool);
    COPY_ENTRY(DestroyDescriptorPool);
    COPY_ENTRY(AllocateDescriptorSets);
    COPY_ENTRY(FreeDescriptorSets);
    COPY_ENTRY(UpdateDescriptorSets);
    COPY_ENTRY(CreatePipelineLayout);
    COPY_ENTRY(DestroyPipelineLayout);
    COPY_ENTRY(CreateShaderModule);
    COPY_ENTRY(DestroyShaderModule);
    COPY_ENTRY(CreateGraphicsPipelines);
    COPY_ENTRY(DestroyPipeline);
    COPY_ENTRY(CreateCommandPool);
    COPY_ENTRY(DestroyCommandPool);
    COPY_ENTRY(AllocateCommandBuffers);
    COPY_ENTRY(FreeCommandBuffers);
    COPY_ENTRY(BeginCommandBuffer);
    COPY_ENTRY(EndCommandBuffer);
    COPY_ENTRY(ResetCommandBuffer);
    COPY_ENTRY(CmdBeginRenderPass);
    COPY_ENTRY(CmdEndRenderPass);
    COPY_ENTRY(CmdBindPipeline);
    COPY_ENTRY(CmdBindDescriptorSets);
    COPY_ENTRY(CmdDraw);
    COPY_ENTRY(CmdPushConstants);
    COPY_ENTRY(CmdSetViewport);
    COPY_ENTRY(CmdSetScissor);
    COPY_ENTRY(CmdPipelineBarrier);
    COPY_ENTRY(CmdCopyImage);
    COPY_ENTRY(CmdBlitImage);
    COPY_ENTRY(CmdDispatch);
    COPY_ENTRY(CreateComputePipelines);
    COPY_ENTRY(UnmapMemory);
    COPY_ENTRY(CmdCopyBufferToImage);
    COPY_ENTRY(CreateSampler);
    COPY_ENTRY(DestroySampler);
    COPY_ENTRY(CreateSemaphore);
    COPY_ENTRY(DestroySemaphore);
    COPY_ENTRY(CreateFence);
    COPY_ENTRY(DestroyFence);
    COPY_ENTRY(WaitForFences);
    COPY_ENTRY(ResetFences);
    COPY_ENTRY(GetFenceStatus);
    COPY_ENTRY(GetAndroidHardwareBufferPropertiesANDROID);
#undef COPY_ENTRY

    if (!required_wfg_entries_resolved(vkd)) {
        clear_dispatch();
        return false;
    }
    return true;
}

extern "C" bool wfg_bind_proc(PFN_vkGetInstanceProcAddr gipa, VkInstance instance,
                                VkDevice device) {
    clear_dispatch();
    if (!gipa || instance == VK_NULL_HANDLE || device == VK_NULL_HANDLE) return false;

    VkDispatch loaded = {};
    loaded.GetInstanceProcAddr = gipa;

#define LOAD_GLOBAL(name) \
    loaded.name = (PFN_vk##name)gipa(VK_NULL_HANDLE, "vk" #name)
#define LOAD_INSTANCE(name) \
    loaded.name = (PFN_vk##name)gipa(instance, "vk" #name)
#define LOAD_DEVICE(name) do { \
    PFN_vkVoidFunction proc = loaded.GetDeviceProcAddr \
            ? loaded.GetDeviceProcAddr(device, "vk" #name) : NULL; \
    if (!proc) proc = gipa(instance, "vk" #name); \
    loaded.name = (PFN_vk##name)proc; \
} while (0)

    LOAD_GLOBAL(CreateInstance);
    LOAD_GLOBAL(EnumerateInstanceExtensionProperties);
    LOAD_GLOBAL(EnumerateInstanceLayerProperties);

    LOAD_INSTANCE(DestroyInstance);
    LOAD_INSTANCE(EnumeratePhysicalDevices);
    LOAD_INSTANCE(GetPhysicalDeviceProperties);
    LOAD_INSTANCE(GetPhysicalDeviceMemoryProperties);
    LOAD_INSTANCE(GetPhysicalDeviceFeatures2);
    LOAD_INSTANCE(GetPhysicalDeviceQueueFamilyProperties);
    LOAD_INSTANCE(GetPhysicalDeviceFormatProperties);
    LOAD_INSTANCE(GetPhysicalDeviceImageFormatProperties);
    LOAD_INSTANCE(GetPhysicalDeviceSurfaceCapabilitiesKHR);
    LOAD_INSTANCE(GetPhysicalDeviceSurfaceFormatsKHR);
    LOAD_INSTANCE(GetPhysicalDeviceSurfacePresentModesKHR);
    LOAD_INSTANCE(GetPhysicalDeviceSurfaceSupportKHR);
    LOAD_INSTANCE(CreateAndroidSurfaceKHR);
    LOAD_INSTANCE(DestroySurfaceKHR);
    LOAD_INSTANCE(CreateDevice);
    LOAD_INSTANCE(EnumerateDeviceExtensionProperties);
    LOAD_INSTANCE(CreateDebugUtilsMessengerEXT);
    LOAD_INSTANCE(DestroyDebugUtilsMessengerEXT);
    LOAD_INSTANCE(GetDeviceProcAddr);

    LOAD_DEVICE(DestroyDevice);
    LOAD_DEVICE(GetDeviceQueue);
    LOAD_DEVICE(DeviceWaitIdle);
    LOAD_DEVICE(AllocateMemory);
    LOAD_DEVICE(FreeMemory);
    LOAD_DEVICE(MapMemory);
    LOAD_DEVICE(UnmapMemory);
    LOAD_DEVICE(FlushMappedMemoryRanges);
    LOAD_DEVICE(InvalidateMappedMemoryRanges);
    LOAD_DEVICE(GetAndroidHardwareBufferPropertiesANDROID);
    LOAD_DEVICE(CreateBuffer);
    LOAD_DEVICE(DestroyBuffer);
    LOAD_DEVICE(BindBufferMemory);
    LOAD_DEVICE(GetBufferMemoryRequirements);
    LOAD_DEVICE(CreateImage);
    LOAD_DEVICE(DestroyImage);
    LOAD_DEVICE(BindImageMemory);
    LOAD_DEVICE(GetImageMemoryRequirements);
    LOAD_DEVICE(CreateImageView);
    LOAD_DEVICE(DestroyImageView);
    LOAD_DEVICE(CreateSampler);
    LOAD_DEVICE(DestroySampler);
    LOAD_DEVICE(CreateSamplerYcbcrConversion);
    LOAD_DEVICE(DestroySamplerYcbcrConversion);
    LOAD_DEVICE(CreateSamplerYcbcrConversionKHR);
    LOAD_DEVICE(DestroySamplerYcbcrConversionKHR);
    LOAD_DEVICE(CreateDescriptorSetLayout);
    LOAD_DEVICE(DestroyDescriptorSetLayout);
    LOAD_DEVICE(CreateDescriptorPool);
    LOAD_DEVICE(DestroyDescriptorPool);
    LOAD_DEVICE(AllocateDescriptorSets);
    LOAD_DEVICE(FreeDescriptorSets);
    LOAD_DEVICE(UpdateDescriptorSets);
    LOAD_DEVICE(CreatePipelineLayout);
    LOAD_DEVICE(DestroyPipelineLayout);
    LOAD_DEVICE(CreateGraphicsPipelines);
    LOAD_DEVICE(CreateComputePipelines);
    LOAD_DEVICE(DestroyPipeline);
    LOAD_DEVICE(CreateShaderModule);
    LOAD_DEVICE(DestroyShaderModule);
    LOAD_DEVICE(CreateRenderPass);
    LOAD_DEVICE(DestroyRenderPass);
    LOAD_DEVICE(CreateFramebuffer);
    LOAD_DEVICE(DestroyFramebuffer);
    LOAD_DEVICE(CreateFence);
    LOAD_DEVICE(DestroyFence);
    LOAD_DEVICE(ResetFences);
    LOAD_DEVICE(WaitForFences);
    LOAD_DEVICE(GetFenceStatus);
    LOAD_DEVICE(CreateSemaphore);
    LOAD_DEVICE(DestroySemaphore);
    LOAD_DEVICE(CreateQueryPool);
    LOAD_DEVICE(DestroyQueryPool);
    LOAD_DEVICE(CmdResetQueryPool);
    LOAD_DEVICE(CmdWriteTimestamp);
    LOAD_DEVICE(GetQueryPoolResults);
    LOAD_DEVICE(CreateCommandPool);
    LOAD_DEVICE(DestroyCommandPool);
    LOAD_DEVICE(ResetCommandPool);
    LOAD_DEVICE(AllocateCommandBuffers);
    LOAD_DEVICE(FreeCommandBuffers);
    LOAD_DEVICE(BeginCommandBuffer);
    LOAD_DEVICE(EndCommandBuffer);
    LOAD_DEVICE(ResetCommandBuffer);
    LOAD_DEVICE(CmdBeginRenderPass);
    LOAD_DEVICE(CmdEndRenderPass);
    LOAD_DEVICE(CmdBindPipeline);
    LOAD_DEVICE(CmdBindDescriptorSets);
    LOAD_DEVICE(CmdBindVertexBuffers);
    LOAD_DEVICE(CmdPushConstants);
    LOAD_DEVICE(CmdSetViewport);
    LOAD_DEVICE(CmdSetScissor);
    LOAD_DEVICE(CmdDraw);
    LOAD_DEVICE(CmdPipelineBarrier);
    LOAD_DEVICE(CmdCopyBufferToImage);
    LOAD_DEVICE(CmdBlitImage);
    LOAD_DEVICE(CmdCopyImage);
    LOAD_DEVICE(CmdDispatch);
    LOAD_DEVICE(QueueSubmit);
    LOAD_DEVICE(QueueWaitIdle);
    LOAD_DEVICE(QueuePresentKHR);
    LOAD_DEVICE(CreateSwapchainKHR);
    LOAD_DEVICE(DestroySwapchainKHR);
    LOAD_DEVICE(GetSwapchainImagesKHR);
    LOAD_DEVICE(AcquireNextImageKHR);

#undef LOAD_DEVICE
#undef LOAD_INSTANCE
#undef LOAD_GLOBAL

    if (!required_wfg_entries_resolved(loaded)) return false;
    vkd = loaded;
    return true;
}
