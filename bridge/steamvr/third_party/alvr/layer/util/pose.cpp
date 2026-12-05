#include "pose.hpp"

#include <cmath>
#include <cstdint>
#include <cstdio>

namespace {

inline bool check_pose(const TrackedDevicePose_t & p)
{
  if (p.bPoseIsValid != 1 or p.bDeviceIsConnected != 1)
    return false;

  if (p.eTrackingResult != 200)
    return false;

  // rotation part must be orthonormal: A * transpose(A) close to identity
  const auto & m = p.mDeviceToAbsoluteTracking.m;
  for (int i = 0 ; i < 3; ++i)
  {
    for (int j = 0 ; j < 3 ; ++j)
    {
      float d = m[i][0] * m[j][0] + m[i][1] * m[j][1] + m[i][2] * m[j][2];
      if (!(std::abs(d - (i == j)) < 0.1f))
        return false;
    }
  }
  return true;
}

// End of the memory mapping that holds sp. Looked up in /proc/self/maps instead of asking pthread, so it is
// also right when the caller runs on a stack it allocated itself.
uintptr_t stack_end(uintptr_t sp)
{
  static thread_local uintptr_t lo = 0, hi = 0;
  if (sp >= lo && sp < hi)
    return hi;
  lo = hi = 0;
  if (FILE * f = fopen("/proc/self/maps", "r"))
  {
    char line[512];
    while (fgets(line, sizeof line, f))
    {
      unsigned long a, b;
      char perm[8];
      if (sscanf(line, "%lx-%lx %7s", &a, &b, perm) == 3 && sp >= a && sp < b && perm[0] == 'r')
      {
        lo = a;
        hi = b;
        break;
      }
    }
    fclose(f);
  }
  return hi;
}

}

// For a smooth experience, the correct pose for a frame must be known.
// Of course this is not part of vulkan parameters, so we must inspect
// the stack of the compositor's render thread, which calls us.
// Upstream looks for the frame of CRenderThread::UpdateAsync by name, but
// SteamVR 2.19 ships vrcompositor without symbol names, so that never
// matches. Instead scan every live frame above us for a variable that
// looks like a TrackedDevicePose_t: both booleans exactly 1, a tracking
// result of 200, and an orthonormal rotation matrix. The place is
// remembered, since the render loop calls us from the same depth each time.
const TrackedDevicePose_t & find_pose_in_call_stack()
{
  static TrackedDevicePose_t notfound;
  static thread_local const TrackedDevicePose_t * res = nullptr;
  static int reports = 0;

  volatile char here = 0;
  uintptr_t sp = ((uintptr_t)&here + 15) & ~(uintptr_t)3;
  uintptr_t end = stack_end(sp);
  static int calls = 0;
  bool report = calls++ % 300 == 0 && reports < 200;
  if (end == 0 || end <= sp)
  {
    if (report)
    {
      reports += 1;
      if (FILE * f = fopen("/tmp/skyglass_pose_scan.log", "a"))
      {
        fprintf(f, "pose scan: no stack mapping found\n");
        fclose(f);
      }
    }
    return notfound;
  }
  if (end - sp > (1u << 19))
    end = sp + (1u << 19);

  if (res != nullptr && (uintptr_t)res >= sp && (uintptr_t)res + sizeof(TrackedDevicePose_t) <= end && check_pose(*res))
    return *res;

  res = nullptr;
  int candidates = 0;
  uintptr_t first = 0;
  for (uintptr_t addr = sp; addr + sizeof(TrackedDevicePose_t) <= end; addr += 4)
  {
    auto * p = (const TrackedDevicePose_t *)addr;
    if (check_pose(*p))
    {
      if (res == nullptr)
      {
        res = p;
        first = addr;
      }
      candidates += 1;
      addr += sizeof(TrackedDevicePose_t) - 4;
    }
  }
  if (report)
  {
    reports += 1;
    if (FILE * f = fopen("/tmp/skyglass_pose_scan.log", "a"))
    {
      fprintf(f, "pose scan: %d candidate(s), first at sp+%lu, stack depth %lu\n", candidates,
              (unsigned long)(first ? first - sp : 0), (unsigned long)(end - sp));
      fclose(f);
    }
  }
  return res != nullptr ? *res : notfound;
}
