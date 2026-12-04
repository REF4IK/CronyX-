#ifndef FRAMEGEN_ENGINE_H
#define FRAMEGEN_ENGINE_H
/*
 * C face of the optional Wayland WFG engine for framegen_bridge.c.
 *
 * framegen_engine_wfg.c drives vkr_dis on the compositor's Turnip device. A build without
 * the WFG target compiles framegen_engine_stub.c instead and generates nothing.
 *
 * Every function runs on the compositor thread.
 */
#include <stdint.h>
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif
#include <vulkan/vulkan.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Probe the physical device and return the optional feature chain needed by WFG. `ring_fmt` is
 * the generation-ring format. NULL means WFG is not available or needs no extra feature chain. */
const void *fge_probe(PFN_vkGetInstanceProcAddr gipa, VkInstance inst, VkPhysicalDevice pd,
                      VkFormat ring_fmt);
/* The device exists; resolve WFG entry points. features_enabled reports whether the probe's
 * requested storage-image feature chain was accepted by vkCreateDevice. */
void fge_device_ready(PFN_vkGetInstanceProcAddr gipa, VkInstance inst, VkPhysicalDevice pd,
                      VkDevice dev, VkQueue queue, uint32_t qfam, int features_enabled);
/* 1 when WFG (kind 1) can run on this device. */
int fge_caps_ok(int kind);
/* Why WFG is unavailable ("supported" when it passes); static string. */
const char *fge_caps_reason(void);
/* 1 when WFG can generate in `fmt` on this device, beyond the ring format probed at fge_probe. */
int fge_format_ok(VkFormat fmt);

/* Create WFG for engine kind 1. 0 = ready, -1 = failed. Only one instance exists. */
int fge_start(int kind);
void fge_stop(void);
/* WFG came up but later found it cannot generate (chain build failed). */
int fge_unavailable(void);
void fge_configure(uint32_t multiplier, float flow_scale, float refresh_hz, int flow_min_side,
                   int target_fps);   /* WFG uses flow_min_side and target_fps. */
/* Build/rebuild the chain for this extent. 1 = chain valid. */
int fge_prepare(uint32_t w, uint32_t h, VkFormat fmt);
/* How many frames to generate for this source frame (0 until the history is valid). */
uint32_t fge_plan(uint32_t capacity, uint64_t source_frames, float presented_rate);
/* Take the scene image (GENERAL) as frame N and run the shared part of the chain. */
void fge_process(VkCommandBuffer cmd, VkImage source, uint32_t w, uint32_t h, uint32_t gens);
/* Synthesise generated frame g of `count` into a storage image (GENERAL). */
void fge_generate(VkCommandBuffer cmd, uint32_t g, uint32_t count, VkImage img, VkImageView view,
                  uint32_t w, uint32_t h);
/* The generation targets were recreated: drop cached descriptors. */
void fge_forget_targets(void);
/* Engine-side telemetry: accepted generations, source rate (0 = engine has none), thermal. */
void fge_telemetry(float *accepted, float *source_rate, float *thermal);
const char *fge_engine_name(int kind);
/* Build provenance for the start log line. */
const char *fge_build_info(void);

#ifdef __cplusplus
}
#endif
#endif
