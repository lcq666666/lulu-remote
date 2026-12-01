// SPDX-License-Identifier: GPL-3.0-only
#include "display_manager.h"

#include <mmsystem.h>

#include <algorithm>
#include <cwctype>
#include <map>
#include <utility>

#include "utils.h"

namespace {

bool ContainsCaseInsensitive(const std::wstring& haystack,
                             const wchar_t* needle) {
  if (!needle || *needle == L'\0') return false;
  std::wstring lower_h = haystack;
  std::wstring lower_n(needle);
  std::transform(lower_h.begin(), lower_h.end(), lower_h.begin(),
                 [](wchar_t c) { return static_cast<wchar_t>(::towlower(c)); });
  std::transform(lower_n.begin(), lower_n.end(), lower_n.begin(),
                 [](wchar_t c) { return static_cast<wchar_t>(::towlower(c)); });
  return lower_h.find(lower_n) != std::wstring::npos;
}

bool IsLikelyVirtualDisplay(const std::wstring& device_string,
                            const std::wstring& monitor_string) {
  const std::wstring combined = device_string + L" " + monitor_string;
  return ContainsCaseInsensitive(combined, L"virtual") ||
         ContainsCaseInsensitive(combined, L"iddsample") ||
         ContainsCaseInsensitive(combined, L"indirect display") ||
         ContainsCaseInsensitive(combined, L"vdd") ||
         ContainsCaseInsensitive(combined, L"parsec") ||
         ContainsCaseInsensitive(combined, L"sunshine");
}

uint64_t FileTimeToUint64(const FILETIME& ft) {
  return (static_cast<uint64_t>(ft.dwHighDateTime) << 32) |
         static_cast<uint64_t>(ft.dwLowDateTime);
}

}  // namespace

std::vector<DisplayInfoEntry> DisplayManager::ListDisplays() const {
  std::vector<DisplayInfoEntry> results;
  DISPLAY_DEVICEW adapter{};
  adapter.cb = sizeof(adapter);
  for (DWORD idx = 0; ::EnumDisplayDevicesW(nullptr, idx, &adapter, 0); ++idx) {
    if ((adapter.StateFlags & DISPLAY_DEVICE_ACTIVE) == 0) {
      adapter = {};
      adapter.cb = sizeof(adapter);
      continue;
    }

    DEVMODEW current{};
    current.dmSize = sizeof(current);
    if (!::EnumDisplaySettingsExW(adapter.DeviceName, ENUM_CURRENT_SETTINGS,
                                  &current, 0)) {
      adapter = {};
      adapter.cb = sizeof(adapter);
      continue;
    }

    DISPLAY_DEVICEW monitor{};
    monitor.cb = sizeof(monitor);
    std::wstring monitor_name = adapter.DeviceString;
    if (::EnumDisplayDevicesW(adapter.DeviceName, 0, &monitor, 0) &&
        monitor.DeviceString[0] != L'\0') {
      monitor_name = monitor.DeviceString;
    }

    DisplayInfoEntry entry;
    entry.device_name = Utf8FromUtf16(adapter.DeviceName);
    entry.friendly_name = Utf8FromUtf16(monitor_name.c_str());
    entry.primary = (adapter.StateFlags & DISPLAY_DEVICE_PRIMARY_DEVICE) != 0;
    entry.is_virtual =
        IsLikelyVirtualDisplay(adapter.DeviceString, monitor_name);
    entry.current_width = static_cast<int>(current.dmPelsWidth);
    entry.current_height = static_cast<int>(current.dmPelsHeight);
    entry.current_hz = static_cast<int>(
        current.dmDisplayFrequency > 0 ? current.dmDisplayFrequency : 60);

    // Deduplicate modes by (width, height), keeping highest refresh rate per pair.
    std::map<std::pair<int, int>, int> best_hz;
    DEVMODEW mode{};
    mode.dmSize = sizeof(mode);
    for (DWORD m = 0;
         ::EnumDisplaySettingsExW(adapter.DeviceName, m, &mode, 0); ++m) {
      const int w = static_cast<int>(mode.dmPelsWidth);
      const int h = static_cast<int>(mode.dmPelsHeight);
      const int hz =
          static_cast<int>(mode.dmDisplayFrequency > 0 ? mode.dmDisplayFrequency : 60);
      if (w < 800 || h < 600 || mode.dmBitsPerPel < 32) continue;
      auto key = std::make_pair(w, h);
      auto it = best_hz.find(key);
      if (it == best_hz.end() || hz > it->second) {
        best_hz[key] = hz;
      }
      mode = {};
      mode.dmSize = sizeof(mode);
    }

    for (const auto& kv : best_hz) {
      entry.modes.push_back({kv.first.first, kv.first.second, kv.second});
      if (entry.modes.size() >= 48) break;
    }

    results.push_back(std::move(entry));
    adapter = {};
    adapter.cb = sizeof(adapter);
  }
  return results;
}

bool DisplayManager::SetResolution(const std::string& device_name,
                                   int width,
                                   int height,
                                   int refresh_hz) {
  if (device_name.empty() || width < 640 || width > 7680 || height < 480 ||
      height > 4320 || refresh_hz < 24 || refresh_hz > 240) {
    return false;
  }
  const std::wstring wide_device = Utf16FromUtf8(device_name);
  DEVMODEW current{};
  current.dmSize = sizeof(current);
  if (!::EnumDisplaySettingsExW(wide_device.c_str(), ENUM_CURRENT_SETTINGS,
                                &current, 0)) {
    return false;
  }

  DEVMODEW target = current;
  target.dmPelsWidth = static_cast<DWORD>(width);
  target.dmPelsHeight = static_cast<DWORD>(height);
  target.dmDisplayFrequency = static_cast<DWORD>(refresh_hz);
  target.dmFields = DM_PELSWIDTH | DM_PELSHEIGHT | DM_DISPLAYFREQUENCY;

  if (::ChangeDisplaySettingsExW(wide_device.c_str(), &target, nullptr,
                                 CDS_TEST, nullptr) != DISP_CHANGE_SUCCESSFUL) {
    // Retry without forcing refresh frequency in case monitor uses a slightly
    // different nominal rate (e.g. 59 Hz vs 60 Hz).
    target.dmFields = DM_PELSWIDTH | DM_PELSHEIGHT;
    if (::ChangeDisplaySettingsExW(wide_device.c_str(), &target, nullptr,
                                   CDS_TEST, nullptr) !=
        DISP_CHANGE_SUCCESSFUL) {
      return false;
    }
  }

  if (saved_originals_.find(wide_device) == saved_originals_.end()) {
    saved_originals_[wide_device] = current;
  }

  const LONG applied = ::ChangeDisplaySettingsExW(
      wide_device.c_str(), &target, nullptr,
      CDS_UPDATEREGISTRY | CDS_NORESET, nullptr);
  if (applied != DISP_CHANGE_SUCCESSFUL) {
    return false;
  }
  return ::ChangeDisplaySettingsExW(nullptr, nullptr, nullptr, 0, nullptr) ==
         DISP_CHANGE_SUCCESSFUL;
}

bool DisplayManager::RestoreAll() {
  if (saved_originals_.empty()) return true;
  bool all_ok = true;
  for (auto& kv : saved_originals_) {
    DEVMODEW original = kv.second;
    original.dmFields = DM_PELSWIDTH | DM_PELSHEIGHT | DM_DISPLAYFREQUENCY;
    const LONG rc = ::ChangeDisplaySettingsExW(
        kv.first.c_str(), &original, nullptr, CDS_UPDATEREGISTRY | CDS_NORESET,
        nullptr);
    if (rc != DISP_CHANGE_SUCCESSFUL) {
      all_ok = false;
    }
  }
  if (::ChangeDisplaySettingsExW(nullptr, nullptr, nullptr, 0, nullptr) !=
      DISP_CHANGE_SUCCESSFUL) {
    all_ok = false;
  }
  saved_originals_.clear();
  return all_ok;
}

HardwareTelemetrySnapshot DisplayManager::ReadHardwareTelemetry() {
  HardwareTelemetrySnapshot snap;

  MEMORYSTATUSEX mem{};
  mem.dwLength = sizeof(mem);
  if (::GlobalMemoryStatusEx(&mem)) {
    const int64_t total_mb =
        static_cast<int64_t>(mem.ullTotalPhys / (1024ULL * 1024ULL));
    const int64_t avail_mb =
        static_cast<int64_t>(mem.ullAvailPhys / (1024ULL * 1024ULL));
    snap.memory_total_mb = total_mb;
    snap.memory_used_mb = total_mb > avail_mb ? (total_mb - avail_mb) : 0;
  }

  snap.uptime_seconds = static_cast<int64_t>(::GetTickCount64() / 1000ULL);

  FILETIME idle_ft{};
  FILETIME kernel_ft{};
  FILETIME user_ft{};
  if (::GetSystemTimes(&idle_ft, &kernel_ft, &user_ft)) {
    const uint64_t idle = FileTimeToUint64(idle_ft);
    const uint64_t kernel = FileTimeToUint64(kernel_ft);
    const uint64_t user = FileTimeToUint64(user_ft);
    if (has_cpu_sample_) {
      const uint64_t d_idle = idle - last_idle_time_;
      const uint64_t d_total =
          (kernel - last_kernel_time_) + (user - last_user_time_);
      if (d_total > 0) {
        const uint64_t busy = d_total > d_idle ? (d_total - d_idle) : 0;
        snap.cpu_percent = static_cast<int>(
            std::min<uint64_t>(100ULL, (busy * 100ULL) / d_total));
      }
    }
    last_idle_time_ = idle;
    last_kernel_time_ = kernel;
    last_user_time_ = user;
    has_cpu_sample_ = true;
  }

  DISPLAY_DEVICEW adapter{};
  adapter.cb = sizeof(adapter);
  for (DWORD idx = 0; ::EnumDisplayDevicesW(nullptr, idx, &adapter, 0); ++idx) {
    if ((adapter.StateFlags & DISPLAY_DEVICE_PRIMARY_DEVICE) != 0) {
      snap.gpu_name = Utf8FromUtf16(adapter.DeviceString);
      break;
    }
    adapter = {};
    adapter.cb = sizeof(adapter);
  }
  return snap;
}

bool DisplayManager::TriggerSendSas() {
  using SendSasFn = VOID(WINAPI*)(BOOL);
  HMODULE mod = ::LoadLibraryW(L"sas.dll");
  if (!mod) return false;
  auto* fn = reinterpret_cast<SendSasFn>(::GetProcAddress(mod, "SendSAS"));
  if (!fn) {
    ::FreeLibrary(mod);
    return false;
  }
  fn(FALSE);
  ::FreeLibrary(mod);
  return true;
}

std::vector<AudioOutputEntry> DisplayManager::ListAudioOutputs() {
  std::vector<AudioOutputEntry> outputs;
  const UINT count = ::waveOutGetNumDevs();
  for (UINT i = 0; i < count && outputs.size() < 32; ++i) {
    WAVEOUTCAPSW caps{};
    if (::waveOutGetDevCapsW(i, &caps, sizeof(caps)) != MMSYSERR_NOERROR) {
      continue;
    }
    const std::wstring wide_name(caps.szPname);
    const bool is_virtual =
        ContainsCaseInsensitive(wide_name, L"cable input") ||
        ContainsCaseInsensitive(wide_name, L"vb-audio") ||
        ContainsCaseInsensitive(wide_name, L"virtual audio") ||
        ContainsCaseInsensitive(wide_name, L"voicemeeter") ||
        ContainsCaseInsensitive(wide_name, L"steam streaming") ||
        ContainsCaseInsensitive(wide_name, L"virtual cable");
    outputs.push_back(
        {static_cast<int>(i), Utf8FromUtf16(caps.szPname), is_virtual});
  }
  return outputs;
}
