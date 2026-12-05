# Sky Glass SteamVR connector: one SteamVR driver and one Vulkan capture layer.
# Needs: g++ (C++17), pkg-config, nasm, libdrm, libva, X11 + Xrandr development files, xxd, and
# ./build-deps.sh run once (patched FFmpeg + Vulkan headers). Output in dist/: a driver folder SteamVR can register.
CXX ?= g++
CC ?= gcc
A := third_party/alvr
PKGS := libavcodec libavutil libavfilter vulkan libdrm x11 xrandr libva libva-drm
# FFmpeg and Vulkan headers come from ./build-deps.sh (build/deps/prefix), linked statically.
PC := PKG_CONFIG_PATH=$(CURDIR)/build/deps/prefix/lib/pkgconfig:$$PKG_CONFIG_PATH pkg-config
CXXFLAGS ?= -O2 -g
CXXFLAGS += -std=c++17 -fPIC -pthread -fvisibility=hidden -w
INC := -I$(A)/driver -I$(A)/driver/alvr_server -Ithird_party/openvr/headers -I../../native/skysource $(shell $(PC) --cflags $(PKGS))
LIBS := $(shell $(PC) --static --libs $(PKGS)) -Wl,-Bsymbolic -Lthird_party/openvr/bin/linux64 -lopenvr_api -ldl -lpthread -Wl,-rpath,'$$ORIGIN'

DRV_SRC := $(shell find $(A)/driver -name '*.cpp') src/core.cpp build/shaders.cpp
DRV_OBJ := $(patsubst %.cpp,build/drv/%.o,$(DRV_SRC)) build/drv/skysource.o
LAY_SRC := $(shell find $(A)/layer -name '*.cpp') src/layer_entry.cpp
LAY_OBJ := $(patsubst %.cpp,build/lay/%.o,$(LAY_SRC))
D := dist/skyglass

all: $(D)/bin/linux64/driver_skyglass.so $(D)/layer/libskyglass_capture_layer.so
	cp driver.vrdrivermanifest $(D)/
	mkdir -p $(D)/scripts && cp scripts/*.sh $(D)/scripts/ && cp bridge.conf.example README.md $(D)/
	cp third_party/alvr/layer/LICENSE $(D)/LICENSE-ALVR-capture-layer.txt
	cp third_party/ffmpeg/NOTICE.md $(D)/NOTICE-FFmpeg.md
	cp layer_manifest.json $(D)/layer/skyglass_capture_layer.json
	cp third_party/alvr/LICENSE $(D)/LICENSE-ALVR.txt
	cp third_party/openvr/LICENSE $(D)/LICENSE-OpenVR.txt
	cp third_party/openvr/bin/linux64/libopenvr_api.so $(D)/bin/linux64/

build/shaders.cpp: $(wildcard $(A)/driver/platform/linux/shader/*.spv)
	@mkdir -p build
	@{ echo '// generated: compiled compute shaders from third_party/alvr'; echo '#include "alvr_server/bindings.h"'; \
	  for n in quad color ffr rgbtoyuv420; do (cd $(A)/driver/platform/linux/shader && xxd -i $$n.comp.spv); done; \
	  echo 'extern "C" void sky_bridge_set_shaders() {'; \
	  echo ' QUAD_SHADER_COMP_SPV_PTR = quad_comp_spv; QUAD_SHADER_COMP_SPV_LEN = quad_comp_spv_len;'; \
	  echo ' COLOR_SHADER_COMP_SPV_PTR = color_comp_spv; COLOR_SHADER_COMP_SPV_LEN = color_comp_spv_len;'; \
	  echo ' FFR_SHADER_COMP_SPV_PTR = ffr_comp_spv; FFR_SHADER_COMP_SPV_LEN = ffr_comp_spv_len;'; \
	  echo ' RGBTOYUV420_SHADER_COMP_SPV_PTR = rgbtoyuv420_comp_spv; RGBTOYUV420_SHADER_COMP_SPV_LEN = rgbtoyuv420_comp_spv_len; }'; } > $@

build/drv/%.o: %.cpp
	@mkdir -p $(dir $@)
	$(CXX) $(CXXFLAGS) $(INC) -c $< -o $@
build/drv/skysource.o: ../../native/skysource/skysource.c
	@mkdir -p $(dir $@)
	$(CC) -O2 -g -fPIC -pthread -c $< -o $@
build/lay/%.o: %.cpp
	@mkdir -p $(dir $@)
	$(CXX) $(CXXFLAGS) -DVK_USE_PLATFORM_XLIB_XRANDR_EXT -I$(A)/layer -I$(A)/driver $(shell $(PC) --cflags vulkan x11 xrandr) -c $< -o $@

$(D)/bin/linux64/driver_skyglass.so: $(DRV_OBJ)
	@mkdir -p $(dir $@)
	$(CXX) -shared -o $@ $(DRV_OBJ) $(LIBS) -Wl,--no-undefined
$(D)/layer/libskyglass_capture_layer.so: $(LAY_OBJ)
	@mkdir -p $(dir $@)
	$(CXX) -shared -o $@ $(LAY_OBJ) -lpthread -Wl,--no-undefined

clean:
	rm -rf build dist
