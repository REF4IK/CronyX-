#pragma once

#ifndef VK_NO_PROTOTYPES
#define VK_NO_PROTOTYPES
#endif
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif

#include <stdbool.h>
#include <vulkan/vulkan.h>

#if defined(__GNUC__)
#define WFG_VK_HIDDEN __attribute__((visibility("hidden")))
#else
#define WFG_VK_HIDDEN
#endif

#ifdef __cplusplus
struct VkTable;
typedef struct VkTable VkTable;
extern "C" {
#else
typedef struct VkTable VkTable;
#endif

typedef struct VkDispatch {
    /* Loader */
    PFN_vkGetInstanceProcAddr GetInstanceProcAddr;
    PFN_vkCreateInstance CreateInstance;
    PFN_vkEnumerateInstanceExtensionProperties EnumerateInstanceExtensionProperties;
    PFN_vkEnumerateInstanceLayerProperties EnumerateInstanceLayerProperties;

    /* Instance and physical device */
    PFN_vkDestroyInstance DestroyInstance;
    PFN_vkEnumeratePhysicalDevices EnumeratePhysicalDevices;
    PFN_vkGetPhysicalDeviceProperties GetPhysicalDeviceProperties;
    PFN_vkGetPhysicalDeviceMemoryProperties GetPhysicalDeviceMemoryProperties;
    PFN_vkGetPhysicalDeviceFeatures2 GetPhysicalDeviceFeatures2;
    PFN_vkGetPhysicalDeviceQueueFamilyProperties GetPhysicalDeviceQueueFamilyProperties;
    PFN_vkGetPhysicalDeviceFormatProperties GetPhysicalDeviceFormatProperties;
    PFN_vkGetPhysicalDeviceImageFormatProperties GetPhysicalDeviceImageFormatProperties;
    PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR GetPhysicalDeviceSurfaceCapabilitiesKHR;
    PFN_vkGetPhysicalDeviceSurfaceFormatsKHR GetPhysicalDeviceSurfaceFormatsKHR;
    PFN_vkGetPhysicalDeviceSurfacePresentModesKHR GetPhysicalDeviceSurfacePresentModesKHR;
    PFN_vkGetPhysicalDeviceSurfaceSupportKHR GetPhysicalDeviceSurfaceSupportKHR;
    PFN_vkCreateAndroidSurfaceKHR CreateAndroidSurfaceKHR;
    PFN_vkDestroySurfaceKHR DestroySurfaceKHR;
    PFN_vkCreateDevice CreateDevice;
    PFN_vkEnumerateDeviceExtensionProperties EnumerateDeviceExtensionProperties;
    PFN_vkCreateDebugUtilsMessengerEXT CreateDebugUtilsMessengerEXT;
    PFN_vkDestroyDebugUtilsMessengerEXT DestroyDebugUtilsMessengerEXT;

    /* Device */
    PFN_vkGetDeviceProcAddr GetDeviceProcAddr;
    PFN_vkDestroyDevice DestroyDevice;
    PFN_vkGetDeviceQueue GetDeviceQueue;
    PFN_vkDeviceWaitIdle DeviceWaitIdle;

    /* Memory */
    PFN_vkAllocateMemory AllocateMemory;
    PFN_vkFreeMemory FreeMemory;
    PFN_vkMapMemory MapMemory;
    PFN_vkUnmapMemory UnmapMemory;
    PFN_vkFlushMappedMemoryRanges FlushMappedMemoryRanges;
    PFN_vkInvalidateMappedMemoryRanges InvalidateMappedMemoryRanges;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID GetAndroidHardwareBufferPropertiesANDROID;

    /* Buffers */
    PFN_vkCreateBuffer CreateBuffer;
    PFN_vkDestroyBuffer DestroyBuffer;
    PFN_vkBindBufferMemory BindBufferMemory;
    PFN_vkGetBufferMemoryRequirements GetBufferMemoryRequirements;

    /* Images and views */
    PFN_vkCreateImage CreateImage;
    PFN_vkDestroyImage DestroyImage;
    PFN_vkBindImageMemory BindImageMemory;
    PFN_vkGetImageMemoryRequirements GetImageMemoryRequirements;
    PFN_vkCreateImageView CreateImageView;
    PFN_vkDestroyImageView DestroyImageView;

    /* Samplers */
    PFN_vkCreateSampler CreateSampler;
    PFN_vkDestroySampler DestroySampler;
    PFN_vkCreateSamplerYcbcrConversion CreateSamplerYcbcrConversion;
    PFN_vkDestroySamplerYcbcrConversion DestroySamplerYcbcrConversion;
    PFN_vkCreateSamplerYcbcrConversionKHR CreateSamplerYcbcrConversionKHR;
    PFN_vkDestroySamplerYcbcrConversionKHR DestroySamplerYcbcrConversionKHR;

    /* Descriptors */
    PFN_vkCreateDescriptorSetLayout CreateDescriptorSetLayout;
    PFN_vkDestroyDescriptorSetLayout DestroyDescriptorSetLayout;
    PFN_vkCreateDescriptorPool CreateDescriptorPool;
    PFN_vkDestroyDescriptorPool DestroyDescriptorPool;
    PFN_vkAllocateDescriptorSets AllocateDescriptorSets;
    PFN_vkFreeDescriptorSets FreeDescriptorSets;
    PFN_vkUpdateDescriptorSets UpdateDescriptorSets;

    /* Pipelines and shaders */
    PFN_vkCreatePipelineLayout CreatePipelineLayout;
    PFN_vkDestroyPipelineLayout DestroyPipelineLayout;
    PFN_vkCreateGraphicsPipelines CreateGraphicsPipelines;
    PFN_vkCreateComputePipelines CreateComputePipelines;
    PFN_vkDestroyPipeline DestroyPipeline;
    PFN_vkCreateShaderModule CreateShaderModule;
    PFN_vkDestroyShaderModule DestroyShaderModule;

    /* Render passes and framebuffers */
    PFN_vkCreateRenderPass CreateRenderPass;
    PFN_vkDestroyRenderPass DestroyRenderPass;
    PFN_vkCreateFramebuffer CreateFramebuffer;
    PFN_vkDestroyFramebuffer DestroyFramebuffer;

    /* Synchronization and profiling */
    PFN_vkCreateFence CreateFence;
    PFN_vkDestroyFence DestroyFence;
    PFN_vkResetFences ResetFences;
    PFN_vkWaitForFences WaitForFences;
    PFN_vkGetFenceStatus GetFenceStatus;
    PFN_vkCreateSemaphore CreateSemaphore;
    PFN_vkDestroySemaphore DestroySemaphore;
    PFN_vkCreateQueryPool CreateQueryPool;
    PFN_vkDestroyQueryPool DestroyQueryPool;
    PFN_vkCmdResetQueryPool CmdResetQueryPool;
    PFN_vkCmdWriteTimestamp CmdWriteTimestamp;
    PFN_vkGetQueryPoolResults GetQueryPoolResults;

    /* Commands */
    PFN_vkCreateCommandPool CreateCommandPool;
    PFN_vkDestroyCommandPool DestroyCommandPool;
    PFN_vkResetCommandPool ResetCommandPool;
    PFN_vkAllocateCommandBuffers AllocateCommandBuffers;
    PFN_vkFreeCommandBuffers FreeCommandBuffers;
    PFN_vkBeginCommandBuffer BeginCommandBuffer;
    PFN_vkEndCommandBuffer EndCommandBuffer;
    PFN_vkResetCommandBuffer ResetCommandBuffer;
    PFN_vkCmdBeginRenderPass CmdBeginRenderPass;
    PFN_vkCmdEndRenderPass CmdEndRenderPass;
    PFN_vkCmdBindPipeline CmdBindPipeline;
    PFN_vkCmdBindDescriptorSets CmdBindDescriptorSets;
    PFN_vkCmdBindVertexBuffers CmdBindVertexBuffers;
    PFN_vkCmdPushConstants CmdPushConstants;
    PFN_vkCmdSetViewport CmdSetViewport;
    PFN_vkCmdSetScissor CmdSetScissor;
    PFN_vkCmdDraw CmdDraw;
    PFN_vkCmdPipelineBarrier CmdPipelineBarrier;
    PFN_vkCmdCopyBufferToImage CmdCopyBufferToImage;
    PFN_vkCmdBlitImage CmdBlitImage;
    PFN_vkCmdCopyImage CmdCopyImage;
    PFN_vkCmdDispatch CmdDispatch;

    /* Queues and swapchain */
    PFN_vkQueueSubmit QueueSubmit;
    PFN_vkQueueWaitIdle QueueWaitIdle;
    PFN_vkQueuePresentKHR QueuePresentKHR;
    PFN_vkCreateSwapchainKHR CreateSwapchainKHR;
    PFN_vkDestroySwapchainKHR DestroySwapchainKHR;
    PFN_vkGetSwapchainImagesKHR GetSwapchainImagesKHR;
    PFN_vkAcquireNextImageKHR AcquireNextImageKHR;
} VkDispatch;

#ifdef __cplusplus
extern thread_local VkDispatch vkd WFG_VK_HIDDEN;
#else
extern _Thread_local VkDispatch vkd WFG_VK_HIDDEN;
#endif

/* Copy the renderer's already-resolved dispatch table into WFG's global table. */
WFG_VK_HIDDEN bool wfg_bind_vk_table(const VkTable* table);

/* Resolve against an existing instance/device (e.g. Wayland's compositor device). */
WFG_VK_HIDDEN bool wfg_bind_proc(PFN_vkGetInstanceProcAddr gipa, VkInstance instance,
                                 VkDevice device);

#ifdef __cplusplus
}
#endif

/* WinNative-compatible aliases for sources that call the Vulkan names directly. */
#define vkGetInstanceProcAddr vkd.GetInstanceProcAddr
#define vkCreateInstance vkd.CreateInstance
#define vkEnumerateInstanceExtensionProperties vkd.EnumerateInstanceExtensionProperties
#define vkEnumerateInstanceLayerProperties vkd.EnumerateInstanceLayerProperties

#define vkDestroyInstance vkd.DestroyInstance
#define vkEnumeratePhysicalDevices vkd.EnumeratePhysicalDevices
#define vkGetPhysicalDeviceProperties vkd.GetPhysicalDeviceProperties
#define vkGetPhysicalDeviceMemoryProperties vkd.GetPhysicalDeviceMemoryProperties
#define vkGetPhysicalDeviceFeatures2 vkd.GetPhysicalDeviceFeatures2
#define vkGetPhysicalDeviceQueueFamilyProperties vkd.GetPhysicalDeviceQueueFamilyProperties
#define vkGetPhysicalDeviceFormatProperties vkd.GetPhysicalDeviceFormatProperties
#define vkGetPhysicalDeviceImageFormatProperties vkd.GetPhysicalDeviceImageFormatProperties
#define vkGetPhysicalDeviceSurfaceCapabilitiesKHR vkd.GetPhysicalDeviceSurfaceCapabilitiesKHR
#define vkGetPhysicalDeviceSurfaceFormatsKHR vkd.GetPhysicalDeviceSurfaceFormatsKHR
#define vkGetPhysicalDeviceSurfacePresentModesKHR vkd.GetPhysicalDeviceSurfacePresentModesKHR
#define vkGetPhysicalDeviceSurfaceSupportKHR vkd.GetPhysicalDeviceSurfaceSupportKHR
#define vkCreateAndroidSurfaceKHR vkd.CreateAndroidSurfaceKHR
#define vkDestroySurfaceKHR vkd.DestroySurfaceKHR
#define vkCreateDevice vkd.CreateDevice
#define vkEnumerateDeviceExtensionProperties vkd.EnumerateDeviceExtensionProperties
#define vkCreateDebugUtilsMessengerEXT vkd.CreateDebugUtilsMessengerEXT
#define vkDestroyDebugUtilsMessengerEXT vkd.DestroyDebugUtilsMessengerEXT

#define vkGetDeviceProcAddr vkd.GetDeviceProcAddr
#define vkDestroyDevice vkd.DestroyDevice
#define vkGetDeviceQueue vkd.GetDeviceQueue
#define vkDeviceWaitIdle vkd.DeviceWaitIdle

#define vkAllocateMemory vkd.AllocateMemory
#define vkFreeMemory vkd.FreeMemory
#define vkMapMemory vkd.MapMemory
#define vkUnmapMemory vkd.UnmapMemory
#define vkFlushMappedMemoryRanges vkd.FlushMappedMemoryRanges
#define vkInvalidateMappedMemoryRanges vkd.InvalidateMappedMemoryRanges
#define vkGetAndroidHardwareBufferPropertiesANDROID vkd.GetAndroidHardwareBufferPropertiesANDROID

#define vkCreateBuffer vkd.CreateBuffer
#define vkDestroyBuffer vkd.DestroyBuffer
#define vkBindBufferMemory vkd.BindBufferMemory
#define vkGetBufferMemoryRequirements vkd.GetBufferMemoryRequirements

#define vkCreateImage vkd.CreateImage
#define vkDestroyImage vkd.DestroyImage
#define vkBindImageMemory vkd.BindImageMemory
#define vkGetImageMemoryRequirements vkd.GetImageMemoryRequirements
#define vkCreateImageView vkd.CreateImageView
#define vkDestroyImageView vkd.DestroyImageView

#define vkCreateSampler vkd.CreateSampler
#define vkDestroySampler vkd.DestroySampler
#define vkCreateSamplerYcbcrConversion vkd.CreateSamplerYcbcrConversion
#define vkDestroySamplerYcbcrConversion vkd.DestroySamplerYcbcrConversion
#define vkCreateSamplerYcbcrConversionKHR vkd.CreateSamplerYcbcrConversionKHR
#define vkDestroySamplerYcbcrConversionKHR vkd.DestroySamplerYcbcrConversionKHR

#define vkCreateDescriptorSetLayout vkd.CreateDescriptorSetLayout
#define vkDestroyDescriptorSetLayout vkd.DestroyDescriptorSetLayout
#define vkCreateDescriptorPool vkd.CreateDescriptorPool
#define vkDestroyDescriptorPool vkd.DestroyDescriptorPool
#define vkAllocateDescriptorSets vkd.AllocateDescriptorSets
#define vkFreeDescriptorSets vkd.FreeDescriptorSets
#define vkUpdateDescriptorSets vkd.UpdateDescriptorSets

#define vkCreatePipelineLayout vkd.CreatePipelineLayout
#define vkDestroyPipelineLayout vkd.DestroyPipelineLayout
#define vkCreateGraphicsPipelines vkd.CreateGraphicsPipelines
#define vkCreateComputePipelines vkd.CreateComputePipelines
#define vkDestroyPipeline vkd.DestroyPipeline
#define vkCreateShaderModule vkd.CreateShaderModule
#define vkDestroyShaderModule vkd.DestroyShaderModule

#define vkCreateRenderPass vkd.CreateRenderPass
#define vkDestroyRenderPass vkd.DestroyRenderPass
#define vkCreateFramebuffer vkd.CreateFramebuffer
#define vkDestroyFramebuffer vkd.DestroyFramebuffer

#define vkCreateFence vkd.CreateFence
#define vkDestroyFence vkd.DestroyFence
#define vkResetFences vkd.ResetFences
#define vkWaitForFences vkd.WaitForFences
#define vkGetFenceStatus vkd.GetFenceStatus
#define vkCreateSemaphore vkd.CreateSemaphore
#define vkDestroySemaphore vkd.DestroySemaphore
#define vkCreateQueryPool vkd.CreateQueryPool
#define vkDestroyQueryPool vkd.DestroyQueryPool
#define vkCmdResetQueryPool vkd.CmdResetQueryPool
#define vkCmdWriteTimestamp vkd.CmdWriteTimestamp
#define vkGetQueryPoolResults vkd.GetQueryPoolResults

#define vkCreateCommandPool vkd.CreateCommandPool
#define vkDestroyCommandPool vkd.DestroyCommandPool
#define vkResetCommandPool vkd.ResetCommandPool
#define vkAllocateCommandBuffers vkd.AllocateCommandBuffers
#define vkFreeCommandBuffers vkd.FreeCommandBuffers
#define vkBeginCommandBuffer vkd.BeginCommandBuffer
#define vkEndCommandBuffer vkd.EndCommandBuffer
#define vkResetCommandBuffer vkd.ResetCommandBuffer
#define vkCmdBeginRenderPass vkd.CmdBeginRenderPass
#define vkCmdEndRenderPass vkd.CmdEndRenderPass
#define vkCmdBindPipeline vkd.CmdBindPipeline
#define vkCmdBindDescriptorSets vkd.CmdBindDescriptorSets
#define vkCmdBindVertexBuffers vkd.CmdBindVertexBuffers
#define vkCmdPushConstants vkd.CmdPushConstants
#define vkCmdSetViewport vkd.CmdSetViewport
#define vkCmdSetScissor vkd.CmdSetScissor
#define vkCmdDraw vkd.CmdDraw
#define vkCmdPipelineBarrier vkd.CmdPipelineBarrier
#define vkCmdCopyBufferToImage vkd.CmdCopyBufferToImage
#define vkCmdBlitImage vkd.CmdBlitImage
#define vkCmdCopyImage vkd.CmdCopyImage
#define vkCmdDispatch vkd.CmdDispatch

#define vkQueueSubmit vkd.QueueSubmit
#define vkQueueWaitIdle vkd.QueueWaitIdle
#define vkQueuePresentKHR vkd.QueuePresentKHR

#define vkCreateSwapchainKHR vkd.CreateSwapchainKHR
#define vkDestroySwapchainKHR vkd.DestroySwapchainKHR
#define vkGetSwapchainImagesKHR vkd.GetSwapchainImagesKHR
#define vkAcquireNextImageKHR vkd.AcquireNextImageKHR

#undef WFG_VK_HIDDEN
