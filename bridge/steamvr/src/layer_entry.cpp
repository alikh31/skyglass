// Entry point of the capture layer (loaded into SteamVR's compositor). Tells the layer where the driver
// wrote the display description, then hands over to the layer code from ALVR.
#include <cstdlib>
#include <string>
#include <vulkan/vk_layer.h>

extern "C" const char* g_sessionPath;
extern "C" VKAPI_ATTR VkResult VKAPI_CALL wsi_layer_Negotiate(VkNegotiateLayerInterface* nli);

extern "C" __attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL SKYGLASS_Negotiate(VkNegotiateLayerInterface* nli) {
    static std::string path;
    const char* rt = getenv("XDG_RUNTIME_DIR");
    path = std::string(rt && *rt ? rt : "/tmp") + "/skyglass-bridge/session.json";
    g_sessionPath = path.c_str();
    return wsi_layer_Negotiate(nli);
}
