# metal189 native library + shader library
JAVA_HOME ?= /Library/Java/JavaVirtualMachines/zulu-8.jdk/Contents/Home
BUILD     := build
SRC       := $(wildcard src/*.mm)
OBJ       := $(patsubst src/%.mm,$(BUILD)/obj/%.o,$(SRC))
HDR       := $(wildcard src/*.h) $(wildcard shaders/*.h)
SHADERS   := $(wildcard shaders/*.metal)
AIR       := $(patsubst shaders/%.metal,$(BUILD)/air/%.air,$(SHADERS))

CXXFLAGS  := -std=c++20 -O2 -g -fobjc-arc -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter \
             -mmacosx-version-min=26.0 -arch arm64 -arch x86_64 \
             -I$(JAVA_HOME)/include -I$(JAVA_HOME)/include/darwin -Isrc -Ishaders
LDFLAGS   := -dynamiclib -arch arm64 -arch x86_64 -mmacosx-version-min=26.0 \
             -framework Cocoa -framework Metal -framework MetalFX -framework QuartzCore -framework CoreVideo \
             -framework IOKit -framework CoreGraphics -framework ImageIO -framework UniformTypeIdentifiers -install_name @rpath/libmetal189.dylib
MTLFLAGS  := -std=metal4.0 -O3 -ffast-math -Ishaders -Wall

all: $(BUILD)/libmetal189.dylib $(BUILD)/metal189.metallib

$(BUILD)/obj/%.o: src/%.mm $(HDR)
	@mkdir -p $(dir $@)
	clang++ $(CXXFLAGS) -c $< -o $@

$(BUILD)/libmetal189.dylib: $(OBJ)
	clang++ $(LDFLAGS) $(OBJ) -o $@

$(BUILD)/air/%.air: shaders/%.metal $(wildcard shaders/*.h)
	@mkdir -p $(dir $@)
	xcrun -sdk macosx metal $(MTLFLAGS) -c $< -o $@

$(BUILD)/metal189.metallib: $(AIR)
	xcrun -sdk macosx metallib $(AIR) -o $@

# ---- iOS (experimental, for launchers such as PojavLauncher): arm64, iOS 26 (Metal 4) ----
IOS_BUILD    := build-ios
IOS_SDK      := $(shell xcrun --sdk iphoneos --show-sdk-path)
IOS_OBJ      := $(patsubst src/%.mm,$(IOS_BUILD)/obj/%.o,$(SRC))
IOS_AIR      := $(patsubst shaders/%.metal,$(IOS_BUILD)/air/%.air,$(SHADERS))
IOS_CXXFLAGS := -std=c++20 -O2 -g -fobjc-arc -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter \
                -isysroot $(IOS_SDK) -miphoneos-version-min=26.0 -arch arm64 \
                -I$(JAVA_HOME)/include -I$(JAVA_HOME)/include/darwin -Isrc -Ishaders
IOS_LDFLAGS  := -dynamiclib -isysroot $(IOS_SDK) -miphoneos-version-min=26.0 -arch arm64 \
                -framework Foundation -framework UIKit -framework Metal -framework MetalFX -framework QuartzCore \
                -framework CoreGraphics -framework ImageIO -framework UniformTypeIdentifiers \
                -install_name @rpath/libmetal189.dylib

ios: $(IOS_BUILD)/libmetal189.dylib $(IOS_BUILD)/metal189.metallib

$(IOS_BUILD)/obj/%.o: src/%.mm $(HDR)
	@mkdir -p $(dir $@)
	clang++ $(IOS_CXXFLAGS) -c $< -o $@

# iOS loads only signed code: ad-hoc unless IOS_SIGN_IDENTITY names the launcher's team
# identity (a launcher may also re-sign it, or bypass library validation while debugged)
IOS_SIGN_IDENTITY ?= -
$(IOS_BUILD)/libmetal189.dylib: $(IOS_OBJ)
	clang++ $(IOS_LDFLAGS) $(IOS_OBJ) -o $@
	codesign --force --timestamp=none --sign "$(IOS_SIGN_IDENTITY)" $@

$(IOS_BUILD)/air/%.air: shaders/%.metal $(wildcard shaders/*.h)
	@mkdir -p $(dir $@)
	xcrun -sdk iphoneos metal $(MTLFLAGS) -c $< -o $@

$(IOS_BUILD)/metal189.metallib: $(IOS_AIR)
	xcrun -sdk iphoneos metallib $(IOS_AIR) -o $@

clean:
	rm -rf $(BUILD) $(IOS_BUILD) $(MODERN_BUILD) $(GL_BUILD)

.PHONY: all ios clean

# ---- modern (Fabric, Minecraft 26.3): the Metal 4 renderpearl backend and the engine, arm64, macOS 26 ----
MODERN_BUILD    := build-modern
MODERN_JAVA     ?= /Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home
MODERN_SRC      := $(filter-out src/platform_ios.mm,$(SRC)) $(wildcard modern/*.mm)
MODERN_OBJ      := $(patsubst %.mm,$(MODERN_BUILD)/obj/%.o,$(MODERN_SRC))
MODERN_AIR      := $(patsubst shaders/%.metal,$(MODERN_BUILD)/air/%.air,$(SHADERS))
MODERN_CXXFLAGS := -std=c++20 -O2 -g -fobjc-arc -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter \
                   -mmacosx-version-min=26.0 -arch arm64 -Isrc -Ishaders -Imodern \
                   -I$(MODERN_JAVA)/include -I$(MODERN_JAVA)/include/darwin
MODERN_LDFLAGS  := -dynamiclib -arch arm64 -mmacosx-version-min=26.0 \
                   -framework Cocoa -framework Metal -framework MetalFX -framework QuartzCore -framework CoreVideo \
                   -framework IOKit -framework CoreGraphics -framework ImageIO -framework UniformTypeIdentifiers \
                   -install_name @rpath/libmetal189.dylib

modern: $(MODERN_BUILD)/libmetal189.dylib $(MODERN_BUILD)/metal189.metallib

$(MODERN_BUILD)/obj/%.o: %.mm $(HDR) $(wildcard modern/*.h)
	@mkdir -p $(dir $@)
	clang++ $(MODERN_CXXFLAGS) -c $< -o $@

$(MODERN_BUILD)/libmetal189.dylib: $(MODERN_OBJ)
	clang++ $(MODERN_LDFLAGS) $(MODERN_OBJ) -o $@

$(MODERN_BUILD)/air/%.air: shaders/%.metal $(wildcard shaders/*.h)
	@mkdir -p $(dir $@)
	xcrun -sdk macosx metal $(MTLFLAGS) -c $< -o $@

$(MODERN_BUILD)/metal189.metallib: $(MODERN_AIR)
	xcrun -sdk macosx metallib $(MODERN_AIR) -o $@

.PHONY: modern

# ---- gl (Minecraft 1.21.1, Fabric and NeoForge): the engine composited into Minecraft's OpenGL
# frame through IOSurfaces, JNI (Java 21), arm64, macOS 26 ----
GL_BUILD    := build-gl
GL_JAVA     ?= /Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home
GL_SRC      := $(filter-out src/platform_ios.mm src/jni_entry.mm,$(SRC)) $(wildcard gl/*.mm)
GL_OBJ      := $(patsubst %.mm,$(GL_BUILD)/obj/%.o,$(GL_SRC))
GL_AIR      := $(patsubst shaders/%.metal,$(GL_BUILD)/air/%.air,$(SHADERS))
GL_CXXFLAGS := -std=c++20 -O2 -g -fobjc-arc -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter \
               -mmacosx-version-min=26.0 -arch arm64 -Isrc -Ishaders -Igl -DGL_SILENCE_DEPRECATION \
               -I$(GL_JAVA)/include -I$(GL_JAVA)/include/darwin
GL_LDFLAGS  := -dynamiclib -arch arm64 -mmacosx-version-min=26.0 \
               -framework Cocoa -framework Metal -framework MetalFX -framework QuartzCore -framework CoreVideo \
               -framework IOKit -framework IOSurface -framework OpenGL -framework CoreGraphics -framework ImageIO \
               -framework UniformTypeIdentifiers -install_name @rpath/libmetal189.dylib

gl: $(GL_BUILD)/libmetal189.dylib $(GL_BUILD)/metal189.metallib

$(GL_BUILD)/obj/%.o: %.mm $(HDR) $(wildcard gl/*.h)
	@mkdir -p $(dir $@)
	clang++ $(GL_CXXFLAGS) -c $< -o $@

$(GL_BUILD)/libmetal189.dylib: $(GL_OBJ)
	clang++ $(GL_LDFLAGS) $(GL_OBJ) -o $@

$(GL_BUILD)/air/%.air: shaders/%.metal $(wildcard shaders/*.h)
	@mkdir -p $(dir $@)
	xcrun -sdk macosx metal $(MTLFLAGS) -c $< -o $@

$(GL_BUILD)/metal189.metallib: $(GL_AIR)
	xcrun -sdk macosx metallib $(GL_AIR) -o $@

.PHONY: gl
