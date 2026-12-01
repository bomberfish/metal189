// Copyright 2026 bomberfish. Licensed under the Apache License, Version 2.0.
//
// Loaded into test clients only (tools/*-test.sh, DYLD_INSERT_LIBRARIES): keeps a test client from
// disturbing the person at the computer.
// - The app never activates itself: GLFW and SDL activate on window creation and focus, which
//   takes keyboard focus and switches a display away from a fullscreen game.
// - Every window it opens is moved onto METAL189_TEST_SCREEN ("x,y,w,h": global display points,
//   top-left origin, as tools/other-display.swift prints them), shrunk to fit when larger.
#import <AppKit/AppKit.h>
#import <objc/runtime.h>

static NSRect g_target;      // Cocoa coordinates (bottom-left origin)
static BOOL g_haveTarget = NO;

static NSRect place(NSRect r) {
    if (!g_haveTarget) return r;
    NSPoint c = NSMakePoint(NSMidX(r), NSMidY(r));
    if (NSPointInRect(c, g_target) && NSContainsRect(g_target, r)) return r;
    r.size.width = MIN(r.size.width, g_target.size.width);
    r.size.height = MIN(r.size.height, g_target.size.height);
    r.origin.x = NSMidX(g_target) - r.size.width / 2;
    r.origin.y = NSMidY(g_target) - r.size.height / 2;
    return r;
}

static void swap(Class c, SEL sel, IMP imp, IMP* old) {
    Method m = class_getInstanceMethod(c, sel);
    if (!m) return;
    if (old) *old = method_getImplementation(m);
    method_setImplementation(m, imp);
}

static IMP o_initRect, o_initRectScreen, o_setFrame, o_setFrameAnimate, o_setOrigin, o_setTopLeft;

static id m_initRect(id self, SEL s, NSRect r, NSUInteger style, NSUInteger backing, BOOL defer) {
    return ((id (*)(id, SEL, NSRect, NSUInteger, NSUInteger, BOOL))o_initRect)(self, s, place(r), style, backing, defer);
}
static id m_initRectScreen(id self, SEL s, NSRect r, NSUInteger style, NSUInteger backing, BOOL defer, id screen) {
    return ((id (*)(id, SEL, NSRect, NSUInteger, NSUInteger, BOOL, id))o_initRectScreen)(self, s, place(r), style, backing, defer, nil);
}
static void m_setFrame(id self, SEL s, NSRect r, BOOL display) {
    ((void (*)(id, SEL, NSRect, BOOL))o_setFrame)(self, s, place(r), display);
}
static void m_setFrameAnimate(id self, SEL s, NSRect r, BOOL display, BOOL animate) {
    ((void (*)(id, SEL, NSRect, BOOL, BOOL))o_setFrameAnimate)(self, s, place(r), display, animate);
}
static void m_setOrigin(NSWindow* self, SEL s, NSPoint p) {
    NSRect r = place(NSMakeRect(p.x, p.y, self.frame.size.width, self.frame.size.height));
    ((void (*)(id, SEL, NSPoint))o_setOrigin)(self, s, r.origin);
}
static void m_setTopLeft(NSWindow* self, SEL s, NSPoint p) {
    NSSize sz = self.frame.size;
    NSRect r = place(NSMakeRect(p.x, p.y - sz.height, sz.width, sz.height));
    ((void (*)(id, SEL, NSPoint))o_setTopLeft)(self, s, NSMakePoint(r.origin.x, NSMaxY(r)));
}
static void m_noActivate(id self, SEL s, BOOL flag) {}
static void m_noActivate0(id self, SEL s) {}
static BOOL m_noActivateOptions(id self, SEL s, NSUInteger options) { return NO; }

__attribute__((constructor)) static void testwindow_init(void) {
    const char* t = getenv("METAL189_TEST_SCREEN");
    double x, y, w, h;
    if (t && sscanf(t, "%lf,%lf,%lf,%lf", &x, &y, &w, &h) == 4 && w > 0 && h > 0) {
        // global display points (top-left origin) -> Cocoa (bottom-left origin of the main display)
        CGRect main = CGDisplayBounds(CGMainDisplayID());
        g_target = NSMakeRect(x, main.size.height - (y + h), w, h);
        g_haveTarget = YES;
    }
    Class win = [NSWindow class];
    swap(win, @selector(initWithContentRect:styleMask:backing:defer:), (IMP)m_initRect, &o_initRect);
    swap(win, @selector(initWithContentRect:styleMask:backing:defer:screen:), (IMP)m_initRectScreen, &o_initRectScreen);
    swap(win, @selector(setFrame:display:), (IMP)m_setFrame, &o_setFrame);
    swap(win, @selector(setFrame:display:animate:), (IMP)m_setFrameAnimate, &o_setFrameAnimate);
    swap(win, @selector(setFrameOrigin:), (IMP)m_setOrigin, &o_setOrigin);
    swap(win, @selector(setFrameTopLeftPoint:), (IMP)m_setTopLeft, &o_setTopLeft);
    swap([NSApplication class], @selector(activateIgnoringOtherApps:), (IMP)m_noActivate, NULL);
    swap([NSApplication class], @selector(activate), (IMP)m_noActivate0, NULL);
    swap([NSRunningApplication class], @selector(activateWithOptions:), (IMP)m_noActivateOptions, NULL);
    fprintf(stderr, "metal189 testwindow: no activation; windows on %s\n", g_haveTarget ? t : "(any display)");
}
