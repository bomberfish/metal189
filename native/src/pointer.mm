// Copyright 2026 bomberfish. Licensed under the Apache License, Version 2.0.
//
// metal189: trackpad and mouse handling while the game has the pointer (in game, not in menus).
// Each pointer movement is told apart by the device that sent it (the event's sender, an I/O
// registry entry: the trackpad is an AppleMultitouchTrackpadHIDEventDriver), and trackpad
// movement is dropped when it is likely a palm's rather than the aiming finger's:
// - while a contact larger than a finger (a palm) touches the trackpad,
// - for a moment after a contact lands or lifts (the pointer jumps as macOS re-tracks),
// - optionally while more than one contact touches,
// - when a single movement is a jump far beyond any aiming movement,
// - or always / while a mouse is in use (Trackpad Aiming).
// Trackpad and mouse movement each get their own sensitivity. Contacts come from the private
// MultitouchSupport framework (loaded at run time; without it, the contact-based filters do
// nothing). The filter sits where the game takes events off the queue
// (-[NSApplication nextEventMatchingMask:untilDate:inMode:dequeue:]): GLFW (1.21.1) and SDL (26.3)
// both read pointer movement from the events they take there, SDL sometimes before dispatching
// them, so a monitor on dispatch would be too late for it.
#import <TargetConditionals.h>
#if TARGET_OS_OSX
#import <AppKit/AppKit.h>
#import <IOKit/IOKitLib.h>
#import <QuartzCore/QuartzCore.h>
#include <atomic>
#include <cmath>
#include <dlfcn.h>
#include <objc/runtime.h>
#include <mutex>
#include <unordered_map>
#include "m189.h"

namespace {

// ---- settings (m189PointerConfigure) ----
enum : int {
    P_TRACKPAD_AIM,       // 0 on, 1 off while a mouse is in use, 2 off
    P_MOUSE_GRACE_MS,     // "in use": a mouse moved this recently
    P_TRACKPAD_SENS,      // percent
    P_MOUSE_SENS,         // percent
    P_PALM_REJECTION,     // 0/1: drop trackpad movement while a palm-sized contact touches
    P_PALM_SIZE,          // contact size (major axis, the framework's units: about tenths of a cm) above which it is a palm
    P_SETTLE_MS,          // drop trackpad movement this long after a contact lands or lifts
    P_SINGLE_CONTACT,     // 0/1: drop trackpad movement while more than one contact touches
    P_JUMP_LIMIT,         // points per event above which trackpad movement is dropped (0: off)
    P_COUNT
};
std::atomic<int> g_cfg[P_COUNT];
std::atomic<bool> g_grabbed{false};
std::atomic<bool> g_debug{false};
bool g_hooked = false;
IMP g_nextEvent = nullptr;   // NSApplication's own nextEventMatchingMask:untilDate:inMode:dequeue:

// ---- trackpad contacts (MultitouchSupport, its own thread) ----
struct MTPoint { float x, y; };
struct MTReadout { MTPoint pos, vel; };
struct MTContact {   // the framework's Finger record
    int frame;
    double timestamp;
    int identifier, state, unknown1, unknown2;
    MTReadout normalized;
    float size;
    int unknown3;
    float angle, majorAxis, minorAxis;
    MTReadout mm;
    int unknown4[2];
    float unknown5;
};
typedef void* MTDeviceRef;
typedef int (*MTContactCallback)(MTDeviceRef, MTContact*, int, double, int);

std::atomic<int> g_contacts{0};             // touching now
std::atomic<float> g_largest{0.f};          // largest major axis touching now
std::atomic<double> g_contactsChanged{0.0}; // when a contact last landed or lifted (CACurrentMediaTime)
std::atomic<double> g_palmSeen{0.0};        // when a palm-sized contact last touched
std::atomic<float> g_maxSeen{0.f};          // largest contact since the last status read (calibration)
std::atomic<bool> g_mtStarted{false};

int contactFrame(MTDeviceRef, MTContact* c, int n, double, int) {
    int touching = 0;
    float largest = 0.f;
    for (int i = 0; i < n; i++) {
        // states: 1 not tracking, 2 starting, 3 hovering, 4 making contact, 5 touching, 6 breaking, 7 lingering
        if (c[i].state < 3 || c[i].state > 6) continue;
        touching++;
        largest = std::max(largest, c[i].majorAxis);
    }
    double now = CACurrentMediaTime();
    if (touching != g_contacts.exchange(touching)) g_contactsChanged.store(now);
    g_largest.store(largest);
    if (largest > g_maxSeen.load()) g_maxSeen.store(largest);
    int palm = g_cfg[P_PALM_SIZE].load();
    if (palm > 0 && largest >= (float)palm) g_palmSeen.store(now);
    return 0;
}

void startContacts() {
    if (g_mtStarted.exchange(true)) return;
    void* fw = dlopen("/System/Library/PrivateFrameworks/MultitouchSupport.framework/MultitouchSupport", RTLD_LAZY);
    if (!fw) {
        m189::log("pointer: no MultitouchSupport (trackpad contact filters off)");
        return;
    }
    auto createList = (CFArrayRef (*)())dlsym(fw, "MTDeviceCreateList");
    auto registerCb = (void (*)(MTDeviceRef, MTContactCallback))dlsym(fw, "MTRegisterContactFrameCallback");
    auto start = (int (*)(MTDeviceRef, int))dlsym(fw, "MTDeviceStart");
    if (!createList || !registerCb || !start) {
        m189::log("pointer: MultitouchSupport without the expected functions (trackpad contact filters off)");
        return;
    }
    CFArrayRef list = createList();
    int n = list ? (int)CFArrayGetCount(list) : 0;
    for (int i = 0; i < n; i++) {
        MTDeviceRef d = (MTDeviceRef)CFArrayGetValueAtIndex(list, i);
        registerCb(d, contactFrame);
        start(d, 0);
    }
    m189::log("pointer: watching %d trackpad%s", n, n == 1 ? "" : "s");
    // (the list is kept: the devices must stay alive)
}

// ---- which device sent an event ----
enum Kind : int { UNKNOWN, TRACKPAD, MOUSE };
std::mutex g_kindLock;
std::unordered_map<int64_t, int> g_kinds;   // sender (registry entry id) -> Kind

int classify(int64_t sender) {
    if (sender == 0) return UNKNOWN;
    {
        std::lock_guard<std::mutex> lk(g_kindLock);
        auto it = g_kinds.find(sender);
        if (it != g_kinds.end()) return it->second;
    }
    int kind = UNKNOWN;
    char product[128] = "?";
    io_service_t s = IOServiceGetMatchingService(kIOMainPortDefault, IORegistryEntryIDMatching((uint64_t)sender));
    if (s) {
        io_name_t cls = {0};
        IOObjectGetClass(s, cls);
        CFTypeRef p = IORegistryEntrySearchCFProperty(s, kIOServicePlane, CFSTR("Product"), kCFAllocatorDefault,
                                                      kIORegistryIterateRecursively | kIORegistryIterateParents);
        if (p && CFGetTypeID(p) == CFStringGetTypeID()) CFStringGetCString((CFStringRef)p, product, sizeof product, kCFStringEncodingUTF8);
        if (p) CFRelease(p);
        // the built-in and Magic Trackpads' driver (not the Magic Mouse's multitouch one, nor the
        // keyboard's, which shares the product name "Apple Internal Keyboard / Trackpad")
        bool trackpad = IOObjectConformsTo(s, "AppleMultitouchTrackpadHIDEventDriver") || (strstr(cls, "Trackpad") && !strstr(cls, "Mouse"));
        kind = trackpad ? TRACKPAD : MOUSE;
        m189::log("pointer: movement from \"%s\" (%s): %s", product, cls, trackpad ? "trackpad" : "mouse");
        IOObjectRelease(s);
    }
    std::lock_guard<std::mutex> lk(g_kindLock);
    g_kinds[sender] = kind;
    return kind;
}

std::atomic<double> g_mouseMoved{-1e9};
std::atomic<int> g_dropped{0};
double g_restX[3], g_restY[3];   // per kind: what scaling left over (events carry whole points)

NSEvent* rescale(NSEvent* e, double s, int kind) {
    if (std::fabs(s - 1.0) < 1e-3) return e;
    double x = e.deltaX * s + g_restX[kind], y = e.deltaY * s + g_restY[kind];
    double ix = std::trunc(x + std::copysign(1e-6, x)), iy = std::trunc(y + std::copysign(1e-6, y));
    g_restX[kind] = x - ix;
    g_restY[kind] = y - iy;
    CGEventRef cg = CGEventCreateCopy(e.CGEvent);
    if (!cg) return e;
    CGEventSetIntegerValueField(cg, kCGMouseEventDeltaX, (int64_t)ix);
    CGEventSetIntegerValueField(cg, kCGMouseEventDeltaY, (int64_t)iy);
    CGEventSetDoubleValueField(cg, kCGMouseEventDeltaX, ix);
    CGEventSetDoubleValueField(cg, kCGMouseEventDeltaY, iy);
    NSEvent* out = [NSEvent eventWithCGEvent:cg];
    CFRelease(cg);
    return out ? out : e;
}

}  // namespace

// The filter itself (also called directly by tests): the event to dispatch, or nil to drop it.
// sender: the event's device (CGEvent field 87), passed so tests can give one.
extern "C" __attribute__((visibility("default"))) NSEvent* m189PointerFilter(NSEvent* e, int64_t sender) {
    if (!g_grabbed.load()) return e;
    int kind = classify(sender);
    double now = CACurrentMediaTime();
    // an unknown sender is the trackpad when a contact is on it (otherwise a mouse)
    if (kind == UNKNOWN) kind = g_contacts.load() > 0 ? TRACKPAD : MOUSE;
    if (kind == MOUSE) {
        g_mouseMoved.store(now);
        return rescale(e, g_cfg[P_MOUSE_SENS].load() / 100.0, MOUSE);
    }
    const char* why = nullptr;
    int aim = g_cfg[P_TRACKPAD_AIM].load();
    double dist = std::hypot(e.deltaX, e.deltaY);
    if (aim == 2) why = "trackpad aiming off";
    else if (aim == 1 && now - g_mouseMoved.load() < g_cfg[P_MOUSE_GRACE_MS].load() / 1000.0) why = "a mouse is in use";
    else if (g_cfg[P_PALM_REJECTION].load() && now - g_palmSeen.load() < 0.05) why = "palm on the trackpad";
    else if (now - g_contactsChanged.load() < g_cfg[P_SETTLE_MS].load() / 1000.0) why = "a contact landed or lifted";
    else if (g_cfg[P_SINGLE_CONTACT].load() && g_contacts.load() > 1) why = "more than one contact";
    else if (g_cfg[P_JUMP_LIMIT].load() > 0 && dist > g_cfg[P_JUMP_LIMIT].load()) why = "a sudden jump";
    if (why) {
        g_dropped.fetch_add(1);
        if (g_debug.load()) m189::log("pointer: dropped trackpad movement (%.1f, %.1f): %s", e.deltaX, e.deltaY, why);
        return nil;
    }
    return rescale(e, g_cfg[P_TRACKPAD_SENS].load() / 100.0, TRACKPAD);
}

namespace {

bool isMove(NSEvent* e) {
    switch (e.type) {
        case NSEventTypeMouseMoved:
        case NSEventTypeLeftMouseDragged:
        case NSEventTypeRightMouseDragged:
        case NSEventTypeOtherMouseDragged: return true;
        default: return false;
    }
}

// The queue's next event, with pointer movement filtered: dropped movement is taken off the queue
// and the next event returned instead (without waiting again).
NSEvent* nextEvent(id self, SEL sel, NSEventMask mask, NSDate* until, NSRunLoopMode mode, BOOL dequeue) {
    auto next = (NSEvent* (*)(id, SEL, NSEventMask, NSDate*, NSRunLoopMode, BOOL))g_nextEvent;
    for (;;) {
        NSEvent* e = next(self, sel, mask, until, mode, dequeue);
        if (!e || !dequeue || !g_grabbed.load() || !isMove(e)) return e;
        NSEvent* f = m189PointerFilter(e, CGEventGetIntegerValueField(e.CGEvent, (CGEventField)87));
        if (f) return f;
        until = [NSDate distantPast];
    }
}

}  // namespace

// Settings, in the order of the enum above. The first call starts the filter (main thread).
extern "C" __attribute__((visibility("default"))) void m189PointerConfigure(const int32_t* v, int n) {
    for (int i = 0; i < P_COUNT && i < n; i++) g_cfg[i].store(v[i]);
    if (getenv("METAL189_POINTER_DEBUG")) g_debug.store(true);
    if (g_hooked) return;
    g_hooked = true;
    startContacts();
    Method m = class_getInstanceMethod([NSApplication class], @selector(nextEventMatchingMask:untilDate:inMode:dequeue:));
    if (!m) {
        m189::log("pointer: no event queue to filter");
        return;
    }
    g_nextEvent = method_setImplementation(m, (IMP)nextEvent);
    // an application subclass (SDL's) may override it: filter there too
    Class app = NSApp ? object_getClass(NSApp) : nil;
    if (app && app != [NSApplication class]) {
        Method sub = class_getInstanceMethod(app, @selector(nextEventMatchingMask:untilDate:inMode:dequeue:));
        if (sub && sub != m) m189::log("pointer: %s overrides the event queue (filtered through NSApplication's)", class_getName(app));
    }
}

// Whether the game has the pointer (in game, not in a menu): the filter only acts then.
extern "C" __attribute__((visibility("default"))) void m189PointerGrabbed(bool grabbed) { g_grabbed.store(grabbed); }

// Calibration: {contacts touching now, largest contact now, largest since the last call, trackpad movements dropped}
extern "C" __attribute__((visibility("default"))) void m189PointerStatus(float* out) {
    out[0] = (float)g_contacts.load();
    out[1] = g_largest.load();
    out[2] = g_maxSeen.exchange(0.f);
    out[3] = (float)g_dropped.load();
}
#endif
