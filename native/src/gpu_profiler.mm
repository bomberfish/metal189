// metal189: per-pass GPU timing from Metal 4 timestamps.
//
// A timestamp is written into the command buffer at the start of the frame (profBeginFrame),
// before each named pass (profRender, profCompute, profBlit, profAccel: called just before the
// pass is encoded) and at its end (profEndFrame). A name's time is from its timestamp to the next
// one, so work between named passes (MetalFX, small unnamed passes) counts towards the pass before
// it. Passes run in recording order (the M4 encoders start with a barrier), so the times add up to
// the frame. Logged every 300 frames.
#import "gpu_profiler.h"
#include <map>
#include <mutex>
#include <string>

namespace m189 {

extern bool g_optGpuStats;

namespace {

constexpr int kSlots = kFramesInFlight + 1;
constexpr int kMaxStamps = 96;  // per frame

id<MTL4CounterHeap> g_heap = nil;
bool g_tried = false;
int g_slot = 0;
int g_used = 0;
M4Cmd* g_cmd = nil;   // the frame being recorded
std::vector<const char*> g_names[kSlots];   // the name of the time after each stamp (the last: none)
double g_nsPerTick = 1.0;

std::mutex g_mu;
std::map<std::string, std::pair<double, int>> g_acc;
double g_total = 0.0;
int g_frames = 0;

bool init() {
    if (g_tried) return g_heap != nil;
    g_tried = true;
    id<MTLDevice> dev = device();
    MTL4CounterHeapDescriptor* d = [MTL4CounterHeapDescriptor new];
    d.type = MTL4CounterHeapTypeTimestamp;
    d.count = (NSUInteger)(kSlots * kMaxStamps);
    NSError* err = nil;
    g_heap = [dev newCounterHeapWithDescriptor:d error:&err];
    if (!g_heap) {
        log("gpu profiler: no timestamp heap (%s)", err ? err.localizedDescription.UTF8String : "?");
        return false;
    }
    uint64_t hz = [dev queryTimestampFrequency];
    g_nsPerTick = hz ? 1e9 / (double)hz : 1.0;
    return true;
}

void stamp(const char* name) {
    if (!g_cmd || !g_heap || g_used >= kMaxStamps) return;
    [g_cmd.mtl writeTimestampIntoHeap:g_heap atIndex:(NSUInteger)(g_slot * kMaxStamps + g_used)];
    g_used++;
    g_names[g_slot].push_back(name);
}

} // namespace

bool profEnabled() { return g_optGpuStats && g_heap; }

void profBeginFrame(M4Cmd* cb) {
    static int env = -1;   // METAL189_GPU_PROFILE=1: on from the start (hosted builds)
    if (env < 0) {
        const char* e = getenv("METAL189_GPU_PROFILE");
        env = e && *e == '1';
        if (env) g_optGpuStats = true;
    }
    g_cmd = nil;
    if (!g_optGpuStats || !init()) return;
    g_slot = (g_slot + 1) % kSlots;
    g_used = 0;
    g_names[g_slot].clear();
    g_cmd = cb;
    stamp("(frame start: uploads, setup)");
    int slot = g_slot;
    [cb addCompletedHandler:^(M4Cmd*) {
        size_t n = g_names[slot].size();
        if (n < 2) return;
        NSData* data = [g_heap resolveCounterRange:NSMakeRange((NSUInteger)(slot * kMaxStamps), n)];
        if (!data || data.length < n * sizeof(MTL4TimestampHeapEntry)) return;
        const MTL4TimestampHeapEntry* t = (const MTL4TimestampHeapEntry*)data.bytes;
        std::lock_guard<std::mutex> lock(g_mu);
        for (size_t i = 0; i + 1 < n; i++) {
            uint64_t a = t[i].timestamp, b = t[i + 1].timestamp;
            if (b < a || a == 0) continue;
            double ms = (double)(b - a) * g_nsPerTick * 1e-6;
            auto& e = g_acc[g_names[slot][i]];
            e.first += ms;
            e.second++;
            g_total += ms;
        }
        if (++g_frames == 300) {
            std::vector<std::pair<double, std::string>> v;
            for (auto& [name, a] : g_acc) v.push_back({a.first / g_frames, name});
            std::sort(v.begin(), v.end(), [](auto& x, auto& y) { return x.first > y.first; });
            std::string line;
            for (auto& [ms, name] : v) {
                char buf[128];
                snprintf(buf, sizeof buf, "%s %.2f | ", name.c_str(), ms);
                line += buf;
            }
            log("gpu passes (ms/frame, total %.2f; each until the next named pass): %s", g_total / g_frames, line.c_str());
            g_acc.clear();
            g_total = 0.0;
            g_frames = 0;
        }
    }];
}

void profEndFrame(M4Cmd* cb) {
    if (cb && cb == g_cmd) stamp("(end)");
    g_cmd = nil;
}

void profRender(MTLRenderPassDescriptor*, const char* name, bool) { stamp(name); }
void profCompute(MTLComputePassDescriptor*, const char* name) { stamp(name); }
void profBlit(MTLBlitPassDescriptor*, const char* name) { stamp(name); }
void profAccel(MTLAccelerationStructurePassDescriptor*, const char* name) { stamp(name); }

} // namespace m189
