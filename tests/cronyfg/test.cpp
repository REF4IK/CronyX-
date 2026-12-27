// Run the production compute chain against procedurally rendered ground truth.
#include <cassert>
#include <cstdio>
#include <cmath>
#include <chrono>
#include <algorithm>
#include <vulkan/vulkan.h>
#define private public
#include "cronyfg_chain.h"
#undef private
#define __android_log_print(...) ((void)0)
#define RLOG_E(...) fprintf(stderr, __VA_ARGS__)
#include "host.inc"

constexpr int W=FG_720P ? 1280 : 384, H=FG_720P ? 720 : 256, bytes=W*H*4;
struct Scene { const char* name; int dx,dy; bool object=false, textured=false; };
uint32_t pixel(int x,int y,Scene s,float t) {
    if (y<12 && x<100) return (x%5<2) ? 0xffffffff : 0xff000000;
    double u=x*(256.0/H)-s.dx*t, v=y*(256.0/H)-s.dy*t;
    bool front=s.object && u>=100 && u<164 && v>=60 && v<170;
    if(s.object && !front) { u=x*(256.0/H); v=y*(256.0/H); }
    double l=110+36*sin(.12*u+.04*v)+32*cos(.17*v-.03*u)+28*sin(.33*u)*cos(.27*v);
    if (s.textured) {
        // Irregular tiles with high-contrast edges and a smooth gradient.
        unsigned hash=unsigned(int(floor(u/11)))*73856093u ^ unsigned(int(floor(v/7)))*19349663u;
        hash ^= hash >> 13;
        l=32+(hash%160)+28*cos(.075*u+.19*v);
    }
    unsigned c=unsigned(l);
    return 0xff000000 | c<<16 | c<<8 | (front ? 255 : c);
}
void check(VkResult r) { if(r!=VK_SUCCESS) { fprintf(stderr,"Vulkan %d\n",r); std::abort(); } }
int main() {
    printf("Resolution %dx%d\n",W,H);
    VkInstanceCreateInfo ic{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    VkInstance instance; check(vkCreateInstance(&ic,nullptr,&instance));
    uint32_t n=1; VkPhysicalDevice gpu; check(vkEnumeratePhysicalDevices(instance,&n,&gpu));
    assert(n==1);
    VkPhysicalDeviceProperties props; vkGetPhysicalDeviceProperties(gpu,&props); puts(props.deviceName);
    float priority=1;
    VkDeviceQueueCreateInfo qc{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
    qc.queueCount=1; qc.pQueuePriorities=&priority;
    VkDeviceCreateInfo dc{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
    VkPhysicalDeviceFeatures features{}; features.shaderStorageImageExtendedFormats=VK_TRUE;
    dc.pEnabledFeatures=&features; dc.queueCreateInfoCount=1; dc.pQueueCreateInfos=&qc;
    VkDevice d; check(vkCreateDevice(gpu,&dc,nullptr,&d));
    VkQueue q; vkGetDeviceQueue(d,0,0,&q);
    VkCommandPoolCreateInfo pc{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    pc.flags=VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    VkCommandPool pool; check(vkCreateCommandPool(d,&pc,nullptr,&pool));
    VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    ca.commandPool=pool; ca.commandBufferCount=1;
    VkCommandBuffer cmd; check(vkAllocateCommandBuffers(d,&ca,&cmd));
    VkBufferCreateInfo bc{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
    bc.size=5*bytes; bc.usage=VK_BUFFER_USAGE_TRANSFER_SRC_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    VkBuffer buf; check(vkCreateBuffer(d,&bc,nullptr,&buf));
    VkMemoryRequirements req; vkGetBufferMemoryRequirements(d,buf,&req);
    VkMemoryAllocateInfo ma{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO}; ma.allocationSize=req.size;
    VkPhysicalDeviceMemoryProperties mem; vkGetPhysicalDeviceMemoryProperties(gpu,&mem);
    auto flags=VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    while(ma.memoryTypeIndex<mem.memoryTypeCount && (!(req.memoryTypeBits&(1u<<ma.memoryTypeIndex)) ||
          (mem.memoryTypes[ma.memoryTypeIndex].propertyFlags&flags)!=flags)) ++ma.memoryTypeIndex;
    assert(ma.memoryTypeIndex<mem.memoryTypeCount);
    VkDeviceMemory alloc; check(vkAllocateMemory(d,&ma,nullptr,&alloc));
    check(vkBindBufferMemory(d,buf,alloc,0)); void* mapped;
    check(vkMapMemory(d,alloc,0,bc.size,0,&mapped)); auto data=static_cast<uint32_t*>(mapped);
    {
        VkTable table; cronyfg::Chain chain(table,d,gpu);
        cronyfg::Chain::Image img[5]{};
        for(auto& i:img) assert(chain.createImage(i,W,H,VK_FORMAT_R8G8B8A8_UNORM));
        VkBufferImageCopy copy{}; copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        copy.imageExtent={W,H,1};
        auto barrier=[&](int i,VkImageLayout old,VkAccessFlags src,VkAccessFlags dst){
            VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
            b.image=img[i].image; b.oldLayout=old; b.newLayout=VK_IMAGE_LAYOUT_GENERAL;
            b.srcAccessMask=src; b.dstAccessMask=dst;
            b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                                 0,0,nullptr,0,nullptr,1,&b);
        };
        Scene cases[]={{"still",0,0},{"slow",4,0},{"pan",16,0},{"vertical",0,-16},
                       {"diagonal",12,12},{"fast",24,-4},{"object",24,0,true},
                       {"reverse",-21,3},{"tilt",5,-19},{"mixed",9,6},{"small",-2,1},
                       {"tiles",-7,2,false,true},{"tilesY",0,13,false,true},
                       {"tilesFast",23,5,false,true},{"tilesLeft",-18,-8,false,true},
                       {"tilesUp",6,-22,false,true},{"tilesDiag",17,15,false,true},
                       {"tilesNear",2,-1,false,true},{"tilesObj",19,4,true,true}};
        for(int preset:{2,3}) for(auto s:cases) {
            auto quality=cronyfg::presetAt(preset); chain.setQuality(quality);
            assert(chain.prepare(W,H,quality.flowShort));
            printf("preset %d %-9s",preset,s.name);
            for(int mult=2;mult<=4;++mult) {
                VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
                check(vkBeginCommandBuffer(cmd,&begin));
                for(int i=0;i<2;++i) {
                    for(int y=0;y<H;++y) for(int x=0;x<W;++x) data[i*W*H+y*W+x]=pixel(x,y,s,i);
                    barrier(i,VK_IMAGE_LAYOUT_UNDEFINED,0,VK_ACCESS_TRANSFER_WRITE_BIT);
                    copy.bufferOffset=i*bytes;
                    vkCmdCopyBufferToImage(cmd,buf,img[i].image,VK_IMAGE_LAYOUT_GENERAL,1,&copy);
                    barrier(i,VK_IMAGE_LAYOUT_GENERAL,VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT);
                    chain.luma(cmd,img[i].view,i,W,H); chain.downsample(cmd,i);
                }
                chain.searchCoarse(cmd,1,false); chain.searchFine(cmd,1); chain.searchFwd(cmd,1); chain.refine(cmd,1);
                for(int j=1;j<mult;++j) {
                    int i=j+1;
                    chain.interp(cmd,img[i].image,img[0].view,img[1].view,img[i].view,j-1,mult-1,W,H);
                    barrier(i,VK_IMAGE_LAYOUT_GENERAL,VK_ACCESS_SHADER_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT);
                    copy.bufferOffset=i*bytes;
                    vkCmdCopyImageToBuffer(cmd,img[i].image,VK_IMAGE_LAYOUT_GENERAL,buf,1,&copy);
                }
                check(vkEndCommandBuffer(cmd)); VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
                submit.commandBufferCount=1; submit.pCommandBuffers=&cmd;
                check(vkQueueSubmit(q,1,&submit,nullptr)); check(vkQueueWaitIdle(q));
#ifdef __ANDROID__
                // Replay only after initialization. Includes transfers and queue wait.
                if (mult==2) {
                    using namespace std::chrono;
                    double times[21];
                    for(double& ms:times) {
                        auto start=steady_clock::now();
                        check(vkQueueSubmit(q,1,&submit,nullptr)); check(vkQueueWaitIdle(q));
                        ms=duration<double,std::milli>(steady_clock::now()-start).count();
                    }
                    std::sort(times,times+21);
                    printf(" %.3fms",times[10]);
                }
#endif
                double error=0;
                for(int j=1;j<mult;++j) for(int y=0;y<H;++y) for(int x=0;x<W;++x) {
                    auto gt=pixel(x,y,s,float(j)/mult), got=data[(j+1)*W*H+y*W+x];
                    if((x<100 && y<12)||(!s.dx&&!s.dy)) assert(gt==got);
                    for(int k:{0,8,16}) error+=abs(int((gt>>k)&255)-int((got>>k)&255));
                }
                printf(" x%d MAE %.3f",mult,error/(3*W*H*(mult-1)));
            }
            puts("");
        }
        for(auto& i:img) chain.destroyImage(i);
    }
    vkUnmapMemory(d,alloc); vkDestroyBuffer(d,buf,nullptr); vkFreeMemory(d,alloc,nullptr);
    vkDestroyCommandPool(d,pool,nullptr); vkDestroyDevice(d,nullptr); vkDestroyInstance(instance,nullptr);
}
